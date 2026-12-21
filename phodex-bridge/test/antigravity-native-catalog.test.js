const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const {createNativeCatalogReader, createNativeCanceller, createNativeStepReader, createNativeInteractionResponder, createNativeSessionStarter, createNativeMessageSender, resolveDesktopPlanModel, normalizeNativeCatalog, normalizeWaitingSteps, buildCascadeUserInteraction, readOwner, cancelOwnerCascade, extractActiveBackgroundConversationIds, filterAwaitedBackgroundTasksForRow} = require('../src/antigravity-native-catalog');
const {diagnostic} = require('../src/ai-session-rpc');
const row = (status = 'CASCADE_RUN_STATUS_RUNNING', extra = {}) => ({summary:'Same title', status,
  lastModifiedTime:'2026-12-07T08:00:00Z', createdTime:'2026-12-01T00:00:00Z',
  lastUserInputTime:'2026-12-07T07:00:00Z', lastUserInputStepIndex: 3, annotations:{lastUserViewTime:'2026-12-07T07:30:00Z'},
  workspaces:[{workspaceFolderAbsoluteUri:'file:///projects/a%20b'}], ...extra});
test('owner catalog uses explicit execution state and real visits, omits internal trajectories', () => {
  const r = normalizeNativeCatalog({trajectorySummaries:{
    a:row('CASCADE_RUN_STATUS_RUNNING'),
    b:row('CASCADE_RUN_STATUS_CANCELING'),
    c:row('CASCADE_RUN_STATUS_BUSY'),
    d:row('CASCADE_RUN_STATUS_IDLE'),
    e:row('future-state'),
    internal:{},
  }}).sessions;
  assert.deepEqual(r.map(s=>s.status),['active','active','active','idle','notLoaded']);
  assert.equal(r[0].recencyAt,Date.parse('2026-12-07T07:30:00Z'));
  assert.equal(r[0].cwd,'/projects/a b');
  assert.equal(r[0].lastUserInputStepIndex, 3);
  assert.throws(()=>normalizeNativeCatalog({}),{code:'PROTOCOL_ERROR',stage:'antigravity/native-catalog'});
  assert.throws(()=>normalizeNativeCatalog({trajectorySummaries:{a:{...row(),workspaces:[]}}}), e=>e.code==='PROTOCOL_ERROR' && !!e.cause && e.data.sessionId==='a');
});
test('owner discovery skips exited owners but preserves corrupt metadata diagnostics without credentials', async t => {
  const daemonDir = fs.mkdtempSync(path.join(os.tmpdir(),'agy-owner-'));t.after(()=>fs.rmSync(daemonDir,{recursive:true,force:true}));
  const file = path.join(daemonDir,'ls_fixture.json');
  const read = createNativeCatalogReader({daemonDir,isAlive:()=>{throw Object.assign(new Error('exited'),{code:'ESRCH'});}});
  fs.writeFileSync(file,JSON.stringify({pid:99999,httpPort:1234,csrfToken:'private-fixture-secret'}));
  assert.equal(await read(),null);
  fs.writeFileSync(file,'{"csrfToken":"private-fixture-secret", broken}');
  await assert.rejects(read(), e=> {
    assert.equal(e.code,'NATIVE_DISCOVERY_FAILED');assert.equal(e.cause.name,'SyntaxError');
    assert.ok(e.cause.stack);assert.match(e.cause.message,/redacted/);
    assert.equal(JSON.stringify(diagnostic(e)).includes('private-fixture-secret'),false);return true;
  });
});
test('loopback read authenticates, preserves HTTP/protocol/timeout causes, and bounds bodies', async t => {
  let mode='ok';
  const server=http.createServer((req,res)=>{
    assert.equal(req.headers['x-codeium-csrf-token'],'fixture-token');
    assert.equal(req.url,'/exa.language_server_pb.LanguageServerService/GetAllCascadeTrajectories');
    if(mode==='timeout') return;
    if(mode==='denied'){res.writeHead(403);res.end('denied '.repeat(1000));return;}
    res.end(mode==='invalid'?'bad json':JSON.stringify({trajectorySummaries:{a:row()}}));
  });
  await new Promise(r=>server.listen(0,'127.0.0.1',r));t.after(()=>{server.closeAllConnections();server.close();});
  const owner={httpPort:server.address().port,csrfToken:'fixture-token'};
  assert.ok((await readOwner(owner)).trajectorySummaries.a);
  mode='denied';await assert.rejects(readOwner(owner),e=>e.code==='NATIVE_HTTP_ERROR'&&e.data.httpStatus===403&&e.data.truncated&&e.data.body.length===4096);
  mode='invalid';await assert.rejects(readOwner(owner),e=>e.code==='PROTOCOL_ERROR'&&e.cause.name==='SyntaxError');
  mode='timeout';await assert.rejects(readOwner(owner,{timeoutMs:25}),e=>e.code==='RPC_TIMEOUT'&&e.cause.data.timeoutMs===25&&e.stage==='antigravity/native-catalog');
});

test('cancelOwnerCascade sends CancelCascadeInvocation with CSRF header and preserves auth/protocol/timeout/reset errors without leaking token', async t => {
  let mode = 'ok';
  const bodies = [];
  const server = http.createServer((req, res) => {
    assert.equal(req.headers['x-codeium-csrf-token'], 'secret-cancel-token');
    assert.equal(req.headers['connect-protocol-version'], '1');
    assert.equal(req.url, '/exa.language_server_pb.LanguageServerService/CancelCascadeInvocation');
    let raw = '';
    req.on('data', chunk => { raw += chunk; });
    req.on('end', () => {
      bodies.push(JSON.parse(raw));
      if (mode === 'timeout') return;
      if (mode === 'reset') { req.socket.destroy(); return; }
      if (mode === '401') { res.writeHead(401); res.end('unauthorized'); return; }
      if (mode === '403') { res.writeHead(403); res.end('forbidden '.repeat(600)); return; }
      if (mode === '500') { res.writeHead(500); res.end('boom'); return; }
      if (mode === 'invalid') { res.end('not json'); return; }
      res.end('{}');
    });
  });
  await new Promise(r => server.listen(0, '127.0.0.1', r));
  t.after(() => { server.closeAllConnections(); server.close(); });
  const owner = {httpPort: server.address().port, csrfToken: 'secret-cancel-token'};

  assert.deepEqual(await cancelOwnerCascade(owner, 'conv-123'), {});
  assert.deepEqual(bodies[0], {cascadeId: 'conv-123'});

  mode = '401';
  await assert.rejects(cancelOwnerCascade(owner, 'conv-123'), e => {
    assert.equal(e.code, 'NATIVE_AUTH_FAILED');
    assert.equal(e.stage, 'antigravity/native-cancel/submit');
    assert.equal(e.data.httpStatus, 401);
    assert.equal(e.data.authError, true);
    assert.equal(e.data.notSubmitted, undefined);
    assert.equal(JSON.stringify(diagnostic(e)).includes('secret-cancel-token'), false);
    return true;
  });

  mode = '403';
  await assert.rejects(cancelOwnerCascade(owner, 'conv-123'), e =>
    e.code === 'NATIVE_AUTH_FAILED' && e.data.httpStatus === 403 && e.data.truncated && e.data.body.length === 4096);

  mode = '500';
  await assert.rejects(cancelOwnerCascade(owner, 'conv-123'), e =>
    e.code === 'NATIVE_HTTP_ERROR' && e.data.httpStatus === 500 && e.stage === 'antigravity/native-cancel/submit');

  mode = 'invalid';
  await assert.rejects(cancelOwnerCascade(owner, 'conv-123'), e =>
    e.code === 'PROTOCOL_ERROR' && e.cause.name === 'SyntaxError' && e.stage === 'antigravity/native-cancel/submit');

  mode = 'timeout';
  await assert.rejects(cancelOwnerCascade(owner, 'conv-123', {timeoutMs: 25}), e =>
    e.code === 'RPC_TIMEOUT' && e.cause.data.outcomeUnknown === true && e.data.notSubmitted === undefined);

  mode = 'reset';
  await assert.rejects(cancelOwnerCascade(owner, 'conv-123'), e =>
    e.stage === 'antigravity/native-cancel/submit' && !!e.cause && e.data.notSubmitted === undefined);
});

