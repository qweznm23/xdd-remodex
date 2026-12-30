const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const {createHash} = require('node:crypto');
const {createAntigravityRuntime} = require('../src/antigravity-runtime');
const {AntigravityAcpClient} = require('../src/antigravity-acp-client');
const {createHistoryReplay, reconcileHistory} = require('../src/antigravity-history');
const message = (role, text) => ({sessionUpdate: role + '_message_chunk', content: {type: 'text', text}});
const session = (id, cwd = '/projects/same') => ({sessionId: id, cwd, title: 'Same title', updatedAt: '2026-12-07T01:00:00Z',
  updates: [message('user', 'old question'), message('agent', 'old answer')]});
function setup(t, extra = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-sync-'));
  const events = [], errors = [];
  const write = (source, data) => fs.writeFileSync(path.join(dir, source + '.json'), JSON.stringify(data));
  write('cli', {sessions: [session('same-id'), session('second-id', '/other/same')]});
  write('desktop', {sessions: [session('same-id')]});
  const options = {command: process.execPath, stateDir: path.join(dir, 'state'), desktopDataDir: 'antigravity', readNativeCatalog: async () => null,
    onNotification: event => events.push(structuredClone(event)), onError: error => errors.push(error),
    createClient: options => new AntigravityAcpClient({command: process.execPath, timeoutMs: 2000,
      args: [path.join(__dirname, 'fixtures/acp-history-agent.js'), path.join(dir, (options.args.includes('antigravity') ? 'desktop' : 'cli') + '.json')]}), ...extra};
  const runtime = createAntigravityRuntime(options);
  t.after(async () => {await runtime.shutdown(); fs.rmSync(dir, {recursive: true, force: true});});
  const read = (id, method = 'thread/read', params = {}) => runtime.handleRequest({method, params: {threadId: id, ...params}});
  return {runtime, options, events, errors, write, read, dir};
}
test('explicitly hidden validation chats stay out of lists/events while native caches and safety bindings remain', async t => {
  const hidden = 'antigravity:same-id';
  const {runtime, events, read, dir, options} = setup(t, {hiddenThreadIds: [hidden]});
  await runtime.refreshThreadCatalog();
  assert.equal(runtime.listThreadCatalog().active.some(s => s.id === hidden), false);
  assert.equal(runtime.listThreadCatalog({includeHidden: true}).active.some(s => s.id === hidden), true);
  assert.ok(runtime.listThreadCatalog().active.some(s => s.id === 'antigravity:desktop:same-id'));
  assert.equal(events.some(e => e.method === 'thread/started' && e.params.thread.id === hidden), false);
  await assert.rejects(read(hidden), e => e.code === 'SESSION_EXCLUDED' && e.data.notSubmitted === true);
  const before = fs.readdirSync(path.join(dir, 'state'));
  runtime.notifyHiddenThreads(); runtime.notifyHiddenThreads();
  assert.equal(events.filter(e => e.method === 'thread/deleted').length, 1);
  assert.deepEqual(events.at(-1).params, {threadId: hidden, reason: 'excluded_from_sync'});
  runtime.resetCatalogNotifications(); runtime.notifyHiddenThreads();
  assert.equal(events.filter(e => e.method === 'thread/deleted').length, 2);
  assert.deepEqual(fs.readdirSync(path.join(dir, 'state')), before);
  await runtime.shutdown();
  const restored = createAntigravityRuntime({...options, hiddenThreadIds: []});
  t.after(() => restored.shutdown());
  assert.ok(restored.listThreadCatalog().active.some(s => s.id === hidden));
});
test('native catalogs paginate, isolate same IDs/titles by source and preserve project paths', async t => {
  const {runtime, events} = setup(t);
  await runtime.refreshThreadCatalog();
  const rows = runtime.listThreadCatalog().active;
  assert.deepEqual(rows.map(r => r.id), ['antigravity:same-id', 'antigravity:second-id', 'antigravity:desktop:same-id']);
  assert.deepEqual(rows.map(r => r.cwd), ['/projects/same', '/other/same', '/projects/same']);
  assert.equal(events.filter(e => e.method === 'thread/started').length, 3);
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(events.filter(e => e.method === 'thread/started').length, 3);
});
test('loads native history, preserves IDs/cursors across desktop appends and restart, resumes the native session', async t => {
  const {runtime, options, events, write, read} = setup(t);
  const id = 'antigravity:desktop:same-id';
  const old = (await read(id)).thread;
  assert.equal(old.turns[0].status, 'unknown'); // ACP did not supply a historical turn outcome.
  assert.equal(old.turns[0].items[1].text, 'old answer');
  assert.equal(events.some(e => e.method === 'item/completed'), false); // Replay is not a fresh streamed message.
  const firstPage = await read(id, 'thread/items/list', {limit: 1});
  const extended = session('same-id'); extended.updatedAt = '2026-12-07T02:00:00Z';
  extended.updates.push(message('user', 'desktop followup'), message('agent', 'new answer'));
  write('desktop', {sessions: [extended]});
  await runtime.refreshThreadCatalog({force: true});
  const current = (await read(id)).thread;
  assert.equal(current.turns.length, 2);
  assert.deepEqual(current.turns[0], old.turns[0]);
  assert.equal((await read(id, 'thread/items/list', {cursor: firstPage.nextCursor})).data[0].item.type, 'userMessage');
  await runtime.shutdown();
  const restored = createAntigravityRuntime(options); t.after(() => restored.shutdown());
  const resumed = await restored.handleRequest({method: 'thread/resume', params: {threadId: id}});
  assert.deepEqual(resumed.thread.turns, current.turns);
  const done = new Promise(resolve => {
    const original = options.onNotification;
    // Use the source's real stream event, without polling the stored history.
    options.onNotification = event => {original(event); if (event.method === 'turn/completed') resolve(event);};
  });
  // A separate instance lets the callback be set before source construction.
  await restored.shutdown();
  const continuing = createAntigravityRuntime(options); t.after(() => continuing.shutdown());
  await continuing.handleRequest({method: 'turn/start', params: {threadId: id, input: [{type: 'text', text: 'phone followup'}]}});
  const completed = await done;
  assert.equal(completed.params.threadId, id);
  assert.equal(completed.params.turn.status, 'completed');
  assert.equal(events.find(e => e.method === 'item/agentMessage/delta').params.delta, 'continued native session');
});
test('partial failed replay does not replace cached history and retains remote code/cause/stage', async t => {
  const {runtime, write, read, dir} = setup(t);
  const id = 'antigravity:desktop:same-id'; await read(id);
  const before = fs.readdirSync(path.join(dir, 'state/desktop')).map(f => fs.readFileSync(path.join(dir, 'state/desktop', f), 'utf8'));
  const changed = session('same-id'); changed.updatedAt = '2026-12-07T03:00:00Z'; changed.updates = [message('user', 'partial')];
  write('desktop', {sessions: [changed], loadError: {code: -32042, message: 'fixture native load failed', data: {phase: 'decode-history'}}});
  await runtime.refreshThreadCatalog({force: true});
  await assert.rejects(read(id), error => error.code === -32042 && error.stage === 'session/load' && error.cause.data.phase === 'decode-history');
  const saved = JSON.parse(fs.readFileSync(path.join(dir, 'state/desktop', fs.readdirSync(path.join(dir, 'state/desktop'))[0]), 'utf8'));
  assert.deepEqual(saved.turns, JSON.parse(before[0]).turns);
  assert.equal(saved.historyVersion, '2026-12-07T01:00:00Z');
});
test('failed source keeps known rows while healthy source imports, and local archive/title survive refresh', async t => {
  const {runtime, write, read} = setup(t);
  await runtime.refreshThreadCatalog();
  await read('antigravity:desktop:same-id', 'thread/name/set', {name: 'Phone title'});
  await read('antigravity:desktop:same-id', 'thread/archive');
  write('cli', {sessions: [], listError: {code: -32001, message: 'fixture permission denied', data: {reason: 'access'}}});
  write('desktop', {sessions: [session('same-id'), session('new-id')]});
  await assert.rejects(runtime.refreshThreadCatalog({force: true}), error => error.code === 'CATALOG_SYNC_FAILED' && error.cause.code === -32001 && error.cause.cause.data.reason === 'access');
  const catalog = runtime.listThreadCatalog();
  assert.equal(catalog.active.length, 3);
  assert.equal(catalog.archived[0].name, 'Phone title');
});
test('catalog/history readers do not interrupt another running native session or replace its live turn', async t => {
  const {runtime, write, read, events} = setup(t);
  write('cli', {sessions: [session('same-id')], wait: true});
  await runtime.refreshThreadCatalog();
  const id = 'antigravity:same-id';
  await read(id);
  await runtime.handleRequest({method: 'turn/start', params: {threadId: id, input: [{type: 'text', text: 'running'}]}});
  write('cli', {sessions: [session('same-id'), session('discovered')]});
  await runtime.refreshThreadCatalog({force: true});
  await read('antigravity:discovered');
  assert.equal(events.some(e => e.method === 'turn/completed'), false);
  const active = (await read(id)).thread;
  assert.equal(active.turns.at(-1).status, 'inProgress');
  assert.equal(active.turns.at(-1).items[0].content[0].text, 'running');
  await read(id, 'turn/interrupt');
  await runtime.shutdown();
  assert.equal(events.find(e => e.method === 'turn/completed').params.turn.status, 'interrupted');
});
test('history decoder retains tools, images and reasoning; bounds replay without truncating successful history', () => {
  const replay = createHistoryReplay('antigravity:desktop:one');
  replay.receive(message('user', 'question'));
  replay.receive({sessionUpdate: 'user_message_chunk', content: {type: 'image', mimeType: 'image/png', data: 'YQ=='}});
  replay.receive({sessionUpdate: 'agent_thought_chunk', content: {type: 'text', text: 'thought'}});
  replay.receive({sessionUpdate: 'tool_call', toolCallId: 'call-1', kind: 'execute', title: 'ls', status: 'in_progress'});
  replay.receive({sessionUpdate: 'tool_call_update', toolCallId: 'call-1', status: 'failed', rawOutput: {exit_code: 2, output: 'original error'}});
  replay.receive(message('agent', 'answer'));
  assert.equal(replay.error, null);
  assert.equal(replay.turns[0].items[0].content[1].url, 'data:image/png;base64,YQ==');
  assert.equal(replay.turns[0].items[1].text, 'thought');
  assert.equal(replay.turns[0].items[2].exitCode, 2);
  assert.equal(replay.turns[0].items[2].acp.rawOutput.output, 'original error');
  const limited = createHistoryReplay('id', 10); limited.receive(message('user', 'large'));
  assert.equal(limited.error.code, 'HISTORY_LIMIT'); assert.equal(limited.error.data.truncated, false);
  assert.throws(() => reconcileHistory(replay.turns, []), {code: 'STALE_HISTORY'});
});

test('native owner pins and visits survive restart, updates are not visits, running state is authoritative', async t => {
  const {AGY_PINNED_SECTION_ID} = require('../src/antigravity-runtime');
  let rows=[{...session('owner'),status:'active',recencyAt:Date.parse('2026-12-07T00:00:00Z')}];
  const {runtime,options,events,read}=setup(t,{desktopDataDir:null,pollIntervalMs:0,readNativeCatalog:async()=>({sessions:rows})});
  await runtime.refreshThreadCatalog();
  const id='antigravity:owner';
  const get=()=>runtime.listThreadCatalog().active.find(t=>t.id===id);
  assert.equal(get().status.type,'active');
  assert.equal(get().sectionId,null);
  await assert.rejects(read(id,'turn/interrupt'),e=>e.code==='EXTERNAL_SESSION_RUNNING'&&e.data.notSubmitted);
  await read(id,'thread/section/move',{sectionId:AGY_PINNED_SECTION_ID});
  const before=get().recencyAt;
  rows=[{...rows[0],updatedAt:'2026-12-07T03:00:00Z',status:'idle'}];
  await runtime.refreshThreadCatalog({force:true});
  assert.equal(get().recencyAt,before);assert.equal(get().status.type,'idle');
  assert.equal(get().sectionId,AGY_PINNED_SECTION_ID);
  await read(id,'remodex/antigravity/thread/visit');
  const visited=get().recencyAt;assert.ok(visited>before);
  assert.ok(events.some(e=>e.method==='thread/recency/changed'));
  await runtime.shutdown();
  const restored=createAntigravityRuntime(options);t.after(()=>restored.shutdown());
  assert.equal(restored.listThreadCatalog().active[0].recencyAt,visited);
  assert.equal(restored.listThreadCatalog().active[0].sectionId,AGY_PINNED_SECTION_ID);
  assert.equal(restored.listThreadCatalog().active[0].status.type,'notLoaded');
  await restored.handleRequest({method:'thread/section/move',params:{threadId:id,sectionId:null}});
  assert.equal(restored.listThreadCatalog().active[0].sectionId,null);
  await assert.rejects(restored.handleRequest({method:'thread/section/move',params:{threadId:id,sectionId:'custom'}}),{code:'UNSUPPORTED_SECTION'});
});
test('native polling delivers running transitions and failures as unknown, retains original failure evidence', async t => {
  let status='active', failure=null;
  const {runtime,events,errors}=setup(t,{desktopDataDir:null,pollIntervalMs:15,readNativeCatalog:async()=>{
    if(failure)throw failure;return {sessions:[{...session('polled'),status}]};
  }});
  await runtime.refreshThreadCatalog();
  const wait=async predicate=>{for(let i=0;i<100&&!predicate();i++)await new Promise(r=>setTimeout(r,10));assert.ok(predicate());};
  status='idle';await wait(()=>events.some(e=>e.method==='thread/status/changed'&&e.params.status.type==='idle'));
  status='active';await wait(()=>events.filter(e=>e.method==='thread/status/changed'&&e.params.status.type==='active').length===2);
  failure=Object.assign(new Error('owner unavailable',{cause:Object.assign(new Error('socket reset'),{code:'ECONNRESET'})}),{code:'NATIVE_REQUEST_FAILED',stage:'antigravity/native-catalog'});
  await wait(()=>errors.length>0);
  const unknown=events.find(e=>e.method==='thread/status/changed'&&e.params.status.type==='notLoaded');
  assert.equal(unknown.params.diagnostic.cause.code,'ECONNRESET');
  assert.equal(runtime.listThreadCatalog().active[0].status.type,'notLoaded');
  failure=null;await wait(()=>runtime.listThreadCatalog().active[0].status.type==='active');
  await runtime.shutdown();
  const count=events.length;await new Promise(r=>setTimeout(r,40));assert.equal(events.length,count);
});

test('failed pin persistence keeps prior membership and preserves storage cause/stage', async t => {
  const {runtime,read,dir}=setup(t,{desktopDataDir:null,pollIntervalMs:0,readNativeCatalog:async()=>({sessions:[{...session('pin-storage'),status:'idle'}]})});
  await runtime.refreshThreadCatalog();
  const state=path.join(dir,'state');fs.renameSync(state,state+'-saved');fs.writeFileSync(state,'blocks directory');
  await assert.rejects(read('antigravity:pin-storage','thread/section/move',{sectionId:'01984de2-8f74-7c91-a3b2-5c5e937cf318'}),e=>e.code==='STORAGE_FAILED'&&e.stage==='persist'&&!!e.cause.code&&!!e.cause.stack);
  assert.equal(runtime.listThreadCatalog().active[0].sectionId,null);
});

