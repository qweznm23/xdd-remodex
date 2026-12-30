// Codex can emit the same cumulative snapshot repeatedly. Only charge the change
// between two known boundaries, never the sum of the per-request snapshots.
const { TERMINAL_TASK_EVENT_TYPES } = require("./rollout-turn-semantics");

function createTurnTokenTracker() {
  const open = new Set();
  const turns = new Map();
  let previous;
  let current;
  let latest;
  function record(completed) {
    const tokens = previous - current.base;
    if (Number.isSafeInteger(tokens) && tokens > 0) {
      turns.set(current.id, { tokens, completed });
      if (turns.size > 128) turns.delete(turns.keys().next().value);
    }
  }
  function observe(payload, usage) {
    const id = payload.turn_id || payload.turnId;
    if (payload.type === "task_started") {
      if (!id || open.has(id)) return;
      open.add(id);
      // An untagged token_count cannot be attributed across overlapping turns.
      if (current) turns.delete(current.id);
      current = open.size === 1 ? { id, base: previous } : null;
    } else if (TERMINAL_TASK_EVENT_TYPES.has(payload.type)) {
      const target = id || (open.size === 1 ? open.values().next().value : null);
      if (current && target === current.id) {
        record(true);
        current = null;
      }
      open.delete(target);
    } else if (usage) {
      latest = usage;
      const total = usage.sessionTokens;
      if (total == null) return;
      if (current && ((id && id !== current.id) || total < previous)) {
        turns.delete(current.id);
        current = null;
      }
      if (current && previous == null) {
        // A truncated tail or fork can start with a nonzero inherited counter.
        const last = payload.info.last_token_usage ?? payload.info.lastTokenUsage;
        if (total === 0 || total === (last?.total_tokens ?? last?.totalTokens)) current.base = 0;
      }
      previous = total;
      if (current) record(false);
    }
  }
  return {
    observe,
    activeTurn() {
      return current && Number.isSafeInteger(current.base) ? { id: current.id, base: current.base } : null;
    },
    snapshot() {
      if (!latest || !turns.size) return latest;
      return { ...latest, turnUsage: Object.fromEntries(turns) };
    },
  };
}

module.exports = { createTurnTokenTracker };