test('createNativeCanceller targets only the unique active owner, handles multi-owner ambiguity, generation guard, exit and bounded confirmation', async t => {
  const daemonDir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-cancel-'));
  t.after(() => fs.rmSync(daemonDir, {recursive: true, force: true}));
  const writeOwner = (name, pid, port) => fs.writeFileSync(path.join(daemonDir, name), JSON.stringify({pid, httpPort: port, csrfToken: 'tok-' + pid}));
  writeOwner('ls_owner1.json', 1001, 41001);
  writeOwner('ls_owner2.json', 1002, 41002);

  const alive = new Set([1001, 1002]);
  const isAlive = pid => { if (!alive.has(pid)) throw Object.assign(new Error('gone'), {code: 'ESRCH'}); };
  const canceledPorts = [];
  let state1 = row('CASCADE_RUN_STATUS_IDLE');
  let state2 = row('CASCADE_RUN_STATUS_RUNNING', {waitingSteps: [{stepIndex: 4}]});

  const canceller = createNativeCanceller({
    daemonDir, isAlive, confirmTimeoutMs: 60, confirmPollMs: 10,
    read: async owner => ({trajectorySummaries: {target: owner.httpPort === 41001 ? state1 : state2}}),
    cancel: async (owner, cascadeId) => {
      canceledPorts.push({port: owner.httpPort, cascadeId});
      state2 = row('CASCADE_RUN_STATUS_IDLE', {interrupted: true, latestExecutorTerminationReason: 'EXECUTOR_TERMINATION_REASON_USER_CANCELED'});
      return {};
    },
  });

  // 1. Only owner 2 is active (even with waitingSteps) -> cancels ONLY owner 2 and confirms stopped.
  const res = await canceller('target', {expectedExecution: {lastUserInputTime: '2026-12-07T07:00:00Z', lastUserInputStepIndex: 3}});
  assert.deepEqual(canceledPorts, [{port: 41002, cascadeId: 'target'}]);
  assert.equal(res.status, 'stopped');
  assert.equal(res.confirmed, true);
  assert.equal(res.submitted, true);

  // 2. Already idle -> no cancel RPC sent.
  const already = await canceller('target');
  assert.equal(already.status, 'alreadyIdle');
  assert.equal(already.confirmed, true);
  assert.equal(already.submitted, false);
  assert.equal(canceledPorts.length, 1);

  // 3. Ambiguous: both owners report active -> refuses with notSubmitted: true.
  state1 = row('CASCADE_RUN_STATUS_RUNNING');
  state2 = row('CASCADE_RUN_STATUS_RUNNING');
  await assert.rejects(canceller('target'), e =>
    e.code === 'AMBIGUOUS_DESKTOP_OWNER' && e.data.notSubmitted === true && e.data.activeOwnerCount === 2);
  assert.equal(canceledPorts.length, 1);

  // 4. Execution changed (newer turn started) -> refuses with EXECUTION_CHANGED, notSubmitted: true.
  state1 = row('CASCADE_RUN_STATUS_IDLE');
  state2 = row('CASCADE_RUN_STATUS_RUNNING', {lastUserInputTime: '2026-12-07T07:05:00Z', lastUserInputStepIndex: 9});
  await assert.rejects(canceller('target', {expectedExecution: {lastUserInputTime: '2026-12-07T07:00:00Z', lastUserInputStepIndex: 3}}), e =>
    e.code === 'EXECUTION_CHANGED' && e.data.notSubmitted === true);
  assert.equal(canceledPorts.length, 1);

  // 5. Unknown status -> refuses with DESKTOP_STATE_UNKNOWN, does not fake idle.
  state1 = row('future-unknown');
  state2 = row('future-unknown');
  await assert.rejects(canceller('target'), e =>
    e.code === 'DESKTOP_STATE_UNKNOWN' && e.data.notSubmitted === true);

  // 6. Accepted but stays CANCELING past confirmTimeoutMs -> confirmed: false (does not fake idle).
  state1 = row('CASCADE_RUN_STATUS_IDLE');
  state2 = row('CASCADE_RUN_STATUS_RUNNING');
  const slowCanceller = createNativeCanceller({
    daemonDir, isAlive, confirmTimeoutMs: 30, confirmPollMs: 10,
    read: async owner => ({trajectorySummaries: {target: owner.httpPort === 41001 ? state1 : state2}}),
    cancel: async () => { state2 = row('CASCADE_RUN_STATUS_CANCELING'); return {}; },
  });
  const accepted = await slowCanceller('target');
  assert.equal(accepted.status, 'accepted');
  assert.equal(accepted.confirmed, false);
  assert.equal(accepted.nativeStatus, 'CASCADE_RUN_STATUS_CANCELING');

  // 7. Owner exits during confirm -> accepted with confirmed: false and diagnostic, never faking idle.
  state2 = row('CASCADE_RUN_STATUS_RUNNING');
  const exitCanceller = createNativeCanceller({
    daemonDir, isAlive, confirmTimeoutMs: 30, confirmPollMs: 5,
    read: async owner => ({trajectorySummaries: {target: owner.httpPort === 41001 ? state1 : state2}}),
    cancel: async () => { alive.delete(1002); return {}; },
  });
  const exited = await exitCanceller('target');
  assert.equal(exited.status, 'accepted');
  assert.equal(exited.confirmed, false);
  assert.equal(exited.reason, 'owner_exited');
  assert.equal(exited.confirmDiagnostic.code, 'NATIVE_OWNER_EXITED');
});