test('desktop cancel confirms stop, coalesces duplicate clicks, isolates CLI/Desktop same UUID, and blocks stale mobile turnId', async t => {
  const calls = [];
  let releaseCancel;
  let mode = 'confirmed';
  const desktopRows = [{...session('same-id'), status: 'active', nativeStatus: 'CASCADE_RUN_STATUS_RUNNING',
    lastUserInputTime: '2026-12-07T07:00:00Z', lastUserInputStepIndex: 5}];
  const cliRows = [{...session('same-id'), status: 'active', nativeStatus: 'CASCADE_RUN_STATUS_RUNNING'}];
  let desktopCatalog = desktopRows;
  const {runtime, events, read} = setup(t, {
    pollIntervalMs: 0,
    readNativeCatalog: async () => ({sessions: desktopCatalog}),
    cancelNativeSession: async (nativeId, meta) => {
      calls.push({nativeId, appDataDir: meta.appDataDir, threadId: meta.threadId, expectedExecution: meta.expectedExecution});
      if (mode === 'slow') {
        await new Promise(resolve => { releaseCancel = resolve; });
        return {status: 'accepted', confirmed: false, submitted: true, nativeStatus: 'CASCADE_RUN_STATUS_CANCELING'};
      }
      desktopCatalog = [{...session('same-id'), status: 'idle', nativeStatus: 'CASCADE_RUN_STATUS_IDLE'}];
      return {status: 'stopped', confirmed: true, submitted: true, nativeStatus: 'CASCADE_RUN_STATUS_IDLE'};
    },
  });
  await runtime.refreshThreadCatalog();
  const desktopId = 'antigravity:desktop:same-id';
  const cliId = 'antigravity:same-id';
  assert.equal(runtime.listThreadCatalog().active.find(r => r.id === desktopId).status.type, 'active');

  // Stale mobile turnId must NEVER cancel an active desktop run.
  await assert.rejects(
    read(desktopId, 'turn/interrupt', {turnId: 'agy-turn:stale-mobile-turn'}),
    e => e.code === 'STALE_TURN_ID' && e.data.notSubmitted === true,
  );
  assert.equal(calls.length, 0);

  // Duplicate taps coalesce into a single cancelNativeSession call and stay active when confirmed=false.
  mode = 'slow';
  const p1 = read(desktopId, 'turn/interrupt');
  const p2 = read(desktopId, 'turn/interrupt');
  assert.equal(calls.length, 1);
  assert.equal(calls[0].nativeId, 'same-id');
  assert.equal(calls[0].appDataDir, 'antigravity');
  assert.equal(calls[0].threadId, desktopId);
  assert.deepEqual(calls[0].expectedExecution, {lastUserInputTime: '2026-12-07T07:00:00Z', lastUserInputStepIndex: 5});
  releaseCancel();
  const [r1, r2] = await Promise.all([p1, p2]);
  assert.equal(r1.status, 'accepted');
  assert.equal(r1.confirmed, false);
  assert.equal(r2.status, 'accepted');
  assert.equal(r2.confirmed, false);
  assert.equal(runtime.listThreadCatalog().active.find(r => r.id === desktopId).status.type, 'active');

  // Confirmed desktop cancel transitions ONLY desktop thread to idle and emits thread/status/changed.
  mode = 'confirmed';
  const stopped = await read(desktopId, 'turn/interrupt');
  assert.equal(stopped.status, 'stopped');
  assert.equal(stopped.confirmed, true);
  assert.equal(stopped.scope, 'desktop');
  assert.equal(runtime.listThreadCatalog().active.find(r => r.id === desktopId).status.type, 'idle');
  assert.equal(runtime.listThreadCatalog().active.find(r => r.id === cliId).status.type, 'active');
  assert.ok(events.some(e => e.method === 'thread/status/changed' && e.params.threadId === desktopId && e.params.status.type === 'idle'));
  assert.equal(events.some(e => e.method === 'thread/status/changed' && e.params.threadId === cliId && e.params.status.type === 'idle'), false);
});

test('AGY supports queueing with idempotency, deletion, and automatic drain after desktop completes; mirrors live desktop steps and routes desktop approvals', async t => {
  const approvalReplies = [];
  let desktopStatus = 'active';
  let waitingSteps = [{
    stepIndex: 6,
    stepType: 'CORTEX_STEP_TYPE_RUN_COMMAND',
    interactionKind: 'runCommand',
    command: 'echo hi',
    proposedCommandLine: 'echo hi',
    reason: 'Run command: echo hi',
  }];
  let liveSteps = [
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_RUNNING', plannerResponse: {thinking: 'plan 1', response: 'hello '}},
    {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_RUNNING', runCommand: {commandLine: 'echo hi', cwd: '/projects/same'}},
  ];
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 15,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('same-id'),
        status: desktopStatus,
        nativeStatus: desktopStatus === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex: 5,
        trajectoryId: 'traj-live',
        waitingSteps: desktopStatus === 'active' ? waitingSteps : [],
      }],
    }),
    readNativeSteps: async (nativeId, offset) => ({
      steps: liveSteps,
      stepOffset: offset,
      row: {sessionId: nativeId, status: desktopStatus, lastUserInputStepIndex: 5, trajectoryId: 'traj-live', waitingSteps: desktopStatus === 'active' ? waitingSteps : []},
    }),
    respondNativeInteraction: async (nativeId, payload) => {
      approvalReplies.push({nativeId, ...payload});
      waitingSteps = [];
      return {submitted: true};
    },
  });

  await runtime.refreshThreadCatalog();
  const desktopId = 'antigravity:desktop:same-id';

  // 1. Desktop waiting step surfaced as approval request and routed back on mobile accept.
  const approvalEvent = events.find(e => e.method === 'item/commandExecution/requestApproval' && e.params.threadId === desktopId);
  assert.ok(approvalEvent, 'Expected desktop waiting step to emit approval request');
  assert.equal(runtime.ownsClientResponse({id: approvalEvent.id}), true);
  assert.equal(runtime.handleClientResponse({id: approvalEvent.id, result: {decision: 'accept'}}), true);
  await new Promise(r => setTimeout(r, 20));
  assert.equal(approvalReplies.length, 1);
  assert.equal(approvalReplies[0].stepIndex, 6);
  assert.equal(approvalReplies[0].allow, true);
  assert.ok(events.some(e => e.method === 'serverRequest/resolved' && e.params.requestId === approvalEvent.id));

  // 2. Live desktop step streaming delivers reasoning + agent delta + commandExecution.
  const wait = async pred => { for (let i = 0; i < 80 && !pred(); i++) await new Promise(r => setTimeout(r, 10)); assert.ok(pred()); };
  await wait(() => events.some(e => e.method === 'item/agentMessage/delta' && e.params.delta === 'hello '));
  assert.ok(events.some(e => e.method === 'item/reasoning/textDelta' && e.params.delta === 'plan 1'));
  // Under default zh-CN mode, pure-English server thinking stays in textDelta and does not flood the live Chinese summary.
  assert.equal(events.some(e => e.method === 'item/reasoning/summaryTextDelta' && e.params.delta === 'plan 1'), false);
  liveSteps = [
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {thinking: 'plan 1', response: 'hello world'}},
    {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_DONE', runCommand: {commandLine: 'echo hi', cwd: '/projects/same', exitCode: 0, combinedOutput: {full: 'hi\n'}}},
  ];
  await wait(() => events.some(e => e.method === 'item/agentMessage/delta' && e.params.delta === 'world'));

  // 3. Queueing while desktop is active: idempotent add, list, delete, and auto-drain on desktop idle.
  const changes = () => events.filter(e => e.method === 'thread/queue/changed').map(e => e.params);
  const q1 = await read(desktopId, 'remodex/queue/add', {clientUserMessageId: 'c-1', input: [{type: 'text', text: 'queued follow-up'}]});
  const q1Dup = await read(desktopId, 'remodex/queue/add', {clientUserMessageId: 'c-1', input: [{type: 'text', text: 'queued follow-up'}]});
  assert.equal(q1.queuedSubmissionId, q1Dup.queuedSubmissionId);
  const q2 = await read(desktopId, 'remodex/queue/add', {clientUserMessageId: 'c-2', input: [{type: 'text', text: 'to delete'}]});
  assert.equal((await read(desktopId, 'thread/queue/list')).data.length, 2);
  assert.deepEqual(await read(desktopId, 'thread/queue/delete', {queuedSubmissionId: q2.queuedSubmissionId}), {deleted: true});
  assert.equal((await read(desktopId, 'thread/queue/list')).data.length, 1);
  assert.deepEqual(changes(), Array(3).fill({threadId: desktopId}));

  // Desktop completes -> mirror emits turn/completed AND queued follow-up automatically starts & completes!
  desktopStatus = 'idle';
  await runtime.refreshThreadCatalog({force: true});
  await wait(() => events.some(e => e.method === 'turn/completed' && e.params.threadId === desktopId && e.params.turnId.startsWith('agy-turn:')));
  assert.equal((await read(desktopId, 'thread/queue/list')).data.length, 0);
  assert.deepEqual(changes(), Array(4).fill({threadId: desktopId}));
});

test('native AGY queue refresh drops only the submitted draft and preserves a rejected one', async t => {
  const id = 'antigravity:desktop:same-id';
  let status = 'active';
  const sent = [];
  const rejected = Object.assign(new Error('owner unavailable'), {
    stage: 'turn/start', code: 'NATIVE_OFFLINE', data: {notSubmitted: true},
  });
  const {runtime, read, events, errors} = setup(t, {
    enableCliSource: false, pollIntervalMs: 0, stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({sessions: [{...session('same-id'), status}]}),
    sendNativeMessage: async (_, blocks) => {
      sent.push(blocks[0].text);
      if (sent.length > 1) throw rejected;
      status = 'active';
      return {submitted: true};
    },
  });
  await runtime.refreshThreadCatalog();
  const add = clientUserMessageId => read(id, 'remodex/queue/add', {
    clientUserMessageId, input: [{type: 'text', text: 'same text'}],
  });
  const queue = async () => (await read(id, 'thread/queue/list')).data.map(row => row.id);
  const changes = () => events.filter(e => e.method === 'thread/queue/changed').map(e => e.params);
  const finish = async () => {
    status = 'idle';
    await runtime.refreshThreadCatalog({force: true});
    await new Promise(resolve => setImmediate(resolve));
    return queue(); // The list call is serialized behind the drain.
  };
  const first = await add('first');
  const second = await add('second');
  assert.deepEqual(await queue(), [first.queuedSubmissionId, second.queuedSubmissionId]);
  events.length = 0;
  assert.deepEqual(await finish(), [second.queuedSubmissionId]);
  assert.deepEqual(sent, ['same text']);
  assert.deepEqual(changes(), [{threadId: id}]);
  assert.deepEqual(await finish(), [second.queuedSubmissionId]);
  assert.equal(errors.at(-1), rejected);
  assert.deepEqual(changes(), [{threadId: id}]);
  for (const deleted of [true, false]) {
    assert.deepEqual(await read(id, 'remodex/queue/cancelPending', {clientUserMessageId: 'second'}), {deleted});
  }
  assert.deepEqual(changes(), [{threadId: id}, {threadId: id}]);
  assert.deepEqual(await queue(), []);
});

test('AGY publishes only durable queue changes and preserves the receipt if notification fails', async t => {
  const id = 'antigravity:desktop:same-id';
  const offline = new Error('socket closed');
  const {runtime, read, errors, options} = setup(t, {
    enableCliSource: false, pollIntervalMs: 0, stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({sessions: [{...session('same-id'), status: 'active'}]}),
    onNotification: event => { if (event.method === 'thread/queue/changed') throw offline; },
  });
  await runtime.refreshThreadCatalog();
  const temp = path.join(options.stateDir, 'desktop', createHash('sha256').update(id).digest('hex') + '.json.tmp');
  const add = () => read(id, 'remodex/queue/add', {clientUserMessageId: 'draft', input: [{type: 'text', text: 'draft'}]});
  fs.mkdirSync(temp);
  await assert.rejects(add(), error => error.code === 'STORAGE_FAILED' && error.stage === 'persist' &&
    error.cause?.code === 'EISDIR' && error.cause.path === temp);
  assert.deepEqual((await read(id, 'thread/queue/list')).data, []);
  assert.equal(errors.length, 0);
  fs.rmdirSync(temp);
  const receipt = await add();
  assert.deepEqual(await add(), receipt);
  assert.deepEqual((await read(id, 'thread/queue/list')).data.map(row => row.id), [receipt.queuedSubmissionId]);
  assert.equal(errors.length, 1);
  assert.equal(errors[0].code, 'NOTIFICATION_FAILED');
  assert.equal(errors[0].stage, 'thread/queue/changed');
  assert.equal(errors[0].cause, offline);
});

test('AGY input steps are authoritative through delayed submission, stale catalog and identical consecutive prompts', async t => {
  const id = 'antigravity:desktop:same-id';
  const done = (type, data) => ({type: 'CORTEX_STEP_TYPE_' + type, status: 'CORTEX_STEP_STATUS_DONE', ...data});
  const input = clientMessageId => done('USER_INPUT', {userInput: {clientMessageId, items: [{text: 'continue'}]}});
  const reply = response => done('PLANNER_RESPONSE', {plannerResponse: {response}});
  const steps = [input('old'), reply('old reply')];
  let last = 0, status = 'idle', reads = 0;
  const row = () => ({...session('same-id'), status, stepCount: steps.length, lastUserInputStepIndex: last});
  const calls = [];
  const {runtime, read, events} = setup(t, {
    enableCliSource: false, pollIntervalMs: 0, stepPollIntervalMs: 15,
    readNativeCatalog: async () => ({sessions: [row()]}),
    readNativeSteps: async (_, offset) => {
      reads++;
      return {row: row(), stepOffset: offset, steps: steps.slice(offset)};
    },
    sendNativeMessage: async (_, blocks, opts) => {
      calls.push(opts.clientMessageId);
      return {submitted: true};
    },
  });
  await runtime.refreshThreadCatalog();
  const userEvents = () => events.filter(e => e.params?.item?.type === 'userMessage');
  const params = clientUserMessageId => ({clientUserMessageId, input: [{type: 'text', text: 'continue'}]});
  const receipt = await read(id, 'turn/start', params('first'));
  assert.deepEqual(receipt, {submitted: true, pendingUserInput: true});
  await runtime.refreshThreadCatalog({force: true}); // idle snapshot still describes old turn
  assert.equal(userEvents().length, 0);
  assert.ok(!events.some(e => e.method === 'turn/started'));
  status = 'active';
  steps.push(done('SYSTEM_MESSAGE'), reply('before interrupt'), input('first'));
  await waitCondition(() => userEvents().length > 0);
  await runtime.refreshThreadCatalog({force: true});
  const turn = index => `${id}:step:${index}`;
  const second = await read(id, 'turn/steer', {...params('second'), expectedTurnId: turn(4)});
  assert.equal(second.pendingNextInvocation, true);
  steps.push(reply('one'), input('second'), reply('two'), input('desktop'), reply('three'));
  last = 8; // catalog jumps ahead by two turns, keep both replies and both inputs
  await waitCondition(() => events.some(e => e.params?.item?.text === 'three'));
  const before = reads;
  await waitCondition(() => reads > before);
  assert.deepEqual(calls, ['first', 'second']);
  assert.deepEqual(userEvents().map(e => e.params.item.clientUserMessageId), ['first', 'second', 'desktop']);
  assert.deepEqual(userEvents().map(e => e.params.item.id), [4,6,8].map(i => `${turn(i)}:step:${i}:user`));
  assert.deepEqual(events.filter(e => e.method === 'item/completed' && e.params.item.type === 'agentMessage')
    .map(e => [e.params.turnId, e.params.item.text]), [[turn(4),'one'], [turn(6),'two'], [turn(8),'three']]);
  status = 'idle';
  await runtime.refreshThreadCatalog({force: true});
  const history = await read(id, 'thread/read', {includeTurns: true});
  const users = history.thread.turns.flatMap(t => t.items).filter(item => item.type === 'userMessage');
  assert.deepEqual(users.slice(1).map(item => item.id), userEvents().map(e => e.params.item.id));
  assert.deepEqual(users.map(item => item.clientUserMessageId), ['old', 'first', 'second', 'desktop']);
});

test('AGY read failure after accepted send preserves its cause and recovers without resubmission', async t => {
  const id = 'antigravity:desktop:same-id';
  const cause = Object.assign(new Error('native step stream reset'), {code: 'ECONNRESET'});
  let sends = 0, reads = 0;
  const {runtime, read, events, errors} = setup(t, {
    enableCliSource: false, pollIntervalMs: 0, stepPollIntervalMs: 15,
    readNativeCatalog: async () => ({sessions: [{...session('same-id'), status: 'idle', stepCount: 0, lastUserInputStepIndex: 0}]}),
    sendNativeMessage: async () => { sends++; return {submitted: true}; },
    readNativeSteps: async (_, offset) => {
      if (++reads === 1) throw cause;
      return {row: {status: 'active'}, stepOffset: offset, steps: offset ? [] : [{
        type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE',
        userInput: {items: [{text: 'continue'}], clientMessageId: 'once'},
      }]};
    },
  });
  await runtime.refreshThreadCatalog();
  const receipt = await read(id, 'turn/start', {clientUserMessageId: 'once', input: [{type: 'text', text: 'continue'}]});
  assert.equal(receipt.pendingUserInput, true);
  assert.equal(errors[0].code, 'NATIVE_STEP_READ_FAILED');
  assert.equal(errors[0].stage, 'observeSubmission');
  assert.equal(errors[0].cause, cause);
  assert.equal(errors[0].data.submitted, true);
  const inputs = () => events.filter(e => e.params?.item?.type === 'userMessage');
  await waitCondition(() => inputs().length > 0);
  assert.equal(sends, 1);
  assert.deepEqual(inputs().map(e => e.params.item.id), [`${id}:step:0:step:0:user`]);
});

