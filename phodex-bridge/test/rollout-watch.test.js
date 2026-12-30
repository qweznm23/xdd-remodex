// FILE: rollout-watch.test.js
// Purpose: Verifies rollout token parsing prefers last-turn usage over cumulative session totals.
// Layer: Unit test
// Exports: node:test suite
// Depends on: node:test, node:assert/strict, ../src/rollout-watch

const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const test = require("node:test");
const assert = require("node:assert/strict");
const { setTimeout: wait } = require("node:timers/promises");

const {
  contextUsageFromTokenCountPayload,
  createThreadRolloutActivityWatcher,
  findRecentRolloutFileForContextRead,
  invalidateRolloutLookupCache,
  readLatestContextWindowUsage,
} = require("../src/rollout-watch");

test("contextUsageFromTokenCountPayload prefers last_token_usage totals", () => {
  const usage = contextUsageFromTokenCountPayload({
    info: {
      total_token_usage: {
        total_tokens: 123_884_753,
      },
      last_token_usage: {
        total_tokens: 200_930,
      },
      model_context_window: 258_400,
    },
  });

  assert.deepEqual(usage, {
    tokensUsed: 200_930,
    tokenLimit: 258_400,
    sessionTokens: 123_884_753,
  });
});

test("session totals are independent of context availability and reasoning is part of output", () => {
  assert.deepEqual(contextUsageFromTokenCountPayload({
    info: { totalTokenUsage: { totalTokens: 3_000_000_000 }, modelContextWindow: 500 },
  }), { sessionTokens: 3_000_000_000 });
  assert.deepEqual(contextUsageFromTokenCountPayload({
    info: { total_token_usage: { total_tokens: 0 } },
  }), { sessionTokens: 0 });
  assert.deepEqual(contextUsageFromTokenCountPayload({
    info: {
      last_token_usage: { input_tokens: 100, output_tokens: 22, reasoning_output_tokens: 12 },
      total_token_usage: { total_tokens: -1 },
      model_context_window: 500,
    },
  }), { tokensUsed: 122, tokenLimit: 500 });
});

test("watcher and history read preserve changes to just the cumulative counter", async (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const previousCodexHome = process.env.CODEX_HOME;
  process.env.CODEX_HOME = homeDir;
  const file = path.join(threadDir, "rollout-2026-03-05T13-23-27-thread-a.jsonl");
  const append = (total_tokens) => fs.appendFileSync(file, JSON.stringify({
    type: "event_msg",
    payload: { type: "token_count", info: {
      model_context_window: 500, last_token_usage: { total_tokens: 80 },
      total_token_usage: { total_tokens },
    } },
  }) + "\n");
  append(3_000_000_000);
  const totals = [];
  const watcher = createThreadRolloutActivityWatcher({
    threadId: "thread-a", intervalMs: 5, onUsage: ({ usage }) => totals.push(usage.sessionTokens),
  });
  t.after(() => {
    watcher.stop();
    restoreCodexHome(previousCodexHome);
    fs.rmSync(homeDir, { recursive: true, force: true });
  });
  append(3_000_000_080);
  await wait(30);
  assert.deepEqual(totals, [3_000_000_000, 3_000_000_080]);
  assert.deepEqual(readLatestContextWindowUsage({ threadId: "thread-a" }).usage,
    { tokensUsed: 80, tokenLimit: 500, sessionTokens: 3_000_000_080 });
});

test("watcher falls back to the thread-scoped rollout when turn id is unavailable", async (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const previousCodexHome = process.env.CODEX_HOME;
  process.env.CODEX_HOME = homeDir;
  t.after(() => {
    restoreCodexHome(previousCodexHome);
    fs.rmSync(homeDir, { recursive: true, force: true });
  });

  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-23-27-thread-a.jsonl"), {
    turnId: "turn-a",
    tokensUsed: 111,
    tokenLimit: 1_000,
  });
  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-25-27-thread-b.jsonl"), {
    turnId: "turn-b",
    tokensUsed: 999,
    tokenLimit: 1_000,
  });

  const usages = [];
  const watcher = createThreadRolloutActivityWatcher({
    threadId: "thread-a",
    intervalMs: 5,
    lookupTimeoutMs: 100,
    idleTimeoutMs: 100,
    onUsage: ({ usage }) => usages.push(usage),
  });

  await wait(30);
  watcher.stop();

  assert.deepEqual(usages[0], {
    tokensUsed: 111,
    tokenLimit: 1_000,
  });
});

