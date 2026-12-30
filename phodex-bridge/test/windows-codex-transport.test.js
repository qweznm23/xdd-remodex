const test = require("node:test");
const assert = require("node:assert/strict");
const { EventEmitter } = require("node:events");
const { PassThrough } = require("node:stream");
const { once } = require("node:events");
const { spawn } = require("node:child_process");
const { setTimeout: wait } = require("node:timers/promises");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const { createCodexTransport } = require("../src/codex-transport");

function fakeLauncher(t, env = {}) {
  const calls = [];
  const events = new EventEmitter();
  const transport = createCodexTransport({
    platform: "win32", env,
    spawnImpl(command, args, options) {
      const child = Object.assign(new EventEmitter(), {
        stdout: new PassThrough(), stdin: new PassThrough(), stderr: new PassThrough(),
        exitCode: null, killed: false, kill() { this.killed = true; },
      });
      calls.push({command, args, options, child});
      setImmediate(() => child.emit("spawn"));
      return child;
    },
  });
  transport.onError(error => events.emit("failure", error));
  transport.onStarted(info => events.emit("ready", info));
  t.after(() => transport.shutdown());
  const exit = stderr => {
    const child = calls[0].child;
    child.exitCode = 1;
    child.stderr.end(stderr);
    child.stdout.end();
    child.emit("close", 1, null);
  };
  return {transport, calls, events, exit};
}

for (const reason of [
  "failed to connect to socket at C:\\test (os error 2)",
  "failed to connect to socket at C:\\test (os error 10061)",
  "error: unrecognized subcommand 'proxy'",
]) {
  test("Windows starts one stdio child only after " + reason, async t => {
    const {calls, events, exit} = fakeLauncher(t);
    assert.equal(calls[0].args[2], "codex app-server proxy");
    const ready = once(events, "ready");
    exit(reason);
    await ready;
    assert.equal(calls.length, 2);
    assert.match(calls[1].args[2], /^codex app-server -c /);
    assert.equal(calls[1].options.windowsHide, true);
  });
}

test("Windows 10050 requires an independently verified absent control socket", async t => {
  const home = fs.mkdtempSync(path.join(os.tmpdir(),"rmx-"));
  t.after(() => fs.rmSync(home, {recursive:true, force:true}));
  const message = "failed to connect to socket at test (os error 10050)";
  const missing = fakeLauncher(t, {CODEX_HOME:home});
  const ready = once(missing.events, "ready");
  missing.exit(message);
  await ready;
  assert.equal(missing.calls.length,2);
  fs.mkdirSync(path.join(home, "app-server-control"));
  fs.writeFileSync(path.join(home, "app-server-control", "app-server-control.sock"), "");
  const existing = fakeLauncher(t, {CODEX_HOME:home});
  const failed = once(existing.events,"failure");
  existing.exit(message);
  const [error] = await failed;
  assert.match(error.cause.message,/10050/);
  assert.equal(existing.calls.length,1);
});

test("Windows proxy refusal keeps the diagnostic and never starts a competing child", async t => {
  const {calls, events, exit} = fakeLauncher(t);
  const failure = once(events,"failure");
  exit("failed to connect to socket at test (os error 5)");
  const [error] = await failure;
  assert.equal(error.stage,"codex_proxy_connect");
  assert.match(error.cause.message,/os error 5/);
  assert.equal(error.exitCode,1);
  assert.equal(calls.length,1);
});

test("Windows shutdown cancels startup and prevents delayed stdio fallback", async t => {
  const {calls, transport, exit} = fakeLauncher(t);
  transport.shutdown();
  exit("failed to connect to socket at test (os error 2)");
  assert.equal(calls.length,1);
  assert.equal(calls[0].child.killed,true);
});

test("Windows explicit stdio and endpoint options take precedence", async t => {
  const {calls} = fakeLauncher(t,{REMODEX_WINDOWS_CODEX_MODE:"stdio"});
  assert.match(calls[0].args[2],/^codex app-server -c /);
  class Socket extends EventEmitter {
    constructor(endpoint) { super(); assert.equal(endpoint,"ws://127.0.0.1:4500"); }
  }
  const explicit = createCodexTransport({
    endpoint:"ws://127.0.0.1:4500", platform:"win32", WebSocketImpl:Socket,
    spawnImpl() { assert.fail("explicit endpoint must not spawn anything"); },
  });
  assert.equal(explicit.mode,"websocket");
});

// Opt-in real CLI exercise. Use an empty, short home, no logins or model calls.
if (process.env.REMODEX_TEST_CODEX_PROXY === "1") {
  test("real Codex: absent daemon, then two connections sharing one app-server", {timeout:45000}, async t => {
    const home = fs.mkdtempSync(path.join(os.tmpdir(),"rmx-"));
    const env = {PATH:process.env.PATH, HOME:home, USERPROFILE:home, CODEX_HOME:home};
    for (const key of ["SystemRoot","ComSpec","PATHEXT","TEMP","TMP"]) {
      if (process.env[key]) env[key] = process.env[key];
    }
    async function check(shared) {
      const launches = [];
      const transport = createCodexTransport({
        platform:"win32",env,
        spawnImpl(command,args,opts) {
          launches.push(args[2]);
          if (process.platform === "win32") return spawn(command,args,opts);
          return spawn("codex",args[2].split(" ").slice(1),opts);
        },
      });
      try {
        await new Promise((resolve,reject) => {
          const timer=setTimeout(() => reject(new Error("No Codex response")),10000);
          timer.unref();
          transport.onError(reject);
          transport.onStarted(() => transport.send(JSON.stringify({
            id:1, method:"initialize", params:{clientInfo:{name:"remodex", version:"1.0"}, capabilities:{experimentalApi:true}},
          })));
          transport.onMessage(raw => {
            const msg=JSON.parse(raw);
            if (msg.error) return reject(new Error(msg.error.message));
            if (msg.id===1 && msg.result) {
              transport.send(JSON.stringify({method:"initialized"}));
              transport.send(JSON.stringify({id:2, method:"thread/loaded/list", params:{}}));
            }
            if (msg.id===2 && Array.isArray(msg.result?.data)) { clearTimeout(timer); resolve(); }
          });
        });
        assert.equal(launches.length, shared ? 1 : 2);
        assert.equal(transport.mode, shared ? "websocket" : "spawn");
      } finally { transport.shutdown(); }
    }
    await check(false);
    const server = spawn("codex",["app-server","--listen","unix://"],{env,stdio:["ignore","ignore","inherit"]});
    t.after(async () => {
      if (server.exitCode === null && !server.signalCode) {
        const closed = once(server,"close");
        server.kill();
        await closed;
      }
      fs.rmSync(home,{recursive:true,force:true,maxRetries:10,retryDelay:200});
    });
    const socket = path.join(home,"app-server-control","app-server-control.sock");
    for(let i=0; i<100 && !fs.existsSync(socket) && server.exitCode===null;i++) await wait(50);
    assert.equal(server.exitCode,null);
    await check(true);
    await wait(150);
    assert.equal(server.exitCode,null);
    await check(true);
  });
}