test('native turn/start resolves exact new step offset, emits userMessage immediately, never replays previous turns, and aligns live IDs with history sync', async t => {
  const allSteps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: 'old prompt'}]}, metadata: {createdAt: '2026-12-08T01:00:00Z'}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: 'old reply'}, metadata: {createdAt: '2026-12-08T01:00:05Z'}},
  ];
  let status = 'idle';
  let lastUserStep = 0;
  let updatedAt = '2026-12-08T01:00:05Z';
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 15,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('same-id'),
        updatedAt,
        status,
        nativeStatus: status === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex: lastUserStep,
        stepCount: allSteps.length,
      }],
    }),
    sendNativeMessage: async (_nativeId, blocks) => {
      allSteps.push({
        type: 'CORTEX_STEP_TYPE_USER_INPUT',
        status: 'CORTEX_STEP_STATUS_DONE',
        userInput: {items: [{text: blocks[0].text}]},
        metadata: {createdAt: '2026-12-08T02:00:00Z'},
      });
      lastUserStep = 2;
      status = 'active';
      updatedAt = '2026-12-08T02:00:00Z';
      return {submitted: true, planModel: 'MODEL_DEFAULT'};
    },
    readNativeSteps: async (nativeId, offset) => ({
      steps: allSteps.slice(offset),
      stepOffset: offset,
      row: {
        sessionId: nativeId,
        status,
        nativeStatus: status === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex: lastUserStep,
        stepCount: allSteps.length,
      },
    }),
  });

  await runtime.refreshThreadCatalog();
  const desktopId = 'antigravity:desktop:same-id';
  events.length = 0;

  const started = await read(desktopId, 'turn/start', {input: [{type: 'text', text: 'continue publish'}]});
  const expectedTurnId = `${desktopId}:step:2`;
  const expectedUserId = `${expectedTurnId}:step:2:user`;
  assert.equal(started.turn.id, expectedTurnId);

  const userCompletedEvents = events.filter(e => e.method === 'item/completed' && e.params.item?.type === 'userMessage');
  assert.equal(userCompletedEvents.length, 1);
  assert.equal(userCompletedEvents[0].params.turnId, expectedTurnId);
  assert.equal(userCompletedEvents[0].params.item.id, expectedUserId);
  assert.equal(userCompletedEvents[0].params.item.content[0].text, 'continue publish');

  // Agent replies at step 3 and finishes.
  allSteps.push({
    type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE',
    status: 'CORTEX_STEP_STATUS_DONE',
    plannerResponse: {response: 'Published!'},
    metadata: {createdAt: '2026-12-08T02:00:04Z'},
  });
  status = 'idle';
  updatedAt = '2026-12-08T02:00:04Z';

  const wait = async pred => { for (let i = 0; i < 80 && !pred(); i++) await new Promise(r => setTimeout(r, 10)); assert.ok(pred()); };
  await wait(() => events.some(e => e.method === 'turn/completed' && e.params.turnId === expectedTurnId));

  // Old reply from step 1 was NEVER replayed as live delta, and userMessage was never emitted twice.
  assert.equal(events.some(e => e.method === 'item/agentMessage/delta' && e.params.delta.includes('old reply')), false);
  assert.ok(events.some(e => e.method === 'item/agentMessage/delta' && e.params.turnId === expectedTurnId && e.params.itemId === `${expectedTurnId}:step:3:message` && e.params.delta === 'Published!'));
  assert.equal(events.filter(e => e.method === 'item/completed' && e.params.item?.type === 'userMessage').length, 1);

  // Subsequent history sync produces the EXACT SAME turnId & itemIds and strictly ordered items!
  await runtime.refreshThreadCatalog({force: true});
  const page = await read(desktopId, 'thread/items/list', {sortDirection: 'asc', limit: 30});
  assert.equal(page.data.length, 4);
  assert.equal(page.data[2].turnId, expectedTurnId);
  assert.equal(page.data[2].item.id, expectedUserId);
  assert.equal(page.data[3].turnId, expectedTurnId);
  assert.equal(page.data[3].item.id, `${expectedTurnId}:step:3:message`);
  assert.ok(page.data[3].startedAtMs > page.data[2].startedAtMs);
});

test('AGY surfaces context compaction, live steps checklist (turn/plan/updated), focus/task boundary, fileChange edits, and tool steps', async t => {
  const liveSteps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: 'audit cloud sync'}]}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', generic: {result: {stepRenderInfo: {title: 'Auditing cloud sync UI', hidden: true}}}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', generic: {result: {stepRenderInfo: {
      title: 'Step 1',
      markdown: '- [x] Inspect code\n- [>] Patch bug\n- [ ] Run tests\n',
      hidden: true,
    }}}},
    {type: 'CORTEX_STEP_TYPE_CHECKPOINT', status: 'CORTEX_STEP_STATUS_RUNNING', checkpoint: {}},
    {type: 'CORTEX_STEP_TYPE_VIEW_FILE', status: 'CORTEX_STEP_STATUS_DONE', viewFile: {absolutePathUri: 'file:///projects/same/src/app.kt', startLine: 1, endLine: 40}},
    {type: 'CORTEX_STEP_TYPE_CODE_ACTION', status: 'CORTEX_STEP_STATUS_DONE', codeAction: {
      actionSpec: {editFile: {path: {absoluteUri: 'file:///projects/same/src/app.kt'}}},
      actionResult: {edit: {absoluteUri: 'file:///projects/same/src/app.kt'}},
      diffStats: {additions: 12, deletions: 3},
    }},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', generic: {result: {stepRenderInfo: {titlePrefix: 'Checked task', titleParts: [{text: 'build'}]}}}} ,
    {type: 'CORTEX_STEP_TYPE_ERROR_MESSAGE', status: 'CORTEX_STEP_STATUS_DONE', errorMessage: {error: {shortError: 'HTTP 503 temporary capacity'}}},
  ];
  let status = 'active';
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 15,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('same-id'),
        status,
        nativeStatus: status === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex: 0,
        stepCount: liveSteps.length,
      }],
    }),
    readNativeSteps: async (nativeId, offset) => ({
      steps: liveSteps.slice(offset),
      stepOffset: offset,
      row: {sessionId: nativeId, status, lastUserInputStepIndex: 0, stepCount: liveSteps.length},
    }),
  });

  await runtime.refreshThreadCatalog();
  const desktopId = 'antigravity:desktop:same-id';
  const wait = async pred => { for (let i = 0; i < 80 && !pred(); i++) await new Promise(r => setTimeout(r, 10)); assert.ok(pred()); };

  await wait(() => events.some(e => e.method === 'turn/plan/updated'));
  const planEvent = events.find(e => e.method === 'turn/plan/updated');
  assert.deepEqual(planEvent.params.plan, [
    {step: 'Inspect code', status: 'completed'},
    {step: 'Patch bug', status: 'inProgress'},
    {step: 'Run tests', status: 'pending'},
  ]);
  assert.ok(events.some(e => e.method === 'item/completed' && e.params.item?.type === 'reasoning' && e.params.item?.summary?.[0] === 'Auditing cloud sync UI'));
  assert.ok(events.some(e => e.method === 'item/reasoning/summaryTextDelta' && e.params.delta === '正在压缩上下文…'));
  assert.ok(events.some(e => e.method === 'item/completed' && e.params.item?.type === 'fileChange' && e.params.item?.changes?.[0]?.path === 'src/app.kt' && e.params.item?.changes?.[0]?.additions === 12));
  assert.ok(events.some(e => e.method === 'item/completed' && e.params.item?.type === 'commandExecution' && e.params.item?.command === 'view_file src/app.kt L1-40'));
  assert.ok(events.some(e => e.method === 'item/completed' && e.params.item?.type === 'commandExecution' && e.params.item?.command === 'Checked task build'));
  assert.ok(events.some(e => e.method === 'item/completed' && e.params.item?.type === 'commandExecution' && e.params.item?.status === 'failed' && e.params.item?.command === 'HTTP 503 temporary capacity'));

  // While still active, thread/items/list carries the latest transient plan and running compaction status.
  const activeHistory = await read(desktopId, 'thread/items/list', {sortDirection: 'asc', limit: 30});
  assert.ok(activeHistory.data.some(d => d.item.type === 'plan'));
  const activeCompact = activeHistory.data.find(d => d.item.id?.endsWith(':compact'));
  assert.equal(activeCompact?.item?.status, 'inProgress');
  const activeTurns = await read(desktopId, 'thread/read', {includeTurns: true});
  const projectedCompact = activeTurns.thread.turns[0].items.find(i => i.type === 'contextCompaction');
  assert.equal(projectedCompact?.status, 'inProgress');

  // Transition checkpoint to DONE and finish turn -> no duplicate item/completed(plan), and completed history drops transient plan while keeping compaction/edits/tools.
  liveSteps[3].status = 'CORTEX_STEP_STATUS_DONE';
  status = 'idle';
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(events.some(e => e.method === 'item/completed' && e.params.threadId === desktopId && e.params.item?.type === 'plan'), false);
  const history = await read(desktopId, 'thread/items/list', {sortDirection: 'asc', limit: 30});
  const types = history.data.map(d => d.item.type);
  assert.equal(types.includes('plan'), false);
  assert.ok(types.includes('contextCompaction'));
  assert.equal(history.data.find(d => d.item.type === 'contextCompaction')?.item?.status, 'completed');
  assert.ok(types.includes('fileChange'));
  assert.ok(types.includes('commandExecution'));
});

test('AGY askQuestion waiting step routes through item/tool/requestUserInput (never auto-approved), translates selected/writeIn/skipped/cancelled back to HandleCascadeUserInteraction, and renders in history', async t => {
  const {normalizeWaitingSteps, buildCascadeUserInteraction} = require('../src/antigravity-native-catalog');
  const rawWaiting = [{
    stepIndex: 513,
    step: {
      type: 'CORTEX_STEP_TYPE_ASK_QUESTION',
      status: 'CORTEX_STEP_STATUS_WAITING',
      requestedInteraction: {
        askQuestion: {
          questions: [
            {question: 'Pick mode', options: [{id: '1', text: 'Plan'}, {id: '2', text: 'Execute'}]},
            {question: 'Deploy scope', options: [{id: '1', text: 'Local only'}, {id: '2', text: 'Production'}]},
            {question: 'Optional note', options: [{id: '1', text: 'Yes'}, {id: '2', text: 'No'}]},
          ],
        },
      },
    },
  }];
  const waitingSteps = normalizeWaitingSteps(rawWaiting);
  assert.equal(waitingSteps.length, 1);
  assert.equal(waitingSteps[0].interactionKind, 'askQuestion');
  assert.equal(waitingSteps[0].questions.length, 3);

  const built = buildCascadeUserInteraction({
    trajectoryId: 'traj-q',
    stepIndex: 513,
    waitingStep: waitingSteps[0],
    askQuestion: {
      answers: {
        q0: {answers: ['Execute']},
        q1: {answers: ['custom staging cluster']},
        q2: {answers: ['用户选择跳过此问题。']},
      },
    },
  });
  assert.deepEqual(built.askQuestion.responses, [
    {question: 'Pick mode', options: [{id: '1', text: 'Plan'}, {id: '2', text: 'Execute'}], selectedOptionIds: ['2']},
    {question: 'Deploy scope', options: [{id: '1', text: 'Local only'}, {id: '2', text: 'Production'}], writeInResponse: 'custom staging cluster'},
    {question: 'Optional note', options: [{id: '1', text: 'Yes'}, {id: '2', text: 'No'}], skipped: true},
  ]);
  const builtCancel = buildCascadeUserInteraction({
    trajectoryId: 'traj-q',
    stepIndex: 513,
    waitingStep: waitingSteps[0],
    askQuestion: {cancelled: true},
  });
  assert.deepEqual(builtCancel.askQuestion, {cancelled: true});

  const replies = [];
  let status = 'active';
  const historySteps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: 'start'}]}},
    {
      type: 'CORTEX_STEP_TYPE_ASK_QUESTION',
      status: 'CORTEX_STEP_STATUS_DONE',
      completedInteractions: [{
        response: {
          askQuestion: {
            responses: built.askQuestion.responses,
          },
        },
      }],
    },
  ];
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('same-id'),
        status,
        nativeStatus: status === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex: 0,
        trajectoryId: 'traj-q',
        waitingSteps: status === 'active' ? waitingSteps : [],
      }],
    }),
    readNativeSteps: async (nativeId, offset) => ({
      steps: historySteps.slice(offset),
      stepOffset: offset,
      row: {sessionId: nativeId, status, lastUserInputStepIndex: 0, trajectoryId: 'traj-q', waitingSteps: []},
    }),
    respondNativeInteraction: async (nativeId, payload) => {
      replies.push({nativeId, ...payload});
      return {submitted: true};
    },
  });

  await runtime.refreshThreadCatalog();
  const desktopId = 'antigravity:desktop:same-id';
  // Even if the user had previously switched this session to full-access, askQuestion MUST prompt!
  const qReq = events.find(e => e.method === 'item/tool/requestUserInput' && e.params.threadId === desktopId);
  assert.ok(qReq, 'Expected askQuestion to emit item/tool/requestUserInput');
  assert.equal(qReq.params.questions.length, 3);
  assert.equal(qReq.params.questions[0].id, 'q0');
  assert.equal(qReq.params.questions[0].options[1].label, 'Execute');
  assert.equal(replies.length, 0);

  // Route phone response back to AGY interaction responder.
  assert.equal(runtime.ownsClientResponse({id: qReq.id}), true);
  assert.equal(runtime.handleClientResponse({
    id: qReq.id,
    result: {
      answers: {
        q0: {answers: ['Execute']},
        q1: {answers: ['custom staging cluster']},
        q2: {answers: ['用户选择跳过此问题。']},
      },
    },
  }), true);
  await new Promise(r => setTimeout(r, 20));
  assert.equal(replies.length, 1);
  assert.equal(replies[0].stepIndex, 513);
  assert.equal(replies[0].askQuestion.cancelled, false);
  assert.deepEqual(replies[0].askQuestion.answers.q0.answers, ['Execute']);

  // History renders answered Q&A cleanly.
  status = 'idle';
  await runtime.refreshThreadCatalog({force: true});
  const history = await read(desktopId, 'thread/items/list', {sortDirection: 'asc', limit: 30});
  const qItem = history.data.find(d => d.item.id.endsWith(':question'));
  assert.ok(qItem);
  assert.match(qItem.item.text, /Pick mode/);
  assert.match(qItem.item.text, /Execute/);
  assert.match(qItem.item.text, /custom staging cluster/);
  assert.match(qItem.item.text, /本次未作答/);
});

test('AGY keeps Chinese mobile titles against pure-English auto-summaries, accepts Chinese summaries, and respects manual renames', async t => {
  let nativeTitle = 'Cloud Sync Interface Audit';
  let catalogReady = false;
  const {runtime, read} = setup(t, {
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    startNativeSession: async () => ({sessionId: 'cn-chat'}),
    sendNativeMessage: async () => ({submitted: true, planModel: 'MODEL_DEFAULT'}),
    readNativeCatalog: async () => ({
      sessions: catalogReady ? [{
        ...session('cn-chat'),
        title: nativeTitle,
        status: 'idle',
        nativeStatus: 'CASCADE_RUN_STATUS_IDLE',
      }] : [],
    }),
  });

  const started = await runtime.handleRequest({method: 'thread/start', params: {runtimeProvider: 'antigravity', cwd: '/projects/same'}});
  const desktopId = started.thread.id;
  assert.equal(desktopId, 'antigravity:desktop:cn-chat');

  await read(desktopId, 'turn/start', {input: [{type: 'text', text: '帮我审计云同步界面'}]});
  assert.equal(runtime.listThreadCatalog().active.find(r => r.id === desktopId).title, '帮我审计云同步界面');

  // 1. Pure-English auto-generated title from Antigravity must NOT overwrite our Chinese mobile title.
  catalogReady = true;
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active.find(r => r.id === desktopId).title, '帮我审计云同步界面');

  // 2. Chinese summary from Antigravity DOES upgrade the title cleanly.
  nativeTitle = '云同步界面设计审计';
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active.find(r => r.id === desktopId).title, '云同步界面设计审计');

  // 3. Manual rename via thread/name/set always takes highest priority over subsequent native summaries.
  await read(desktopId, 'thread/name/set', {name: '我的云同步专项'});
  nativeTitle = '另一个自动标题';
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active.find(r => r.id === desktopId).title, '我的云同步专项');
});

