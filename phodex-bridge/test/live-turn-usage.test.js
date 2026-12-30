const test = require("node:test");
const assert = require("node:assert/strict");
const { createLiveTurnUsage } = require("../src/live-turn-usage");

function stream() {
  const live = createLiveTurnUsage();
  const event = (method, threadId, id) => live.observe({ method, params: { threadId, turn: { id } } });
  return {
    live,
    start: (thread, id) => event("turn/started", thread, id),
    end: (thread, id) => event("turn/completed", thread, id),
    push(threadId, turnId, totalTokens, last, extra = {}) {
      const tokenUsage = { total: { totalTokens }, last: { totalTokens: last } };
      const response = live.observe({ method: "thread/tokenUsage/updated", params: { threadId, turnId, tokenUsage, ...extra } });
      return response?.params.usage.turnUsage[turnId]?.tokens;
    },
  };
}

test("native live accounting survives long pauses, duplicates, skipped snapshots and late events", (t) => {
  t.mock.timers.enable({ apis: ["Date", "setTimeout", "setInterval"] });
  const { start, end, push } = stream();
  start("thread", "first");
  t.mock.timers.tick(14000);
  assert.equal(push("thread", "first", 1000, 1000), 1000);
  start("thread", "first");
  assert.equal(push("thread", "first", 1000, 1000), undefined);
  t.mock.timers.tick(90000);
  assert.equal(push("thread", "first", 1300, 100), 1300);
  assert.equal(push("thread", "first", 1200, 100), undefined);
  assert.deepEqual(end("thread", "first").params.usage.turnUsage.first, { tokens: 1300, completed: true });
  assert.equal(end("thread", "first"), undefined);
  start("thread", "second");
  assert.equal(push("thread", "first", 1500, 200), undefined);
  assert.equal(push("thread", "second", 1700, 150), 400);
  assert.equal(push("thread", "second", 1900, 200, { remodexReplayedEvent: true }), undefined);
});

test("mid-turn history restores the baseline and cannot roll live counters back", () => {
  const { live, push, end } = stream();
  assert.equal(push("thread", "turn", 5010, 10), undefined);
  live.seed("thread", { usage: { sessionTokens: 5010 }, activeTurn: { id: "turn", base: 4500 } });
  assert.equal(push("thread", "turn", 5100, 90), 600);
  live.seed("thread", { usage: { sessionTokens: 5000 }, activeTurn: { id: "turn", base: 4800 } });
  assert.equal(push("thread", "turn", 5200, 100), 700);
  assert.equal(end("thread", "turn").params.usage.turnUsage.turn.tokens, 700);
});

test("a delayed rollout can supply the missing baseline only for the matching native turn", () => {
  const { live, push, end } = stream();
  assert.equal(push("thread", "live", 5200, 100), undefined);
  live.seed("thread", { usage: { sessionTokens: 5000 }, activeTurn: { id: "old", base: 4000 } });
  assert.equal(end("thread", "old"), undefined);
  live.seed("thread", { usage: { sessionTokens: 5100 }, activeTurn: { id: "live", base: 4500 } });
  assert.equal(push("thread", "live", 5300, 100), 800);
  assert.equal(end("thread", "live").params.usage.sessionTokens, 5300);
});

test("a completed history entry closes a missed turn and reverting resets the session baseline", () => {
  const { live, start, push } = stream();
  start("a", "first");
  assert.equal(push("a", "first", 100, 100), 100);
  live.seed("a", { usage: { sessionTokens: 300, turnUsage: { first: { tokens: 300, completed: true } } } });
  start("a", "second");
  assert.equal(push("a", "first", 350, 50), undefined);
  assert.equal(push("a", "second", 500, 100), 200);
  live.observe({ method: "thread/reverted", params: { threadId: "a" } });
  start("a", "new");
  assert.equal(push("a", "new", 320, 20), 20);
});

test("parallel sessions are independent and overlapping sibling turns do not share charges", () => {
  const { live, start, end, push } = stream();
  live.seed("a", { usage: { sessionTokens: 3100000000 } });
  start("a", "same");
  start("b", "same");
  assert.equal(push("a", "same", 3100000222, 22), 222);
  assert.equal(push("b", "same", 330, 30), 30);
  start("a", "overlap");
  assert.equal(push("a", "overlap", 3100000444, 222), undefined);
  assert.equal(end("a", "same"), undefined);
  assert.equal(end("a", "overlap"), undefined);
  assert.equal(push("b", "same", 400, 70), 100);
  live.forget("b");
  assert.equal(push("b", "same", 470, 70), undefined);
  start("a", "next");
  assert.equal(push("a", "next", 3100000544, 100), 100);
  live.clear();
  assert.equal(end("a", "next"), undefined);
});

test("malformed, unscoped and synthetic updates cannot fabricate a count", () => {
  const { live, start, push, end } = stream();
  start("a", "t");
  assert.equal(push("a", "", 10, 10), undefined);
  assert.equal(push("a", "t", -1, 0), undefined);
  assert.equal(push("a", "t", 2 ** 54, 10), undefined);
  assert.equal(live.observe({ method: "thread/tokenUsage/updated", params: {
    threadId: "a", turnId: "t", usage: { sessionTokens: 90 },
  } }), undefined);
  assert.equal(push("a", "t", 100, 200), undefined);
  assert.equal(end("a", "t"), undefined);
});