test("watcher prefers the newest rollout when the same thread has multiple files", async (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const previousCodexHome = process.env.CODEX_HOME;
  process.env.CODEX_HOME = homeDir;
  t.after(() => {
    restoreCodexHome(previousCodexHome);
    fs.rmSync(homeDir, { recursive: true, force: true });
  });

  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-23-27-thread-a.jsonl"), {
    turnId: "turn-a-old",
    tokensUsed: 111,
    tokenLimit: 1_000,
  });
  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-25-27-thread-a.jsonl"), {
    turnId: "turn-a-new",
    tokensUsed: 333,
    tokenLimit: 1_000,
  });

  const usages = [];
  const watcher = createThreadRolloutActivityWatcher({
    threadId: "thread-a",
    intervalMs: 5,
    lookupTimeoutMs: 100,
    idleTimeoutMs: 100,
    onUsage: ({ usage }) => usages.push(usage),
  });

  await wait(30);
  watcher.stop();

  assert.deepEqual(usages[0], {
    tokensUsed: 333,
    tokenLimit: 1_000,
  });
});

test("watcher falls back to an older thread rollout outside the recent lookback window", async (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const previousCodexHome = process.env.CODEX_HOME;
  process.env.CODEX_HOME = homeDir;
  t.after(() => {
    restoreCodexHome(previousCodexHome);
    fs.rmSync(homeDir, { recursive: true, force: true });
  });

  const nowMs = Date.UTC(2026, 2, 12, 13, 30, 0);
  const oldRolloutPath = path.join(threadDir, "rollout-2026-03-05T13-23-27-thread-a.jsonl");
  writeRolloutFile(oldRolloutPath, {
    turnId: "turn-a-old",
    tokensUsed: 555,
    tokenLimit: 1_000,
  });
  setFileMTime(oldRolloutPath, nowMs - (24 * 60 * 60 * 1000));

  const newerOtherPath = path.join(threadDir, "rollout-2026-03-12T13-29-00-thread-b.jsonl");
  writeRolloutFile(newerOtherPath, {
    turnId: "turn-b-new",
    tokensUsed: 999,
    tokenLimit: 1_000,
  });
  setFileMTime(newerOtherPath, nowMs - 60_000);

  const usages = [];
  const watcher = createThreadRolloutActivityWatcher({
    threadId: "thread-a",
    intervalMs: 5,
    lookupTimeoutMs: 100,
    idleTimeoutMs: 100,
    now: () => nowMs,
    onUsage: ({ usage }) => usages.push(usage),
  });

  await wait(30);
  watcher.stop();

  assert.deepEqual(usages[0], {
    tokensUsed: 555,
    tokenLimit: 1_000,
  });
});

test("readLatestContextWindowUsage prefers the thread-scoped rollout over newer unrelated files", (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const previousCodexHome = process.env.CODEX_HOME;
  process.env.CODEX_HOME = homeDir;
  t.after(() => {
    restoreCodexHome(previousCodexHome);
    fs.rmSync(homeDir, { recursive: true, force: true });
  });

  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-23-27-thread-a.jsonl"), {
    turnId: "turn-a",
    tokensUsed: 222,
    tokenLimit: 1_000,
  });
  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-25-27-thread-b.jsonl"), {
    turnId: "turn-b",
    tokensUsed: 999,
    tokenLimit: 1_000,
  });

  const result = readLatestContextWindowUsage({ threadId: "thread-a" });
  assert.deepEqual(result?.usage, {
    tokensUsed: 222,
    tokenLimit: 1_000,
  });
  assert.match(result?.rolloutPath ?? "", /thread-a\.jsonl$/);
});

test("readLatestContextWindowUsage prefers the newest same-thread rollout", (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const previousCodexHome = process.env.CODEX_HOME;
  process.env.CODEX_HOME = homeDir;
  t.after(() => {
    restoreCodexHome(previousCodexHome);
    fs.rmSync(homeDir, { recursive: true, force: true });
  });

  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-23-27-thread-a.jsonl"), {
    turnId: "turn-a-old",
    tokensUsed: 222,
    tokenLimit: 1_000,
  });
  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-25-27-thread-a.jsonl"), {
    turnId: "turn-a-new",
    tokensUsed: 444,
    tokenLimit: 1_000,
  });

  const result = readLatestContextWindowUsage({ threadId: "thread-a" });
  assert.deepEqual(result?.usage, {
    tokensUsed: 444,
    tokenLimit: 1_000,
  });
  assert.match(result?.rolloutPath ?? "", /13-25-27-thread-a\.jsonl$/);
});

