// FILE: codex-transport.js
// Purpose: Abstracts the Codex-side transport so the bridge can talk to either a spawned app-server or an existing WebSocket endpoint.
// Layer: CLI helper
// Exports: createCodexTransport
// Depends on: child_process, fs, path, ws

const { execFile, spawn } = require("child_process");
const { homedir } = require("node:os");
const { promisify } = require("node:util");
const { randomUUID } = require("node:crypto");
const fs = require("fs");
const path = require("path");
const WebSocket = require("ws");
const { resolveBundledCodexCommand, resolveCodexAppPath } = require("./codex-desktop-app");

function createCodexTransport({
  endpoint = "",
  env = process.env,
  appPath = "",
  platform = process.platform,
  spawnImpl = spawn,
  WebSocketImpl = WebSocket,
  runCommand = promisify(execFile),
} = {}) {
  if (endpoint) {
    const home = path.resolve(env.CODEX_HOME || path.join(env.HOME || homedir(), ".codex"));
    const localDaemon = (platform === "linux" || platform === "darwin")
      && endpoint === `ws+unix://${path.join(home, "app-server-control/app-server-control.sock")}:/`;
    if (localDaemon || (platform === "darwin" && endpoint.startsWith("ws+unix:"))) {
      return unixTransport(
        () => createWebSocketTransport({ endpoint, WebSocketImpl }),
        localDaemon ? signal => startLocalDaemon({ env, home, platform, runCommand, signal }) : null
      );
    }
    return createWebSocketTransport({ endpoint, WebSocketImpl });
  }

  const spawnServer = () => createSpawnTransport({ env, appPath, platform, spawnImpl });
  if (platform === "win32" && env.REMODEX_WINDOWS_CODEX_MODE !== "stdio") {
    const { createWindowsCodexTransport } = require("./windows-codex-transport");
    return createWindowsCodexTransport({
      env, spawnImpl, WebSocketImpl, fallback: spawnServer, stopChild: shutdownCodexProcess,
    });
  }
  return spawnServer();
}

async function startLocalDaemon({ env, home, platform, runCommand, signal }) {
  const installed = path.join(home, "packages/app-server-daemon/current/bin/codex");
  const command = fs.existsSync(installed) ? installed : "codex";
  const args = ["app-server", "daemon", "start"];
  const options = { env, signal, timeout: 30_000, maxBuffer: 16_384 };
  // A root system service must not leave the shared daemon in its own
  // KillMode=control-group. A transient scope inherits the launch environment.
  if (platform === "linux" && process.getuid?.() === 0 && env.INVOCATION_ID
      && fs.readFileSync("/proc/self/cgroup", "utf8").includes("/system.slice/")) {
    await runCommand("systemd-run", ["--scope", "--quiet", "--no-ask-password", "--", command, ...args], options);
  } else {
    await runCommand(command, args, options);
  }
}

function unixTransport(connect, startDaemon) {
  const events = createListenerBag();
  const controller = new AbortController();
  let active, deadline = 0, retry = null, restoring = false, stopped = false, onRestarting;
  let wakeAttempted = false;
  function attach() {
    const link = active = connect();
    let opened = false;
    let missing = null;
    link.onMessage(message => { if (active === link) events.emitMessage(message); });
    link.onStarted(info => {
      if (active !== link || stopped) return;
      const reconnected = restoring;
      opened = true;
      wakeAttempted = false;
      deadline = 0;
      restoring = false;
      events.emitStarted({ ...info, reconnected });
    });
    link.onError(error => {
      if (active !== link || stopped) return;
      if (startDaemon && !opened && ["ENOENT", "ECONNREFUSED"].includes(error.code)) {
        missing = error;
        return;
      }
      const transient = ["ENOENT", "ECONNREFUSED", "ECONNRESET", "EPIPE"].includes(error.code);
      if (!transient || Date.now() >= deadline) events.emitError(error);
    });
    link.onClose(async (code, reason) => {
      if (active !== link) return;
      if (stopped) { events.emitClose(code, reason); return; }
      if (missing && !deadline && !wakeAttempted) {
        wakeAttempted = true;
        try {
          await startDaemon(controller.signal);
        } catch (cause) {
          if (stopped) return;
          const error = new Error(`codex app-server daemon start failed after ${missing.code}: ${cause.message}`, { cause });
          Object.assign(error, { stage: "codex_daemon_start", code: cause.code, socketError: missing });
          events.emitError(error);
          events.emitClose(code, reason);
          return;
        }
        if (stopped) return;
        deadline = Date.now() + 15_000;
      } else if (!(startDaemon && opened) && Date.now() >= deadline) {
        if (missing) events.emitError(missing);
        events.emitClose(code, reason);
        return;
      }
      if (opened && !restoring) { restoring = true; onRestarting?.(); }
      retry = setTimeout(attach, 350);
    });
  }
  attach();
  return {
    mode: "websocket", waitForLocalDaemon: Boolean(startDaemon), describe: () => active.describe(), send: message => active.send(message),
    expectRestart: () => { deadline = Date.now() + 180_000; },
    restartFinished: () => { if (!restoring) deadline = 0; },
    onRestarting: handler => { onRestarting = handler; },
    onStarted: handler => { events.onStarted = handler; }, onClose: handler => { events.onClose = handler; },
    onMessage: handler => { events.onMessage = handler; }, onError: handler => { events.onError = handler; },
    shutdown() { stopped = true; controller.abort(); clearTimeout(retry); active.shutdown(); },
  };
}

