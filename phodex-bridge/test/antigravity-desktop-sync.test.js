'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const {EventEmitter} = require('node:events');
const {createAntigravitySource, AGY_PINNED_SECTION_ID} = require('../src/antigravity-runtime');
const {createAnnotationWriter, createNativeMessageSender, normalizeNativeCatalog, nativeReadState,
  createNativeCatalogReader, startOwnerCascade, sendOwnerMessage} = require('../src/antigravity-native-catalog');
const {mergeOpenCodeThreadsIntoListResponse} = require('../src/bridge');

function row(title = '原生标题') {
  return {summary: title, annotations: {title}, status: 'CASCADE_RUN_STATUS_IDLE',
    trajectoryMetadata: {workspaceUris: ['file:///projects/app'], projectId: 'project'},
    createdTime: '2026-12-01T00:00:00Z', trajectoryId: 'trajectory'};
}

async function fixture(t, handler) {
  const server = http.createServer(async (req, res) => {
    let text = '';
    for await (const part of req) text += part;
    const result = handler(req.url.split('/').pop(), JSON.parse(text), res);
    res.end(JSON.stringify(result));
  });
  await new Promise(r => server.listen(0, '127.0.0.1', r));
  t.after(() => { server.closeAllConnections(); server.close(); });
  return {httpPort: server.address().port, csrfToken: 'fixture', pid: 1};
}

test('desktop sends locale on creation and submission and preserves planner language', async t => {
  const calls = [];
  const owner = await fixture(t, (method, params) => { calls.push(params); return {}; });
  await startOwnerCascade(owner, '/projects/app', {locale: 'zh-CN', projectId: 'project'});
  await sendOwnerMessage(owner, 'id', [{type: 'text', text: '中文'}], {responseLanguage: 'zh-CN'});
  assert.deepEqual(calls.map(c => c.metadata.locale), ['zh-CN', 'zh-CN']);
  assert.equal(calls[1].cascadeConfig.plannerConfig.responseLanguage, 'zh-CN');
});

test('cold index adds empty and archived conversations without replacing live execution or including children', async () => {
  const index = {live: row('旧标题'), cold: row(), child: row('子任务')};
  index.cold.annotations.archived = true;
  index.child.trajectoryMetadata.parentConversationId = 'cold';
  const read = createNativeCatalogReader({getOwners: async () => [{}], getSnapshot: () => index,
    read: async () => ({trajectorySummaries: {live: {...row('新标题'), status: 'CASCADE_RUN_STATUS_RUNNING'}}})});
  const {sessions} = await read();
  assert.equal(sessions.length, 2);
  assert.equal(sessions[0].title, '新标题');
  assert.equal(sessions[0].status, 'active');
  assert.equal(sessions[1].updatedAt, index.cold.createdTime);
  assert.equal(sessions[1].annotations.archived, true);
});

test('annotation merges preserve unrelated fields, reject stale reads, and never claim unconfirmed writes', async t => {
  const current = row();
  let writes = 0, mode = 'ok';
  const owner = await fixture(t, (method, params, res) => {
    if (method === 'GetAllCascadeTrajectories') return {trajectorySummaries: {id: current}};
    assert.equal(method, 'UpdateConversationAnnotations');
    assert.equal(params.mergeAnnotations, true);
    writes++;
    if (mode === 'denied') { res.writeHead(403); return {code: 'permission_denied'}; }
    if (mode === 'ok') Object.assign(current.annotations, params.annotations);
    return {};
  });
  const writer = createAnnotationWriter({getOwners: async () => [owner]});
  assert((await writer('id', {title: '过期建议'}, {onlyUntitled: true})).skipped);
  assert((await writer('id', {markedAsUnread: false}, {expectedRevision: 'stale'})).skipped);
  assert.equal(writes, 0);
  await writer('id', {pinned: true});
  assert.equal(current.annotations.title, '原生标题');
  mode = 'ignored';
  await assert.rejects(writer('id', {pinned: false}), e =>
    e.code === 'ANNOTATION_UNCONFIRMED' && e.stage.endsWith('/verify') && e.data.outcomeUnknown);
  mode = 'denied';
  await assert.rejects(writer('id', {archived: true}), e =>
    e.code === 'NATIVE_AUTH_FAILED' && e.stage === 'antigravity/annotations' &&
    e.data.httpStatus === 403 && e.data.body.includes('permission_denied'));
});