test('desktop waiting steps normalize cleanly and createNativeInteractionResponder targets only the unique active owner', async t => {
  const daemonDir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-interact-'));
  t.after(() => fs.rmSync(daemonDir, {recursive: true, force: true}));
  fs.writeFileSync(path.join(daemonDir, 'ls_a.json'), JSON.stringify({pid: 2001, httpPort: 42001, csrfToken: 'tok-a'}));
  fs.writeFileSync(path.join(daemonDir, 'ls_b.json'), JSON.stringify({pid: 2002, httpPort: 42002, csrfToken: 'tok-b'}));
  const waitingStep = {
    stepIndex: 7,
    step: {
      type: 'CORTEX_STEP_TYPE_RUN_COMMAND',
      status: 'CORTEX_STEP_STATUS_WAITING',
      requestedInteraction: {runCommand: {}},
      runCommand: {proposedCommandLine: 'ls -la'},
    },
  };
  const normalized = normalizeWaitingSteps([
    waitingStep,
    {stepIndex: 8, step: {type: 'CORTEX_STEP_TYPE_RUN_COMMAND', status: 'CORTEX_STEP_STATUS_DONE', requestedInteraction: {runCommand: {}}}},
  ]);
  assert.equal(normalized.length, 1);
  assert.equal(normalized[0].interactionKind, 'runCommand');
  assert.equal(normalized[0].command, 'ls -la');
  assert.deepEqual(
    buildCascadeUserInteraction({trajectoryId: 'traj-1', stepIndex: 7, allow: true, waitingStep: normalized[0]}),
    {trajectoryId: 'traj-1', stepIndex: 7, runCommand: {confirm: true, proposedCommandLine: 'ls -la', submittedCommandLine: 'ls -la'}},
  );
  assert.throws(
    () => buildCascadeUserInteraction({trajectoryId: 'traj-1', stepIndex: 7, allow: true, waitingStep: {interactionKind: 'unknown'}}),
    e => e.code === 'UNSUPPORTED_INTERACTION' && e.data.notSubmitted === true,
  );

  const submitted = [];
  const responder = createNativeInteractionResponder({
    daemonDir,
    isAlive: () => {},
    read: async owner => ({
      trajectorySummaries: {
        'conv-1': owner.httpPort === 42002
          ? row('CASCADE_RUN_STATUS_RUNNING', {trajectoryId: 'traj-1', waitingSteps: [waitingStep]})
          : row('CASCADE_RUN_STATUS_IDLE'),
      },
    }),
    respond: async (owner, cascadeId, interaction) => {
      submitted.push({port: owner.httpPort, cascadeId, interaction});
      return {};
    },
  });

  const ok = await responder('conv-1', {stepIndex: 7, allow: true});
  assert.equal(ok.submitted, true);
  assert.equal(submitted.length, 1);
  assert.equal(submitted[0].port, 42002);
  assert.equal(submitted[0].interaction.runCommand.confirm, true);

  await assert.rejects(responder('conv-1', {stepIndex: 99, allow: true}), e => e.code === 'STALE_APPROVAL' && e.data.notSubmitted === true);

  const stepReader = createNativeStepReader({
    daemonDir,
    isAlive: () => {},
    read: async owner => ({
      trajectorySummaries: {
        'conv-1': owner.httpPort === 42002 ? row('CASCADE_RUN_STATUS_RUNNING') : row('CASCADE_RUN_STATUS_IDLE'),
      },
    }),
    readSteps: async (owner, cascadeId, offset) => ({
      steps: [{type: 'CORTEX_STEP_TYPE_PLANNER_RESPONSE', status: 'CORTEX_STEP_STATUS_RUNNING', plannerResponse: {response: `from-${owner.httpPort}-${cascadeId}-${offset}`}}],
    }),
  });
  const readRes = await stepReader('conv-1', 3);
  assert.equal(readRes.steps[0].plannerResponse.response, 'from-42002-conv-1-3');
});

test('native session starter and message sender use live desktop owner when running and return null for ACP fallback when closed', async t => {
  const daemonDir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-send-'));
  t.after(() => fs.rmSync(daemonDir, {recursive: true, force: true}));
  assert.equal(resolveDesktopPlanModel({
    defaultOverrideModelConfig: {modelOrAlias: {model: 'MODEL_DEFAULT'}},
    clientModelConfigs: [{label: 'Gemini 4 Neon (Medium)', modelOrAlias: {model: 'MODEL_M533'}}],
  }, 'antigravity/gemini-4-neon-medium'), 'MODEL_M533');
  assert.equal(resolveDesktopPlanModel({
    defaultOverrideModelConfig: {modelOrAlias: {model: 'MODEL_DEFAULT'}},
    clientModelConfigs: [],
  }, null), 'MODEL_DEFAULT');

  // No alive owners -> returns null so runtime falls back to ACP.
  const starterOffline = createNativeSessionStarter({daemonDir, isAlive: () => { throw Object.assign(new Error('gone'), {code: 'ESRCH'}); }});
  const senderOffline = createNativeMessageSender({daemonDir, isAlive: () => { throw Object.assign(new Error('gone'), {code: 'ESRCH'}); }});
  assert.equal(await starterOffline('/projects/demo'), null);
  assert.equal(await senderOffline('conv-1', [{type: 'text', text: 'hi'}]), null);

  // Alive owner -> starts cascade and sends message with resolved planModel.
  fs.writeFileSync(path.join(daemonDir, 'ls_live.json'), JSON.stringify({pid: 3001, httpPort: 43001, csrfToken: 'tok-live'}));
  const sentCalls = [];
  const starter = createNativeSessionStarter({
    daemonDir, isAlive: () => {},
    start: async (owner, cwd) => ({cascadeId: `new-for-${owner.httpPort}-${path.basename(cwd)}`}),
  });
  const sender = createNativeMessageSender({
    daemonDir, isAlive: () => {},
    readModels: async () => ({
      defaultOverrideModelConfig: {modelOrAlias: {model: 'MODEL_DEFAULT'}},
      clientModelConfigs: [{label: 'Gemini 4 Neon (Medium)', modelOrAlias: {model: 'MODEL_M533'}}],
    }),
    send: async (owner, cascadeId, blocks, opts) => { sentCalls.push({port: owner.httpPort, cascadeId, blocks, opts}); return {}; },
  });
  assert.deepEqual(await starter('/projects/demo'), {sessionId: 'new-for-43001-demo'});
  const sent = await sender('conv-1', [{type: 'text', text: 'hello'}], {model: 'antigravity/gemini-4-neon-medium', fullAccess: true});
  assert.deepEqual(sent, {submitted: true, planModel: 'MODEL_M533'});
  assert.equal(sentCalls.length, 1);
  assert.equal(sentCalls[0].opts.fullAccess, true);
  assert.equal(sentCalls[0].opts.responseLanguage, 'zh-CN');
});