test("readLatestContextWindowUsage falls back when the matching rollout is outside the recent candidate slice", (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const previousCodexHome = process.env.CODEX_HOME;
  process.env.CODEX_HOME = homeDir;
  t.after(() => {
    restoreCodexHome(previousCodexHome);
    fs.rmSync(homeDir, { recursive: true, force: true });
  });

  const oldRolloutPath = path.join(threadDir, "rollout-2026-03-05T13-23-27-thread-a.jsonl");
  writeRolloutFile(oldRolloutPath, {
    turnId: "turn-a-old",
    tokensUsed: 321,
    tokenLimit: 1_000,
  });
  setFileMTime(oldRolloutPath, Date.UTC(2026, 2, 10, 12, 0, 0));

  const newerOtherPath = path.join(threadDir, "rollout-2026-03-12T13-25-27-thread-b.jsonl");
  writeRolloutFile(newerOtherPath, {
    turnId: "turn-b-new",
    tokensUsed: 999,
    tokenLimit: 1_000,
  });
  setFileMTime(newerOtherPath, Date.UTC(2026, 2, 12, 13, 25, 27));

  const result = readLatestContextWindowUsage({
    threadId: "thread-a",
    candidateLimit: 1,
  });

  assert.deepEqual(result?.usage, {
    tokensUsed: 321,
    tokenLimit: 1_000,
  });
  assert.match(result?.rolloutPath ?? "", /thread-a\.jsonl$/);
});

test("readLatestContextWindowUsage returns null when no rollout matches the requested thread", (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const previousCodexHome = process.env.CODEX_HOME;
  process.env.CODEX_HOME = homeDir;
  t.after(() => {
    restoreCodexHome(previousCodexHome);
    fs.rmSync(homeDir, { recursive: true, force: true });
  });

  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-25-27-thread-b.jsonl"), {
    turnId: "turn-b",
    tokensUsed: 999,
    tokenLimit: 1_000,
  });

  const result = readLatestContextWindowUsage({ threadId: "missing-thread" });
  assert.equal(result, null);
  assert.equal(readLatestContextWindowUsage({ threadId: "missing-thread", turnId: "turn-b" }), null);
});

test("context lookup reuses the candidate-list walk within its TTL", (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const sessionsRoot = path.join(homeDir, "sessions");
  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-25-27-thread-a.jsonl"), {
    turnId: "turn-a",
    tokensUsed: 111,
    tokenLimit: 1_000,
  });
  const trackedFs = createTrackedFs();
  t.after(() => {
    invalidateRolloutLookupCache({ fsModule: trackedFs });
    fs.rmSync(homeDir, { recursive: true, force: true });
  });

  findRecentRolloutFileForContextRead(sessionsRoot, {
    threadId: "missing-a",
    fsModule: trackedFs,
    now: () => 1_000,
  });
  const readsAfterFirstLookup = trackedFs.readdirCalls;
  findRecentRolloutFileForContextRead(sessionsRoot, {
    threadId: "missing-b",
    fsModule: trackedFs,
    now: () => 2_999,
  });
  assert.equal(trackedFs.readdirCalls, readsAfterFirstLookup);

  findRecentRolloutFileForContextRead(sessionsRoot, {
    threadId: "missing-c",
    fsModule: trackedFs,
    now: () => 3_000,
  });
  assert.ok(trackedFs.readdirCalls > readsAfterFirstLookup);
});

test("context lookup negative memo skips a repeated tree walk", (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const sessionsRoot = path.join(homeDir, "sessions");
  writeRolloutFile(path.join(threadDir, "rollout-2026-03-05T13-25-27-thread-a.jsonl"), {
    turnId: "turn-a",
    tokensUsed: 111,
    tokenLimit: 1_000,
  });
  const trackedFs = createTrackedFs();
  t.after(() => {
    invalidateRolloutLookupCache({ fsModule: trackedFs });
    fs.rmSync(homeDir, { recursive: true, force: true });
  });

  assert.equal(findRecentRolloutFileForContextRead(sessionsRoot, {
    threadId: "missing-thread",
    fsModule: trackedFs,
    now: () => 1_000,
  }), null);
  const readsAfterFirstLookup = trackedFs.readdirCalls;
  invalidateRolloutLookupCache({ root: sessionsRoot, fsModule: trackedFs });

  assert.equal(findRecentRolloutFileForContextRead(sessionsRoot, {
    threadId: "missing-thread",
    fsModule: trackedFs,
    now: () => 1_100,
  }), null);
  assert.equal(trackedFs.readdirCalls, readsAfterFirstLookup);
});

