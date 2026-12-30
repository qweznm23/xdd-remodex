'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const {createAntigravityTokenUsage} = require('../src/antigravity-token-usage');
const {createAntigravitySource} = require('../src/antigravity-runtime');

const threadId = 'antigravity:desktop:fixture';
const turn = index => threadId + ':step:' + index;
const user = {type: 'CORTEX_STEP_TYPE_USER_INPUT', userInput: {items: []}, status: 'CORTEX_STEP_STATUS_DONE'};
const call = (id, output = '12') => ({
  type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: 'done'},
  metadata: {modelApiContentId: id, modelUsage: {
    inputTokens: '5', cacheReadTokens: '70', outputTokens: output, thinkingOutputTokens: '8',
    responseOutputTokens: '4', responseHeader: {private: 'never forward'}, messageId: 'private',
  }},
});

test('AGY full and sparse stream frames count unique calls once, including cached input and thinking', () => {
  const t = createAntigravityTokenUsage(threadId);
  assert.equal(t.observe([call('a')], 0, [1], 2), false);
  assert.equal(t.snapshot(true), null);
  const full = [user, call('a'), call('a'), user, call('b')];
  t.observe(full, 0, [0, 1, 2, 3, 4], 5);
  assert.deepEqual(t.snapshot(true), {sessionTokens: 174, turnUsage: {
    [turn(0)]: {tokens: 87, completed: true}, [turn(3)]: {tokens: 87, completed: false},
  }});
  assert.equal(t.observe([call('b')], 0, [4], 5), false);
  t.observe([call('b', '17')], 0, [4], 5);
  t.observe([call('c')], 0, [5], 6);
  t.observe([call('b', '12')], 0, [4], 6);
  assert.equal(t.snapshot(true).sessionTokens, 266);
  assert.deepEqual(t.snapshot(false).turnUsage[turn(3)], {tokens: 179, completed: true});
  assert.equal(t.observe([call('x')], 0, [6], 6), false);
  assert.equal(t.observe([call('x', '-1')], 0, [5], 6), false);
  assert.equal(t.snapshot(false).sessionTokens, 266);
  t.observe([user, call('new')], 0, [0, 1], 2);
  assert.deepEqual(t.snapshot(false), {sessionTokens: 87, turnUsage: {[turn(0)]: {tokens: 87, completed: true}}});
});

test('AGY incomplete tails omit partial turns and session totals, cap history without capping totals', () => {
  const t = createAntigravityTokenUsage(threadId);
  t.observe([call('orphan'), user, call('visible')], 80);
  assert.deepEqual(t.snapshot(true), {turnUsage: {[turn(81)]: {tokens: 87, completed: false}}});
  t.observe(Array.from({length: 130}, (_, i) => [user, call(String(i))]).flat());
  const snapshot = t.snapshot(false);
  assert.equal(Object.keys(snapshot.turnUsage).length, 128);
  assert.equal(snapshot.sessionTokens, 130 * 87);
  assert.equal(snapshot.turnUsage[turn(0)], undefined);
  assert.equal(snapshot.turnUsage[turn(258)].tokens, 87);
});

function fixture(t, options) {
  const stateDir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-usage-'));
  const events = [], errors = [];
  const runtime = createAntigravitySource({
    stateDir, idPrefix: 'antigravity:desktop:', pollIntervalMs: 0,
    onNotification: e => events.push(e), onError: e => errors.push(e),
    readNativeCatalog: async () => ({sessions: [{sessionId: 'fixture', cwd: '/projects/test',
      updatedAt: '2026-12-07T01:00:00Z', ...options.row()}]}),
    readNativeSteps: options.read, stepPollIntervalMs: options.interval || 0,
  });
  t.after(async () => { await runtime.shutdown(); fs.rmSync(stateDir, {recursive: true, force: true}); });
  const request = {method: 'thread/contextWindow/read', params: {threadId}};
  assert.equal(runtime.shouldHandleRequest(request), true);
  return {runtime, events, errors, read: () => runtime.handleRequest(request)};
}

test('AGY context requests and native mirror notifications agree on turn identity and final status', async t => {
  let status = 'active';
  const row = () => ({status, stepCount: 2, lastUserInputStepIndex: 0});
  const {read, runtime, events} = fixture(t, {row, interval: 20,
    read: async (_, offset) => ({steps: [user, call('a')].slice(offset), stepOffset: offset, row: row()})});
  const expected = completed => ({threadId, usage: {sessionTokens: 87, turnUsage: {[turn(0)]: {tokens: 87, completed}}}});
  assert.deepEqual(await read(), expected(false));
  const updates = () => events.filter(e => e.method === 'thread/tokenUsage/updated');
  for (let n = 0; n < 100 && !updates().length; n++) await new Promise(r => setTimeout(r, 10));
  assert.deepEqual(updates().map(e => e.params), [expected(false)]);
  status = 'idle';
  await runtime.refreshThreadCatalog({force: true});
  assert.deepEqual(updates().map(e => e.params), [expected(false), expected(true)]);
  assert.deepEqual(await read(), expected(true));
  const page = await runtime.handleRequest({method: 'thread/turns/list', params: {threadId, itemsView: 'notLoaded'}});
  assert.equal(page.data[0].id, turn(0));
});

test('only a native size limit allows a tail read and the original error remains available', async t => {
  const limit = Object.assign(new Error('native limit'), {code: 'RESPONSE_LIMIT', stage: 'native/steps'});
  const row = () => ({status: 'idle', stepCount: 200, lastUserInputStepIndex: 20});
  const {read, errors} = fixture(t, {row, read: async (_, offset) => {
    if (!offset) throw limit;
    return {steps: [user, call('a')], stepOffset: offset, row: row()};
  }});
  assert.deepEqual((await read()).usage, {turnUsage: {[turn(20)]: {tokens: 87, completed: true}}});
  assert.equal(errors[0], limit);
  const failure = Object.assign(new Error('native read'), {code: 'NATIVE_AUTH_FAILED', stage: 'native/steps', cause: limit});
  const other = fixture(t, {row, read: async () => { throw failure; }});
  await assert.rejects(other.read(), error => error === failure && error.cause === limit && error.stage === 'native/steps');
});

test('a late usage read cannot replace a newer native counter or hold up the mirror', async t => {
  const row = () => ({status: 'active', stepCount: 2, lastUserInputStepIndex: 0});
  let release;
  const delayed = new Promise(resolve => { release = resolve; });
  let first = true;
  const {read, events} = fixture(t, {row, interval: 20, read: async (_, offset) => {
    if (first) {
      first = false;
      await delayed;
      return {steps: [user, call('a', '1')], stepOffset: 0, row: row()};
    }
    return {steps: [user, call('a')].slice(offset), stepOffset: offset, row: row()};
  }});
  const reading = read();
  try {
    for (let n = 0; n < 100 && !events.some(e => e.method === 'thread/tokenUsage/updated'); n++) {
      await new Promise(r => setTimeout(r, 10));
    }
    assert.ok(events.some(e => e.method === 'thread/tokenUsage/updated'));
  } finally {
    release();
  }
  assert.equal((await reading).usage.sessionTokens, 87);
});