test('normalizeNativeQuotaSummary and normalizeNativeModels decode language_server quota and model payloads cleanly', () => {
  const {normalizeNativeQuotaSummary, normalizeNativeModels} = require('../src/antigravity-native-catalog');
  const groups = normalizeNativeQuotaSummary({
    response: {
      groups: [
        {
          displayName: 'Gemini Models',
          description: 'Gemini 4',
          buckets: [
            {bucketId: 'gemini-weekly', displayName: 'Weekly Limit Remaining', window: 'weekly', remainingFraction: 0.85, resetTime: '2026-12-14T02:11:57Z'},
            {bucketId: 'gemini-5h', displayName: 'Five Hour Limit Remaining', window: '5h', remainingFraction: 1},
          ],
        },
      ],
    },
  });
  assert.equal(groups.length, 1);
  assert.equal(groups[0].name, 'Gemini Models');
  assert.equal(groups[0].buckets[0].id, 'gemini-weekly');
  assert.equal(groups[0].buckets[0].remainingFraction, 0.85);
  assert.equal(groups[0].buckets[0].resetAt, '2026-12-14T02:11:57.000Z');
  assert.equal(groups[0].buckets[1].resetAt, null);
  assert.throws(() => normalizeNativeQuotaSummary({response: {}}), e => e.code === 'PROTOCOL_ERROR');
  assert.throws(() => normalizeNativeQuotaSummary({response: {groups: [{displayName: 'G', buckets: [{remainingFraction: 1.5}]}]}}), e => e.code === 'PROTOCOL_ERROR');

  const models = normalizeNativeModels({
    defaultOverrideModelConfig: {modelOrAlias: {model: 'MODEL_M532'}},
    clientModelSorts: [{name: 'Recommended', groups: [{modelLabels: ['Gemini 4 Neon (High)', 'Claude Opus 5.5 (Low)']}]}],
    clientModelConfigs: [
      {label: 'Claude Opus 5.5 (Low)', modelId: 'claude-opus-5-5-low', modelOrAlias: {model: 'MODEL_M400'}},
      {label: 'Gemini 4 Neon (High)', modelId: 'gemini-4-neon-high', modelOrAlias: {model: 'MODEL_M532'}, tagDescription: 'Deep reasoning'},
    ],
  });
  assert.equal(models.enabled, true);
  assert.deepEqual(models.data.map(m => m.id), ['antigravity/gemini-4-neon-high', 'antigravity/claude-opus-5-5-low']);
  assert.equal(models.data[0].isDefault, true);
  assert.equal(models.data[1].isDefault, false);
});