test('missing explicit model never sends with the account default', async () => {
  let sent = 0;
  const sender = createNativeMessageSender({getOwners: async () => [{}],
    readModels: async () => ({defaultOverrideModelConfig: {modelOrAlias: {model: 'MODEL_DEFAULT'}}}),
    send: async () => { sent++; }});
  await assert.rejects(sender('id', [], {model: 'antigravity/not-present'}),
    e => e.code === 'MODEL_UNAVAILABLE' && e.data.notSubmitted && e.stage.endsWith('/model'));
  assert.equal(sent, 0);
});

function source(t, extra) {
  const stateDir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-source-'));
  const runtime = createAntigravitySource({stateDir, idPrefix: 'antigravity:desktop:', appDataDir: 'antigravity',
    readNativeCatalog: async () => ({sessions: []}), pollIntervalMs: 0, stepPollIntervalMs: 0, ...extra});
  t.after(async () => {await runtime.shutdown(); fs.rmSync(stateDir, {recursive: true, force: true});});
  return {runtime, stateDir};
}

test('Chinese seed is written only on first successful send and never invokes generic Codex title generation', async t => {
  const calls = [];
  const {runtime} = source(t, {
    startNativeSession: async () => ({sessionId: 'id'}), sendNativeMessage: async () => ({submitted: true}),
    writeAnnotations: async (id, patch, options) => {
      calls.push({id, patch, options}); return {row: row(patch.title)};
    },
  });
  const {thread} = await runtime.handleRequest({method: 'thread/start', params: {cwd: '/projects/app'}});
  const titleReq = {method: 'thread/generateTitle', params: {model: 'antigravity/test', message: '请测试中文标题'}};
  assert(runtime.shouldHandleRequest(titleReq));
  assert.equal((await runtime.handleRequest(titleReq)).title, '测试中文标题');
  const params = {threadId: thread.id, input: [{type: 'text', text: '帮我检查模型选择。\nAttached files:\nsecret'}]};
  await runtime.handleRequest({method: 'turn/start', params});
  await new Promise(r => setImmediate(r));
  assert.deepEqual(calls, [{id: 'id', patch: {title: '检查模型选择'}, options: {onlyUntitled: true}}]);
});

test('desktop metadata follows folder moves, English renames, pin, archive and read revisions', async t => {
  const current = row();
  current.trajectoryMetadata = {projectId: 'outside-of-project'};
  const manager = Object.assign(new EventEmitter(), {shutdown: async () => {}, getOwners: async () => []});
  const {runtime, stateDir} = source(t, {
    lsManager: manager, writeAnnotations: async () => assert.fail('read must not mutate AGY'),
    readNativeCatalog: async () => normalizeNativeCatalog({trajectorySummaries: {id: current}}),
  });
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active[0].projectless, true);
  assert(fs.readdirSync(stateDir).some(f => f.endsWith('.projectless.json')));
  current.trajectoryMetadata = row().trajectoryMetadata;
  current.annotations = {title: 'Desktop rename', pinned: true, markedAsUnread: true, archived: true};
  await runtime.refreshThreadCatalog({force: true});
  const {active, archived} = runtime.listThreadCatalog();
  assert.equal(active.length, 0);
  assert.equal(archived[0].title, 'Desktop rename');
  assert.equal(archived[0].cwd, '/projects/app');
  assert.equal(archived[0].sectionId, AGY_PINNED_SECTION_ID);
  assert(!fs.readdirSync(stateDir).some(f => f.endsWith('.projectless.json')));
  const original = {id: 1,result: {data: [],readStates: {existing: {revision: 'keep'}}}};
  const response = JSON.parse(mergeOpenCodeThreadsIntoListResponse(JSON.stringify(original), archived));
  assert.equal(response.result.readStates.existing.revision, 'keep');
  assert.deepEqual(response.result.readStates[archived[0].id], nativeReadState(current));
  assert.equal(archived[0].readState.firstUnread.type, 'threadStart');
});