test('AGY keeps live summary in Chinese (focus priority + English thinking suppression) and reports live & historical turn timings', async t => {
  let status = 'active';
  const t0 = '2026-12-08T02:00:00.000Z';
  const t1 = '2026-12-08T02:00:04.000Z';
  const t2 = '2026-12-08T02:00:12.500Z';
  let steps = [
    {
      type: 'CORTEX_STEP_TYPE_USER_INPUT',
      status: 'CORTEX_STEP_STATUS_DONE',
      userInput: {items: [{text: '检查一下耗时显示'}]},
      metadata: {createdAt: t0},
    },
    {
      type: 'CORTEX_STEP_TYPE_GENERIC',
      status: 'CORTEX_STEP_STATUS_DONE',
      generic: {stepRenderInfo: {hidden: true, title: '正在排查耗时计时器逻辑'}},
      metadata: {createdAt: t1},
    },
    {
      type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE',
      status: 'CORTEX_STEP_STATUS_RUNNING',
      plannerResponse: {thinking: 'Inspecting TurnActivityTiming.kt in Android'},
      metadata: {createdAt: t1},
    },
  ];
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 15,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('timing-cn'),
        status,
        nativeStatus: status === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex: 0,
        lastUserInputTime: t0,
        stepCount: steps.length,
        updatedAt: status === 'active' ? t1 : t2,
      }],
    }),
    readNativeSteps: async (nativeId, offset) => ({
      steps: steps.slice(offset),
      stepOffset: offset,
      row: {
        sessionId: nativeId,
        status,
        lastUserInputStepIndex: 0,
        lastUserInputTime: t0,
        stepCount: steps.length,
      },
    }),
  });

  await runtime.refreshThreadCatalog();
  const desktopId = 'antigravity:desktop:timing-cn';
  const wait = async pred => { for (let i = 0; i < 80 && !pred(); i++) await new Promise(r => setTimeout(r, 10)); assert.ok(pred()); };

  await wait(() => events.some(e => e.method === 'item/completed' && e.params.item?.id?.endsWith(':focus') && e.params.item.summary?.[0] === '正在排查耗时计时器逻辑'));

  // 1. turn/started carries startedAt (epoch ms), and thread/turns/list(itemsView=notLoaded) exposes the live inProgress turn header.
  const turnStarted = events.find(e => e.method === 'turn/started' && e.params.threadId === desktopId);
  assert.ok(turnStarted);
  assert.equal(turnStarted.params.turn.startedAt, Date.parse(t0));
  const liveTurns = await read(desktopId, 'thread/turns/list', {itemsView: 'notLoaded', limit: 16});
  assert.equal(liveTurns.data.length, 1);
  assert.equal(liveTurns.data[0].status, 'inProgress');
  assert.equal(liveTurns.data[0].startedAt, Date.parse(t0));
  assert.deepEqual(liveTurns.data[0].items, []);

  // 2. Pure-English thinking does NOT emit summaryTextDelta; updating focus reuses the single :focus itemId.
  assert.equal(events.some(e => e.method === 'item/reasoning/summaryTextDelta' && /Inspecting/.test(e.params.delta)), false);
  steps = [
    ...steps.slice(0, 2),
    {
      type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE',
      status: 'CORTEX_STEP_STATUS_DONE',
      plannerResponse: {thinking: 'Inspecting TurnActivityTiming.kt in Android', response: '已修复。'},
      metadata: {createdAt: t1, finishedGeneratingAt: t2},
    },
    {
      type: 'CORTEX_STEP_TYPE_GENERIC',
      status: 'CORTEX_STEP_STATUS_DONE',
      generic: {stepRenderInfo: {hidden: true, title: '补齐 bridge 耗时字段并验证'}},
      metadata: {createdAt: t2},
    },
    {
      type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE',
      status: 'CORTEX_STEP_STATUS_DONE',
      plannerResponse: {thinking: '已确认字段名应为 startedAt 和 durationMs'},
      metadata: {createdAt: t2},
    },
  ];
  await wait(() => events.some(e => e.method === 'item/completed' && e.params.threadId === desktopId && e.params.item?.id?.endsWith(':focus') && e.params.item.summary?.[0] === '补齐 bridge 耗时字段并验证'));
  const focusIds = new Set(events.filter(e => e.method === 'item/completed' && e.params.threadId === desktopId && e.params.item?.id?.endsWith(':focus')).map(e => e.params.item.id));
  assert.equal(focusIds.size, 1);
  // Chinese planner thinking DOES emit summaryTextDelta.
  assert.ok(events.some(e => e.method === 'item/reasoning/summaryTextDelta' && e.params.delta.includes('已确认字段名')));

  // 3. Completing emits turn/completed with startedAt, completedAt, durationMs; historical turns/list computes exact duration from step metadata.
  status = 'idle';
  await runtime.refreshThreadCatalog({force: true});
  const turnCompleted = events.find(e => e.method === 'turn/completed' && e.params.threadId === desktopId);
  assert.ok(turnCompleted);
  assert.equal(turnCompleted.params.turn.startedAt, Date.parse(t0));
  assert.ok(typeof turnCompleted.params.turn.completedAt === 'number' && turnCompleted.params.turn.completedAt >= Date.parse(t0));
  assert.equal(turnCompleted.params.turn.durationMs, turnCompleted.params.turn.completedAt - turnCompleted.params.turn.startedAt);

  const histTurns = await read(desktopId, 'thread/turns/list', {itemsView: 'notLoaded', limit: 16});
  assert.equal(histTurns.data.length, 1);
  assert.equal(histTurns.data[0].status, 'completed');
  assert.equal(histTurns.data[0].startedAt, Date.parse(t0));
  assert.equal(histTurns.data[0].completedAt, Date.parse(t2));
  assert.equal(histTurns.data[0].durationMs, 12500);
  assert.deepEqual(histTurns.data[0].items, []);

  // Full thinking (including English) is still preserved in history details.
  const histItems = await read(desktopId, 'thread/items/list', {sortDirection: 'asc', limit: 30});
  assert.ok(histItems.data.some(d => d.item.type === 'reasoning' && d.item.summary?.[0] === 'Inspecting TurnActivityTiming.kt in Android'));
});

test('AGY desktop language_server mode works with no REMODEX_AGY_BIN, never invokes agy CLI, and honors REMODEX_AGY_ENABLED=0', async t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-pure-ls-'));
  t.after(() => fs.rmSync(dir, {recursive: true, force: true}));
  const fakeLsManager = {
    on() {},
    async getOwners() { return []; },
    markDirty() {},
    async shutdown() {},
  };
  const runtime = createAntigravityRuntime({
    command: undefined,
    env: {},
    stateDir: path.join(dir, 'state'),
    desktopDataDir: 'antigravity',
    lsManager: fakeLsManager,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{...session('pure-ls'), status: 'idle', nativeStatus: 'CASCADE_RUN_STATUS_IDLE'}],
    }),
    startNativeSession: async () => ({sessionId: 'pure-ls-new'}),
  });
  t.after(() => runtime.shutdown());

  // Refreshes cleanly with zero CLI source errors and no REMODEX_AGY_BIN.
  await runtime.refreshThreadCatalog({force: true});
  const rows = runtime.listThreadCatalog().active;
  assert.deepEqual(rows.map(r => r.id), ['antigravity:desktop:pure-ls']);
  const started = await runtime.handleRequest({method: 'thread/start', params: {runtimeProvider: 'antigravity', cwd: '/projects/same'}});
  assert.equal(started.thread.id, 'antigravity:desktop:pure-ls-new');

  // Explicit opt-out via REMODEX_AGY_ENABLED=0 disables account and models cleanly.
  const disabled = createAntigravityRuntime({
    command: undefined,
    env: {REMODEX_AGY_ENABLED: '0'},
    stateDir: path.join(dir, 'state-disabled'),
    desktopDataDir: 'antigravity',
    lsManager: fakeLsManager,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
  });
  t.after(() => disabled.shutdown());
  assert.equal((await disabled.handleRequest({method: 'remodex/antigravity/account/read'})).enabled, false);
  assert.deepEqual(await disabled.handleRequest({method: 'remodex/antigravity/models'}), {data: [], enabled: false});
});

test('AGY history sync restores latest update_focus cleanly during active background runs without English summary clutter', async t => {
  const t0 = '2026-12-09T05:30:00.000Z';
  const t1 = '2026-12-09T05:30:02.000Z';
  const t2 = '2026-12-09T05:30:05.000Z';
  const t3 = '2026-12-09T05:30:09.000Z';
  let status = 'active';
  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', metadata: {createdAt: t0}, userInput: {items: [{text: '后台执行任务'}]}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', metadata: {createdAt: t1}, plannerResponse: {thinking: 'Inspecting background worker state'}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', metadata: {createdAt: t1}, generic: {stepRenderInfo: {hidden: true, title: '正在检查后台任务状态'}}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', metadata: {createdAt: t2}, generic: {stepRenderInfo: {hidden: true, title: '正在运行桥接回归测试'}}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', metadata: {createdAt: t2}, generic: {stepRenderInfo: {title: 'Steps', markdown: '- [x] 检查日志\n- [>] 跑单测'}}},
  ];
  const {runtime, read} = setup(t, {
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('bg-focus'),
        status,
        nativeStatus: status === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex: 0,
        updatedAt: '2026-12-09T05:30:05.000Z',
      }],
    }),
    readNativeSteps: async (nativeId, offset) => ({
      steps: steps.slice(offset),
      stepOffset: offset,
      row: {sessionId: nativeId, status, lastUserInputStepIndex: 0, waitingSteps: []},
    }),
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:bg-focus';

  // Mid-run open via thread/read gets only the latest update_focus with stable :focus ID and omits pure-English thinking from live summary.
  const midRead = await read(desktopId, 'thread/read', {includeTurns: true});
  assert.equal(midRead.thread.turns.length, 1);
  const activeTurn = midRead.thread.turns[0];
  assert.equal(activeTurn.status, 'inProgress');
  const focusItems = activeTurn.items.filter(it => it.id.endsWith(':focus'));
  assert.equal(focusItems.length, 1);
  assert.equal(focusItems[0].id, `${activeTurn.id}:focus`);
  assert.deepEqual(focusItems[0].summary, ['正在运行桥接回归测试']);
  const engReasoning = activeTurn.items.find(it => it.type === 'reasoning' && it.text === 'Inspecting background worker state');
  assert.ok(engReasoning);
  assert.deepEqual(engReasoning.summary, []);

  // Subsequent focus update during the same active run replaces the single :focus item cleanly on next read (even if catalog updatedAt hasn't changed yet).
  steps.push({
    type: 'CORTEX_STEP_TYPE_GENERIC',
    status: 'CORTEX_STEP_STATUS_DONE',
    metadata: {createdAt: t3},
    generic: {stepRenderInfo: {hidden: true, title: '正在打包并验证最终结果'}},
  });
  const secondMidRead = await read(desktopId, 'thread/read', {includeTurns: true});
  const updatedFocus = secondMidRead.thread.turns[0].items.filter(it => it.id.endsWith(':focus'));
  assert.equal(updatedFocus.length, 1);
  assert.equal(updatedFocus[0].id, `${activeTurn.id}:focus`);
  assert.deepEqual(updatedFocus[0].summary, ['正在打包并验证最终结果']);

  // Once idle, turn completes, transient plan is omitted, and history still retains full reasoning and latest focus.
  status = 'idle';
  await runtime.refreshThreadCatalog({force: true});
  const doneRead = await read(desktopId, 'thread/read', {includeTurns: true});
  const doneTurn = doneRead.thread.turns[0];
  assert.equal(doneTurn.status, 'completed');
  assert.equal(doneTurn.items.some(it => it.type === 'plan'), false);
  const doneFocus = doneTurn.items.filter(it => it.id.endsWith(':focus'));
  assert.equal(doneFocus.length, 1);
  assert.deepEqual(doneFocus[0].summary, ['正在打包并验证最终结果']);
  assert.ok(doneTurn.items.some(it => it.type === 'reasoning' && it.summary?.[0] === 'Inspecting background worker state'));
});

test('AGY turn/start echoes original localImage upload path while forwarding inline image blocks, and history extracts userInput media', async t => {
  const sentPayloads = [];
  const uploadedPath = '/root/.codex/remodex_uploads/11111111-1111-1111-1111-111111111111/photo.jpg';
  const savedMediaUri = '/root/.gemini/antigravity/brain/img-echo/.user_uploaded/media_1.jpg';
  const steps = [
    {
      type: 'CORTEX_STEP_TYPE_USER_INPUT',
      status: 'CORTEX_STEP_STATUS_DONE',
      userInput: {
        items: [{text: '帮我看这张图'}],
        media: [{uri: savedMediaUri, mimeType: 'image/jpeg'}],
      },
    },
  ];
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{...session('img-echo'), status: 'idle', nativeStatus: 'CASCADE_RUN_STATUS_IDLE', stepCount: 0}],
    }),
    readNativeSteps: async (nativeId, offset) => ({
      steps: steps.slice(offset),
      stepOffset: offset,
      row: {sessionId: nativeId, status: 'idle', lastUserInputStepIndex: 0, stepCount: steps.length},
    }),
    sendNativeMessage: async (nativeId, blocks) => {
      sentPayloads.push({nativeId, blocks});
      return {submitted: true};
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:img-echo';
  const inlineInput = [
    {type: 'image', url: 'data:image/jpeg;base64,AQID'},
    {type: 'text', text: '帮我看这张图'},
  ];
  const originalInput = [
    {type: 'localImage', path: uploadedPath},
    {type: 'text', text: '帮我看这张图'},
  ];
  await runtime.handleRequest({
    method: 'turn/start',
    params: {threadId: desktopId, input: inlineInput},
    _originalInput: originalInput,
  });

  assert.equal(sentPayloads.length, 1);
  assert.deepEqual(sentPayloads[0].blocks, [
    {type: 'image', mimeType: 'image/jpeg', data: 'AQID'},
    {type: 'text', text: '帮我看这张图'},
  ]);
  const echoedUser = events.find(e => e.method === 'item/completed' && e.params.item?.type === 'userMessage');
  assert.ok(echoedUser);
  assert.deepEqual(echoedUser.params.item.content, originalInput);

  // History read extracts media uri as localImage alongside text.
  const hist = await read(desktopId, 'thread/read', {includeTurns: true});
  const histUser = hist.thread.turns[0].items.find(i => i.type === 'userMessage');
  assert.deepEqual(histUser.content, [
    {type: 'localImage', path: savedMediaUri, mimeType: 'image/jpeg'},
    {type: 'text', text: '帮我看这张图'},
  ]);
});

test('AGY thread/items/list bounds each descending page to 3 dialogue turns and skips resync on cursor pages', async t => {
  let stepReads = 0;
  const steps = [];
  for (let i = 1; i <= 10; i++) {
    steps.push(
      {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: `问题 ${i}`}]}},
      {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: `回答 ${i}`}},
    );
  }
  const {runtime, read} = setup(t, {
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{...session('paged-turns'), status: 'active', nativeStatus: 'CASCADE_RUN_STATUS_RUNNING', stepCount: steps.length}],
    }),
    readNativeSteps: async (nativeId, offset) => {
      stepReads++;
      return {steps: steps.slice(offset), stepOffset: offset, row: {sessionId: nativeId, status: 'active', stepCount: steps.length}};
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:paged-turns';
  const page1 = await read(desktopId, 'thread/items/list', {limit: 30, sortDirection: 'desc'});
  assert.equal(new Set(page1.data.map(r => r.turnId)).size, 3);
  assert.equal(page1.data.length, 6);
  assert.ok(page1.nextCursor);
  const readsAfterPage1 = stepReads;

  // Older cursor page reuses already-synced snapshot without rescanning all steps from language_server.
  const page2 = await read(desktopId, 'thread/items/list', {limit: 30, sortDirection: 'desc', cursor: page1.nextCursor});
  assert.equal(stepReads, readsAfterPage1);
  assert.equal(new Set(page2.data.map(r => r.turnId)).size, 3);
  assert.equal(page2.data.length, 6);
  assert.ok(page2.nextCursor);
  // Zero overlap between page1 and page2.
  const page1Keys = new Set(page1.data.map(r => `${r.turnId}/${r.item.id}`));
  assert.equal(page2.data.some(r => page1Keys.has(`${r.turnId}/${r.item.id}`)), false);
});

test('AGY desktop history sync preserves deterministic step IDs without duplicates and honors forceRefresh', async t => {
  let stepReads = 0;
  let updatedAt = '2026-12-10T03:00:00Z';
  let steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '检查代码'}]}},
    {type: 'CORTEX_STEP_TYPE_VIEW_FILE', status: 'CORTEX_STEP_STATUS_DONE', viewFile: {absolutePathUri: 'file:///workspace/a.js'}},
    {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_DONE', runCommand: {commandLine: 'npm test'}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: '第一版结果'}},
  ];
  const {runtime, read} = setup(t, {
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{...session('force-refresh-det'), updatedAt, status: 'idle', nativeStatus: 'CASCADE_RUN_STATUS_IDLE', stepCount: steps.length}],
    }),
    readNativeSteps: async (nativeId, offset) => {
      stepReads++;
      return {steps: steps.slice(offset), stepOffset: offset, row: {sessionId: nativeId, status: 'idle', stepCount: steps.length}};
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:force-refresh-det';
  const first = await read(desktopId, 'thread/read', {includeTurns: true});
  const firstIds = first.thread.turns[0].items.map(it => it.id);
  assert.equal(new Set(firstIds).size, firstIds.length);
  const readsAfterFirst = stepReads;

  // Normal read with unchanged updatedAt reuses cached snapshot.
  await read(desktopId, 'thread/read', {includeTurns: true});
  assert.equal(stepReads, readsAfterFirst);

  // Even when updatedAt hasn't changed, explicit forceRefresh re-reads from language_server and keeps unique step IDs.
  steps = [
    ...steps,
    {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_DONE', runCommand: {commandLine: 'git status'}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: '刷新后的新结果'}},
  ];
  const forced = await read(desktopId, 'thread/read', {includeTurns: true, forceRefresh: true});
  assert.equal(stepReads, readsAfterFirst + 1);
  const forcedIds = forced.thread.turns[0].items.map(it => it.id);
  assert.equal(new Set(forcedIds).size, forcedIds.length);
  assert.ok(forced.thread.turns[0].items.some(it => it.type === 'agentMessage' && it.text === '刷新后的新结果'));
});