function createSpawnTransport({ env, appPath, platform, spawnImpl = spawn }) {
  const launchPlans = createCodexLaunchPlans({ env, appPath, platform });
  let launchIndex = -1;
  let activeLaunch = null;
  let codex = null;
  let stdoutBuffer = "";
  let stderrBuffer = "";
  let didRequestShutdown = false;
  let didReportError = false;
  let retiring = null;
  let generation = null;
  const listeners = createListenerBag();

  spawnNextLaunch();

  return {
    mode: "spawn",
    childIdentity() {
      if (!generation || retiring || didRequestShutdown || codex.exitCode !== null || codex.signalCode) {
        throw new Error("The bridge-owned Codex child is unavailable");
      }
      return generation;
    },
    async restartOwned(expected) {
      if (this.childIdentity() !== expected) throw new Error("The bridge-owned Codex changed before restart");
      const old = codex;
      retiring = old;
      let timeout, second;
      let onClose;
      try {
        await new Promise((resolve, reject) => {
          onClose = resolve;
          old.once("close", onClose);
          second = setTimeout(() => old.kill("SIGTERM"), 3000);
          timeout = setTimeout(() => reject(new Error("Timed out stopping bridge-owned Codex")), 15000);
          old.stdin.end();
          old.kill("SIGTERM");
        });
        if (didRequestShutdown) throw new Error("Bridge stopped during Codex restart");
        // Reuse the executable that actually launched, including a bundled binary.
        launchIndex -= 1;
        spawnNextLaunch();
        const replacement = codex;
        await new Promise((resolve, reject) => {
          const started = () => { replacement.removeListener("error", failed); resolve(); };
          const failed = error => { replacement.removeListener("spawn", started); reject(error); };
          replacement.once("spawn", started);
          replacement.once("error", failed);
        });
        return generation;
      } finally {
        clearTimeout(second);
        clearTimeout(timeout);
        old.removeListener("close", onClose);
        retiring = null;
      }
    },
    describe() {
      return activeLaunch?.description || launchPlans[0]?.description || "`codex app-server`";
    },
    send(message) {
      if (!codex.stdin.writable || codex.stdin.destroyed || codex.stdin.writableEnded) {
        return;
      }

      codex.stdin.write(message.endsWith("\n") ? message : `${message}\n`);
    },
    onMessage(handler) {
      listeners.onMessage = handler;
    },
    onClose(handler) {
      listeners.onClose = handler;
    },
    onError(handler) {
      listeners.onError = handler;
    },
    onStarted(handler) {
      listeners.onStarted = handler;
    },
    shutdown() {
      didRequestShutdown = true;
      shutdownCodexProcess(codex);
    },
  };

  // Retries the launch once with the bundled desktop binary when the shell-visible
  // `codex` command is unavailable in daemon environments like launchd.
  function spawnNextLaunch() {
    launchIndex += 1;
    activeLaunch = launchPlans[launchIndex] || null;
    if (!activeLaunch) {
      return;
    }

    stdoutBuffer = "";
    stderrBuffer = "";
    codex = spawnImpl(activeLaunch.command, activeLaunch.args, activeLaunch.options);
    generation = null;
    attachChildListeners(codex, activeLaunch);
  }

  function attachChildListeners(child, launch) {
    child.on("spawn", () => {
      if (child !== codex) {
        return;
      }

      generation = randomUUID();
      listeners.emitStarted({
        mode: "spawn",
        launchDescription: launch.description,
      });
    });
    child.on("error", (error) => {
      if (child !== codex) {
        return;
      }

      if (!didRequestShutdown && shouldRetryLaunchError(error, launchIndex, launchPlans)) {
        spawnNextLaunch();
        return;
      }

      didReportError = true;
      listeners.emitError(error);
    });
    child.on("close", (code, signal) => {
      if (child !== codex || child === retiring) {
        return;
      }

      if (!didRequestShutdown && !didReportError && code !== 0) {
        didReportError = true;
        listeners.emitError(createCodexCloseError({
          code,
          signal,
          stderrBuffer,
          launchDescription: launch.description,
        }));
        return;
      }

      listeners.emitClose(code, signal);
    });
    // Ignore broken-pipe shutdown noise once the child is already going away.
    child.stdin.on("error", (error) => {
      if (child !== codex) {
        return;
      }

      if (didRequestShutdown && isIgnorableStdinShutdownError(error)) {
        return;
      }

      if (isIgnorableStdinShutdownError(error)) {
        return;
      }

      didReportError = true;
      listeners.emitError(error);
    });
    // Keep stderr muted during normal operation, but preserve enough output to
    // explain launch failures when the child exits before the bridge can use it.
    child.stderr.on("data", (chunk) => {
      if (child !== codex) {
        return;
      }
      stderrBuffer = appendOutputBuffer(stderrBuffer, chunk.toString("utf8"));
    });

    child.stdout.on("data", (chunk) => {
      if (child !== codex) {
        return;
      }
      stdoutBuffer += chunk.toString("utf8");
      let newlineIndex;
      while ((newlineIndex = stdoutBuffer.indexOf("\n")) !== -1) {
        const line = stdoutBuffer.substring(0, newlineIndex).trim();
        stdoutBuffer = stdoutBuffer.substring(newlineIndex + 1);
        if (line) {
          listeners.emitMessage(line);
        }
      }
    });
  }
}

