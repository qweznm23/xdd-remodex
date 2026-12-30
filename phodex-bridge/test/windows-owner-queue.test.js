const test = require("node:test");
const assert = require("node:assert/strict");
const { spawn } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const http = require("node:http");
const { once } = require("node:events");
const { createInterface } = require("node:readline");
const { setTimeout: wait } = require("node:timers/promises");

// Local stub only. No credentials or requests to a model service.
if (process.env.REMODEX_TEST_CODEX_PROXY === "1")
  test(
    "Codex native queue crosses independent stdio servers with no Desktop pipe",
    { timeout: 100000 },
    async (t) => {
      const home = fs.mkdtempSync(path.join(os.tmpdir(), "rmx-q-"));
      // Windows can keep a helper's inherited working directory locked
      // after app-server exits. Keep it separate from our disposable home.
      const cwd = process.platform === "win32" ? os.tmpdir() : home;
      const env = { PATH: process.env.PATH, HOME: home, USERPROFILE: home, CODEX_HOME: home };
      for (const key of ["SystemRoot", "TEMP", "TMP", "ComSpec", "PATHEXT", "SystemDrive", "WINDIR"])
        if (process.env[key]) env[key] = process.env[key];
      const server = http.createServer((req, res) => {
        req.resume();
        if (!req.url.endsWith("/responses")) {
          res.writeHead(404).end();
          return;
        }
        res.writeHead(200, { "Content-Type": "text/event-stream" });
        for (const data of [
          { type: "response.created", response: { id: "test", status: "in_progress" } },
          {
            type: "response.output_item.done",
            item: {
              type: "message",
              role: "assistant",
              id: "answer",
              content: [{ type: "output_text", text: "OK" }],
            },
          },
          { type: "response.completed", response: { id: "test", status: "completed", output: [] } },
        ])
          res.write("data: " + JSON.stringify(data) + "\n\n");
        res.end();
      });
      server.listen(0, "127.0.0.1");
      await once(server, "listening");
      const kids = [];
      t.after(async () => {
        for (const p of kids) if (p.exitCode == null) p.stdin.end();
        await Promise.all(
          kids.map(async (p) => {
            if (p.exitCode != null || p.signalCode != null) return;
            const timer = setTimeout(() => p.kill(), 5000);
            try { await once(p, "exit"); } finally { clearTimeout(timer); }
          }),
        );
        server.closeAllConnections();
        server.close();
        await fs.promises.rm(home, { recursive: true, force: true, maxRetries: 36, retryDelay: 100 });
      });
      fs.writeFileSync(
        path.join(home, "config.toml"),
        `model = "gpt-5.4"
model_provider = "test"
[features]
daemon_auto_start = false
shell_snapshot = false
[model_providers.test]
name = "Test"
base_url = "http://127.0.0.1:${server.address().port}/v1"
wire_api = "responses"
request_max_retries = 0
stream_max_retries = 0
`,
      );
      async function connect(name) {
        const p = spawn("codex", ["app-server"], { env, cwd, stdio: ["pipe", "pipe", "inherit"] });
        kids.push(p);
        const events = [],
          pending = new Map();
        let id = 0;
        createInterface({ input: p.stdout }).on("line", (line) => {
          const m = JSON.parse(line);
          if (m.id != null && !m.method) pending.get(m.id)?.(m);
          else events.push(m);
        });
        function rpc(method, params) {
          return new Promise((resolve, reject) => {
            const key = ++id;
            const timeout = setTimeout(() => reject(new Error(method + " timed out")), 9000);
            pending.set(key, (m) => {
              clearTimeout(timeout);
              pending.delete(key);
              if (m.error) reject(Object.assign(new Error(m.error.message), { code: m.error.code }));
              else resolve(m.result);
            });
            p.stdin.write(JSON.stringify({ id: key, method, params }) + "\n");
          });
        }
        await rpc("initialize", {
          clientInfo: { name, version: "1.0" },
          capabilities: { experimentalApi: true },
        });
        p.stdin.write('{"method":"initialized"}\n');
        return { rpc, events };
      }
      const owner = await connect("desktop_test");
      const {
        thread: { id: threadId },
      } = await owner.rpc("thread/start", { cwd, approvalPolicy: "never", sandbox: "read-only" });
      const input = (text) => [{ type: "text", text, text_elements: [] }];
      await owner.rpc("turn/start", { threadId, input: input("test one") });
      const completed = () =>
        owner.events.filter((m) => m.method === "turn/completed" && m.params.threadId === threadId);
      for (let i = 0; i < 100 && !completed().length; i++) await wait(100);
      assert.equal(
        completed()[0]?.params.turn.status,
        "completed",
        JSON.stringify(completed()[0]?.params.turn.error),
      );
      const bridge = await connect("remodex");
      const { createDesktopIpcActionFollower } = require("../src/desktop-ipc-action-follower");
      const previousHome = process.env.CODEX_HOME;
      process.env.CODEX_HOME = home;
      const live = [];
      const mirror = require("../src/rollout-live-mirror").createRolloutLiveMirrorController({
        sendApplicationResponse: (raw) => live.push(JSON.parse(raw)),
      });
      t.after(() => {
        mirror.stopAll();
        if (previousHome == null) delete process.env.CODEX_HOME;
        else process.env.CODEX_HOME = previousHome;
      });
      const outbound = [];
      const follower = createDesktopIpcActionFollower({
        platform: "win32",
        socketPath:
          process.platform === "win32"
            ? String.raw`\\.\pipe\missing-${require("node:crypto").randomUUID()}`
            : path.join(home, "no-ipc"),
        onExternalQueue: (id) => mirror.observeExternalQueue(id),
        readThreadMetadata: (id) => bridge.rpc("thread/read", { threadId: id, includeTurns: false }),
        resumeThreadLocally: (m) => bridge.rpc("thread/resume", m.params),
        checkNativeQueue: (id) => bridge.rpc("thread/queue/list", { threadId: id, limit: 1 }),
        sendApplicationResponse: (raw) => outbound.push(JSON.parse(raw)),
      });
      t.after(() => follower.stopAll());
      follower.observeInbound(
        JSON.stringify({ id: 1, method: "thread/resume", params: { threadId, excludeTurns: true } }),
      );
      for (let i = 0; i < 100 && !outbound.length; i++) await wait(100);
      assert.equal(
        outbound[0]?.error?.data?.submissionRoute,
        "codexNativeQueue",
        JSON.stringify(outbound[0]?.error),
      );
      assert.equal(outbound[0].error.data.threadId, threadId);
      assert.equal(outbound[0].error.data.diagnostic.cause.code, -32600);
      assert.equal((await bridge.rpc("thread/queue/list", { threadId })).data.length, 0);
      const clientUserMessageId = require("node:crypto").randomUUID();
      assert.ok(follower.hasExternalQueue(threadId));
      for (const method of ["thread/queue/list", "thread/queue/delete"]) {
        assert.equal(follower.observeInbound(JSON.stringify({id: 2, method, params: {threadId}})), false);
      }
      const { createQueueReceipts } = require("../src/queue-receipts");
      const receipts = () => createQueueReceipts(path.join(home, "receipts"), bridge.rpc);
      const params = { threadId, clientUserMessageId, input: input("test two") };
      const receipt = await receipts().add(params);
      assert.ok(receipt.queuedSubmissionId);
      assert.deepEqual(await receipts().add(params), receipt);
      for (let i = 0; i < 180 && completed().length < 2; i++) await wait(100);
      assert.equal(completed().length, 2);
      assert.equal(completed()[1].params.turn.status, "completed");
      assert.equal((await bridge.rpc("thread/queue/list", { threadId })).data.length, 0);
      const started = () => live.filter(m => m.method === "turn/started" && m.params.threadId === threadId);
      for (let i = 0; i < 35 && !started().length; i++) await wait(100);
      assert.equal(started().length, 1, JSON.stringify(live.map(m => m.method)));
      const { thread } = await bridge.rpc("thread/read", { threadId, includeTurns: true });
      assert.deepEqual(
        thread.turns.flatMap((turn) =>
          turn.items.filter((item) => item.type === "userMessage").map((item) => item.content[0].text),
        ),
        ["test one", "test two"],
      );
    },
  );