test('AGY turn/interrupt with matching native turnId cancels the active mobile-started native turn', async t => {
  const cancelCalls = [];
  let running = false;
  const steps = [];
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('native-stop'),
        status: running ? 'active' : 'idle',
        nativeStatus: running ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex: steps.length ? 0 : null,
        stepCount: steps.length,
      }],
    }),
    sendNativeMessage: async (nativeId, blocks) => {
      running = true;
      steps.push({type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: blocks[0]?.text || ''}]}});
      return {submitted: true, planModel: 'MODEL_M533'};
    },
    readNativeSteps: async (nativeId, offset) => ({
      steps: steps.slice(offset),
      stepOffset: offset,
      row: {sessionId: nativeId, status: running ? 'active' : 'idle', lastUserInputStepIndex: 0, stepCount: steps.length},
    }),
    cancelNativeSession: async (nativeId, meta) => {
      cancelCalls.push({nativeId, meta});
      running = false;
      return {status: 'stopped', confirmed: true, submitted: true, nativeStatus: 'CASCADE_RUN_STATUS_IDLE'};
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:native-stop';
  const started = await read(desktopId, 'turn/start', {input: [{type: 'text', text: '误发的消息'}]});
  const turnId = started.turn.id;
  assert.equal(turnId, `${desktopId}:step:0`);

  // Stale/wrong turnId is still rejected.
  await assert.rejects(
    read(desktopId, 'turn/interrupt', {turnId: `${desktopId}:step:999`}),
    e => e.code === 'STALE_TURN_ID' && e.data?.notSubmitted === true,
  );
  assert.equal(cancelCalls.length, 0);

  // Matching active native turnId succeeds and finalizes the mirror as interrupted.
  const stopped = await read(desktopId, 'turn/interrupt', {turnId});
  assert.equal(stopped.confirmed, true);
  assert.equal(stopped.status, 'stopped');
  assert.equal(cancelCalls.length, 1);
  assert.ok(events.some(e => e.method === 'turn/completed' && e.params?.turnId === turnId && e.params?.turn?.status === 'interrupted'));
});

test('AGY stays active across background task idle window, projects generic run_command, and avoids duplicate replay on wakeup continuation', async t => {
  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '跑完完整测试并汇报'}]}},
    {
      type: 'CORTEX_STEP_TYPE_GENERIC',
      status: 'CORTEX_STEP_STATUS_RUNNING',
      metadata: {
        toolCall: {
          id: 'call_bg_1',
          name: 'run_command',
          argumentsJson: JSON.stringify({CommandLine: './gradlew testReleaseUnitTest', toolSummary: 'Run unit tests'}),
        },
      },
      taskDetails: {id: 'task-1', progress: 'Compiling Kotlin sources...'},
    },
  ];
  let hasBackgroundTask = true;
  let summaryStatus = 'idle';
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('bg-wakeup'),
        status: hasBackgroundTask ? 'active' : summaryStatus,
        nativeStatus: summaryStatus === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        hasBackgroundTask,
        lastUserInputStepIndex: 0,
        stepCount: steps.length,
        updatedAt: '2026-12-10T10:00:00Z',
      }],
    }),
    readNativeSteps: async (nativeId, offset) => ({
      steps: steps.slice(offset),
      stepOffset: offset,
      row: {
        sessionId: nativeId,
        status: hasBackgroundTask ? 'active' : summaryStatus,
        nativeStatus: summaryStatus === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        hasBackgroundTask,
        lastUserInputStepIndex: 0,
        stepCount: steps.length,
      },
    }),
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:bg-wakeup';
  assert.equal(runtime.listThreadCatalog().active[0].status.type, 'active');

  // Calling thread/turns/list while active returns an inProgress turn even before step polling runs.
  const turnsWhileWaiting = await read(desktopId, 'thread/turns/list', {limit: 1});
  assert.equal(turnsWhileWaiting.data[0].status, 'inProgress');

  // Flip summary row to idle WITHOUT hasBackgroundTask, while step[1] is STILL CORTEX_STEP_STATUS_RUNNING:
  // refreshThreadCatalog must refuse premature completion!
  hasBackgroundTask = false;
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active[0].status.type, 'active');
  assert.equal(events.some(e => e.method === 'turn/completed'), false);
  const startedCmd = events.find(e => e.method === 'item/started' && e.params?.item?.type === 'commandExecution');
  assert.ok(startedCmd);
  assert.equal(startedCmd.params.item.command, './gradlew testReleaseUnitTest');
  assert.equal(startedCmd.params.item.aggregatedOutput, 'Compiling Kotlin sources...');

  // Simulate reactive wakeup appending SYSTEM_MESSAGE + final PLANNER_RESPONSE and finishing step[1].
  steps[1].status = 'CORTEX_STEP_STATUS_DONE';
  steps[1].taskDetails.progress = 'BUILD SUCCESSFUL';
  steps.push(
    {type: 'CORTEX_STEP_TYPE_SYSTEM_MESSAGE', status: 'CORTEX_STEP_STATUS_DONE'},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: '测试全部通过！'}},
  );
  // refreshThreadCatalog sees idle and drains trailing steps BEFORE emitting turn/completed, then persists turns.
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active[0].status.type, 'idle');
  assert.equal(events.filter(e => e.method === 'turn/completed').length, 1);
  assert.ok(events.some(e => e.method === 'item/completed' && e.params?.item?.type === 'agentMessage' && e.params.item.text === '测试全部通过！'));
  const finalRead = await read(desktopId, 'thread/read', {includeTurns: true});
  assert.ok(finalRead.thread.turns[0].items.some(it => it.type === 'agentMessage' && it.text === '测试全部通过！'));
  assert.ok(finalRead.thread.turns[0].items.some(it => it.type === 'commandExecution' && it.command === './gradlew testReleaseUnitTest' && it.aggregatedOutput === 'BUILD SUCCESSFUL'));
});

test('AGY finalized turn does not replay older steps when reactivated under the same lastUserInputStepIndex', async t => {
  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '第一波'}]}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: '阶段一回复'}},
  ];
  let status = 'active';
  const offsetsRequested = [];
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 15,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('same-base-wake'),
        status,
        nativeStatus: status === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex: 0,
        stepCount: steps.length,
        updatedAt: `2026-12-10T10:00:0${steps.length}Z`,
      }],
    }),
    readNativeSteps: async (nativeId, offset) => {
      offsetsRequested.push(offset);
      return {
        steps: steps.slice(offset),
        stepOffset: offset,
        row: {
          sessionId: nativeId,
          status,
          nativeStatus: status === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
          lastUserInputStepIndex: 0,
          stepCount: steps.length,
        },
      };
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const wait = async pred => { for (let i = 0; i < 100 && !pred(); i++) await new Promise(r => setTimeout(r, 10)); assert.ok(pred()); };
  await wait(() => events.some(e => e.method === 'item/completed' && e.params?.item?.text === '阶段一回复'));
  status = 'idle';
  await runtime.refreshThreadCatalog({force: true});
  await wait(() => events.filter(e => e.method === 'turn/completed').length === 1);

  const stage1Count = events.filter(e => e.method === 'item/completed' && e.params?.item?.text === '阶段一回复').length;
  assert.equal(stage1Count, 1);

  // Later wakeup continues at index 2 under the same lastUserInputStepIndex=0.
  offsetsRequested.length = 0;
  steps.push({type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: '阶段二补发'}});
  status = 'active';
  await runtime.refreshThreadCatalog({force: true});
  await wait(() => events.some(e => e.method === 'item/completed' && e.params?.item?.text === '阶段二补发'));

  // Resumed from offset 2 rather than re-scanning from 0 or re-emitting stage 1.
  assert.equal(offsetsRequested[0], 2);
  assert.equal(events.filter(e => e.method === 'item/completed' && e.params?.item?.text === '阶段一回复').length, 1);
  status = 'idle';
  await runtime.refreshThreadCatalog({force: true});
  const after = await read('antigravity:desktop:same-base-wake', 'thread/read', {includeTurns: true});
  assert.ok(after.thread.turns[0].items.some(it => it.text === '阶段二补发'));
});

test('AGY desktop mirror coalesces multi-step focus/plan updates in one scan and skips settled steps while earlier step runs', async t => {
  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '检查并执行'}]}},
    {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_RUNNING', runCommand: {commandLine: 'grep -rn foo .', cwd: '/projects/same'}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', metadata: {toolCall: {name: 'update_focus', argumentsJson: JSON.stringify({focus: '步骤一焦点'})}}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', metadata: {toolCall: {name: 'update_steps', argumentsJson: JSON.stringify({steps: [{title: '一步', status: 'in_progress'}]})}}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', metadata: {toolCall: {name: 'update_focus', argumentsJson: JSON.stringify({focus: '步骤二焦点'})}}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', metadata: {toolCall: {name: 'update_steps', argumentsJson: JSON.stringify({steps: [{title: '一步', status: 'done'}, {title: '二步', status: 'in_progress'}]})}}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', metadata: {toolCall: {name: 'update_focus', argumentsJson: JSON.stringify({focus: '最新当前焦点'})}}},
  ];
  let pollCount = 0;
  const {runtime, events} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 15,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('no-flicker'),
        status: 'active',
        nativeStatus: 'CASCADE_RUN_STATUS_RUNNING',
        lastUserInputStepIndex: 0,
        stepCount: steps.length,
        updatedAt: `2026-12-10T11:00:0${steps.length}Z`,
      }],
    }),
    readNativeSteps: async (nativeId, offset) => {
      pollCount += 1;
      return {
        steps: steps.slice(offset),
        stepOffset: offset,
        row: {
          sessionId: nativeId,
          status: 'active',
          nativeStatus: 'CASCADE_RUN_STATUS_RUNNING',
          lastUserInputStepIndex: 0,
          stepCount: steps.length,
        },
      };
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const wait = async pred => { for (let i = 0; i < 100 && !pred(); i++) await new Promise(r => setTimeout(r, 10)); assert.ok(pred()); };
  await wait(() => events.some(e => e.method === 'item/completed' && e.params?.item?.id?.endsWith(':focus') && e.params.item.summary?.[0] === '最新当前焦点'));
  await wait(() => events.some(e => e.method === 'turn/plan/updated'));

  const initialFocusEvents = events.filter(e => e.method === 'item/completed' && e.params?.item?.id?.endsWith(':focus'));
  const initialPlanEvents = events.filter(e => e.method === 'turn/plan/updated');
  assert.deepEqual(initialFocusEvents.map(e => e.params.item.summary[0]), ['最新当前焦点']);
  assert.equal(initialPlanEvents.length, 1);
  assert.deepEqual(initialPlanEvents[0].params.plan, [
    {step: '一步', status: 'completed'},
    {step: '二步', status: 'inProgress'},
  ]);

  // Step[1] stays RUNNING across multiple subsequent polls; already-settled focus/plan steps must never re-emit or flicker.
  const pollsBefore = pollCount;
  await wait(() => pollCount >= pollsBefore + 3);
  assert.equal(events.filter(e => e.method === 'item/completed' && e.params?.item?.id?.endsWith(':focus')).length, 1);
  assert.equal(events.filter(e => e.method === 'turn/plan/updated').length, 1);

  // Adding a brand-new focus step emits only the new focus cleanly.
  steps.push({
    type: 'CORTEX_STEP_TYPE_GENERIC',
    status: 'CORTEX_STEP_STATUS_DONE',
    metadata: {toolCall: {name: 'update_focus', argumentsJson: JSON.stringify({focus: '后续新焦点'})}},
  });
  await wait(() => events.some(e => e.method === 'item/completed' && e.params?.item?.summary?.[0] === '后续新焦点'));
  assert.deepEqual(
    events.filter(e => e.method === 'item/completed' && e.params?.item?.id?.endsWith(':focus')).map(e => e.params.item.summary[0]),
    ['最新当前焦点', '后续新焦点'],
  );
});

test('AGY desktop mirror settles IDLE conversation with orphaned background task and bypassed RUNNING step after all-done checklist + reply', async t => {
  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '执行桌面重构与验证'}]}},
    {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_RUNNING', runCommand: {commandLine: 'grep -rn foo /data/projects', cwd: '/projects/same'}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {thinking: '绕过卡住命令继续推进'}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', metadata: {toolCall: {name: 'update_focus', argumentsJson: JSON.stringify({focus: '完成重构与测试验证'})}}},
  ];
  for (let i = 0; i < 16; i += 1) {
    steps.push({type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE', metadata: {toolCall: {name: 'view_file', argumentsJson: JSON.stringify({Path: `/projects/same/file${i}.kt`})}}});
  }
  const concludedSteps = [
    ...steps,
    {
      type: 'CORTEX_STEP_TYPE_GENERIC',
      status: 'CORTEX_STEP_STATUS_DONE',
      metadata: {
        toolCall: {
          name: 'update_steps',
          argumentsJson: JSON.stringify({
            steps: [
              {title: '审阅现状', status: 'done'},
              {title: '重构代码', status: 'done'},
              {title: '补充单测', status: 'done'},
              {title: '真机验证', status: 'done'},
            ],
          }),
        },
      },
    },
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: '全部完成，已真机验证。'}},
  ];

  // Live session finishes while an orphaned early RUN_COMMAND remains RUNNING and ListBackgroundTasks flags hasBackgroundTask.
  const activeSteps = [...steps];
  let liveNativeStatus = 'CASCADE_RUN_STATUS_RUNNING';
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [
        {
          ...session('carplay-live-bg'),
          status: 'active',
          nativeStatus: liveNativeStatus,
          hasBackgroundTask: true,
          backgroundTaskStepIndices: [1],
          lastUserInputStepIndex: 0,
          stepCount: activeSteps.length,
          updatedAt: '2026-12-10T11:30:00Z',
        },
        {
          ...session('carplay-cold-bg'),
          status: 'active',
          nativeStatus: 'CASCADE_RUN_STATUS_IDLE',
          hasBackgroundTask: true,
          backgroundTaskStepIndices: [1],
          lastUserInputStepIndex: 0,
          stepCount: concludedSteps.length,
          updatedAt: '2026-12-10T11:31:00Z',
        },
      ],
    }),
    readNativeSteps: async (nativeId, offset) => {
      const srcSteps = nativeId === 'carplay-cold-bg' ? concludedSteps : activeSteps;
      const ns = nativeId === 'carplay-cold-bg' ? 'CASCADE_RUN_STATUS_IDLE' : liveNativeStatus;
      return {
        steps: srcSteps.slice(offset),
        stepOffset: offset,
        row: {
          sessionId: nativeId,
          status: 'active',
          nativeStatus: ns,
          hasBackgroundTask: true,
          backgroundTaskStepIndices: [1],
          lastUserInputStepIndex: 0,
          stepCount: srcSteps.length,
        },
      };
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const liveRow1 = runtime.listThreadCatalog().active.find(r => r.id === 'antigravity:desktop:carplay-live-bg');
  const coldRow1 = runtime.listThreadCatalog().active.find(r => r.id === 'antigravity:desktop:carplay-cold-bg');
  assert.equal(liveRow1.status.type, 'active');
  // Cold session that already concluded on desktop is classified as idle on first discovery despite orphaned background flag.
  assert.equal(coldRow1.status.type, 'idle');

  // Now live session finishes on desktop with CASCADE_RUN_STATUS_IDLE while orphaned hasBackgroundTask stays true.
  activeSteps.splice(0, activeSteps.length, ...concludedSteps);
  liveNativeStatus = 'CASCADE_RUN_STATUS_IDLE';
  await runtime.refreshThreadCatalog({force: true});
  const liveRow2 = runtime.listThreadCatalog().active.find(r => r.id === 'antigravity:desktop:carplay-live-bg');
  assert.equal(liveRow2.status.type, 'idle');
  assert.equal(events.filter(e => e.method === 'turn/completed' && e.params?.threadId === 'antigravity:desktop:carplay-live-bg').length, 1);

  const threadRead = await read('antigravity:desktop:carplay-live-bg', 'thread/read', {includeTurns: true});
  assert.equal(threadRead.thread.status.type, 'idle');
  assert.equal(threadRead.thread.turns[0].status, 'completed');
  assert.equal(threadRead.thread.turns[0].items.some(it => it.status === 'inProgress'), false);
  assert.ok(threadRead.thread.turns[0].items.some(it => it.type === 'agentMessage' && it.text === '全部完成，已真机验证。'));

  // Subsequent catalog polls with the same signature keep both conversations idle without re-triggering.
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active.find(r => r.id === 'antigravity:desktop:carplay-live-bg').status.type, 'idle');
  assert.equal(runtime.listThreadCatalog().active.find(r => r.id === 'antigravity:desktop:carplay-cold-bg').status.type, 'idle');
  assert.equal(events.filter(e => e.method === 'turn/completed' && e.params?.threadId === 'antigravity:desktop:carplay-live-bg').length, 1);
});