test('a cold desktop rename is checked before applying a late phone title', async () => {
  let loaded = false;
  const writer = createAnnotationWriter({
    getOwners: async () => [{}],
    read: async () => loaded ? {trajectorySummaries: {id: row('Desktop')}} : {},
    load: async (owner, id) => { assert.equal(id, 'id'); loaded = true; },
  });
  const result = await writer('id', {title: '首条消息'}, {onlyUntitled: true});
  assert.equal(result.skipped, true);
  assert.equal(result.row.annotations.title, 'Desktop');
  assert.throws(() => normalizeNativeCatalog({trajectorySummaries: {
    id: {...row(), workspaces: [{workspaceFolderAbsoluteUri: 'file:///other'}]},
  }}), e => e.code === 'PROTOCOL_ERROR' && e.cause?.message.includes('workspace disagrees'));
});

test('unpin and restore apply even when AGY omits false fields in the verified response', async t => {
  const current = row();
  current.annotations = {title: 'Desktop', pinned: true, archived: true};
  const {runtime} = source(t, {
    readNativeCatalog: async () => normalizeNativeCatalog({trajectorySummaries: {id: current}}),
    writeAnnotations: async (id, patch) => {
      for (const [key, value] of Object.entries(patch)) {
        assert.equal(value, false);
        delete current.annotations[key];
      }
      return {row: current};
    },
  });
  await runtime.refreshThreadCatalog({force: true});
  const threadId = runtime.listThreadCatalog().archived[0].id;
  await runtime.handleRequest({method: 'thread/unarchive', params: {threadId}});
  assert.equal(runtime.listThreadCatalog().active[0].id, threadId);
  const {thread} = await runtime.handleRequest({method: 'thread/section/move', params: {threadId, sectionId: null}});
  assert.equal(thread.sectionId, null);
});

test('phone rename accepts old and new Android fields, preserves exclusions and requires a native writer', async t => {
  const {createAntigravityRuntime} = require('../src/antigravity-runtime');
  const stateDir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-rename-'));
  const current = row();
  const writes = [];
  const options = {
    stateDir, desktopDataDir: 'antigravity', enableCliSource: true, pollIntervalMs: 0, stepPollIntervalMs: 0,
    hiddenThreadIds: ['antigravity:desktop:hidden'],
    readNativeCatalog: async () => normalizeNativeCatalog({trajectorySummaries: {id: current}}),
  };
  const runtime = createAntigravityRuntime({...options, writeAnnotations: async (id, patch) => {
    writes.push([id, patch.title]);
    Object.assign(current.annotations, patch);
    return {row: current};
  }});
  t.after(async () => { await runtime.shutdown(); fs.rmSync(stateDir, {recursive: true, force: true}); });
  await runtime.refreshThreadCatalog({force: true});
  const method = 'thread/name/set', threadId = 'antigravity:desktop:id';
  for (const key of ['thread_id', 'threadId']) {
    const request = {method, params: {[key]: threadId, name: key, requireNative: true}};
    assert(runtime.shouldHandleRequest(request));
    assert.equal((await runtime.handleRequest(request)).thread.id, threadId);
    await runtime.refreshThreadCatalog({force: true});
    assert.equal(runtime.listThreadCatalog().active.find(s => s.id === threadId).title, key);
  }
  assert.equal(runtime.shouldHandleRequest({method, params: {thread_id: 'codex'}}), false);
  await assert.rejects(runtime.handleRequest({method, params: {thread_id: 'antigravity:desktop:hidden', name: 'no'}}),
    e => e.code === 'SESSION_EXCLUDED' && e.data.notSubmitted);
  assert.deepEqual(writes, [['id', 'thread_id'], ['id', 'threadId']]);
  const legacy = source(t, {readNativeCatalog: options.readNativeCatalog}).runtime;
  await legacy.refreshThreadCatalog({force: true});
  for (const method of ['thread/name/set', 'thread/archive', 'thread/unarchive', 'thread/section/move']) {
    await assert.rejects(legacy.handleRequest({method, params: {threadId, requireNative: true, name: 'local'}}),
      e => e.code === 'UNSUPPORTED_OPERATION' && e.data.notSubmitted);
  }
  assert.equal(legacy.listThreadCatalog().active[0].title, 'threadId');
});

