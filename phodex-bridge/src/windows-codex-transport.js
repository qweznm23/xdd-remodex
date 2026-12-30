// The CLI proxy is a byte tunnel to the existing daemon's AF_UNIX socket.
// Desktop's named pipe speaks a different, length-prefixed IPC protocol.
const fs = require("node:fs");
const path = require("node:path");
const { homedir } = require("node:os");
const { Duplex } = require("node:stream");
const { StringDecoder } = require("node:string_decoder");

function fallbackReason(exitCode, stderr, env) {
  if (!Number.isInteger(exitCode) || exitCode === 0) return null;
  if (/unrecognized subcommand ['`"]proxy['`"]/i.test(stderr)) return "proxy_unsupported";
  if (!/failed to connect to socket at /i.test(stderr)) return null;
  // ERROR_FILE_NOT_FOUND, ERROR_PATH_NOT_FOUND and WSAECONNREFUSED.
  if (/\(os error (?:2|3|10061)\)/.test(stderr)) return "daemon_absent";
  // Windows AF_UNIX can also return WSAENETDOWN on a missing socket directory.
  // A network error alone is never evidence that starting a writer is safe.
  if (/\(os error 10050\)/.test(stderr)) {
    const home = env.CODEX_HOME || path.join(env.USERPROFILE || homedir(), ".codex");
    const endpoint = path.join(home, "app-server-control", "app-server-control.sock");
    try {
      if (!fs.lstatSync(endpoint, { throwIfNoEntry: false })) return "socket_absent_10050";
    } catch (error) {
      // Preserve access errors instead of treating them as missing files.
      throw Object.assign(new Error("Unable to verify the Codex socket after WSAENETDOWN", { cause: error }),
        { code: error.code });
    }
  }
  return null;
}

function createWindowsCodexTransport({ env, spawnImpl, WebSocketImpl, fallback, stopChild, timeoutMs = 6000 }) {
  const listeners = {};
  let stopped = false;
  let active;
  let opened = false;
  let settled = false;
  let stderr = "";
  let interrupted;
  const decoder = new StringDecoder("utf8");
  const child = spawnImpl(env.ComSpec || "cmd.exe", ["/d", "/c", "codex app-server proxy"], {
    env: { ...env }, windowsHide: true, stdio: ["pipe", "pipe", "pipe"],
  });
  // No TCP listener or network connection: the HTTP upgrade runs on the proxy's pipes.
  const stream = Duplex.from({ readable: child.stdout, writable: child.stdin });
  const socket = new WebSocketImpl("ws://localhost/", {
    createConnection: () => stream,
    handshakeTimeout: timeoutMs,
    perMessageDeflate: false,
  });
  const deadline = setTimeout(() => fail(Object.assign(new Error("Codex proxy handshake timed out"), {
    code: "ETIMEDOUT", cause: interrupted,
  })), timeoutMs);
  deadline.unref?.();

  function dispose() {
    clearTimeout(deadline);
    if (socket.readyState === WebSocketImpl.CONNECTING || socket.readyState === WebSocketImpl.OPEN) socket.terminate();
    stream.destroy();
    if (child.exitCode === null && child.signalCode == null) stopChild(child);
  }
  function fail(cause) {
    if (stopped || settled) return;
    settled = true;
    dispose();
    const stage = opened ? "codex_proxy_stream" : "codex_proxy_connect";
    const error = Object.assign(new Error(`${stage}: ${cause.message}`, { cause }), {
      code: cause.code, stage, exitCode: child.exitCode, signal: child.signalCode,
    });
    listeners.error?.(error);
  }
  child.stderr.on("data", chunk => { stderr = (stderr + decoder.write(chunk)).slice(-4096); });
  child.on("error", fail);
  child.on("close", (code, signal) => {
    if (settled || stopped) return;
    stderr += decoder.end();
    let reason;
    try {
      reason = !opened && !signal && fallbackReason(code, stderr, env);
    } catch (error) {
      error.suppressed = [new Error(stderr.trim(), {cause: interrupted})];
      fail(error);
      return;
    }
    if (reason) {
      settled = true;
      clearTimeout(deadline);
      stream.destroy();
      console.info(`[remodex] stage=codex_proxy_connect result=${reason} exit=${code} fallback=stdio`);
      try {
        active = fallback();
        active.onStarted(info => { if (!stopped) listeners.started?.(info); });
        active.onMessage(message => { if (!stopped) listeners.message?.(message); });
        active.onError(error => { if (!stopped) listeners.error?.(error); });
        active.onClose((...args) => listeners.close?.(...args));
      } catch (error) {
        listeners.error?.(error);
      }
      return;
    }
    fail(Object.assign(new Error(stderr.trim() || `Codex proxy closed (exit=${code}, signal=${signal})`, {
      cause: interrupted,
    }), { code: interrupted?.code || "CODEX_PROXY_EXIT" }));
  });

  socket.on("open", () => {
    if (stopped || settled) return;
    opened = true;
    clearTimeout(deadline);
    console.info("[remodex] stage=codex_proxy_connect result=connected transport=shared-daemon");
    listeners.started?.({ mode: "websocket", launchDescription: "codex app-server proxy" });
  });
  socket.on("message", data => {
    if (opened && !stopped && !settled) listeners.message?.(data.toString("utf8"));
  });
  socket.on("error", error => {
    // On early EOF wait for the child exit diagnostic before deciding on fallback.
    if (opened || !["ECONNRESET", "EPIPE", "ERR_STREAM_PREMATURE_CLOSE"].includes(error.code)) fail(error);
    else interrupted = error;
  });
  socket.on("close", (code, reason) => {
    if (!opened || stopped || settled) return;
    settled = true;
    dispose();
    listeners.close?.(code, reason.toString("utf8"));
  });

  return {
    waitForTransport: true,
    get mode() { return active?.mode || "websocket"; },
    describe: () => active?.describe() || "codex app-server proxy",
    send(message) {
      if (active) return active.send(message);
      if (!opened || stopped || settled || socket.readyState !== WebSocketImpl.OPEN) {
        throw new Error("Codex proxy is not connected");
      }
      socket.send(message);
    },
    onStarted(handler) { listeners.started = handler; },
    onMessage(handler) { listeners.message = handler; },
    onError(handler) { listeners.error = handler; },
    onClose(handler) { listeners.close = handler; },
    shutdown() {
      if (stopped) return;
      stopped = true;
      if (active) active.shutdown();
      else if (!settled) dispose();
    },
  };
}

module.exports = { createWindowsCodexTransport };
