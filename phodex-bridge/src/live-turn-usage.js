// Live accounting is scoped to a Codex connection. Only explicit history reads
// can seed a turn we joined in progress. No timers or rollout I/O on this path.
function createLiveTurnUsage() {
  const threads = new Map();

  function stateFor(threadId) {
    const state = threads.get(threadId) || { total: null, open: new Map(), closed: new Set() };
    threads.delete(threadId);
    threads.set(threadId, state);
    if (threads.size > 256) threads.delete(threads.keys().next().value);
    return state;
  }

  function start(state, id, base) {
    if (state.closed.has(id) || state.open.has(id)) return;
    // A thread-wide delta cannot separate two concurrent turns in one thread.
    const ambiguous = state.open.size > 0;
    for (const other of state.open.values()) other.ambiguous = true;
    state.open.set(id, { base, ambiguous, tokens: 0 });
    if (state.open.size > 128) state.open.delete(state.open.keys().next().value);
  }

  function close(state, id) {
    state.open.delete(id);
    state.closed.add(id);
    if (state.closed.size > 128) state.closed.delete(state.closed.values().next().value);
  }

  function seed(threadId, snapshot) {
    const total = snapshot?.usage?.sessionTokens;
    if (!isCounter(total)) return;
    const state = stateFor(threadId);
    const active = snapshot.activeTurn;
    if (state.total != null && total < state.total) {
      // A native update can beat the rollout flush when joining mid-turn.
      // Recover only the missing boundary, never replace a live counter.
      if (!active || active.id !== state.unassignedTurnId || state.open.size) return;
    } else {
      state.total = total;
      for (const [id, entry] of Object.entries(snapshot.usage.turnUsage || {})) {
        if (entry.completed) close(state, id);
      }
    }
    if (!active || typeof active.id !== "string" || !active.id || !isCounter(active.base) || active.base > total) return;
    start(state, active.id, active.base);
    const turn = state.open.get(active.id);
    if (!turn || turn.ambiguous) return;
    turn.base = active.base;
    turn.tokens = state.total - active.base;
    state.unassignedTurnId = null;
  }

  function observe(message) {
    const method = message?.method;
    if (method === "thread/reverted") {
      threads.delete(message.params?.threadId);
      return;
    }
    if (method !== "thread/tokenUsage/updated" && method !== "turn/started"
        && method !== "turn/completed" && method !== "turn/failed") return;
    const params = message.params;
    if (params?.remodexReplayedEvent || params?.remodexRolloutBootstrapReplay) return;
    const threadId = params?.threadId ?? params?.turn?.threadId;
    const turnId = params?.turnId ?? params?.turn?.id;
    if (typeof threadId !== "string" || !threadId || typeof turnId !== "string" || !turnId) return;
    const state = stateFor(threadId);
    if (state.closed.has(turnId)) return;
    if (method === "turn/started") {
      start(state, turnId, state.total);
      return;
    }

    const turn = state.open.get(turnId);
    const completed = method !== "thread/tokenUsage/updated";
    if (completed) {
      close(state, turnId);
    } else {
      const usage = params.tokenUsage;
      const total = usage?.total?.totalTokens;
      if (!isCounter(total) || (state.total != null && total <= state.total)) return;
      state.total = total;
      state.unassignedTurnId = turn ? null : turnId;
      if (!turn) {
        // An unobserved sibling may have contributed to this thread's counter.
        for (const other of state.open.values()) other.ambiguous = true;
        return;
      }
      if (turn.ambiguous) return;
      if (turn.base == null) {
        // Cold start: only the first native request following turn/started can
        // establish the initial counter. Never sum repeated "last" snapshots.
        const last = usage?.last?.totalTokens;
        if (!isCounter(last) || last > total) {
          turn.ambiguous = true;
          return;
        }
        turn.base = total - last;
      }
      turn.tokens = total - turn.base;
    }
    if (!turn || turn.ambiguous || turn.tokens <= 0) return;
    return {
      method: "thread/tokenUsage/updated",
      params: {
        threadId, turnId,
        usage: {
          sessionTokens: state.total,
          turnUsage: { [turnId]: { tokens: turn.tokens, completed } },
        },
      },
    };
  }

  return { observe, seed, forget: (threadId) => threads.delete(threadId), clear: () => threads.clear() };
}

function isCounter(value) {
  return Number.isSafeInteger(value) && value >= 0;
}

module.exports = { createLiveTurnUsage };