test('AGY tail-windowed sync loads only tail window, incrementally tracks updates, expands cleanly across 600 steps to step 0, and never emits pseudo turnIds', async t => {
  const steps = [];
  const makeTurnSteps = (turnNum, {withCodeEdit = true, extraThink = false} = {}) => {
    const out = [
      {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: `问题 ${turnNum}`}]}},
      {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {thinking: `分析问题 ${turnNum}`}},
      {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_DONE', runCommand: {commandLine: `cmd-${turnNum}`, cwd: '/projects/same', exitCode: 0}},
    ];
    if (withCodeEdit) {
      out.push({
        type: 'CORTEX_STEP_TYPE_CODE_ACTION',
        status: 'CORTEX_STEP_STATUS_DONE',
        codeAction: {actionResult: {edit: {absoluteUri: 'file:///projects/same/App.kt'}}},
      });
    }
    if (extraThink) {
      out.push(
        {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {thinking: `二次确认 ${turnNum}`}},
        {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_DONE', runCommand: {commandLine: `verify-${turnNum}`, cwd: '/projects/same', exitCode: 0}},
      );
    }
    out.push({
      type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE',
      status: 'CORTEX_STEP_STATUS_DONE',
      plannerResponse: {response: `回答 ${turnNum}`},
    });
    return out;
  };
  for (let n = 1; n <= 120; n++) {
    steps.push(...makeTurnSteps(n));
  }
  assert.equal(steps.length, 600);

  let updatedAt = '2026-12-10T12:00:00Z';
  let lastUserInputStepIndex = 595;
  const stepOffsetsRequested = [];
  const {runtime, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('windowed-600'),
        status: 'idle',
        nativeStatus: 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex,
        stepCount: steps.length,
        updatedAt,
      }],
    }),
    readNativeSteps: async (nativeId, offset) => {
      stepOffsetsRequested.push(offset);
      return {
        steps: steps.slice(offset),
        stepOffset: offset,
        row: {
          sessionId: nativeId,
          status: 'idle',
          nativeStatus: 'CASCADE_RUN_STATUS_IDLE',
          lastUserInputStepIndex,
          stepCount: steps.length,
        },
      };
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:windowed-600';

  // 1) Metadata-only thread/read(includeTurns: false) must never read steps from language_server.
  stepOffsetsRequested.length = 0;
  const metaRead = await read(desktopId, 'thread/read', {includeTurns: false});
  assert.equal(metaRead.thread.id, desktopId);
  assert.deepEqual(stepOffsetsRequested, []);

  // 2) Initial thread/items/list fetches only a recent tail window (never offset=0).
  const page1 = await read(desktopId, 'thread/items/list', {limit: 30, sortDirection: 'desc'});
  assert.equal(stepOffsetsRequested.length, 1);
  assert.ok(stepOffsetsRequested[0] >= 400, `expected tail offset >= 400, got ${stepOffsetsRequested[0]}`);
  assert.ok(page1.nextCursor);
  const tailMsg = page1.data[0];
  assert.equal(tailMsg.item.type, 'agentMessage');
  assert.equal(tailMsg.item.text, '回答 120');
  assert.equal(tailMsg.turnId, `${desktopId}:step:595`);
  assert.equal(tailMsg.item.id, `${desktopId}:step:595:step:599:message`);

  // 3) Unchanged subsequent read triggers 0 step reads.
  stepOffsetsRequested.length = 0;
  await read(desktopId, 'thread/items/list', {limit: 30, sortDirection: 'desc'});
  assert.deepEqual(stepOffsetsRequested, []);

  // 4) Appending turn 121 triggers incremental tail sync starting from recent turn offset (never 0).
  const turn121Start = steps.length;
  steps.push(...makeTurnSteps(121, {extraThink: true}));
  lastUserInputStepIndex = turn121Start;
  updatedAt = '2026-12-10T12:01:00Z';
  const latestPage = await read(desktopId, 'thread/items/list', {limit: 30, sortDirection: 'desc'});
  assert.equal(stepOffsetsRequested.length, 1);
  assert.ok(stepOffsetsRequested[0] >= 580, `expected incremental offset >= 580, got ${stepOffsetsRequested[0]}`);
  assert.equal(latestPage.data[0].item.text, '回答 121');
  assert.equal(latestPage.data[0].turnId, `${desktopId}:step:${turn121Start}`);

  // 5) Paginate backward all the way to step 0 without duplicates, omissions, or pseudo turnIds.
  const collectedDescending = [...latestPage.data];
  let cursor = latestPage.nextCursor;
  const seenCursors = new Set();
  for (let guard = 0; guard < 50 && cursor != null; guard++) {
    assert.equal(seenCursors.has(cursor), false, `cursor repeated: ${cursor}`);
    seenCursors.add(cursor);
    const nextPage = await read(desktopId, 'thread/items/list', {limit: 30, sortDirection: 'desc', cursor});
    assert.ok(nextPage.data.length > 0);
    collectedDescending.push(...nextPage.data);
    cursor = nextPage.nextCursor;
  }
  assert.equal(cursor, null);

  const ascending = [...collectedDescending].reverse();
  const keys = ascending.map(r => `${r.turnId}/${r.item.id}`);
  assert.equal(new Set(keys).size, keys.length);

  // Compare exact turn boundaries and item IDs against a full read(includeTurns: true).
  const fullRead = await read(desktopId, 'thread/read', {includeTurns: true});
  assert.equal(fullRead.thread.turns.length, 121);
  const fullKeys = fullRead.thread.turns.flatMap(t => t.items.map(it => `${t.id}/${it.id}`));
  assert.deepEqual(keys, fullKeys);
});

test('AGY thread/items/list with limit=120 keeps 3 complete heavy-tool turns aligned to userMessage', async t => {
  const steps = [];
  for (let i = 1; i <= 8; i++) {
    steps.push({
      type: 'CORTEX_STEP_TYPE_USER_INPUT',
      status: 'CORTEX_STEP_STATUS_DONE',
      userInput: {items: [{text: `重工具问题 ${i}`}]},
    });
    for (let j = 1; j <= 35; j++) {
      steps.push({
        type: 'CORTEX_STEP_TYPE_RUN_COMMAND',
        status: 'CORTEX_STEP_STATUS_DONE',
        runCommand: {commandLine: `echo step-${i}-${j}`, exitCode: 0},
      });
    }
    steps.push({
      type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE',
      status: 'CORTEX_STEP_STATUS_DONE',
      plannerResponse: {response: `重工具回答 ${i}`},
    });
  }

  const {runtime, read} = setup(t, {
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('heavy-tools-8'),
        status: 'idle',
        nativeStatus: 'CASCADE_RUN_STATUS_IDLE',
        stepCount: steps.length,
        lastUserInputStepIndex: steps.length - 37,
      }],
    }),
    readNativeSteps: async (nativeId, offset) => ({
      steps: steps.slice(offset),
      stepOffset: offset,
      row: {
        sessionId: nativeId,
        status: 'idle',
        stepCount: steps.length,
      },
    }),
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:heavy-tools-8';

  const page1 = await read(desktopId, 'thread/items/list', {limit: 120, sortDirection: 'desc'});
  assert.equal(new Set(page1.data.map(r => r.turnId)).size, 3);
  assert.equal(page1.data.filter(r => r.item.type === 'userMessage').length, 3);
  assert.equal(page1.data.filter(r => r.item.type === 'agentMessage').length, 3);
  assert.equal(page1.data[page1.data.length - 1].item.type, 'userMessage');
  assert.ok(page1.nextCursor);

  const page2 = await read(desktopId, 'thread/items/list', {limit: 120, sortDirection: 'desc', cursor: page1.nextCursor});
  assert.equal(new Set(page2.data.map(r => r.turnId)).size, 3);
  assert.equal(page2.data.filter(r => r.item.type === 'userMessage').length, 3);
  assert.equal(page2.data.filter(r => r.item.type === 'agentMessage').length, 3);
  assert.equal(page2.data[page2.data.length - 1].item.type, 'userMessage');
  assert.ok(page2.nextCursor);

  const page3 = await read(desktopId, 'thread/items/list', {limit: 120, sortDirection: 'desc', cursor: page2.nextCursor});
  assert.equal(new Set(page3.data.map(r => r.turnId)).size, 2);
  assert.equal(page3.data.filter(r => r.item.type === 'userMessage').length, 2);
  assert.equal(page3.data.filter(r => r.item.type === 'agentMessage').length, 2);
  assert.equal(page3.nextCursor, null);

  const allDescending = [...page1.data, ...page2.data, ...page3.data];
  const allKeys = allDescending.map(r => `${r.turnId}/${r.item.id}`);
  assert.equal(new Set(allKeys).size, allKeys.length);

  const fullRead = await read(desktopId, 'thread/read', {includeTurns: true});
  const fullKeys = fullRead.thread.turns.flatMap(turn => turn.items.map(it => `${turn.id}/${it.id}`)).reverse();
  assert.deepEqual(allKeys, fullKeys);
});

test('AGY turn/steer injects MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION into active turn and transitions cleanly on immediate step', async t => {
  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '先查原因'}]}},
    {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_RUNNING', runCommand: {commandLine: 'grep -rn foo'}},
  ];
  const sentCalls = [];
  const requestedOffsets = [];
  let lastUserInputStepIndex = 0;
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 15,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('steer-imm'),
        status: 'active',
        nativeStatus: 'CASCADE_RUN_STATUS_RUNNING',
        lastUserInputStepIndex,
        stepCount: steps.length,
        updatedAt: `2026-12-11T10:00:0${steps.length}Z`,
      }],
    }),
    readNativeSteps: async (nativeId, offset) => {
      requestedOffsets.push(offset);
      return {
        steps: steps.slice(offset),
        stepOffset: offset,
        row: {
          sessionId: nativeId,
          status: 'active',
          nativeStatus: 'CASCADE_RUN_STATUS_RUNNING',
          lastUserInputStepIndex,
          stepCount: steps.length,
        },
      };
    },
    sendNativeMessage: async (nativeId, blocks, opts) => {
      sentCalls.push({nativeId, blocks, opts});
      steps[1].status = 'CORTEX_STEP_STATUS_DONE';
      steps.push({
        type: 'CORTEX_STEP_TYPE_USER_INPUT',
        status: 'CORTEX_STEP_STATUS_DONE',
        userInput: {items: [{text: blocks[0]?.text || ''}]},
      });
      lastUserInputStepIndex = 2;
      return {submitted: true, planModel: 'MODEL_M533'};
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:steer-imm';
  await waitCondition(() => events.some(e => e.method === 'turn/started' && e.params?.turnId === `${desktopId}:step:0`));

  requestedOffsets.length = 0;
  const res = await read(desktopId, 'turn/steer', {
    expectedTurnId: `${desktopId}:step:0`,
    clientUserMessageId: 'cid-steer-imm',
    input: [{type: 'text', text: '重点核查原生协议'}],
  });
  assert.deepEqual(res, {turnId: `${desktopId}:step:2`, steered: true});
  assert.equal(sentCalls.length, 1);
  assert.equal(sentCalls[0].opts.deliveryStrategy, 'MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION');
  assert.equal(sentCalls[0].opts.clientMessageId, 'cid-steer-imm');
  assert.ok(events.some(e => e.method === 'turn/completed' && e.params?.turnId === `${desktopId}:step:0`));
  assert.ok(events.some(e => e.method === 'turn/started' && e.params?.turnId === `${desktopId}:step:2`));
  assert.ok(events.some(e =>
    e.method === 'item/completed' &&
    e.params?.turnId === `${desktopId}:step:2` &&
    e.params?.item?.id === `${desktopId}:step:2:step:2:user` &&
    e.params?.item?.content?.[0]?.text === '重点核查原生协议',
  ));

  // Subsequent steps start from offset 3 cleanly without replaying user step 2.
  steps.push({type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: '已核查协议'}});
  requestedOffsets.length = 0;
  await waitCondition(() => events.some(e =>
    e.method === 'item/completed' &&
    e.params?.turnId === `${desktopId}:step:2` &&
    e.params?.item?.type === 'agentMessage' &&
    e.params?.item?.text === '已核查协议',
  ));
  assert.ok(requestedOffsets.every(offset => offset >= 3), `expected requested offsets >= 3, got ${JSON.stringify(requestedOffsets)}`);
});

test('AGY turn/steer acknowledges delayed delivery without creating a second input in the old turn', async t => {
  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '跑全量测试'}]}},
    {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_RUNNING', runCommand: {commandLine: './gradlew test'}},
  ];
  let lastUserInputStepIndex = 0;
  let running = true;
  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 15,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('steer-delay'),
        status: running ? 'active' : 'idle',
        nativeStatus: running ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex,
        stepCount: steps.length,
        updatedAt: `2026-12-11T11:00:0${steps.length}Z`,
      }],
    }),
    readNativeSteps: async (nativeId, offset) => ({
      steps: steps.slice(offset),
      stepOffset: offset,
      row: {
        sessionId: nativeId,
        status: running ? 'active' : 'idle',
        nativeStatus: running ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex,
        stepCount: steps.length,
      },
    }),
    sendNativeMessage: async () => ({submitted: true, planModel: 'MODEL_M533'}),
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:steer-delay';
  await waitCondition(() => events.some(e => e.method === 'turn/started' && e.params?.turnId === `${desktopId}:step:0`));

  const res = await read(desktopId, 'turn/steer', {
    expectedTurnId: `${desktopId}:step:0`,
    clientUserMessageId: 'cid-steer-delay',
    input: [{type: 'text', text: '先改完再测'}],
  });
  assert.deepEqual(res, {turnId: `${desktopId}:step:0`, steered: true, pendingNextInvocation: true});
  const inputs = () => events.filter(e => e.params?.item?.type === 'userMessage');
  assert.equal(inputs().length, 1); // original input only

  // Long command finishes and writes an additional tool step before the queued steer is dequeued at step 3.
  steps[1].status = 'CORTEX_STEP_STATUS_DONE';
  steps.push(
    {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_DONE', runCommand: {commandLine: 'echo tail-check'}},
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {clientMessageId: 'cid-steer-delay', items: [{text: '先改完再测'}]}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: '已收到插话并完成修改'}},
  );
  lastUserInputStepIndex = 3;
  await waitCondition(() => events.some(e =>
    e.method === 'item/completed' &&
    e.params?.turnId === `${desktopId}:step:3` &&
    e.params?.item?.text === '已收到插话并完成修改',
  ));

  assert.ok(events.some(e => e.method === 'turn/completed' && e.params?.turnId === `${desktopId}:step:0`));
  assert.ok(events.some(e => e.method === 'turn/started' && e.params?.turnId === `${desktopId}:step:3`));
  assert.equal(inputs().length, 2);
  assert.equal(inputs().at(-1).params.item.clientUserMessageId, 'cid-steer-delay');
  assert.ok(events.some(e =>
    e.method === 'item/completed' &&
    e.params?.turnId === `${desktopId}:step:3` &&
    e.params?.item?.id === `${desktopId}:step:3:step:3:user` &&
    e.params?.item?.content?.[0]?.text === '先改完再测',
  ));
});

async function waitCondition(predicate) {
  for (let i = 0; i < 120 && !predicate(); i++) {
    await new Promise(r => setTimeout(r, 10));
  }
  assert.ok(predicate());
}