test('confirmed AGY deletion invalidates delayed catalog rows and queued writes for the deleted session', async t => {
  let finish;
  const gate = new Promise(resolve => { finish = resolve; });
  let started;
  const entered = new Promise(resolve => { started = resolve; });
  const events = [];
  const {runtime, stateDir} = source(t, {
    readNativeCatalog: async () => normalizeNativeCatalog({trajectorySummaries: {id: row()}}),
    deleteNativeSession: async () => { started(); await gate; return {deleted: true}; },
    onNotification: msg => events.push(msg.method),
  });
  await runtime.refreshThreadCatalog();
  const threadId = runtime.listThreadCatalog().active[0].id;
  const deletion = runtime.handleRequest({method: 'thread/delete', params: {threadId}});
  await entered;
  const delayed = runtime.refreshThreadCatalog({force: true});
  const rename = runtime.handleRequest({method: 'thread/name/set', params: {threadId, name: 'late'}});
  finish();
  await deletion;
  await delayed;
  await assert.rejects(rename, e => e.code === 'UNKNOWN_SESSION' && e.data.notSubmitted);
  assert.deepEqual(runtime.listThreadCatalog(), {active: [], archived: []});
  assert(!fs.readdirSync(stateDir).some(f => f.endsWith('.json')));
  assert.equal(events.filter(e => e === 'thread/deleted').length, 1);
});

test('AGY delete checks a unique owner and idle state, verifies removal and preserves read errors', async () => {
  const {createNativeSessionDeleter} = require('../src/antigravity-native-catalog');
  let writes = 0;
  const make = extra => createNativeSessionDeleter({
    getOwners: async () => [{}], deleteCascade: async () => { writes++; },
    read: async () => ({trajectorySummaries: {id: row()}}), ...extra,
  });
  await assert.rejects(make({getOwners: async () => [{}, {}]})('id'),
    e => e.code === 'AMBIGUOUS_DESKTOP_OWNER' && e.data.notSubmitted);
  await assert.rejects(make({read: async () => ({trajectorySummaries: {id: {status: 'CASCADE_RUN_STATUS_RUNNING'}}})})('id'),
    e => e.code === 'SESSION_BUSY' && e.stage.endsWith('/preflight') && e.data.notSubmitted);
  assert.equal(writes, 0);
  await assert.rejects(make({})('id'), e => e.code === 'DELETE_UNCONFIRMED' && e.data.outcomeUnknown);
  const error = Object.assign(new Error('denied'), {code: 403});
  await assert.rejects(make({read: async () => {
    if (writes === 2) throw error;
    return {trajectorySummaries: {id: row()}};
  }})('id'), e => e.code === 'DELETE_UNCONFIRMED' && e.stage.endsWith('/verify') &&
    e.cause === error && e.cause.code === 403 && !!e.cause.stack);
  assert.equal(writes, 2);
});