function makeTemporarySessionsHome() {
  const homeDir = fs.mkdtempSync(path.join(os.tmpdir(), "rollout-watch-"));
  const threadDir = path.join(homeDir, "sessions", "2026", "03", "12");
  fs.mkdirSync(threadDir, { recursive: true });
  return { homeDir, threadDir };
}

function createTrackedFs() {
  return {
    ...fs,
    readdirCalls: 0,
    readdirSync(...args) {
      this.readdirCalls += 1;
      return fs.readdirSync(...args);
    },
  };
}

function writeRolloutFile(filePath, { turnId, tokensUsed, tokenLimit }) {
  const lines = [
    JSON.stringify({
      timestamp: "2026-03-05T13:23:27.971Z",
      type: "event_msg",
      payload: {
        type: "task_started",
        turn_id: turnId,
        model_context_window: tokenLimit,
      },
    }),
    JSON.stringify({
      timestamp: "2026-03-05T13:23:29.357Z",
      type: "event_msg",
      payload: {
        type: "token_count",
        info: {
          last_token_usage: {
            total_tokens: tokensUsed,
          },
          model_context_window: tokenLimit,
        },
      },
    }),
    "",
  ];
  fs.writeFileSync(filePath, lines.join("\n"));
}

function setFileMTime(filePath, timeMs) {
  const timestamp = new Date(timeMs);
  fs.utimesSync(filePath, timestamp, timestamp);
}

function restoreCodexHome(previousCodexHome) {
  if (previousCodexHome == null) {
    delete process.env.CODEX_HOME;
    return;
  }
  process.env.CODEX_HOME = previousCodexHome;
}

test("turn usage follows rollout boundaries, deduplicates repeated totals and finalizes without another count", async (t) => {
  const { homeDir, threadDir } = makeTemporarySessionsHome();
  const previousHome = process.env.CODEX_HOME;
  process.env.CODEX_HOME = homeDir;
  const file = path.join(threadDir, "rollout-2026-03-05T13-23-27-thread-a.jsonl");
  const event = (type, turn_id) => fs.appendFileSync(file,
    JSON.stringify({ type: "event_msg", payload: { type, turn_id } }) + "\n");
  const count = (total, last) => fs.appendFileSync(file, JSON.stringify({
    type: "event_msg", payload: { type: "token_count", info: {
      total_token_usage: { total_tokens: total }, last_token_usage: { total_tokens: last },
      model_context_window: 1000,
    } },
  }) + "\n");
  event("task_started", "a");
  count(40, 40);
  count(40, 40);
  count(100, 60);
  event("task_complete", "a");
  event("task_started", "b");
  count(100, 60);
  count(180, 80);
  const updates = [];
  const watcher = createThreadRolloutActivityWatcher({
    threadId: "thread-a", intervalMs: 5, onUsage: ({ usage }) => updates.push(usage.turnUsage),
  });
  t.after(() => {
    watcher.stop();
    restoreCodexHome(previousHome);
    fs.rmSync(homeDir, { recursive: true, force: true });
  });
  assert.deepEqual(updates[0], { a: { tokens: 100, completed: true }, b: { tokens: 80, completed: false } });
  event("task_complete", "b");
  await wait(30);
  assert.deepEqual(updates[1].b, { tokens: 80, completed: true });
  assert.deepEqual(readLatestContextWindowUsage({ threadId: "thread-a" }).usage.turnUsage, updates[1]);
  event("task_started", "parallel");
  count(210, 30);
  event("task_started", "sibling");
  count(250, 40);
  event("task_complete", "parallel");
  event("task_complete", "sibling");
  event("task_started", "reset");
  count(120, 70);
  event("task_complete", "reset");
  assert.deepEqual(readLatestContextWindowUsage({ threadId: "thread-a" }).usage.turnUsage, updates[1]);
  fs.truncateSync(file);
  event("task_started", "inherited");
  count(333, 100);
  event("task_complete", "inherited");
  assert.equal(readLatestContextWindowUsage({ threadId: "thread-a" }).usage.turnUsage, undefined);
});