test('AGY turn/steer rejects idle turns and mismatched turnIds with notSubmitted=true without submitting', async t => {
  let activeTurn = false;
  let sendCount = 0;
  const {runtime, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({
      sessions: [{
        ...session('steer-reject'),
        status: activeTurn ? 'active' : 'idle',
        nativeStatus: activeTurn ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
        lastUserInputStepIndex: 4,
        stepCount: 6,
      }],
    }),
    readNativeSteps: async (nativeId, offset) => ({
      steps: [],
      stepOffset: offset,
      row: {sessionId: nativeId, status: activeTurn ? 'active' : 'idle', lastUserInputStepIndex: 4, stepCount: 6},
    }),
    sendNativeMessage: async () => {
      sendCount++;
      return {submitted: true};
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const desktopId = 'antigravity:desktop:steer-reject';
  await assert.rejects(
    read(desktopId, 'turn/steer', {expectedTurnId: `${desktopId}:step:4`, input: [{type: 'text', text: '已结束时插话'}]}),
    e => e.code === 'TURN_NOT_ACTIVE' && e.data?.notSubmitted === true,
  );
  assert.equal(sendCount, 0);

  activeTurn = true;
  await runtime.refreshThreadCatalog({force: true});
  await assert.rejects(
    read(desktopId, 'turn/steer', {expectedTurnId: `${desktopId}:step:1`, input: [{type: 'text', text: '旧 turnId'}]}),
    e => e.code === 'TURN_MISMATCH' && e.data?.notSubmitted === true,
  );
  assert.equal(sendCount, 0);
});

test('AGY sanitizes hallucinated <SYSTEM_MESSAGE> spillover tails in live streams, history sync, and cached storage while preserving fenced examples', async t => {
  const realHeader =
    'The following is a <SYSTEM_MESSAGE> not actually sent by the user. It is provided by the system as important information to pay attention to.';
  const dexdumpFlood = Array.from({length: 1200}, (_, idx) =>
    `105a${idx.toString(16)}: 54b9 7d57 |033b: iget-object v9, Lcom/android/server/display/VirtualDisplayAdapter$VirtualDisplayDevice;.mDisplayDeviceInfo`,
  ).join('\n');
  const fencedExample = [
    '说明一下系统注入格式的示例：',
    '```text',
    realHeader,
    '<SYSTEM_MESSAGE>示例内容</SYSTEM_MESSAGE>',
    '```',
    '以上示例应完整保留。',
  ].join('\n');

  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '检查虚拟机策略'}]}},
    {
      type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE',
      status: 'CORTEX_STEP_STATUS_RUNNING',
      plannerResponse: {
        response: '正在检查 `VirtualDisplayAdapter` 确认原生移除策略细节。\n用户\nThe following is a <SYSTEM_MESSAGE',
      },
    },
  ];
  let running = true;
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'remodex-agy-sanitize-'));
  t.after(() => fs.rmSync(dir, {recursive: true, force: true}));

  // Seed legacy cached version 9 session containing a polluted 50KB agentMessage on disk.
  const desktopDir = path.join(dir, 'desktop');
  fs.mkdirSync(desktopDir, {recursive: true});
  const legacyThreadId = 'antigravity:desktop:legacy-dirty';
  const legacyFile = path.join(desktopDir, createHash('sha256').update(legacyThreadId).digest('hex') + '.json');
  fs.writeFileSync(legacyFile, JSON.stringify({
    version: 1,
    id: legacyThreadId,
    nativeId: 'legacy-dirty',
    cwd: '/tmp/work',
    title: '遗留污染会话',
    createdAt: 1700000000000,
    updatedAt: 1700000000000,
    historyFormatVersion: 9,
    historyVersion: 'old',
    turns: [{
      id: `${legacyThreadId}:step:0`,
      status: 'completed',
      items: [
        {id: `${legacyThreadId}:step:0:user`, type: 'userMessage', content: [{type: 'text', text: '旧会话'}]},
        {
          id: `${legacyThreadId}:step:0:message`,
          type: 'agentMessage',
          text: `旧的正常回复正文。\n用户\n${realHeader}\n\n<SYSTEM_MESSAGE>\n${dexdumpFlood}`,
        },
        {
          id: `${legacyThreadId}:step:0:step:1:message`,
          type: 'agentMessage',
          text: fencedExample,
        },
      ],
    }],
  }));

  const events = [];
  const runtime = createAntigravityRuntime({
    stateDir: dir,
    command: process.execPath,
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 15,
    onNotification: msg => events.push(msg),
    readNativeCatalog: async () => ({
      sessions: [
        {
          ...session('live-leak'),
          status: running ? 'active' : 'idle',
          nativeStatus: running ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
          lastUserInputStepIndex: 0,
          stepCount: steps.length,
          updatedAt: `2026-12-12T00:25:0${running ? 1 : 2}Z`,
        },
        {
          ...session('fenced-doc'),
          status: 'idle',
          nativeStatus: 'CASCADE_RUN_STATUS_IDLE',
          lastUserInputStepIndex: 0,
          stepCount: 2,
          updatedAt: '2026-12-12T00:24:00Z',
        },
      ],
    }),
    readNativeSteps: async (nativeId, offset) => {
      if (nativeId === 'fenced-doc') {
        const docSteps = [
          {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '讲讲格式'}]}},
          {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: fencedExample}},
        ];
        return {steps: docSteps.slice(offset), stepOffset: offset, row: {sessionId: nativeId, status: 'idle', lastUserInputStepIndex: 0, stepCount: 2}};
      }
      return {
        steps: steps.slice(offset),
        stepOffset: offset,
        row: {
          sessionId: nativeId,
          status: running ? 'active' : 'idle',
          nativeStatus: running ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
          lastUserInputStepIndex: 0,
          stepCount: steps.length,
        },
      };
    },
  });
  t.after(() => runtime.shutdown());

  // Verify legacy disk cache is cleaned immediately on load.
  runtime.listThreadCatalog();
  const legacyRead = await runtime.handleRequest({
    id: 1,
    method: 'thread/read',
    params: {threadId: legacyThreadId, includeTurns: true},
  });
  const cleanedLegacyItems = legacyRead.thread.turns[0].items;
  assert.equal(cleanedLegacyItems[1].text, '旧的正常回复正文。');
  assert.equal(cleanedLegacyItems[2].text, fencedExample);

  // Start live mirror polling while response has a partial streaming spillover tail.
  await runtime.refreshThreadCatalog({force: true});
  const liveThreadId = 'antigravity:desktop:live-leak';
  await waitCondition(() => events.some(e =>
    e.method === 'item/agentMessage/delta' &&
    e.params?.threadId === liveThreadId &&
    e.params?.delta?.includes('VirtualDisplayAdapter'),
  ));
  const streamedSoFar = events
    .filter(e => e.method === 'item/agentMessage/delta' && e.params?.threadId === liveThreadId)
    .map(e => e.params.delta)
    .join('');
  assert.equal(streamedSoFar, '正在检查 `VirtualDisplayAdapter` 确认原生移除策略细节。');
  assert.ok(!events.some(e =>
    e.method === 'item/completed' &&
    e.params?.item?.id === `${liveThreadId}:step:0:step:1:message`,
  ));

  // Complete the hallucinated spillover header + massive dexdump flood while step stays RUNNING.
  steps[1].plannerResponse.response = `正在检查 \`VirtualDisplayAdapter\` 确认原生移除策略细节。\n用户\n${realHeader}\n\n<SYSTEM_MESSAGE>\n${dexdumpFlood}`;
  await waitCondition(() => events.some(e =>
    e.method === 'item/completed' &&
    e.params?.item?.id === `${liveThreadId}:step:0:step:1:message`,
  ));
  const completedItem = events.find(e =>
    e.method === 'item/completed' &&
    e.params?.item?.id === `${liveThreadId}:step:0:step:1:message`,
  ).params.item;
  assert.equal(completedItem.status, 'completed');
  assert.equal(completedItem.text, '正在检查 `VirtualDisplayAdapter` 确认原生移除策略细节。');

  // Fenced example in history remains intact, and finished live history stays sanitized.
  const fencedRead = await runtime.handleRequest({
    id: 2,
    method: 'thread/read',
    params: {threadId: 'antigravity:desktop:fenced-doc', includeTurns: true},
  });
  assert.equal(fencedRead.thread.turns[0].items[1].text, fencedExample);

  running = false;
  steps[1].status = 'CORTEX_STEP_STATUS_DONE';
  await waitCondition(() => events.some(e => e.method === 'turn/completed' && e.params?.turnId === `${liveThreadId}:step:0`));
  const liveHistoryRead = await runtime.handleRequest({
    id: 3,
    method: 'thread/read',
    params: {threadId: liveThreadId, includeTurns: true},
  });
  const liveAssistantMsg = liveHistoryRead.thread.turns[0].items.find(i => i.id === `${liveThreadId}:step:0:step:1:message`);
  assert.equal(liveAssistantMsg.text, '正在检查 `VirtualDisplayAdapter` 确认原生移除策略细节。');
});

test('AGY keeps final background validation live across an interim reply and a later file read', async t => {
  const id = 'final-check';
  const threadId = 'antigravity:desktop:' + id;
  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: 'verify'}]}},
    {type: 'CORTEX_STEP_TYPE_GENERIC', status: 'CORTEX_STEP_STATUS_DONE',
      generic: {result: {stepRenderInfo: {markdown: '- [x] edit\n- [>] verify'}}}},
    {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_RUNNING',
      taskDetails: {id: 'check', movedToBackgroundAt: new Date().toISOString()}, runCommand: {commandLine: './gradlew test'}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {}},
    {type: 'CORTEX_STEP_TYPE_VIEW_FILE', status: 'CORTEX_STEP_STATUS_DONE', viewFile: {absolutePathUri: 'file:///projects/same/test.txt'}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: 'Waiting for checks'}},
  ];
  let busy = true, background = true;
  const row = () => ({...session(id), status: busy || background ? 'active' : 'idle',
    nativeStatus: busy ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
    lastUserInputStepIndex: 0, stepCount: steps.length, hasBackgroundTask: background,
    backgroundTaskStepIndices: background ? [2] : []});
  const {runtime, events, read} = setup(t, {
    enableCliSource: false, pollIntervalMs: 0, stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({sessions: [row()]}),
    readNativeSteps: async (_, offset) => ({row: row(), steps: steps.slice(offset), stepOffset: offset}),
  });
  await runtime.refreshThreadCatalog({force: true});
  busy = false;
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active[0].status.type, 'active');
  assert.equal(events.some(e => e.method === 'turn/completed'), false);
  const page = await read(threadId, 'thread/items/list', {limit: 3, sortDirection: 'desc'});
  assert.ok(page.data.some(d => d.item.type === 'plan' && d.item.plan.at(-1).status === 'inProgress'));
  background = false;
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active[0].status.type, 'active');
  steps[2].status = 'CORTEX_STEP_STATUS_DONE';
  steps.push({type: 'CORTEX_STEP_TYPE_SYSTEM_MESSAGE', status: 'CORTEX_STEP_STATUS_DONE'},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_GENERATING', plannerResponse: {response: 'Result'}});
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(events.some(e => e.method === 'turn/completed'), false);
  steps.at(-1).status = 'CORTEX_STEP_STATUS_DONE';
  steps.at(-1).plannerResponse.response = 'Result: OK';
  await runtime.refreshThreadCatalog({force: true});
  const final = events.findIndex(e => e.method === 'item/completed' && e.params.item.text === 'Result: OK');
  assert.ok(final >= 0 && final < events.findIndex(e => e.method === 'turn/completed'));
  assert.equal(events.filter(e => e.method === 'turn/completed').length, 1);
  assert.equal(events.filter(e => e.method === 'turn/started').length, 1);
  assert.equal(runtime.listThreadCatalog().active[0].status.type, 'idle');
});

test('AGY idle summary cannot finalize after a failed or incomplete last step read', async t => {
  let status = 'active', mode = 'failed';
  const failure = Object.assign(new Error('last step unavailable'), {code: 'RPC_TIMEOUT', stage: 'readSteps'});
  const row = () => ({...session('late-tail'), status, lastUserInputStepIndex: 0, stepCount: 2,
    nativeStatus: status === 'active' ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE'});
  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: 'verify'}]}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: 'ok'}},
  ];
  const {runtime, errors, events} = setup(t, {
    enableCliSource: false, pollIntervalMs: 0, stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({sessions: [row()]}),
    readNativeSteps: async (_, offset) => {
      if (mode === 'failed') throw failure;
      return {steps: steps.slice(offset, mode === 'partial' ? 1 : 2), row: row(), stepOffset: offset};
    },
  });
  await runtime.refreshThreadCatalog({force: true});
  status = 'idle';
  for (mode of ['failed', 'partial']) {
    await runtime.refreshThreadCatalog({force: true});
    assert.equal(runtime.listThreadCatalog().active[0].status.type, 'active');
    assert.equal(events.some(e => e.method === 'turn/completed'), false);
  }
  assert.equal(errors[0], failure);
  mode = 'full';
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(events.filter(e => e.method === 'turn/completed').length, 1);
  assert.ok(events.some(e => e.method === 'item/completed' && e.params.item.text === 'ok'));
});

test('AGY surfaces foreground vs background/daemon tasks via events and RPCs, transitions cleanly on idle, and stops single task', async t => {
  const {classifyRunningTasksForRow} = require('../src/antigravity-native-catalog');
  const id = 'bg-distinction';
  const threadId = 'antigravity:desktop:' + id;
  let runningForeground = true;
  let runningDaemon = true;
  let stopCalls = [];

  const currentRawTasks = () => [
    ...(runningForeground ? [{
      taskId: `${id}/task-12`,
      stepIndex: 12,
      toolName: 'run_command',
      toolSummary: '运行 Release 单测',
      description: './gradlew testReleaseUnitTest',
      startTime: '2026-12-14T01:02:00Z',
      startedAtMs: Date.parse('2026-12-14T01:02:00Z'),
      isDaemon: false,
      logUri: 'file:///tmp/fg.log',
    }] : []),
    ...(runningDaemon ? [{
      taskId: `${id}/task-5`,
      stepIndex: 5,
      toolName: 'run_command',
      toolSummary: '启动只读APK公网下载服务10021',
      description: 'python3 -m http.server 10021',
      startTime: '2026-12-14T00:50:00Z',
      startedAtMs: Date.parse('2026-12-14T00:50:00Z'),
      isDaemon: true,
      logUri: 'file:///root/.gemini/antigravity/brain/bg/.system_generated/tasks/task-5.log',
    }] : []),
  ];

  const makeRow = () => {
    const base = {
      ...session(id),
      status: runningForeground ? 'active' : 'idle',
      nativeStatus: runningForeground ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
      lastUserInputStepIndex: 10,
      stepCount: 10 + steps.length,
      updatedAt: runningForeground ? '2026-12-14T01:02:05Z' : '2026-12-14T01:03:00Z',
      hasBackgroundTask: runningForeground,
      backgroundTaskStepIndices: runningForeground ? [12] : [],
    };
    return {
      ...base,
      runningTasks: classifyRunningTasksForRow(base, currentRawTasks(), {sessionActive: runningForeground}),
    };
  };

  const steps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '检查并挂起下载服务'}]}},
    {type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_DONE', plannerResponse: {response: '正在等待单测完成。'}},
  ];

  const {runtime, events, read} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({sessions: [makeRow()]}),
    readNativeSteps: async (_, offset) => {
      const idx = Math.max(0, offset - 10);
      return {row: makeRow(), steps: steps.slice(idx), stepOffset: 10 + idx};
    },
    backgroundTaskController: {
      async readTasks(nativeId, {logTaskId} = {}) {
        assert.equal(nativeId, id);
        const r = makeRow();
        return {
          tasks: r.runningTasks,
          ...(logTaskId ? {taskLog: {taskId: logTaskId, content: 'Serving HTTP on 0.0.0.0 port 10021', truncated: false}} : {}),
        };
      },
      async stopTask(nativeId, {taskId, stepIndex}) {
        stopCalls.push({nativeId, taskId, stepIndex});
        if (stepIndex === 5) runningDaemon = false;
        const r = makeRow();
        return {stopped: true, stepIndex, tasks: r.runningTasks};
      },
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  const activeUpdated = events.findLast(e => e.method === 'thread/backgroundTasks/updated' && e.params?.threadId === threadId);
  assert.ok(activeUpdated);
  assert.deepEqual(
    activeUpdated.params.tasks.map(t => ({taskId: t.taskId, mode: t.mode, isDaemon: t.isDaemon})),
    [
      {taskId: `${id}/task-12`, mode: 'foreground', isDaemon: false},
      {taskId: `${id}/task-5`, mode: 'background', isDaemon: true},
    ],
  );

  const readLogRes = await read(threadId, 'remodex/antigravity/backgroundTasks/read', {logTaskId: `${id}/task-5`});
  assert.equal(readLogRes.tasks.length, 2);
  assert.equal(readLogRes.taskLog.content, 'Serving HTTP on 0.0.0.0 port 10021');

  // Foreground turn finishes; session becomes idle while daemon server stays in background.
  runningForeground = false;
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active[0].status.type, 'idle');
  assert.deepEqual(
    runtime.listThreadCatalog().active[0].backgroundTasks.map(t => ({taskId: t.taskId, mode: t.mode, isDaemon: t.isDaemon})),
    [{taskId: `${id}/task-5`, mode: 'background', isDaemon: true}],
  );

  const stopRes = await read(threadId, 'remodex/antigravity/backgroundTasks/stop', {taskId: `${id}/task-5`, stepIndex: 5});
  assert.equal(stopRes.stopped, true);
  assert.deepEqual(stopRes.tasks, []);
  assert.deepEqual(stopCalls, [{nativeId: id, taskId: `${id}/task-5`, stepIndex: 5}]);
  const clearedEvent = events.findLast(e => e.method === 'thread/backgroundTasks/updated' && e.params?.threadId === threadId);
  assert.deepEqual(clearedEvent.params.tasks, []);
});

test('native waiting flags track the executor, block steering and resolve only on actual resume', async t => {
  const question = {interactionKind: 'askQuestion', stepIndex: 7, questions: [{question: 'Select', options: [{text: 'A'}]}]};
  let waitingSteps = [], sent = 0, replies = 0, release;
  const gate = new Promise(resolve => { release = resolve; });
  const cause = Object.assign(new Error('interaction declined'), {code: 'STALE_APPROVAL', stage: 'interaction/discover'});
  const id = 'antigravity:desktop:wait';
  const {runtime, read, events, errors} = setup(t, {
    enableCliSource: false, pollIntervalMs: 0, stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({sessions: [{...session('wait'), status: 'active',
      nativeStatus: 'CASCADE_RUN_STATUS_RUNNING', lastUserInputStepIndex: 4, waitingSteps}]}),
    sendNativeMessage: async () => { sent++; },
    respondNativeInteraction: async () => {
      if (++replies === 1) { await gate; throw cause; }
      return {submitted: true};
    },
  });
  const sync = () => runtime.refreshThreadCatalog({force: true});
  const statuses = () => events.filter(e => e.method === 'thread/status/changed').map(e => e.params.status);
  const prompts = () => events.filter(e => e.method === 'item/tool/requestUserInput');
  await sync();
  waitingSteps = [{interactionKind: 'command', stepIndex: 6}];
  await sync();
  assert.deepEqual(statuses(), [{type: 'active', activeFlags: []}]);
  waitingSteps = [question];
  await sync();
  await sync();
  const blocked = {type: 'active', activeFlags: ['waitingOnUserInput']};
  assert.equal(statuses().length, 2);
  assert.deepEqual(statuses().at(-1), blocked);
  assert.deepEqual(runtime.listThreadCatalog().active.find(t => t.id === id).status, blocked);
  assert.equal(prompts().length, 1);
  const prompt = prompts()[0];
  assert.equal(prompt.params.blocking, true);
  await assert.rejects(read(id, 'turn/steer', {expectedTurnId: id + ':step:1', input: [{type: 'text', text: 'queued'}]}),
    e => e.code === 'WAITING_ON_USER_INPUT' && e.stage === 'turn/steer' && e.data.notSubmitted);
  assert.equal(sent, 0);
  const reply = {id: prompt.id, result: {answers: {q0: {answers: ['A']}}}};
  const resolved = () => events.filter(e => e.method === 'serverRequest/resolved' && e.params.requestId === prompt.id);
  runtime.handleClientResponse(reply);
  runtime.handleClientResponse(reply);
  assert.equal(replies, 1);
  assert.equal(resolved().length, 0);
  release();
  await waitCondition(() => prompts().length === 2);
  assert.equal(errors[0], cause);
  assert.equal(prompts()[1].id, prompt.id);
  runtime.handleClientResponse(reply);
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(replies, 2);
  runtime.handleClientResponse(reply);
  assert.equal(replies, 2, 'a stale WAITING snapshot must not submit the same answer twice');
  assert.equal(resolved().length, 0);
  assert.deepEqual(statuses().at(-1), blocked);
  waitingSteps = [];
  await sync();
  assert.deepEqual(statuses().at(-1), {type: 'active', activeFlags: []});
  assert.equal(resolved().length, 1);
});