test('sendOwnerMessage encodes image blocks in SendUserCascadeMessage media field (inlineData + mimeType + description)', async t => {
  const {sendOwnerMessage} = require('../src/antigravity-native-catalog');
  let receivedBody = null;
  let receivedPath = null;
  const server = http.createServer((req, res) => {
    receivedPath = req.url;
    const chunks = [];
    req.on('data', c => chunks.push(c));
    req.on('end', () => {
      receivedBody = JSON.parse(Buffer.concat(chunks).toString('utf8'));
      res.writeHead(200, {'Content-Type': 'application/json'});
      res.end('{}');
    });
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const {port} = server.address();

  await sendOwnerMessage(
    {pid: process.pid, httpPort: port, csrfToken: 'tok-media'},
    'cascade-media-1',
    [
      {type: 'image', mimeType: 'image/png', data: 'iVBORw0KGgo=', description: 'screenshot.png'},
      {type: 'text', text: '看看这张截图'},
    ],
    {planModel: 'MODEL_M533', responseLanguage: 'zh-CN'},
  );

  assert.equal(receivedPath, '/exa.language_server_pb.LanguageServerService/SendUserCascadeMessage');
  assert.equal(receivedBody.cascadeId, 'cascade-media-1');
  assert.deepEqual(receivedBody.items, [{text: '看看这张截图'}]);
  assert.equal(receivedBody.images, undefined);
  assert.deepEqual(receivedBody.media, [
    {mimeType: 'image/png', inlineData: 'iVBORw0KGgo=', description: 'screenshot.png'},
  ]);
});

test('ListBackgroundTasks promotes non-daemon background tasks to active, ignores daemon servers, and degrades safely on RPC error', async t => {
  const daemonDir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-bg-'));
  t.after(() => fs.rmSync(daemonDir, {recursive: true, force: true}));
  fs.writeFileSync(path.join(daemonDir, 'ls_bg.json'), JSON.stringify({pid: process.pid, httpPort: 44001, csrfToken: 'tok-bg'}));

  const bgIds = extractActiveBackgroundConversationIds({
    tasks: [
      {conversationId: 'conv-worker', task: {taskId: 't1', toolName: 'run_command'}},
      {conversationId: 'conv-explicit-false', task: {taskId: 't2', isDaemon: false}},
      {conversationId: 'conv-daemon', task: {taskId: 't3', isDaemon: true}},
      {conversationId: 'conv-done', status: 'DONE', task: {taskId: 't4', isDaemon: false}},
    ],
  });
  assert.deepEqual([...bgIds].sort(), ['conv-explicit-false', 'conv-worker']);

  let bgMode = 'mixed';
  const catalogReader = createNativeCatalogReader({
    daemonDir,
    isAlive: () => {},
    read: async () => ({
      trajectorySummaries: {
        'conv-worker': row('CASCADE_RUN_STATUS_IDLE'),
        'conv-daemon': row('CASCADE_RUN_STATUS_IDLE'),
      },
    }),
    readBackgroundTasks: async () => {
      if (bgMode === 'error') throw new Error('ListBackgroundTasks unimplemented');
      return {
        tasks: [
          {conversationId: 'conv-worker', task: {taskId: 't1', toolName: 'run_command'}},
          {conversationId: 'conv-daemon', task: {taskId: 't2', isDaemon: true}},
        ],
      };
    },
  });

  const catalog = await catalogReader();
  const workerRow = catalog.sessions.find(s => s.sessionId === 'conv-worker');
  const daemonRow = catalog.sessions.find(s => s.sessionId === 'conv-daemon');
  assert.equal(workerRow.status, 'active');
  assert.equal(workerRow.hasBackgroundTask, true);
  assert.equal(daemonRow.status, 'idle');
  assert.equal(daemonRow.hasBackgroundTask, false);

  const stepReader = createNativeStepReader({
    daemonDir,
    isAlive: () => {},
    read: async () => ({trajectorySummaries: {'conv-worker': row('CASCADE_RUN_STATUS_IDLE')}}),
    readBackgroundTasks: async () => ({tasks: [{conversationId: 'conv-worker', task: {isDaemon: false}}]}),
    readSteps: async () => ({steps: []}),
  });
  const stepRes = await stepReader('conv-worker', 0);
  assert.equal(stepRes.row.status, 'active');
  assert.equal(stepRes.row.hasBackgroundTask, true);

  bgMode = 'error';
  const degraded = await catalogReader();
  assert.equal(degraded.sessions.find(s => s.sessionId === 'conv-worker').status, 'idle');
  assert.equal(degraded.sessions.find(s => s.sessionId === 'conv-worker').hasBackgroundTask, false);
});

test('ListBackgroundTasks ignores orphaned bypassed or previous-turn tasks while keeping active trailing tasks', async t => {
  const daemonDir = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-bg-filter-'));
  t.after(() => fs.rmSync(daemonDir, {recursive: true, force: true}));
  fs.writeFileSync(path.join(daemonDir, 'ls_123.json'), JSON.stringify({pid: process.pid, httpPort: 44002, csrfToken: 't'}));

  const bypassedRow = row('CASCADE_RUN_STATUS_IDLE', {lastUserInputStepIndex: 2082, stepCount: 2142});
  const prevTurnRow = row('CASCADE_RUN_STATUS_IDLE', {lastUserInputStepIndex: 20, stepCount: 25});
  const trailingRow = row('CASCADE_RUN_STATUS_IDLE', {lastUserInputStepIndex: 2100, stepCount: 2135});

  assert.deepEqual(
    filterAwaitedBackgroundTasksForRow(bypassedRow, [{taskId: 't-bypassed', stepIndex: 2087}]),
    [],
  );
  assert.deepEqual(
    filterAwaitedBackgroundTasksForRow(prevTurnRow, [{taskId: 't-prev', stepIndex: 10}]),
    [],
  );
  assert.deepEqual(
    filterAwaitedBackgroundTasksForRow(trailingRow, [{taskId: 't-tail', stepIndex: 2133}]),
    [{taskId: 't-tail', stepIndex: 2133}],
  );

  const catalogReader = createNativeCatalogReader({
    daemonDir,
    isAlive: () => {},
    read: async () => ({
      trajectorySummaries: {
        'conv-bypassed': bypassedRow,
        'conv-prev-turn': prevTurnRow,
        'conv-trailing-active': trailingRow,
      },
    }),
    readBackgroundTasks: async () => ({
      tasks: [
        {conversationId: 'conv-bypassed', task: {taskId: 't-bypassed', stepIndex: 2087, isDaemon: false}},
        {conversationId: 'conv-prev-turn', task: {taskId: 't-prev', stepIndex: 10, isDaemon: false}},
        {conversationId: 'conv-trailing-active', task: {taskId: 't-tail', stepIndex: 2133, isDaemon: false}},
      ],
    }),
  });

  const catalog = await catalogReader();
  const bypassed = catalog.sessions.find(s => s.sessionId === 'conv-bypassed');
  const prevTurn = catalog.sessions.find(s => s.sessionId === 'conv-prev-turn');
  const trailing = catalog.sessions.find(s => s.sessionId === 'conv-trailing-active');
  assert.equal(bypassed.status, 'idle');
  assert.equal(bypassed.hasBackgroundTask, false);
  assert.equal(prevTurn.status, 'idle');
  assert.equal(prevTurn.hasBackgroundTask, false);
  assert.equal(trailing.status, 'active');
  assert.equal(trailing.hasBackgroundTask, true);
  assert.deepEqual(trailing.backgroundTaskStepIndices, [2133]);
});

test('sendOwnerMessage and createNativeMessageSender serialize deliveryStrategy and clientMessageId only when supplied', async t => {
  const {sendOwnerMessage, createNativeMessageSender} = require('../src/antigravity-native-catalog');
  const bodies = [];
  const server = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', c => chunks.push(c));
    req.on('end', () => {
      bodies.push(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      res.writeHead(200, {'Content-Type': 'application/json'});
      res.end('{}');
    });
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const {port} = server.address();

  const owner = {pid: process.pid, httpPort: port, csrfToken: 'tok-steer'};
  await sendOwnerMessage(owner, 'cascade-steer-1', [{type: 'text', text: '普通发送'}]);
  assert.equal('deliveryStrategy' in bodies[0], false);
  assert.equal('clientMessageId' in bodies[0], false);

  await sendOwnerMessage(owner, 'cascade-steer-1', [{type: 'text', text: '立即插话'}], {
    planModel: 'MODEL_M533',
    deliveryStrategy: 'MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION',
    clientMessageId: 'cid-steer-direct',
  });
  assert.equal(bodies[1].deliveryStrategy, 'MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION');
  assert.equal(bodies[1].clientMessageId, 'cid-steer-direct');

  const idleOwner = {pid: process.pid, httpPort: 44111, csrfToken: 'idle'};
  const activeOwner = {pid: process.pid, httpPort: port, csrfToken: 'tok-active'};
  const sender = createNativeMessageSender({
    getOwners: async () => [idleOwner, activeOwner],
    read: async o => ({
      trajectorySummaries: {
        'cascade-steer-1': row(o === activeOwner ? 'CASCADE_RUN_STATUS_RUNNING' : 'CASCADE_RUN_STATUS_IDLE'),
      },
    }),
    readModels: async () => ({
      clientModelConfigs: [{label: 'Gemini 4', modelOrAlias: {model: 'MODEL_M533'}, isRecommended: true}],
    }),
    send: async (o, cid, blocks, opts) => sendOwnerMessage(o, cid, blocks, opts),
  });

  await sender('cascade-steer-1', [{type: 'text', text: '通过活跃 owner 插话'}], {
    deliveryStrategy: 'MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION',
    clientMessageId: 'cid-steer-sender',
  });
  assert.equal(bodies[2].deliveryStrategy, 'MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION');
  assert.equal(bodies[2].clientMessageId, 'cid-steer-sender');
});

test('extractAllRunningTasksByConversation and classifyRunningTasksForRow distinguish foreground vs background/daemon tasks and redact logUri', () => {
  const {
    extractAllRunningTasksByConversation,
    classifyRunningTasksForRow,
  } = require('../src/antigravity-native-catalog');

  const payload = {
    tasks: [
      {
        conversationId: 'conv-mixed',
        task: {
          taskId: 'conv-mixed/task-102',
          toolName: 'run_command',
          toolSummary: 'Run Gradle release build',
          description: './gradlew :app:assembleRelease',
          startTime: '2026-12-14T01:00:00Z',
          stepIndex: 102,
          logUri: 'file:///root/.gemini/antigravity/brain/conv-mixed/.system_generated/tasks/task-102.log',
          isDaemon: false,
        },
      },
      {
        conversationId: 'conv-mixed',
        task: {
          taskId: 'conv-mixed/task-50',
          toolName: 'run_command',
          toolSummary: '启动只读APK公网下载服务10021',
          description: 'python3 -m http.server 10021 --bind 0.0.0.0',
          startTime: '2026-12-13T06:52:17Z',
          stepIndex: 50,
          logUri: 'file:///root/.gemini/antigravity/brain/conv-mixed/.system_generated/tasks/task-50.log',
          isDaemon: true,
        },
      },
      {
        conversationId: 'conv-mixed',
        task: {
          taskId: 'conv-mixed/task-10',
          toolName: 'run_command',
          toolSummary: 'Legacy background probe',
          description: 'sleep 300',
          startTime: '2026-12-13T05:00:00Z',
          stepIndex: 10,
          isDaemon: false,
        },
      },
      {
        conversationId: 'conv-finished',
        status: 'DONE',
        task: {taskId: 'conv-finished/task-9', stepIndex: 9, isDaemon: false},
      },
    ],
  };

  const map = extractAllRunningTasksByConversation(payload);
  assert.equal(map.has('conv-finished'), false);
  const rawList = map.get('conv-mixed');
  assert.equal(rawList.length, 3);

  const activeRow = row('CASCADE_RUN_STATUS_RUNNING', {lastUserInputStepIndex: 95, stepCount: 105});
  const classifiedActive = classifyRunningTasksForRow(activeRow, rawList, {sessionActive: true});
  assert.equal(classifiedActive.length, 3);
  assert.equal(classifiedActive[0].taskId, 'conv-mixed/task-102');
  assert.equal(classifiedActive[0].mode, 'foreground');
  assert.equal(classifiedActive[0].isDaemon, false);
  assert.equal(classifiedActive[0].hasLog, true);
  assert.equal('logUri' in classifiedActive[0], false);

  const prevBg = classifiedActive.find(t => t.taskId === 'conv-mixed/task-10');
  const daemonBg = classifiedActive.find(t => t.taskId === 'conv-mixed/task-50');
  assert.equal(prevBg.mode, 'background');
  assert.equal(prevBg.isDaemon, false);
  assert.equal(prevBg.hasLog, false);
  assert.equal(daemonBg.mode, 'background');
  assert.equal(daemonBg.isDaemon, true);
  assert.equal(daemonBg.toolSummary, '启动只读APK公网下载服务10021');
  assert.equal('logUri' in daemonBg, false);

  const idleRow = row('CASCADE_RUN_STATUS_IDLE', {lastUserInputStepIndex: 95, stepCount: 105});
  const classifiedIdle = classifyRunningTasksForRow(idleRow, rawList, {sessionActive: false});
  assert.ok(classifiedIdle.every(t => t.mode === 'background'));
});

test('createNativeBackgroundTaskController reads bounded task logs safely and stops individual step via CancelCascadeSteps', async t => {
  const {createNativeBackgroundTaskController} = require('../src/antigravity-native-catalog');
  const tmpHome = fs.mkdtempSync(path.join(os.tmpdir(), 'agy-bg-ctrl-'));
  t.after(() => fs.rmSync(tmpHome, {recursive: true, force: true}));

  const safeLogDir = path.join(tmpHome, '.gemini', 'antigravity', 'brain', 'c1', '.system_generated', 'tasks');
  fs.mkdirSync(safeLogDir, {recursive: true});
  const safeLogPath = path.join(safeLogDir, 'task-9764.log');
  fs.writeFileSync(safeLogPath, 'line-1\nline-2\nserver listening on 10021\n');

  const outsideSecret = path.join(tmpHome, 'secret.txt');
  fs.writeFileSync(outsideSecret, 'TOP_SECRET');

  let rpcRequests = [];
  let tasksActive = true;
  const server = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', c => chunks.push(c));
    req.on('end', () => {
      rpcRequests.push({path: req.url, body: JSON.parse(Buffer.concat(chunks).toString('utf8'))});
      if (req.url === '/exa.language_server_pb.LanguageServerService/CancelCascadeSteps') {
        tasksActive = false;
      }
      res.writeHead(200, {'Content-Type': 'application/json'});
      res.end('{}');
    });
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const {port} = server.address();

  const owner = {pid: process.pid, httpPort: port, csrfToken: 'tok-bg-ctrl'};
  const ctrl = createNativeBackgroundTaskController({
    home: tmpHome,
    maxLogBytes: 24,
    getOwners: async () => [owner],
    read: async () => ({
      trajectorySummaries: {
        c1: row('CASCADE_RUN_STATUS_IDLE', {lastUserInputStepIndex: 9700, stepCount: 9770}),
      },
    }),
    readBackgroundTasks: async () => ({
      tasks: tasksActive ? [
        {
          conversationId: 'c1',
          task: {
            taskId: 'c1/task-9764',
            stepIndex: 9764,
            toolName: 'run_command',
            toolSummary: '启动下载服务10021',
            isDaemon: true,
            logUri: `file://${safeLogPath}`,
          },
        },
        {
          conversationId: 'c1',
          task: {
            taskId: 'c1/task-bad-log',
            stepIndex: 9765,
            isDaemon: true,
            logUri: `file://${outsideSecret}`,
          },
        },
      ] : [],
    }),
  });

  const readRes = await ctrl.readTasks('c1', {logTaskId: 'c1/task-9764'});
  assert.equal(readRes.tasks.length, 2);
  assert.equal(readRes.tasks[0].mode, 'background');
  assert.equal(readRes.taskLog.taskId, 'c1/task-9764');
  assert.equal(readRes.taskLog.truncated, true);
  assert.ok(readRes.taskLog.content.includes('10021'));

  await assert.rejects(
    ctrl.readTasks('c1', {logTaskId: 'c1/task-bad-log'}),
    e => e.code === 'INVALID_INPUT',
  );

  const stopRes = await ctrl.stopTask('c1', {taskId: 'c1/task-9764', stepIndex: 9764});
  assert.equal(stopRes.stopped, true);
  assert.equal(stopRes.stepIndex, 9764);
  assert.deepEqual(stopRes.tasks, []);
  assert.equal(rpcRequests[0].path, '/exa.language_server_pb.LanguageServerService/CancelCascadeSteps');
  assert.deepEqual(rpcRequests[0].body, {cascadeId: 'c1', stepIndices: [9764]});
});

test('isStandingDaemonCommand and normalizeNativeCatalog identify explicit and implicit daemon servers without matching finite commands', () => {
  const {
    isStandingDaemonCommand,
    extractActiveBackgroundTasksByConversation,
    extractAllRunningTasksByConversation,
    normalizeNativeCatalog,
  } = require('../src/antigravity-native-catalog');

  // Standing daemons (even when IsDaemon was omitted)
  assert.equal(isStandingDaemonCommand('socat TCP-LISTEN:15555,bind=127.0.0.1,reuseaddr,fork "EXEC:ssh -p 18022 127.0.0.1 nc"', 'run_command'), true);
  assert.equal(isStandingDaemonCommand('nohup python3 -m http.server 10021 --bind 0.0.0.0', 'run_command'), true);
  assert.equal(isStandingDaemonCommand('ssh -N -L 8080:127.0.0.1:8080 user@host', 'run_command'), true);
  assert.equal(isStandingDaemonCommand('tail -f /var/log/syslog', 'run_command'), true);
  assert.equal(isStandingDaemonCommand('npm run dev', 'run_command'), true);
  assert.equal(isStandingDaemonCommand('/opt/android-sdk/platform-tools/adb logcat', 'run_command'), true);

  // Finite build/test/inspection commands must NEVER be treated as standing daemons
  assert.equal(isStandingDaemonCommand('make android-release', 'run_command'), false);
  assert.equal(isStandingDaemonCommand('./gradlew testReleaseUnitTest', 'run_command'), false);
  assert.equal(isStandingDaemonCommand('timeout 10 tail -f /var/log/syslog', 'run_command'), false);
  assert.equal(isStandingDaemonCommand('ps aux | grep socat', 'run_command'), false);
  assert.equal(isStandingDaemonCommand('adb logcat -d -t 50', 'run_command'), false);
  assert.equal(isStandingDaemonCommand('socat TCP-LISTEN:15555', 'schedule'), false);

  const payload = {
    tasks: [
      {
        conversationId: 'c-daemon',
        task: {
          taskId: 'c-daemon/task-49',
          stepIndex: 49,
          toolName: 'run_command',
          toolSummary: '启动15555到坚果投影仪5555的socat+SSH中继',
          description: 'socat TCP-LISTEN:15555,bind=127.0.0.1,reuseaddr,fork "EXEC:ssh -p 18022 127.0.0.1"',
          // Deliberately omit isDaemon to verify command-level fallback
        },
      },
      {
        conversationId: 'c-daemon',
        task: {
          taskId: 'c-daemon/task-50',
          stepIndex: 50,
          toolName: 'run_command',
          toolSummary: '字符串形式 isDaemon',
          description: './custom-proxy',
          isDaemon: 'true',
        },
      },
    ],
  };
  const activeBg = extractActiveBackgroundTasksByConversation(payload);
  const allBg = extractAllRunningTasksByConversation(payload);
  assert.equal(activeBg.has('c-daemon'), false);

  const {sessions} = normalizeNativeCatalog({
    trajectorySummaries: {
      'c-daemon': row('CASCADE_RUN_STATUS_IDLE', {lastUserInputStepIndex: 45, stepCount: 53}),
    },
  }, {activeBackgroundTasks: activeBg, allRunningTasks: allBg});
  assert.equal(sessions.length, 1);
  assert.equal(sessions[0].status, 'idle');
  assert.equal(sessions[0].hasBackgroundTask, false);
  assert.deepEqual(sessions[0].daemonTaskStepIndices, [49, 50]);
  assert.deepEqual(
    sessions[0].runningTasks.map(t => ({stepIndex: t.stepIndex, isDaemon: t.isDaemon, mode: t.mode})),
    [
      {stepIndex: 49, isDaemon: true, mode: 'background'},
      {stepIndex: 50, isDaemon: true, mode: 'background'},
    ],
  );
});

test('background task lookup observes native timeout before a slow task query settles', async t => {
  const {createNativeBackgroundTaskController} = require('../src/antigravity-native-catalog');
  const server = http.createServer((req, res) => {
    req.resume();
    if (req.url.endsWith('/GetAllCascadeTrajectories')) return; // Real request timer fires.
    res.end('{}');
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => { server.closeAllConnections(); server.close(); });
  const owner = {httpPort: server.address().port, csrfToken: 'test-only'};
  let release;
  const slow = new Promise(resolve => { release = resolve; });
  const fallback = setTimeout(() => release({}), 500);
  t.after(() => { clearTimeout(fallback); release({}); });
  let pending = true;
  const ctrl = createNativeBackgroundTaskController({
    getOwners: async () => [owner], timeoutMs: 35,
    readBackgroundTasks: async () => { await slow; pending = false; return {}; },
  });
  await assert.rejects(ctrl.readTasks('demo'), e => {
    assert.equal(pending, true);
    assert.equal(e.code, 'RPC_TIMEOUT');
    assert.equal(e.stage, 'antigravity/native-catalog');
    assert.equal(e.cause.code, 'RPC_TIMEOUT');
    assert.equal(e.cause.data.timeoutMs, 35);
    assert.match(e.cause.stack, /Timeout/);
    return true;
  });
});

test('background lookup propagates cancellation and a failed task RPC cannot trigger a stop', async () => {
  const {createNativeBackgroundTaskController} = require('../src/antigravity-native-catalog');
  const failure = Object.assign(new Error('request failed'), {code: 'NATIVE_HTTP_ERROR', data: {httpStatus: 403}});
  const aborted = Object.assign(new Error('cancelled'), {name: 'AbortError', code: 'ABORT_ERR'});
  let cancelled = false, calls = 0;
  const ctrl = createNativeBackgroundTaskController({
    getOwners: async () => [{}, {}],
    read: async () => ({trajectorySummaries: {demo: row()}}),
    readBackgroundTasks: async () => { calls++; throw cancelled ? aborted : failure; },
    cancelSteps: () => assert.fail('must not stop after lookup failed'),
  });
  await assert.rejects(ctrl.stopTask('demo', {stepIndex: 1}), e => e === failure && e.data.httpStatus === 403);
  cancelled = true;
  calls = 0;
  await assert.rejects(ctrl.readTasks('demo'), e => e === aborted);
  assert.equal(calls, 1);
});

test('catalog isolates malformed metadata across owners, bounds diagnostics and admits recovered sessions', async () => {
  const badId = 'private-session-id';
  const invalid = {[badId]: row(undefined, {workspaces: []}), broken: null,
    old: row(undefined, {lastModifiedTime: 'unknown'}), noTitle: {}, bad1: [], bad2: 'invalid'};
  const good = {valid: row(), other: row('CASCADE_RUN_STATUS_IDLE')};
  const warnings = [];
  const read = createNativeCatalogReader({
    getOwners: async () => [invalid, good],
    read: async trajectorySummaries => ({trajectorySummaries}),
    onRowError: error => warnings.push(diagnostic(error)),
  });
  for (let i = 0; i < 2; i++) {
    assert.deepEqual((await read()).sessions.map(s => [s.sessionId, s.status]), [['valid', 'active'], ['other', 'idle']]);
  }
  assert.equal(warnings.length, 1);
  const [error] = warnings;
  assert.equal(error.code, 'PROTOCOL_ERROR');
  assert.equal(error.stage, 'antigravity/native-catalog');
  assert.equal(error.cause.code, 'ERR_INVALID_ARG_TYPE');
  assert.match(error.cause.stack, /fileURLToPath/);
  assert.equal(error.data.skipped, 5);
  assert.equal(error.data.truncated, true);
  assert.equal(error.suppressed.length, 3);
  assert.ok(!JSON.stringify(warnings).includes(badId));
  assert.throws(() => normalizeNativeCatalog({trajectorySummaries: {...good, ...invalid}}), {code: 'PROTOCOL_ERROR'});
  for (const key of Object.keys(invalid)) delete invalid[key];
  invalid[badId] = row(undefined, {workspaces: [], trajectoryMetadata: {workspaceUris: ['file:///recovered']}});
  assert.equal((await read()).sessions.find(s => s.sessionId === badId).cwd, '/recovered');
  invalid[badId] = row(undefined, {workspaces: []});
  await read();
  assert.equal(warnings.length, 2);
});

test('catalog never converts an entirely corrupt response to a successful empty list', async () => {
  for (const data of [{}, {trajectorySummaries: {broken: row(undefined, {workspaces: []})}}]) {
    const read = createNativeCatalogReader({getOwners: async () => [{}], read: async () => data});
    await assert.rejects(read(), e => e.code === 'PROTOCOL_ERROR' && e.stage === 'antigravity/native-catalog' &&
      (!data.trajectorySummaries || (e.data.skipped === 1 && e.cause.code === 'ERR_INVALID_ARG_TYPE')));
  }
});

async function projectFixture(t) {
  const cwd = path.resolve('/projects/my workspace');
  const uri = require('node:url').pathToFileURL(cwd).href;
  const state = {projects: [{id: 'target', projectResources: {resources: [{folderUri: uri}]}}],
    metadata: {workspaceUris: [uri], projectId: 'target'}, calls: [], mutations: []};
  const server = http.createServer(async (req, res) => {
    let body = '';
    for await (const chunk of req) body += chunk;
    const method = req.url.split('/').pop();
    state.calls.push({method, params: JSON.parse(body)});
    const reply = {
      ListProjects: {projectIds: state.projects.map(p => p.id)},
      ReadProjects: state.incomplete ? {failedIds: ['target']} : {projects: state.projects},
      StartCascade: {cascadeId: 'new-id'},
      GetConversationMetadata: {metadata: state.metadata},
    };
    if (method === state.reject) { res.writeHead(503); res.end('project service unavailable'); return; }
    res.end(JSON.stringify(reply[method]));
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  t.after(() => server.close());
  const owner = {httpPort: server.address().port, csrfToken: 'test'};
  const start = createNativeSessionStarter({appDataDir: 'antigravity', getOwners: async () => [owner],
    onMutation: id => state.mutations.push(id)});
  return {state, cwd, uri, start};
}

test('native desktop matches exact folder and Git project, then verifies created chat before returning', async t => {
  const {state, cwd, uri, start} = await projectFixture(t);
  for (const resource of [{folderUri: uri + '/'}, {gitFolder: {folderUri: uri}}]) {
    state.projects[0].projectResources.resources = [resource];
    state.calls.length = 0;
    assert.deepEqual(await start(cwd), {sessionId: 'new-id'});
    assert.deepEqual(state.calls.map(c => c.method), ['ListProjects','ReadProjects','StartCascade','GetConversationMetadata']);
    assert.deepEqual(state.calls[2].params, {source:'CORTEX_TRAJECTORY_SOURCE_INTERACTIVE_CASCADE',
      projectEnvConfig:{projectId:'target',defaultProjectEnvironment:{}}});
    assert.deepEqual(state.calls[3].params, {conversationId:'new-id'});
  }
  assert.deepEqual(state.mutations, ['new-id','new-id']);
});

test('native desktop retains an unregistered directory without guessing its parent project', async t => {
  const {state, cwd, uri, start} = await projectFixture(t);
  state.metadata = {workspaceUris:[uri+'/child']};
  await start(path.join(cwd,'child'));
  assert.deepEqual(state.calls[2].params.workspaceUris, [uri+'/child']);
  assert.equal(state.calls[2].params.projectEnvConfig, undefined);
});

test('ambiguous or unavailable project catalogs never fall back to an unbound chat', async t => {
  const {state, cwd, start} = await projectFixture(t);
  state.projects.push({...state.projects[0],id:'collision'});
  await assert.rejects(start(cwd),e => e.code === 'AMBIGUOUS_PROJECT' && e.data.notSubmitted);
  state.incomplete = true;
  await assert.rejects(start(cwd),e => e.code === 'INCOMPLETE_PROJECTS' && e.data.failedIds[0] === 'target' && e.data.notSubmitted);
  state.reject = 'ListProjects';
  await assert.rejects(start(cwd), e => e.code === 'NATIVE_HTTP_ERROR' && e.cause?.data?.httpStatus === 503 &&
    e.stage.endsWith('/project') && e.data.notSubmitted === true);
  assert.equal(state.calls.some(c => c.method === 'StartCascade'),false);
});

test('wrong project, wrong directory or verification failure retains the created ID and never retries creation', async t => {
  const {state, cwd, uri, start} = await projectFixture(t);
  for (const metadata of [{workspaceUris:[uri]}, {workspaceUris:[uri],projectId:'other'},
    {workspaceUris:[uri+'/other'],projectId:'target'}]) {
    state.metadata = metadata;
    await assert.rejects(start(cwd), e => e.code === 'PROJECT_MISMATCH' && e.data.created &&
      e.data.sessionId === 'new-id' && !e.data.promptSubmitted);
  }
  state.reject = 'GetConversationMetadata';
  await assert.rejects(start(cwd), e => e.code === 'NATIVE_HTTP_ERROR' && e.cause.data.httpStatus === 503 &&
    e.data.sessionId === 'new-id' && e.stage.endsWith('/verify'));
  assert.equal(state.calls.filter(c => c.method === 'StartCascade').length,4);
  assert.equal(state.mutations.length,4);
});
