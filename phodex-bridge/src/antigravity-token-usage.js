'use strict';

// Native counters are protobuf uint64 strings. outputTokens already includes thinking.
function count(value) {
  if (typeof value === 'string' && /^\d+$/.test(value)) value = Number(value);
  return Number.isSafeInteger(value) && value >= 0 ? value : null;
}

function modelCall(metadata) {
  const usage = metadata?.modelUsage;
  const id = metadata?.modelApiContentId;
  if (!usage || typeof id !== 'string' || !id.trim()) return null;
  let tokens = 0;
  for (const key of ['inputTokens', 'cacheReadTokens', 'cacheWriteTokens', 'outputTokens']) {
    const n = count(usage[key] ?? 0);
    if (n == null) return null;
    tokens += n;
  }
  return tokens > 0 && Number.isSafeInteger(tokens) ? {id, tokens} : null;
}

// Keep only turn boundaries and counters. AGY metadata also contains provider headers.
// The stream sends a complete indexed snapshot followed by sparse replacements.
function createAntigravityTokenUsage(threadId) {
  const entries = new Map();
  let start = null, end = 0, cached = null, revision = 0;
  function observe(steps, offset = 0, indices = null, totalLength = null) {
    if (!Array.isArray(steps) || !steps.length || !Number.isSafeInteger(offset) || offset < 0) return false;
    const indexed = indices != null;
    const length = indexed ? count(totalLength) : offset + steps.length;
    if (indexed && (length == null || !Array.isArray(indices) || indices.length !== steps.length ||
        indices.some(i => !Number.isSafeInteger(i) || i < 0 || i >= length))) return false;
    const full = indexed ? steps.length === length && indices.every((i, n) => i === n) : offset === 0;
    // A sparse update without a baseline cannot identify the owning turn.
    if (indexed && !full && (start == null || length < end)) return false;
    if (indexed && !full && length > end) {
      const additions = new Set(indices.filter(i => i >= end));
      if (additions.size !== length - end) return false;
    }
    let changed = false;
    if (full || (!indexed && offset > end)) {
      entries.clear();
      start = null;
      changed = true;
    }
    if (!indexed || full) {
      const from = full ? 0 : offset;
      if (start == null || from < start) {
        start = from;
        changed = true;
      }
    }
    end = full ? length : Math.max(end, length);
    for (let i = 0; i < steps.length; i++) {
      const step = steps[i];
      const index = indexed ? indices[i] : offset + i;
      const user = step?.type === 'CORTEX_STEP_TYPE_USER_INPUT';
      const call = modelCall(step?.metadata);
      if (!user && !call) continue;
      const old = entries.get(index);
      if (old && old.user === user && (!call || (old.call?.id === call.id && old.call.tokens >= call.tokens))) continue;
      entries.set(index, {user, call});
      changed = true;
    }
    if (changed) {
      cached = null;
      revision++;
    }
    return changed;
  }

  function snapshot(running) {
    if (cached?.running === running) return cached.usage;
    let total = 0;
    const calls = new Set();
    const turns = [];
    for (const [index, entry] of [...entries].sort(([a], [b]) => a - b)) {
      if (entry.user) turns.push({id: threadId + ':step:' + index, tokens: 0});
      if (!entry.call || calls.has(entry.call.id)) continue;
      calls.add(entry.call.id);
      total += entry.call.tokens;
      if (turns.length) turns.at(-1).tokens += entry.call.tokens;
    }
    if (!total || !Number.isSafeInteger(total)) return null;
    const turnUsage = {};
    for (const turn of turns.slice(-128)) {
      if (turn.tokens > 0) turnUsage[turn.id] = {tokens: turn.tokens, completed: !running || turn !== turns.at(-1)};
    }
    const usage = start === 0 ? {sessionTokens: total, turnUsage} : Object.keys(turnUsage).length ? {turnUsage} : null;
    cached = {running, usage};
    return usage;
  }
  return {observe, snapshot, get complete() { return start === 0; }, get length() { return end; },
    get revision() { return revision; }};
}

module.exports = {createAntigravityTokenUsage};