test('live step poll updates active flags and an older catalog cannot reopen a resolved question', async t => {
  const row = { ...session('poll'), status: 'active', nativeStatus: 'CASCADE_RUN_STATUS_RUNNING',
    lastUserInputStepIndex: 1, waitingSteps: [] };
  let hold, started;
  const {runtime, events} = setup(t, {
    enableCliSource: false, pollIntervalMs: 0, stepPollIntervalMs: 10,
    readNativeCatalog: async () => {
      const snapshot = structuredClone(row);
      if (hold) { started = true; await hold; }
      return {sessions: [snapshot]};
    },
    readNativeSteps: async () => ({row: structuredClone(row), steps: []}),
  });
  await runtime.refreshThreadCatalog({force: true});
  const changes = () => events.filter(e => e.method === 'thread/status/changed').map(e => e.params.status.activeFlags);
  row.waitingSteps = [{interactionKind: 'askQuestion', stepIndex: 3, questions: [{question: 'Q'}]}];
  await waitCondition(() => changes().length === 2);
  let release;
  hold = new Promise(resolve => { release = resolve; });
  const inflight = runtime.refreshThreadCatalog({force: true});
  try {
    await waitCondition(() => started);
    row.waitingSteps = [];
    await waitCondition(() => changes().length === 3);
  } finally { release(); }
  await inflight;
  assert.deepEqual(changes(), [[], ['waitingOnUserInput'], []]);
});

test('steer checks for a newly blocking question before dispatch and preserves status-read failures', async t => {
  let waitingSteps = [], failure, sent = 0;
  const {runtime, read} = setup(t, {
    enableCliSource: false, pollIntervalMs: 0, stepPollIntervalMs: 0,
    readNativeCatalog: async () => {
      if (failure) throw failure;
      return {sessions: [{...session('race'), status: 'active', lastUserInputStepIndex: 1, waitingSteps}]};
    },
    sendNativeMessage: async () => { sent++; },
  });
  const id = 'antigravity:desktop:race';
  const steer = () => read(id, 'turn/steer', {expectedTurnId: id + ':step:1', input: [{type: 'text', text: 'continue'}]});
  await runtime.refreshThreadCatalog({force: true});
  waitingSteps = [{interactionKind: 'askQuestion', stepIndex: 2, questions: [{question: 'Q'}]}];
  await assert.rejects(steer(), e => e.code === 'WAITING_ON_USER_INPUT' && e.data.notSubmitted);
  failure = Object.assign(new Error('catalog timeout'), {code: 'ETIMEDOUT', stage: 'catalog/read'});
  await assert.rejects(steer(), e => e.code === 'STEER_STATUS_UNAVAILABLE' && e.data.notSubmitted &&
    e.stage === 'turn/steer' && e.cause === failure);
  assert.equal(sent, 0);
});

test('AGY standing daemon task with RUNNING step and movedToBackgroundAt does not prolong active session state', async t => {
  const {classifyRunningTasksForRow} = require('../src/antigravity-native-catalog');
  const id = 'daemon-idle-conv';
  const threadId = `antigravity:desktop:${id}`;
  let executorRunning = true;

  const rawDaemonTask = {
    taskId: `${id}/task-49`,
    stepIndex: 49,
    toolName: 'run_command',
    toolSummary: '启动15555到坚果投影仪5555的socat+SSH中继',
    description: 'socat TCP-LISTEN:15555,bind=127.0.0.1,reuseaddr,fork "EXEC:ssh -p 18022 127.0.0.1"',
    startTime: '2026-12-18T13:20:17.116888730Z',
    startedAtMs: 1797600017116,
    isDaemon: true,
    logUri: `file:///root/.gemini/antigravity/brain/${id}/.system_generated/tasks/task-49.log`,
  };

  const turnSteps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '拉起中继并连接投影仪'}]}},
    {
      type: 'CORTEX_STEP_TYPE_GENERIC',
      status: 'CORTEX_STEP_STATUS_RUNNING',
      metadata: {toolCall: {name: 'run_command'}},
      taskDetails: {
        id: `${id}/task-49`,
        title: '启动15555到坚果投影仪5555的socat+SSH中继',
        description: rawDaemonTask.description,
        isDaemon: true,
        movedToBackgroundAt: '2026-12-18T13:20:18.930754888Z',
      },
      generic: {
        args: {
          CommandLine: rawDaemonTask.description,
          IsDaemon: 'true',
          toolSummary: '启动15555到坚果投影仪5555的socat+SSH中继',
        },
        result: {
          stepRenderInfo: {
            titlePrefix: 'Running',
            icon: 'terminal',
            titleParts: [{text: '启动15555到坚果投影仪5555的socat+SSH中继'}],
            contentBlocks: [{terminal: {command: rawDaemonTask.description}}],
          },
        },
      },
    },
    {
      type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE',
      status: 'CORTEX_STEP_STATUS_DONE',
      plannerResponse: {response: '已启动 15555 端口中继并常驻后台。'},
    },
  ];

  const makeRow = () => {
    const base = {
      ...session(id),
      status: executorRunning ? 'active' : 'idle',
      nativeStatus: executorRunning ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
      lastUserInputStepIndex: 48,
      stepCount: 48 + turnSteps.length,
      hasBackgroundTask: false,
      backgroundTaskStepIndices: [],
      daemonTaskStepIndices: [49],
    };
    return {
      ...base,
      runningTasks: classifyRunningTasksForRow(base, [rawDaemonTask], {sessionActive: executorRunning}),
    };
  };

  const {runtime, events} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({sessions: [makeRow()]}),
    readNativeSteps: async (_, offset) => {
      const idx = Math.max(0, offset - 48);
      return {row: makeRow(), steps: turnSteps.slice(idx), stepOffset: 48 + idx};
    },
  });

  // First sync while turn is actively running.
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active[0].status.type, 'active');

  // Turn completes and executor becomes IDLE while daemon step 49 remains RUNNING + movedToBackgroundAt.
  executorRunning = false;
  await runtime.refreshThreadCatalog({force: true});

  const settled = runtime.listThreadCatalog().active[0];
  assert.equal(settled.status.type, 'idle', 'standing daemon step must not keep an idle session active');
  assert.deepEqual(
    settled.backgroundTasks.map(task => ({taskId: task.taskId, mode: task.mode, isDaemon: task.isDaemon})),
    [{taskId: `${id}/task-49`, mode: 'background', isDaemon: true}],
  );

  // Timeline item for the detached daemon step must not remain stuck in inProgress.
  const toolEvents = events.filter(
    e => e.method === 'item/completed' && e.params?.item?.id?.endsWith(':step:49:tool'),
  );
  assert.ok(toolEvents.length >= 1, 'detached daemon step should emit completed tool item');
  assert.equal(toolEvents.at(-1).params.item.status, 'completed');
});

test('AGY implicit standing daemon command without isDaemon flag also settles cleanly on IDLE', async t => {
  const id = 'implicit-daemon-conv';
  let executorRunning = true;

  const turnSteps = [
    {type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE', userInput: {items: [{text: '启动临时下载服务'}]}},
    {
      type: 'CORTEX_STEP_TYPE_GENERIC',
      status: 'CORTEX_STEP_STATUS_RUNNING',
      metadata: {toolCall: {name: 'run_command'}},
      taskDetails: {
        id: `${id}/task-11`,
        title: '启动静态下载服务',
        description: 'python3 -m http.server 10021 --bind 0.0.0.0',
        movedToBackgroundAt: '2026-12-18T13:21:00.000Z',
      },
      generic: {
        args: {
          CommandLine: 'python3 -m http.server 10021 --bind 0.0.0.0',
        },
      },
    },
    {
      type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE',
      status: 'CORTEX_STEP_STATUS_DONE',
      plannerResponse: {response: '下载服务已经在 10021 端口运行。'},
    },
  ];

  const makeRow = () => ({
    ...session(id),
    status: executorRunning ? 'active' : 'idle',
    nativeStatus: executorRunning ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE',
    lastUserInputStepIndex: 10,
    stepCount: 10 + turnSteps.length,
    hasBackgroundTask: false,
    backgroundTaskStepIndices: [],
    daemonTaskStepIndices: [],
    runningTasks: [{
      taskId: `${id}/task-11`,
      stepIndex: 11,
      toolName: 'run_command',
      toolSummary: '启动静态下载服务',
      description: 'python3 -m http.server 10021 --bind 0.0.0.0',
      isDaemon: true,
      mode: 'background',
      hasLog: true,
    }],
  });

  const {runtime} = setup(t, {
    enableCliSource: false,
    pollIntervalMs: 0,
    stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({sessions: [makeRow()]}),
    readNativeSteps: async (_, offset) => {
      const idx = Math.max(0, offset - 10);
      return {row: makeRow(), steps: turnSteps.slice(idx), stepOffset: 10 + idx};
    },
  });

  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active[0].status.type, 'active');

  executorRunning = false;
  await runtime.refreshThreadCatalog({force: true});
  assert.equal(runtime.listThreadCatalog().active[0].status.type, 'idle');
});

test('explicit outside-of-project native chats survive restart without ever inheriting the workspace', async t => {
  const {normalizeNativeCatalog} = require('../src/antigravity-native-catalog');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-projectless-'));
  const id = 'antigravity:desktop:linked';
  const data = {summary:'Linked chat', lastModifiedTime:'2026-12-19T11:00:00Z',
    trajectoryMetadata:{projectId:'outside-of-project'}, status:'CASCADE_RUN_STATUS_IDLE', stepCount:0};
  const rows = normalizeNativeCatalog({trajectorySummaries:{
    linked:data, other:{...data, workspaces:[{workspaceFolderAbsoluteUri:'file:///workspace'}]},
  }}).sessions;
  assert.equal(rows[0].cwd, null);
  assert.equal(rows[0].projectless, true);
  assert.equal(rows[1].cwd, '/workspace');
  for (const bad of [{...data,trajectoryMetadata:{}}, {...data,workspaces:[{}]}, {...data,workspaces:[{workspaceFolderAbsoluteUri:'https://invalid/'}]}]) {
    assert.throws(() => normalizeNativeCatalog({trajectorySummaries:{bad}}), {code:'PROTOCOL_ERROR'});
  }
  const options = {env:{},stateDir:dir,desktopDataDir:'antigravity',enableCliSource:false,
    lsManager:{on(){},async getOwners(){return [];},async shutdown(){}},pollIntervalMs:0,stepPollIntervalMs:0,
    readNativeCatalog:async()=>({sessions:rows})};
  let runtime = createAntigravityRuntime(options);
  t.after(async()=>{await runtime.shutdown();fs.rmSync(dir,{recursive:true,force:true});});
  await runtime.refreshThreadCatalog();
  assert.equal(runtime.listThreadCatalog().active.length,2);
  await runtime.shutdown();
  runtime=createAntigravityRuntime(options);
  const saved=runtime.listThreadCatalog().active.find(s=>s.id===id);
  assert.equal(saved.projectless,true);
  assert.equal(saved.cwd,undefined);
  assert.equal(saved.environments[0].cwd,undefined);
  const result=await runtime.handleRequest({method:'thread/resume',params:{threadId:id,excludeTurns:true}});
  assert.equal(result.thread.id,id);
  await assert.rejects(runtime.handleRequest({method:'thread/resume',params:{threadId:id,cwd:'/workspace'}}),{code:'CWD_MISMATCH'});
});

test('AGY queues uploaded originals above the preview and history limits, verifying them again on dispatch', async t => {
  const {inlineUploadedTurnImages} = require('../src/workspace-handler');
  const id = 'antigravity:desktop:same-id';
  let status = 'active';
  const sent = [];
  const {runtime, dir, options, read, errors, events} = setup(t, {
    enableCliSource: false, pollIntervalMs: 0, stepPollIntervalMs: 0,
    readNativeCatalog: async () => ({sessions: [{...session('same-id'), status}]}),
    readNativeSteps: async (_, offset) => ({
      stepOffset: offset, row: {status}, steps: sent.length && offset === 0 ? [{
        type: 'CORTEX_STEP_TYPE_USER_INPUT', status: 'CORTEX_STEP_STATUS_DONE',
        userInput: {clientMessageId: 'photos', items: []},
      }] : [],
    }),
    sendNativeMessage: async (_, blocks, opts) => {
      assert.equal(opts.clientMessageId, 'photos');
      sent.push(blocks.map(b => [b.description, Buffer.byteLength(b.data, 'base64'), b.mimeType]));
      status = 'active';
      return {submitted: true};
    },
  });
  const prev = process.env.CODEX_HOME;
  process.env.CODEX_HOME = dir;
  t.after(() => { if (prev == null) delete process.env.CODEX_HOME; else process.env.CODEX_HOME = prev; });
  await runtime.refreshThreadCatalog();
  const folder = path.join(dir, 'remodex_uploads', require('node:crypto').randomUUID());
  fs.mkdirSync(folder, {recursive: true});
  const input = [9, 4].map(mib => {
    const file = path.join(folder, mib + '.jpg');
    const data = Buffer.alloc(mib * 1024 * 1024, mib);
    data.set([0xff, 0xd8, 0xff]);
    fs.writeFileSync(file, data);
    return {type: 'localImage', path: file};
  });
  const request = {method: 'remodex/queue/add', params: {threadId: id, input, clientUserMessageId: 'photos'}};
  const {queuedSubmissionId} = await runtime.handleRequest({
    ...await inlineUploadedTurnImages(request, undefined, {includeDescription: true}), _originalInput: input,
  });
  const queue = async () => (await read(id, 'thread/queue/list')).data;
  const finish = async () => {
    status = "active";
    await runtime.refreshThreadCatalog({force: true});
    status = 'idle';
    await runtime.refreshThreadCatalog({force: true});
    await new Promise(resolve => setImmediate(resolve));
    return queue();
  };
  const pending = [{id: queuedSubmissionId, input}];
  assert.deepEqual(await queue(), pending);
  const files = fs.readdirSync(options.stateDir, {recursive: true}).filter(n => n.endsWith('.json'));
  assert.ok(files.some(n => fs.readFileSync(path.join(options.stateDir,n),'utf8').includes(queuedSubmissionId)));
  assert.ok(files.every(n => fs.statSync(path.join(options.stateDir,n)).size < 1024 * 1024));
  const file = input[1].path;
  fs.renameSync(file, file + '.original');
  assert.deepEqual(await finish(), pending);
  const failure = errors.at(-1);
  assert.equal(failure.stage, 'queue/image');
  assert.equal(failure.cause.code, 'ENOENT');
  assert.equal(failure.data.attachmentStage, 'uploaded_image_input');
  assert.equal(failure.data.notSubmitted, true);
  fs.writeFileSync(file, Buffer.from([0xff,0xd8,0xff,0xff]));
  assert.deepEqual(await finish(), pending);
  assert.equal(errors.at(-1).code, 'uploaded_image_changed');
  assert.equal(sent.length, 0);
  fs.renameSync(file + '.original', file);
  assert.deepEqual(await finish(), []);
  assert.deepEqual(sent, [[[ '9.jpg', 9 * 1024 * 1024, 'image/jpeg' ], [ '4.jpg', 4 * 1024 * 1024, 'image/jpeg' ]]]);
  assert.ok(events.some(e => e.method === 'item/completed' && e.params.item.content?.[0]?.path === input[0].path));
});

test('only outgoing image prompts opt into the larger ACP write budget', () => {
  const {AcpStdioClient} = require('../src/acp-stdio-client');
  const client = new AcpStdioClient({maxFrameBytes: 128, maxImagePromptBytes: 2048});
  const frames = [];
  client.child = {stdin: {write: frame => frames.push(frame)}};
  const message = {method: 'session/prompt', params: {prompt: [{type: 'image', data: 'a'.repeat(512)}]}};
  client.write(message);
  assert.equal(frames.length, 1);
  assert.equal(client.maxFrameBytes, 128);
  for (const other of [{...message, method: 'session/load'},
    {method: 'session/prompt', params: {prompt: [{type: 'text', text: 'x'.repeat(512)}]}},
    {method: 'session/prompt', params: {prompt: [{type: 'image', data: 'x'.repeat(2048)}]}}]) {
    assert.throws(() => client.write(other), {code: 'FRAME_TOO_LARGE', stage: 'write'});
  }
});

test('desktop new chat cannot default to the bridge directory', async t => {
  let calls = 0;
  const {runtime} = setup(t, {enableCliSource:false, startNativeSession:async () => { calls++; }});
  await assert.rejects(runtime.handleRequest({method:'thread/start',params:{runtimeProvider:'antigravity'}}),
    e => e.code === 'INVALID_CWD' && e.data.notSubmitted && e.stage === 'thread/start');
  assert.equal(calls,0);
});