// Make explicit Desktop handoff responsive after unsubscribe. Codex unloads
// only unsubscribed, inactive threads, and this override stays in our child.
const LOCAL_APP_SERVER_ARGS = ["app-server", "-c", "thread_unload_delay_secs=1"];

// Builds a single, platform-aware launch path so the bridge never "guesses"
// between multiple commands and accidentally starts duplicate runtimes.
function createCodexLaunchPlans({
  env,
  appPath = "",
  platform = process.platform,
  fsImpl = fs,
  pathImpl = path,
} = {}) {
  const sharedOptions = {
    stdio: ["pipe", "pipe", "pipe"],
    env: { ...env },
  };

  if (platform === "win32") {
    return [{
      command: env.ComSpec || "cmd.exe",
      args: ["/d", "/c", `codex ${LOCAL_APP_SERVER_ARGS.join(" ")}`],
      options: {
        ...sharedOptions,
        windowsHide: true,
      },
      description: "`cmd.exe /d /c codex app-server`",
    }];
  }

  const launches = [{
    command: "codex",
    args: LOCAL_APP_SERVER_ARGS,
    options: sharedOptions,
    description: "`codex app-server`",
  }];

  const bundledCommand = resolveBundledCodexCommand(
    resolveCodexAppPath({ appPath, platform, homeDir: env.HOME, fsImpl }),
    { fsImpl, pathImpl }
  );
  if (bundledCommand) {
    launches.push({
      command: bundledCommand,
      args: LOCAL_APP_SERVER_ARGS,
      options: sharedOptions,
      description: `\`${bundledCommand} app-server\``,
    });
  }

  return launches;
}

// Stops the exact process tree we launched on Windows so the shell wrapper
// does not leave a child Codex process running in the background.
function shutdownCodexProcess(codex) {
  if (codex.killed || codex.exitCode !== null) {
    return;
  }

  if (process.platform === "win32" && codex.pid) {
    const killer = spawn("taskkill", ["/pid", String(codex.pid), "/t", "/f"], {
      stdio: "ignore",
      windowsHide: true,
    });
    killer.on("error", () => {
      codex.kill();
    });
    return;
  }

  codex.kill("SIGTERM");
}

function createCodexCloseError({ code, signal, stderrBuffer, launchDescription }) {
  const details = stderrBuffer.trim();
  const reason = details || `Process exited with code ${code}${signal ? ` (signal: ${signal})` : ""}.`;
  return new Error(formatCodexLaunchFailure({
    launchDescription,
    reason,
  }));
}

// Turns common Codex auth/config failures into recovery guidance without handling secrets in Remodex.
function formatCodexLaunchFailure({ launchDescription, reason }) {
  const message = `Codex launcher ${launchDescription} failed: ${reason}`;
  const missingEnvVar = extractMissingEnvironmentVariable(reason);
  if (!missingEnvVar) {
    return message;
  }

  const guidance = [
    `Codex is asking for ${missingEnvVar}, which usually means your Codex config forces API-key auth or a custom provider env var.`,
    "Remodex does not store or forward OpenAI API keys.",
    "Recommended fix: run `codex login` on this Mac, then restart Remodex.",
    "If you intentionally use API-key auth, run `printenv OPENAI_API_KEY | codex login --with-api-key` or make that env var available to the Remodex daemon yourself.",
  ];
  return `${message}\n${guidance.join("\n")}`;
}

function extractMissingEnvironmentVariable(reason) {
  const match = String(reason || "").match(/Missing environment variable:\s*`?([A-Za-z_][A-Za-z0-9_]*)`?/i);
  return match ? match[1] : "";
}

function appendOutputBuffer(buffer, chunk) {
  const next = `${buffer}${chunk}`;
  return next.slice(-4_096);
}

function isIgnorableStdinShutdownError(error) {
  return error?.code === "EPIPE" || error?.code === "ERR_STREAM_DESTROYED";
}

function shouldRetryLaunchError(error, launchIndex, launchPlans) {
  return error?.code === "ENOENT" && launchIndex < launchPlans.length - 1;
}

function createWebSocketTransport({ endpoint, WebSocketImpl = WebSocket }) {
  const socket = new WebSocketImpl(endpoint);
  const listeners = createListenerBag();
  const openState = WebSocketImpl.OPEN ?? WebSocket.OPEN ?? 1;
  const connectingState = WebSocketImpl.CONNECTING ?? WebSocket.CONNECTING ?? 0;

  socket.on("message", (chunk) => {
    const message = typeof chunk === "string" ? chunk : chunk.toString("utf8");
    if (message.trim()) {
      listeners.emitMessage(message);
    }
  });
  socket.on("open", () => {
    listeners.emitStarted({
      mode: "websocket",
      launchDescription: endpoint,
    });
  });

  socket.on("close", (code, reason) => {
    const safeReason = reason ? reason.toString("utf8") : "no reason";
    listeners.emitClose(code, safeReason);
  });

  socket.on("error", (error) => listeners.emitError(error));

  return {
    mode: "websocket",
    describe() {
      return endpoint;
    },
    send(message) {
      if (socket.readyState === openState) {
        socket.send(message);
      }
    },
    onMessage(handler) {
      listeners.onMessage = handler;
    },
    onClose(handler) {
      listeners.onClose = handler;
    },
    onError(handler) {
      listeners.onError = handler;
    },
    onStarted(handler) {
      listeners.onStarted = handler;
    },
    shutdown() {
      if (socket.readyState === openState || socket.readyState === connectingState) {
        socket.close();
      }
    },
  };
}

function createListenerBag() {
  return {
    onMessage: null,
    onClose: null,
    onError: null,
    onStarted: null,
    emitMessage(message) {
      this.onMessage?.(message);
    },
    emitClose(...args) {
      this.onClose?.(...args);
    },
    emitError(error) {
      this.onError?.(error);
    },
    emitStarted(info) {
      this.onStarted?.(info);
    },
  };
}

module.exports = {
  createCodexLaunchPlans,
  createCodexTransport,
  extractMissingEnvironmentVariable,
  formatCodexLaunchFailure,
};
