// Local desktop owner discovery, read-only catalog polling, and targeted cascade cancel.
// CSRF credentials never leave loopback or enter catalog rows, logs, diagnostics, or persisted state.
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const http = require('node:http');
const zlib = require('node:zlib');
const {createHash, randomUUID} = require('node:crypto');
const {fileURLToPath, pathToFileURL} = require('node:url');
const {acpError} = require('./acp-stdio-client');
const {diagnostic} = require('./ai-session-rpc');
const STAGE = 'antigravity/native-catalog';
const CANCEL_STAGE = 'antigravity/native-cancel';
const STEPS_STAGE = 'antigravity/native-steps';
const INTERACTION_STAGE = 'antigravity/native-interaction';
const SEND_STAGE = 'antigravity/native-send';
const MAX_BYTES = 8 * 1024 * 1024;
const STEPS_MAX_BYTES = 32 * 1024 * 1024;
const GET_ALL_TRAJECTORIES_PATH = '/exa.language_server_pb.LanguageServerService/GetAllCascadeTrajectories';
const LIST_BACKGROUND_TASKS_PATH = '/exa.language_server_pb.LanguageServerService/ListBackgroundTasks';
const GET_TRAJECTORY_STEPS_PATH = '/exa.language_server_pb.LanguageServerService/GetCascadeTrajectorySteps';
const GET_MODEL_CONFIG_DATA_PATH = '/exa.language_server_pb.LanguageServerService/GetCascadeModelConfigData';
const GET_USER_STATUS_PATH = '/exa.language_server_pb.LanguageServerService/GetUserStatus';
const RETRIEVE_QUOTA_SUMMARY_PATH = '/exa.language_server_pb.LanguageServerService/RetrieveUserQuotaSummary';
const LOAD_TRAJECTORY_PATH = '/exa.language_server_pb.LanguageServerService/LoadTrajectory';
const SUBSCRIBE_SUMMARIES_PATH = '/exa.language_server_pb.LanguageServerService/JetboxSubscribeToSummaries';
const STREAM_AGENT_STATE_PATH = '/exa.language_server_pb.LanguageServerService/StreamAgentStateUpdates';
const UPDATE_ANNOTATIONS_PATH = '/exa.language_server_pb.LanguageServerService/UpdateConversationAnnotations';
const START_CASCADE_PATH = '/exa.language_server_pb.LanguageServerService/StartCascade';
const LIST_PROJECTS_PATH = '/exa.language_server_pb.LanguageServerService/ListProjects';
const READ_PROJECTS_PATH = '/exa.language_server_pb.LanguageServerService/ReadProjects';
const CONVERSATION_METADATA_PATH = '/exa.language_server_pb.LanguageServerService/GetConversationMetadata';
const SEND_MESSAGE_PATH = '/exa.language_server_pb.LanguageServerService/SendUserCascadeMessage';
const GET_MODEL_RESPONSE_PATH = '/exa.language_server_pb.LanguageServerService/GetModelResponse';
const CANCEL_INVOCATION_PATH = '/exa.language_server_pb.LanguageServerService/CancelCascadeInvocation';
const CANCEL_STEPS_PATH = '/exa.language_server_pb.LanguageServerService/CancelCascadeSteps';
const HANDLE_INTERACTION_PATH = '/exa.language_server_pb.LanguageServerService/HandleCascadeUserInteraction';
const DELETE_TRAJECTORY_PATH = '/exa.language_server_pb.LanguageServerService/DeleteCascadeTrajectory';
const FORK_CONVERSATION_PATH = '/exa.language_server_pb.LanguageServerService/ForkConversation';
const REVERT_CASCADE_STEP_PATH = '/exa.language_server_pb.LanguageServerService/RevertToCascadeStep';
const GET_REVERT_PREVIEW_PATH = '/exa.language_server_pb.LanguageServerService/GetRevertPreview';
const GET_ARTIFACT_SNAPSHOTS_PATH = '/exa.language_server_pb.LanguageServerService/GetArtifactSnapshots';
const GET_TRAJECTORY_FILE_DIFFS_PATH = '/exa.language_server_pb.LanguageServerService/GetTrajectoryFileDiffs';
const GET_TURN_DIFF_PATH = '/exa.language_server_pb.LanguageServerService/GetTurnDiff';
const GET_SLASH_COMMANDS_PATH = '/exa.language_server_pb.LanguageServerService/GetSlashCommands';
const GET_ALL_WORKFLOWS_PATH = '/exa.language_server_pb.LanguageServerService/GetAllWorkflows';
const GET_ALL_SKILLS_PATH = '/exa.language_server_pb.LanguageServerService/GetAllSkills';
const GET_ALL_RULES_PATH = '/exa.language_server_pb.LanguageServerService/GetAllRules';
const SEARCH_FILES_PATH = '/exa.language_server_pb.LanguageServerService/SearchFiles';
const BG_TASK_STAGE = 'antigravity/native-bg-task';
const DELETE_STAGE = 'antigravity/native-delete';
const FORK_STAGE = 'antigravity/native-fork';
const REVERT_STAGE = 'antigravity/native-revert';
const ARTIFACTS_STAGE = 'antigravity/native-artifacts';
const AUTOCOMPLETE_STAGE = 'antigravity/native-autocomplete';

function postOwnerRpc(owner, rpcPath, payload, {timeoutMs = 5000, stage = STAGE, sessionId, authCode, maxBytes = MAX_BYTES} = {}) {
  return new Promise((resolve, reject) => {
    const bodyText = JSON.stringify(payload || {});
    const meta = sessionId ? {sessionId} : {};
    const request = http.request({hostname: '127.0.0.1', port: owner.httpPort, method: 'POST',
      path: rpcPath,
      headers: {'Content-Type': 'application/json', 'Connect-Protocol-Version': '1', 'X-Codeium-Csrf-Token': owner.csrfToken}}, response => {
      const chunks = []; let size = 0;
      response.on('data', chunk => {
        size += chunk.length;
        if (size > maxBytes) request.destroy(acpError('RESPONSE_LIMIT', 'Native AGY response exceeds limit', stage, undefined, {...meta, maxBytes}));
        else chunks.push(chunk);
      });
      response.on('error', cause => reject(acpError('READ_FAILED', 'Cannot read native AGY response', stage, cause, meta)));
      response.on('end', () => {
        const body = Buffer.concat(chunks).toString('utf8');
        if (response.statusCode !== 200) {
          const isAuth = response.statusCode === 401 || response.statusCode === 403;
          const code = isAuth && authCode ? authCode : 'NATIVE_HTTP_ERROR';
          let detail = '';
          try {
            const parsed = JSON.parse(body);
            const msg = typeof parsed?.message === 'string' ? parsed.message.trim()
              : (typeof parsed?.error === 'string' ? parsed.error.trim() : '');
            if (msg) detail = `: ${msg.slice(0, 240)}`;
          } catch {}
          reject(acpError(code, `Native AGY RPC returned HTTP ${response.statusCode}${detail}`, stage, undefined,
            {...meta, httpStatus: response.statusCode, ...(isAuth ? {authError: true} : {}), body: body.slice(0, 4096), truncated: body.length > 4096}));
          return;
        }
        try { resolve(JSON.parse(body)); }
        catch (cause) { reject(acpError('PROTOCOL_ERROR', 'Invalid native AGY JSON response', stage, cause, meta)); }
      });
    });
    const timer = setTimeout(() => request.destroy(acpError('RPC_TIMEOUT', 'Native AGY RPC timed out', stage, undefined,
      {...meta, timeoutMs, ...(sessionId ? {outcomeUnknown: true} : {})})), timeoutMs);
    request.on('close', () => clearTimeout(timer));
    request.on('error', cause => reject(acpError(cause.code || 'NATIVE_REQUEST_FAILED', cause.message, stage, cause, meta)));
    request.end(bodyText);
  });
}

function readOwner(owner, {timeoutMs = 5000} = {}) {
  return postOwnerRpc(owner, GET_ALL_TRAJECTORIES_PATH, {}, {timeoutMs, stage: STAGE});
}

function readOwnerBackgroundTasks(owner, {timeoutMs = 5000} = {}) {
  return postOwnerRpc(owner, LIST_BACKGROUND_TASKS_PATH, {}, {
    timeoutMs, stage: `${STAGE}/bg-tasks`, authCode: 'NATIVE_AUTH_FAILED',
  });
}

const TERMINAL_BG_TASK_STATUS_RE = /(DONE|COMPLETED|FAILED|ERROR|CANCELED|CANCELLED|STOPPED|KILLED|EXITED|TERMINATED)$/i;

function isTruthyDaemonFlag(value) {
  return value === true || (typeof value === 'string' && value.trim().toLowerCase() === 'true');
}

const DAEMON_COMMAND_WRAPPER_RE = /^(?:(?:[A-Za-z_][A-Za-z0-9_]*=(?:'[^']*'|"[^"]*"|\S+)\s+)|(?:(?:env|nohup|exec|sudo|setsid)\s+(?:-[A-Za-z0-9=]+\s+)*)|(?:stdbuf\s+(?:-[iIoOeE]\S*\s+)*))+/;
const NON_DAEMON_INSPECT_CMD_RE = /^(?:timeout|gtimeout|grep|egrep|fgrep|rg|ag|echo|printf|cat|head|pkill|kill|killall|pgrep|ps|which|command|type|ls|rm|mv|cp|chmod|chown|test|\[)\b/;
const STANDING_DAEMON_COMMAND_PATTERNS = [
  /^(?:\/\S+\/)?python(?:\d+(?:\.\d+)?)?\s+(?:-\S+\s+)*-m\s+http\.server\b/,
  /^(?:\/\S+\/)?socat\b[^\n]*\bTCP[46]?-LISTEN:/i,
  /^(?:\/\S+\/)?(?:ssh|autossh)\b[^\n]*(?:\s-[a-zA-Z]*N[a-zA-Z]*\b)/,
  /^(?:\/\S+\/)?(?:frpc|frps|ngrok)\b/,
  /^(?:\/\S+\/)?cloudflared\s+tunnel\b/,
  /^(?:\/\S+\/)?tail\s+(?:-[a-zA-Z]*[fF][a-zA-Z]*\b|--follow\b)/,
  /^(?:\/\S+\/)?journalctl\b[^\n]*(?:\s-[a-zA-Z]*f[a-zA-Z]*\b|\s--follow\b)/,
  /^(?:\/\S+\/)?adb\b[^\n]*\blogcat\b(?![^\n]*(?:\s-d\b|\s--dump\b|\s-t\s))/,
  /^(?:\/\S+\/)?(?:npm|pnpm|yarn|bun)\s+(?:run\s+)?(?:dev|serve|start:dev|watch)\b/,
  /^(?:\/\S+\/)?(?:npx\s+)?(?:vite|next\s+dev|nuxt\s+dev|webpack\s+serve|webpack-dev-server|http-server|uvicorn|gunicorn)\b/,
  /^(?:\/\S+\/)?(?:npx\s+)?serve\s+-s\b/,
];

/**
 * Fallback detector for standing daemon/server/tunnel commands even when a tool call
 * omitted explicit `isDaemon: true`. Deliberately avoids matching finite build/test/deploy
 * commands or `timeout`-wrapped / grep / pkill inspections.
 */
function isStandingDaemonCommand(commandLine, toolName = '') {
  if (typeof commandLine !== 'string') return false;
  const normalizedTool = typeof toolName === 'string' ? toolName.trim().toLowerCase() : '';
  if (normalizedTool && normalizedTool !== 'run_command') return false;
  const trimmed = commandLine.trim();
  if (!trimmed) return false;
  const segments = trimmed.split(/(?:\r?\n|&&|\|\||;)/);
  for (const rawSeg of segments) {
    let seg = rawSeg.trim().replace(/^['"]|['"]$/g, '').trim();
    if (!seg || seg.startsWith('#')) continue;
    seg = seg.replace(DAEMON_COMMAND_WRAPPER_RE, '').trim();
    if (!seg || NON_DAEMON_INSPECT_CMD_RE.test(seg)) continue;
    // Strip trailing pipeline consumer only if the head itself is the daemon (e.g. `socat ... | tee log`),
    // while ignoring commands where a daemon word only appears in a later pipe stage (e.g. `ps | grep socat`).
    const headStage = seg.split('|')[0].trim().replace(DAEMON_COMMAND_WRAPPER_RE, '').trim();
    if (!headStage || NON_DAEMON_INSPECT_CMD_RE.test(headStage)) continue;
    if (STANDING_DAEMON_COMMAND_PATTERNS.some(re => re.test(headStage))) return true;
  }
  return false;
}

function isDaemonBackgroundTaskEntry(entry) {
  if (!entry || typeof entry !== 'object') return false;
  const rawTask = entry.task && typeof entry.task === 'object' ? entry.task : entry;
  if (isTruthyDaemonFlag(entry.isDaemon) || isTruthyDaemonFlag(rawTask.isDaemon)) return true;
  const toolName = typeof rawTask.toolName === 'string' ? rawTask.toolName.trim() : '';
  const description = typeof rawTask.description === 'string' ? rawTask.description.trim() : '';
  return isStandingDaemonCommand(description, toolName);
}

/**
 * Extract active non-daemon background tasks grouped by conversationId.
 * Standing daemon servers (`isDaemon === true` or known standing daemons) must be ignored so idle chats stay idle.
 */
function extractActiveBackgroundTasksByConversation(payload) {
  const byConversation = new Map();
  const tasks = Array.isArray(payload?.tasks) ? payload.tasks : [];
  for (const entry of tasks) {
    if (!entry || typeof entry !== 'object') continue;
    const cid = typeof entry.conversationId === 'string' ? entry.conversationId.trim() : '';
    if (!cid) continue;
    if (isDaemonBackgroundTaskEntry(entry)) continue;
    const status = typeof entry.status === 'string' ? entry.status.trim()
      : (typeof entry.task?.status === 'string' ? entry.task.status.trim() : '');
    if (status && TERMINAL_BG_TASK_STATUS_RE.test(status)) continue;
    const rawStepIdx = entry.task?.stepIndex ?? entry.stepIndex;
    const info = {
      taskId: typeof (entry.task?.taskId || entry.taskId) === 'string' ? (entry.task?.taskId || entry.taskId) : null,
      stepIndex: Number.isInteger(rawStepIdx) ? rawStepIdx : null,
      startTime: typeof (entry.task?.startTime || entry.startTime) === 'string' ? (entry.task?.startTime || entry.startTime) : null,
    };
    let list = byConversation.get(cid);
    if (!list) {
      list = [];
      byConversation.set(cid, list);
    }
    list.push(info);
  }
  return byConversation;
}

/**
 * Filter background tasks so orphaned commands long bypassed by newer trajectory steps
 * (e.g. a background grep left behind before 50+ subsequent completion steps) do not
 * falsely pin an IDLE conversation as active.
 */
function filterAwaitedBackgroundTasksForRow(row, tasks, {maxTrailingStepsAfterTask = 15} = {}) {
  if (!Array.isArray(tasks) || !tasks.length) return [];
  const lastUserInput = Number.isInteger(row?.lastUserInputStepIndex) ? row.lastUserInputStepIndex : null;
  const stepCount = Number.isInteger(row?.stepCount) ? row.stepCount : null;
  return tasks.filter(task => {
    if (!Number.isInteger(task?.stepIndex)) return true;
    if (lastUserInput != null && task.stepIndex < lastUserInput) return false;
    if (stepCount != null && (stepCount - 1 - task.stepIndex) > maxTrailingStepsAfterTask) return false;
    return true;
  });
}

function extractAllRunningTasksByConversation(payload) {
  const byConversation = new Map();
  const tasks = Array.isArray(payload?.tasks) ? payload.tasks : [];
  for (const entry of tasks) {
    if (!entry || typeof entry !== 'object') continue;
    const rawTask = entry.task && typeof entry.task === 'object' ? entry.task : entry;
    const cid = typeof (entry.conversationId || rawTask.conversationId) === 'string'
      ? (entry.conversationId || rawTask.conversationId).trim()
      : '';
    if (!cid) continue;
    const status = typeof entry.status === 'string' ? entry.status.trim()
      : (typeof rawTask.status === 'string' ? rawTask.status.trim() : '');
    if (status && TERMINAL_BG_TASK_STATUS_RE.test(status)) continue;
    const taskId = typeof (rawTask.taskId || entry.taskId) === 'string' && (rawTask.taskId || entry.taskId).trim()
      ? (rawTask.taskId || entry.taskId).trim()
      : null;
    const rawStep = rawTask.stepIndex ?? entry.stepIndex;
    const parsedStepFromId = taskId ? /\/task-(\d+)$/.exec(taskId) : null;
    const stepIndex = Number.isInteger(rawStep)
      ? rawStep
      : (parsedStepFromId ? Number(parsedStepFromId[1]) : null);
    const toolName = typeof rawTask.toolName === 'string' ? rawTask.toolName.trim() : '';
    const toolSummary = typeof rawTask.toolSummary === 'string' ? rawTask.toolSummary.trim() : '';
    const description = typeof rawTask.description === 'string' ? rawTask.description.trim() : '';
    const startTime = typeof (rawTask.startTime || entry.startTime) === 'string' && (rawTask.startTime || entry.startTime).trim()
      ? (rawTask.startTime || entry.startTime).trim()
      : null;
    const startedAtMs = startTime && Number.isFinite(Date.parse(startTime)) ? Date.parse(startTime) : null;
    const isDaemon = isDaemonBackgroundTaskEntry(entry);
    const logUri = typeof rawTask.logUri === 'string' && rawTask.logUri.trim() ? rawTask.logUri.trim() : null;
    const info = {
      taskId,
      stepIndex,
      toolName,
      toolSummary,
      description,
      startTime,
      startedAtMs,
      isDaemon,
      logUri,
    };
    let list = byConversation.get(cid);
    if (!list) {
      list = [];
      byConversation.set(cid, list);
    }
    list.push(info);
  }
  return byConversation;
}

function classifyRunningTasksForRow(row, allTasks, {sessionActive = null, maxTrailingStepsAfterTask = 15} = {}) {
  if (!Array.isArray(allTasks) || !allTasks.length) return [];
  const nonDaemon = allTasks.filter(t => t && !t.isDaemon);
  const awaitedSet = new Set(filterAwaitedBackgroundTasksForRow(row, nonDaemon, {maxTrailingStepsAfterTask}));
  const isRowActive = sessionActive !== null
    ? Boolean(sessionActive)
    : (row?.status === 'active' || nativeStatus(row?.nativeStatus || row?.status) === 'active' || awaitedSet.size > 0);
  return allTasks
    .filter(t => t && typeof t === 'object')
    .map(t => ({
      taskId: t.taskId || (t.stepIndex != null ? `step-${t.stepIndex}` : 'task'),
      stepIndex: Number.isInteger(t.stepIndex) ? t.stepIndex : null,
      toolName: t.toolName || 'run_command',
      toolSummary: t.toolSummary || '',
      description: t.description || '',
      startTime: t.startTime || null,
      startedAtMs: Number.isFinite(t.startedAtMs) ? t.startedAtMs : null,
      isDaemon: Boolean(t.isDaemon),
      mode: (!t.isDaemon && isRowActive && awaitedSet.has(t)) ? 'foreground' : 'background',
      hasLog: Boolean(t.logUri),
    }))
    .sort((a, b) => {
      if (a.mode !== b.mode) return a.mode === 'foreground' ? -1 : 1;
      const stepA = Number.isInteger(a.stepIndex) ? a.stepIndex : Number.MAX_SAFE_INTEGER;
      const stepB = Number.isInteger(b.stepIndex) ? b.stepIndex : Number.MAX_SAFE_INTEGER;
      if (stepA !== stepB) return stepA - stepB;
      return (a.startedAtMs ?? 0) - (b.startedAtMs ?? 0);
    });
}

function extractActiveBackgroundConversationIds(payload) {
  return new Set(extractActiveBackgroundTasksByConversation(payload).keys());
}

async function safeReadBackgroundTasksPayload(owner, readBackgroundTasks, {timeoutMs = 5000} = {}) {
  if (typeof readBackgroundTasks !== 'function') {
    return {activeBackgroundTasks: new Map(), allRunningTasks: new Map()};
  }
  try {
    const payload = await readBackgroundTasks(owner, {timeoutMs});
    return {
      activeBackgroundTasks: extractActiveBackgroundTasksByConversation(payload),
      allRunningTasks: extractAllRunningTasksByConversation(payload),
    };
  } catch {
    return {activeBackgroundTasks: new Map(), allRunningTasks: new Map()};
  }
}

function resolveRowBackgroundTaskState(sessionId, row, {activeBackgroundIds = null, activeBackgroundTasks = null, allRunningTasks = null} = {}) {
  let runningTasks = [];
  if (allRunningTasks instanceof Map) {
    runningTasks = classifyRunningTasksForRow(row, allRunningTasks.get(sessionId));
  } else if (activeBackgroundTasks instanceof Map) {
    runningTasks = classifyRunningTasksForRow(row, activeBackgroundTasks.get(sessionId));
  }
  const daemonTaskStepIndices = runningTasks
    .filter(t => t?.isDaemon && Number.isInteger(t.stepIndex))
    .map(t => t.stepIndex);
  if (activeBackgroundTasks instanceof Map) {
    const awaited = filterAwaitedBackgroundTasksForRow(row, activeBackgroundTasks.get(sessionId));
    return {
      hasBackgroundTask: awaited.length > 0,
      backgroundTaskStepIndices: awaited.map(t => t.stepIndex).filter(Number.isInteger),
      daemonTaskStepIndices,
      runningTasks,
    };
  }
  return {
    hasBackgroundTask: Boolean(activeBackgroundIds && activeBackgroundIds.has(sessionId)),
    backgroundTaskStepIndices: [],
    daemonTaskStepIndices,
    runningTasks,
  };
}

function defaultBgTaskReader(read, readBackgroundTasks) {
  if (readBackgroundTasks !== undefined) return readBackgroundTasks;
  return read === readOwner ? readOwnerBackgroundTasks : null;
}

async function readOwnerWithBackground(owner, read, bgReader, {readOpts, bgTimeoutMs = 5000} = {}) {
  const readPromise = readOpts ? read(owner, readOpts) : read(owner);
  if (!bgReader) {
    return {data: await readPromise, activeBackgroundTasks: new Map(), allRunningTasks: new Map()};
  }
  const [data, bg] = await Promise.all([
    readPromise,
    safeReadBackgroundTasksPayload(owner, bgReader, {timeoutMs: bgTimeoutMs}),
  ]);
  return {
    data,
    activeBackgroundTasks: bg.activeBackgroundTasks,
    allRunningTasks: bg.allRunningTasks,
  };
}

function cancelOwnerCascade(owner, cascadeId, {timeoutMs = 5000} = {}) {
  if (typeof cascadeId !== 'string' || !cascadeId.trim()) {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing native Antigravity cascadeId', CANCEL_STAGE, undefined, {notSubmitted: true}));
  }
  return postOwnerRpc(owner, CANCEL_INVOCATION_PATH, {cascadeId}, {
    timeoutMs, stage: `${CANCEL_STAGE}/submit`, sessionId: cascadeId, authCode: 'NATIVE_AUTH_FAILED',
  });
}

function readOwnerSteps(owner, cascadeId, stepOffset = 0, {timeoutMs = 15000, maxBytes = STEPS_MAX_BYTES} = {}) {
  if (typeof cascadeId !== 'string' || !cascadeId.trim()) {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing native Antigravity cascadeId', STEPS_STAGE, undefined, {notSubmitted: true}));
  }
  const offset = Number.isInteger(stepOffset) && stepOffset >= 0 ? stepOffset : 0;
  return postOwnerRpc(owner, GET_TRAJECTORY_STEPS_PATH, {
    cascadeId,
    stepOffset: offset,
    trajectoryVerbosity: 'CLIENT_TRAJECTORY_VERBOSITY_PROD_UI',
  }, {
    timeoutMs, stage: STEPS_STAGE, sessionId: cascadeId, authCode: 'NATIVE_AUTH_FAILED', maxBytes,
  });
}

function respondOwnerInteraction(owner, cascadeId, interaction, {timeoutMs = 5000} = {}) {
  if (typeof cascadeId !== 'string' || !cascadeId.trim() || !interaction || typeof interaction !== 'object') {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing native Antigravity interaction payload', INTERACTION_STAGE, undefined, {notSubmitted: true}));
  }
  return postOwnerRpc(owner, HANDLE_INTERACTION_PATH, {cascadeId, interaction}, {
    timeoutMs, stage: `${INTERACTION_STAGE}/submit`, sessionId: cascadeId, authCode: 'NATIVE_AUTH_FAILED',
  });
}

function readOwnerModelConfigs(owner, {timeoutMs = 5000} = {}) {
  return postOwnerRpc(owner, GET_MODEL_CONFIG_DATA_PATH, {}, {timeoutMs, stage: `${SEND_STAGE}/models`, authCode: 'NATIVE_AUTH_FAILED'});
}

function readOwnerUserStatus(owner, {timeoutMs = 5000} = {}) {
  return postOwnerRpc(owner, GET_USER_STATUS_PATH, {}, {timeoutMs, stage: 'antigravity/native-account', authCode: 'NATIVE_AUTH_FAILED'});
}

function readOwnerQuotaSummary(owner, {timeoutMs = 5000} = {}) {
  return postOwnerRpc(owner, RETRIEVE_QUOTA_SUMMARY_PATH, {}, {timeoutMs, stage: 'antigravity/native-quota', authCode: 'NATIVE_AUTH_FAILED'});
}

function normalizeNativeQuotaSummary(payload) {
  const groups = payload?.response?.groups ?? payload?.groups;
  if (!Array.isArray(groups)) {
    throw acpError('PROTOCOL_ERROR', 'Native Antigravity quota summary omitted groups', 'antigravity/native-quota');
  }
  return groups.map(group => {
    const name = typeof group?.displayName === 'string' && group.displayName.trim()
      ? group.displayName.trim()
      : typeof group?.name === 'string' && group.name.trim() ? group.name.trim() : null;
    if (!name || !Array.isArray(group.buckets)) {
      throw acpError('PROTOCOL_ERROR', 'Invalid native Antigravity quota group', 'antigravity/native-quota');
    }
    return {
      name,
      description: typeof group.description === 'string' ? group.description : '',
      buckets: group.buckets.map(bucket => {
        const remaining = bucket?.remainingFraction ?? bucket?.remaining_fraction;
        if (typeof remaining !== 'number' || !Number.isFinite(remaining) || remaining < 0 || remaining > 1) {
          throw acpError('PROTOCOL_ERROR', 'Invalid native Antigravity remainingFraction', 'antigravity/native-quota', undefined, {bucketId: bucket?.bucketId || bucket?.id});
        }
        const rawReset = bucket?.resetTime ?? bucket?.reset_time;
        let resetAt = null;
        if (typeof rawReset === 'string' && rawReset.trim()) {
          const parsed = Date.parse(rawReset);
          if (!Number.isFinite(parsed)) {
            throw acpError('PROTOCOL_ERROR', 'Invalid native Antigravity resetTime', 'antigravity/native-quota', undefined, {bucketId: bucket?.bucketId || bucket?.id});
          }
          resetAt = parsed > 0 ? new Date(parsed).toISOString() : null;
        }
        const id = bucket?.bucketId || bucket?.id || null;
        const bucketName = (typeof bucket?.displayName === 'string' && bucket.displayName.trim())
          || (typeof bucket?.name === 'string' && bucket.name.trim())
          || id || 'Quota';
        return {
          id,
          name: bucketName,
          window: typeof bucket?.window === 'string' && bucket.window.trim() ? bucket.window.trim() : null,
          remainingFraction: remaining,
          resetAt,
          disabled: bucket?.disabled === true,
          description: typeof bucket?.description === 'string' ? bucket.description.trim() : '',
        };
      }),
    };
  });
}

function resolveNativeModelIdFromEnum(modelConfigs, modelEnum) {
  if (typeof modelEnum !== 'string' || !modelEnum.trim()) return null;
  const raw = modelEnum.trim();
  const configs = Array.isArray(modelConfigs?.clientModelConfigs) ? modelConfigs.clientModelConfigs : [];
  const matched = configs.find(m => m?.modelOrAlias?.model === raw || m?.modelOrAlias?.alias === raw || m?.modelId === raw);
  if (!matched) return null;
  const slug = (typeof matched.modelId === 'string' && matched.modelId.trim())
    || slugifyModelLabel(matched.label)
    || matched.modelOrAlias?.model;
  return slug ? `antigravity/${slug}` : null;
}

function normalizeNativeModels(modelConfigs) {
  const configs = Array.isArray(modelConfigs?.clientModelConfigs) ? modelConfigs.clientModelConfigs : null;
  if (!configs) {
    throw acpError('PROTOCOL_ERROR', 'Native Antigravity model configs omitted clientModelConfigs', 'antigravity/native-models');
  }
  const defaultModelEnum = modelConfigs?.defaultOverrideModelConfig?.modelOrAlias?.model || null;
  const sortOrder = new Map();
  const recommendedGroups = Array.isArray(modelConfigs?.clientModelSorts) ? modelConfigs.clientModelSorts : [];
  let orderIdx = 0;
  for (const sort of recommendedGroups) {
    for (const grp of (Array.isArray(sort?.groups) ? sort.groups : [])) {
      for (const label of (Array.isArray(grp?.modelLabels) ? grp.modelLabels : [])) {
        if (typeof label === 'string' && !sortOrder.has(label)) sortOrder.set(label, orderIdx++);
      }
    }
  }
  const ordered = configs
    .filter(m => typeof m?.label === 'string' && m.label.trim() && (m?.modelId || m?.modelOrAlias?.model || m?.modelOrAlias?.alias))
    .slice()
    .sort((a, b) => {
      const ia = sortOrder.has(a.label) ? sortOrder.get(a.label) : Number.MAX_SAFE_INTEGER;
      const ib = sortOrder.has(b.label) ? sortOrder.get(b.label) : Number.MAX_SAFE_INTEGER;
      return ia - ib;
    });
  return {
    enabled: true,
    data: ordered.map(m => {
      const slug = (typeof m.modelId === 'string' && m.modelId.trim())
        || slugifyModelLabel(m.label)
        || m.modelOrAlias?.model
        || m.modelOrAlias?.alias;
      const fullId = `antigravity/${slug}`;
      const badge = typeof m.tagTitle === 'string' && m.tagTitle.trim() ? m.tagTitle.trim() : null;
      return {
        id: fullId,
        model: fullId,
        displayName: m.label.trim(),
        runtimeProvider: 'antigravity',
        description: typeof m.tagDescription === 'string' ? m.tagDescription.trim() : '',
        badge,
        isRecommended: Boolean(m.isRecommended),
        isDefault: Boolean(defaultModelEnum && m.modelOrAlias?.model === defaultModelEnum),
        supportedReasoningEfforts: [],
        defaultReasoningEffort: null,
      };
    }),
  };
}

function loadOwnerTrajectory(owner, cascadeId, {timeoutMs = 5000} = {}) {
  if (typeof cascadeId !== 'string' || !cascadeId.trim()) {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing native Antigravity cascadeId', STAGE, undefined, {notSubmitted: true}));
  }
  return postOwnerRpc(owner, LOAD_TRAJECTORY_PATH, {cascadeId}, {timeoutMs, stage: 'antigravity/native-rehydrate', sessionId: cascadeId, authCode: 'NATIVE_AUTH_FAILED'});
}

function openConnectStream(owner, rpcPath, payload, {onMessage, onClose = () => {}, onError = () => {}, maxFrameBytes = 16 * 1024 * 1024} = {}) {
  const jsonBuf = Buffer.from(JSON.stringify(payload || {}), 'utf8');
  const frame = Buffer.alloc(5 + jsonBuf.length);
  frame[0] = 0;
  frame.writeUInt32BE(jsonBuf.length, 1);
  jsonBuf.copy(frame, 5);
  let closed = false;
  const request = http.request({
    hostname: '127.0.0.1',
    port: owner.httpPort,
    method: 'POST',
    path: rpcPath,
    headers: {
      'Content-Type': 'application/connect+json',
      'Connect-Protocol-Version': '1',
      'X-Codeium-Csrf-Token': owner.csrfToken,
    },
  }, response => {
    if (response.statusCode !== 200) {
      let errBody = '';
      response.on('data', c => { errBody += c.toString('utf8').slice(0, 1024); });
      response.on('end', () => {
        if (closed) return;
        closed = true;
        onError(acpError('NATIVE_HTTP_ERROR', `Native AGY stream returned HTTP ${response.statusCode}`, STAGE, undefined, {httpStatus: response.statusCode, body: errBody}));
        onClose();
      });
      return;
    }
    let buf = Buffer.alloc(0);
    response.on('data', chunk => {
      if (closed) return;
      buf = Buffer.concat([buf, chunk]);
      while (buf.length >= 5) {
        const flags = buf[0];
        const len = buf.readUInt32BE(1);
        if (len > maxFrameBytes) {
          closed = true;
          request.destroy();
          onError(acpError('RESPONSE_LIMIT', 'Native AGY stream frame exceeds limit', STAGE, undefined, {maxFrameBytes}));
          onClose();
          return;
        }
        if (buf.length < 5 + len) break;
        const body = buf.subarray(5, 5 + len);
        buf = buf.subarray(5 + len);
        try {
          const decoded = (flags & 1) ? zlib.gunzipSync(body) : body;
          const msg = JSON.parse(decoded.toString('utf8'));
          if (flags & 2) {
            if (msg?.error) onError(acpError('NATIVE_STREAM_ERROR', msg.error.message || 'Native AGY stream error', STAGE, undefined, {code: msg.error.code}));
            continue;
          }
          onMessage(msg);
        } catch (cause) {
          closed = true;
          request.destroy();
          onError(acpError('PROTOCOL_ERROR', 'Invalid native AGY stream frame', STAGE, cause));
          onClose();
          return;
        }
      }
    });
    response.on('end', () => { if (!closed) { closed = true; onClose(); } });
    response.on('error', cause => { if (!closed) { closed = true; onError(acpError('READ_FAILED', cause.message, STAGE, cause)); onClose(); } });
  });
  request.on('error', cause => { if (!closed) { closed = true; onError(acpError(cause.code || 'NATIVE_REQUEST_FAILED', cause.message, STAGE, cause)); onClose(); } });
  request.end(frame);
  return {
    close() {
      if (closed) return;
      closed = true;
      try { request.destroy(); } catch {}
    },
  };
}

function subscribeOwnerSummaries(owner, callbacks) {
  return openConnectStream(owner, SUBSCRIBE_SUMMARIES_PATH, {}, callbacks);
}

function subscribeOwnerAgentState(owner, conversationId, callbacks = {}) {
  const {subscriberId = `remodex-${randomUUID()}`, trajectoryVerbosity = 'CLIENT_TRAJECTORY_VERBOSITY_PROD_UI', ...streamCallbacks} = callbacks;
  return openConnectStream(
    owner,
    STREAM_AGENT_STATE_PATH,
    {
      conversationId,
      subscriberId,
      trajectoryVerbosity,
    },
    streamCallbacks,
  );
}

function slugifyModelLabel(label) {
  return String(label || '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '');
}

function resolveDesktopPlanModel(modelConfigs, requestedModelId) {
  const configs = Array.isArray(modelConfigs?.clientModelConfigs) ? modelConfigs.clientModelConfigs : [];
  const raw = typeof requestedModelId === 'string' ? requestedModelId.replace(/^antigravity\//, '').trim() : '';
  if (raw) {
    const exact = configs.find(m => m?.modelOrAlias?.model === raw || m?.modelId === raw || m?.modelOrAlias?.alias === raw);
    if (exact?.modelOrAlias?.model) return exact.modelOrAlias.model;
    const slug = slugifyModelLabel(raw);
    const byLabel = configs.find(m => slugifyModelLabel(m?.label) === slug);
    if (slug && byLabel?.modelOrAlias?.model) return byLabel.modelOrAlias.model;
    if (modelConfigs?.defaultOverrideModelConfig?.modelOrAlias?.model === raw) return raw;
    throw acpError('MODEL_UNAVAILABLE', 'The selected AGY model is unavailable. Choose a model from the updated list.',
      SEND_STAGE + '/model', undefined, {model: raw, notSubmitted: true});
  }
  return modelConfigs?.defaultOverrideModelConfig?.modelOrAlias?.model
    || configs.find(m => m?.modelOrAlias?.model)?.modelOrAlias?.model
    || null;
}

/**
 * Follow the current session's base model family while stepping down to its lowest thinking tier
 * (mirroring Codex's same-model + low-effort composer prediction strategy).
 */
function resolveLowEffortPredictionModel(modelConfigs, sessionModelId) {
  const configs = Array.isArray(modelConfigs?.clientModelConfigs) ? modelConfigs.clientModelConfigs : [];
  const raw = typeof sessionModelId === 'string' ? sessionModelId.replace(/^antigravity\//, '').trim() : '';
  const findLowByBaseLabel = baseLabel => {
    const baseSlug = slugifyModelLabel(baseLabel);
    if (!baseSlug) return null;
    const targetSlug = `${baseSlug}-low`;
    const match = configs.find(m => {
      const label = String(m?.label || '');
      return slugifyModelLabel(label) === targetSlug ||
        (slugifyModelLabel(label.replace(/\s*\([^)]*\)\s*$/, '')) === baseSlug && /\(low\)\s*$/i.test(label));
    });
    return match?.modelOrAlias?.model || null;
  };
  if (raw) {
    const rawSlug = slugifyModelLabel(raw);
    const matched = configs.find(m => m?.modelOrAlias?.model === raw || m?.modelId === raw || slugifyModelLabel(m?.label) === rawSlug);
    const lowSlug = rawSlug.replace(/-(low|medium|high|xhigh|extra)$/, '-low');
    if (lowSlug !== rawSlug) {
      const byLowId = configs.find(m => slugifyModelLabel(m?.modelId || m?.label) === lowSlug);
      if (byLowId?.modelOrAlias?.model) return byLowId.modelOrAlias.model;
    }
    if (matched?.label) {
      const orch = /^orchestrator\s*\(([^)]+)\)\s*$/i.exec(String(matched.label).trim());
      if (orch) {
        const family = orch[1].trim().toLowerCase();
        const familyLow = configs.find(m => {
          const l = String(m?.label || '').toLowerCase();
          return l.includes(family) && /\(low\)\s*$/i.test(l);
        });
        if (familyLow?.modelOrAlias?.model) return familyLow.modelOrAlias.model;
      }
      const baseLabel = String(matched.label).replace(/\s*\([^)]*\)\s*$/, '').trim();
      const baseLow = findLowByBaseLabel(baseLabel);
      if (baseLow) return baseLow;
      if (matched.modelOrAlias?.model) return matched.modelOrAlias.model;
    }
  }
  const fallbackLow =
    findLowByBaseLabel('Gemini 4 Hydrogen')
    || findLowByBaseLabel('Gemini 4 Neon')
    || configs.find(m => /\(low\)\s*$/i.test(String(m?.label || '')))?.modelOrAlias?.model
    || null;
  return fallbackLow || resolveDesktopPlanModel(modelConfigs, null);
}

function callOwnerModelResponse(owner, {model, systemPrompt, prompt, timeoutMs = 20000} = {}) {
  if (typeof model !== 'string' || !model.trim()) {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing native Antigravity model for GetModelResponse', 'composer/prediction/model'));
  }
  return postOwnerRpc(owner, GET_MODEL_RESPONSE_PATH, {
    model: model.trim(),
    ...(typeof systemPrompt === 'string' && systemPrompt ? {systemPrompt} : {}),
    prompt: String(prompt || ''),
  }, {timeoutMs, stage: 'composer/prediction/model', authCode: 'NATIVE_AUTH_FAILED'});
}

function workspacePath(uri) {
  if (typeof uri !== 'string' || !uri.startsWith('file:')) return null;
  const url = new URL(uri);
  if (url.search || url.hash) throw new TypeError('Unexpected query or fragment on project folder');
  return path.resolve(fileURLToPath(url));
}

// Project IDs are local to the AGY owner. Never infer one from a display
// name, another owner's history, or a parent of the selected directory.
async function projectForDirectory(owner, cwd, timeoutMs) {
  const stage = SEND_STAGE + '/project';
  const opts = {timeoutMs, stage, authCode: 'NATIVE_AUTH_FAILED'};
  try {
    const listing = await postOwnerRpc(owner, LIST_PROJECTS_PATH, {}, opts);
    const ids = listing?.projectIds ?? [];
    if (!listing || Array.isArray(listing) || typeof listing !== 'object' || !Array.isArray(ids) ||
        ids.some(id => typeof id !== 'string' || !id.trim()) || new Set(ids).size !== ids.length) {
      throw new TypeError('Invalid AGY project list');
    }
    if (!ids.length) return null;
    const result = await postOwnerRpc(owner, READ_PROJECTS_PATH, {ids}, opts);
    const projects = result?.projects;
    if (!Array.isArray(projects) || result.failedIds?.length || result.notFoundIds?.length ||
        projects.length !== ids.length || !ids.every(id => projects.some(p => p?.id === id))) {
      throw acpError('INCOMPLETE_PROJECTS', 'AGY did not return all requested projects', stage, undefined,
        {notSubmitted: true, failedIds: result?.failedIds, notFoundIds: result?.notFoundIds, errors: result?.errorMessages});
    }
    const matches = [];
    for (const project of projects) {
      if (project.archived || project.id === 'outside-of-project') continue;
      const resources = project.projectResources?.resources ?? [];
      if (!Array.isArray(resources)) throw new TypeError('Invalid AGY project resources');
      const folders = resources.map(r => workspacePath(r.folderUri ?? r.gitFolder?.folderUri));
      if (!folders.includes(path.resolve(cwd))) continue;
      if (folders.length !== 1 || matches.length) {
        throw acpError('AMBIGUOUS_PROJECT', 'Cannot uniquely bind this directory to one AGY project and workspace',
          stage, undefined, {cwd, notSubmitted: true});
      }
      matches.push(project.id);
    }
    return matches[0] ?? null;
  } catch (cause) {
    if (cause.data?.notSubmitted) throw cause;
    throw acpError(cause.code || 'INVALID_PROJECT_CATALOG', cause.message, stage, cause, {notSubmitted: true, cwd});
  }
}

function localeMetadata(language) {
  const locale = typeof language === 'string' ? language.trim() : '';
  return locale && locale.toLowerCase() !== 'off' ? {metadata: {locale}} : {};
}

function startOwnerCascade(owner, cwd, {timeoutMs = 5000, projectId, locale} = {}) {
  if (typeof cwd !== 'string' || !path.isAbsolute(cwd)) {
    return Promise.reject(acpError('INVALID_CWD', 'Antigravity requires an absolute cwd', SEND_STAGE + '/start', undefined, {notSubmitted: true}));
  }
  // AGY rejects workspaceUris and projectEnvConfig in the same request.
  return postOwnerRpc(owner, START_CASCADE_PATH, {
    source: 'CORTEX_TRAJECTORY_SOURCE_INTERACTIVE_CASCADE',
    ...localeMetadata(locale),
    ...(projectId ? {projectEnvConfig: {projectId, defaultProjectEnvironment: {}}}
      : {workspaceUris: [pathToFileURL(cwd).href]}),
  }, {timeoutMs, stage: `${SEND_STAGE}/start`, authCode: 'NATIVE_AUTH_FAILED'});
}

async function verifyStartedWorkspace(owner, cascadeId, cwd, projectId, timeoutMs) {
  const stage = SEND_STAGE + '/verify';
  const context = {sessionId: cascadeId, cwd, projectId, created: true, promptSubmitted: false};
  try {
    const {metadata} = await postOwnerRpc(owner, CONVERSATION_METADATA_PATH, {conversationId: cascadeId},
      {timeoutMs, stage, sessionId: cascadeId, authCode: 'NATIVE_AUTH_FAILED'});
    const uris = metadata?.workspaceUris;
    if (!Array.isArray(uris) || uris.length !== 1 || workspacePath(uris[0]) !== path.resolve(cwd) ||
        (projectId && metadata.projectId !== projectId)) {
      throw acpError('PROJECT_MISMATCH', 'AGY created a chat outside the selected workspace. No message was sent.',
        stage, undefined, {...context, actualProjectId: metadata?.projectId, actualUris: uris});
    }
  } catch (cause) {
    if (cause.data?.created) throw cause;
    throw acpError(cause.code || 'PROJECT_VERIFY_FAILED', cause.message, stage, cause, context);
  }
}

function sendOwnerMessage(owner, cascadeId, blocks, {
  planModel = null,
  fullAccess = false,
  responseLanguage = null,
  deliveryStrategy = null,
  clientMessageId = null,
  timeoutMs = 10000,
} = {}) {
  if (typeof cascadeId !== 'string' || !cascadeId.trim()) {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing native Antigravity cascadeId', `${SEND_STAGE}/submit`, undefined, {notSubmitted: true}));
  }
  const items = (blocks || []).filter(b => b.type === 'text' && typeof b.text === 'string').map(b => ({text: b.text}));
  const media = (blocks || []).filter(b => b.type === 'image' && b.data && b.mimeType).map((b, idx) => {
    const ext = String(b.mimeType || 'image/png').split('/')[1]?.replace(/[^a-z0-9]/gi, '') || 'png';
    return {
      mimeType: b.mimeType,
      inlineData: b.data,
      description: (typeof b.description === 'string' && b.description.trim()) ? b.description.trim() : `image_${idx + 1}.${ext}`,
    };
  });
  if (!items.length && !media.length) {
    return Promise.reject(acpError('INVALID_INPUT', 'Prompt input is empty', `${SEND_STAGE}/submit`, undefined, {notSubmitted: true}));
  }
  const lang = typeof responseLanguage === 'string' && responseLanguage.trim() && responseLanguage.trim().toLowerCase() !== 'off'
    ? responseLanguage.trim()
    : null;
  const plannerConfig = {
    conversational: {},
    ...(planModel ? {planModel} : {}),
    ...(lang ? {responseLanguage: lang} : {}),
    ...(fullAccess ? {toolConfig: {runCommand: {autoCommandConfig: {autoExecutionPolicy: 'CASCADE_COMMANDS_AUTO_EXECUTION_EAGER'}}}} : {}),
  };
  return postOwnerRpc(owner, SEND_MESSAGE_PATH, {
    cascadeId,
    ...localeMetadata(lang),
    items,
    ...(media.length ? {media} : {}),
    cascadeConfig: {plannerConfig},
    ...(typeof deliveryStrategy === 'string' && deliveryStrategy.trim() ? {deliveryStrategy: deliveryStrategy.trim()} : {}),
    ...(typeof clientMessageId === 'string' && clientMessageId.trim() ? {clientMessageId: clientMessageId.trim()} : {}),
  }, {timeoutMs, stage: `${SEND_STAGE}/submit`, sessionId: cascadeId, authCode: 'NATIVE_AUTH_FAILED'});
}

const SUPPORTED_INTERACTION_KEYS = [
  'runCommand', 'filePermission', 'permission', 'mcp', 'approvalInteraction',
  'sendCommandInput', 'readUrlContent', 'openBrowserUrl', 'browserAction',
  'captureBrowserScreenshot', 'clickBrowserPixel', 'confirmBrowserSetup',
  'deploy', 'elicitation', 'executeBrowserJavascript', 'openBrowserSetup',
  'runExtensionCode', 'askQuestion',
];

function normalizeAskQuestions(rawQuestions) {
  if (!Array.isArray(rawQuestions)) return [];
  const out = [];
  for (const q of rawQuestions) {
    if (!q || typeof q !== 'object') continue;
    const question = typeof q.question === 'string' ? q.question.trim() : '';
    if (!question) continue;
    const options = Array.isArray(q.options)
      ? q.options
        .filter(o => o && typeof o === 'object' && typeof o.text === 'string' && o.text.trim())
        .map((o, idx) => ({
          id: typeof o.id === 'string' && o.id.trim() ? o.id.trim() : String(idx + 1),
          text: o.text.trim(),
        }))
      : [];
    out.push({question, isMultiSelect: q.isMultiSelect === true, options});
  }
  return out;
}

function normalizeWaitingSteps(rawSteps) {
  if (!Array.isArray(rawSteps)) return [];
  const out = [];
  for (const entry of rawSteps) {
    if (!entry || typeof entry !== 'object') continue;
    const stepIndex = Number.isInteger(entry.stepIndex) ? entry.stepIndex : null;
    const step = entry.step && typeof entry.step === 'object' ? entry.step : null;
    if (stepIndex == null || !step) continue;
    // Strictly require active WAITING status so completed or auto-approved transient steps never emit prompts.
    if (step.status !== 'CORTEX_STEP_STATUS_WAITING') continue;
    const req = step.requestedInteraction && typeof step.requestedInteraction === 'object' ? step.requestedInteraction : {};
    const interactionKind = SUPPORTED_INTERACTION_KEYS.find(k => req[k] != null) || null;
    if (!interactionKind) continue;
    const runCmd = step.runCommand && typeof step.runCommand === 'object' ? step.runCommand : null;
    const command = runCmd?.proposedCommandLine || runCmd?.commandLine || req.runCommand?.proposedCommandLine || null;
    const fileUri = req.filePermission?.absolutePathUri || null;
    let filePath = null;
    if (typeof fileUri === 'string' && fileUri.startsWith('file://')) {
      try { filePath = fileURLToPath(fileUri); } catch {}
    } else if (typeof fileUri === 'string' && fileUri) {
      filePath = fileUri;
    }
    const questions = interactionKind === 'askQuestion'
      ? normalizeAskQuestions(req.askQuestion?.questions || step.askQuestion?.questions)
      : null;
    if (interactionKind === 'askQuestion' && (!questions || !questions.length)) continue;
    const permissionTarget = typeof req.permission?.target === 'string' && req.permission.target.trim()
      ? req.permission.target.trim()
      : typeof req.permission?.action === 'string' && req.permission.action.trim()
        ? req.permission.action.trim()
        : null;
    const browserUrl = [
      req.openBrowserUrl?.url,
      req.readUrlContent?.url,
      req.browserAction?.url,
      step.openBrowserUrl?.url,
      step.readUrlContent?.url,
      step.browserAction?.url,
    ].find(v => typeof v === 'string' && v.trim())?.trim() || null;
    const mcpServer = [req.mcp?.serverName, step.mcpTool?.serverName, step.mcp?.serverName]
      .find(v => typeof v === 'string' && v.trim())?.trim() || null;
    const mcpTool = [req.mcp?.toolName, req.mcp?.name, step.mcpTool?.toolName, step.mcpTool?.name]
      .find(v => typeof v === 'string' && v.trim())?.trim() || null;
    const toolTarget = mcpServer && mcpTool
      ? `${mcpServer}/${mcpTool}`
      : (mcpTool || mcpServer || permissionTarget || null);
    const sendInput = [req.sendCommandInput?.input, step.sendCommandInput?.input]
      .find(v => typeof v === 'string' && v.trim())?.trim() || null;
    const effectiveCommand = command || sendInput || null;
    const reason = command
      ? `Run command: ${command}`
      : sendInput
        ? `Send input to command: ${sendInput}`
        : filePath
          ? `File permission: ${filePath}`
          : interactionKind === 'mcp' && toolTarget
            ? `MCP tool: ${toolTarget}`
            : browserUrl
              ? `Browser access: ${browserUrl}`
              : permissionTarget
                ? `Permission (${interactionKind}): ${permissionTarget}`
                : interactionKind === 'askQuestion'
                  ? questions[0].question
                  : `Antigravity Desktop requests approval (${interactionKind || step.type || 'step'})`;
    out.push({
      stepIndex,
      stepType: typeof step.type === 'string' ? step.type : null,
      interactionKind,
      command: effectiveCommand,
      filePath,
      fileUri,
      browserUrl,
      toolTarget,
      mcpServer,
      mcpTool,
      reason,
      proposedCommandLine: runCmd?.proposedCommandLine || runCmd?.commandLine || null,
      ...(questions ? {questions} : {}),
    });
  }
  return out;
}

const SKIPPED_QUESTION_ANSWER = '用户选择跳过此问题。';

function buildAskQuestionInteraction(waitingStep, {answers = null, cancelled = false, responses = null} = {}) {
  if (cancelled) return {cancelled: true};
  if (Array.isArray(responses)) return {responses};
  const questions = Array.isArray(waitingStep?.questions) ? waitingStep.questions : [];
  if (!answers || typeof answers !== 'object' || !Object.keys(answers).length) {
    return {cancelled: true};
  }
  const built = questions.map((q, idx) => {
    const rawEntry = answers[`q${idx}`];
    const list = Array.isArray(rawEntry?.answers)
      ? rawEntry.answers.map(v => String(v ?? '').trim()).filter(Boolean)
      : Array.isArray(rawEntry)
        ? rawEntry.map(v => String(v ?? '').trim()).filter(Boolean)
        : [];
    if (!list.length || list.every(v => v === SKIPPED_QUESTION_ANSWER)) {
      return {question: q.question, options: q.options, skipped: true};
    }
    const selectedOptionIds = [];
    const writeInParts = [];
    for (const ans of list) {
      const matched = q.options.find(opt => opt.text === ans || opt.id === ans);
      if (matched) selectedOptionIds.push(matched.id);
      else writeInParts.push(ans);
    }
    return {
      question: q.question,
      options: q.options,
      ...(selectedOptionIds.length ? {selectedOptionIds} : {}),
      ...(writeInParts.length ? {writeInResponse: writeInParts.join('\n')} : {}),
    };
  });
  return {responses: built};
}

function buildCascadeUserInteraction({
  trajectoryId,
  stepIndex,
  allow,
  forSession = false,
  waitingStep,
  askQuestion = null,
  denyInstruction = null,
}) {
  const kind = waitingStep?.interactionKind;
  if (!kind || !SUPPORTED_INTERACTION_KEYS.includes(kind)) {
    throw acpError('UNSUPPORTED_INTERACTION', `Unsupported Antigravity desktop interaction: ${kind || 'unknown'}`, INTERACTION_STAGE, undefined, {stepIndex, notSubmitted: true});
  }
  const base = {trajectoryId: trajectoryId || '', stepIndex};
  if (kind === 'askQuestion') {
    return {...base, askQuestion: buildAskQuestionInteraction(waitingStep, askQuestion || {})};
  }
  const confirmed = allow === true;
  const scope = confirmed && forSession ? 'PERMISSION_SCOPE_CONVERSATION' : 'PERMISSION_SCOPE_ONCE';
  const cleanedDeny = !confirmed && typeof denyInstruction === 'string' && denyInstruction.trim()
    ? denyInstruction.trim()
    : null;
  if (kind === 'runCommand') {
    const cmd = waitingStep.proposedCommandLine || waitingStep.command || '';
    return {...base, runCommand: {confirm: confirmed, proposedCommandLine: cmd, submittedCommandLine: cmd}};
  }
  if (kind === 'filePermission') {
    return {...base, filePermission: {allow: confirmed, scope, ...(waitingStep.fileUri ? {absolutePathUri: waitingStep.fileUri} : {})}};
  }
  if (kind === 'permission') {
    return {
      ...base,
      permission: {
        allow: confirmed,
        scope,
        ...(cleanedDeny ? {userDenyInstruction: cleanedDeny} : {}),
      },
    };
  }
  return {...base, [kind]: {confirm: confirmed}};
}

function nativeStatus(status) {
  if (status === 'CASCADE_RUN_STATUS_RUNNING' || status === 'CASCADE_RUN_STATUS_CANCELING' || status === 'CASCADE_RUN_STATUS_BUSY') return 'active';
  if (status === 'CASCADE_RUN_STATUS_IDLE') return 'idle';
  return 'notLoaded'; // Unrecognized/missing states are not evidence of completion.
}

// A view receipt belongs to the exact native snapshot the phone displayed.
function nativeReadState(row) {
  const a = row.annotations || {};
  const viewed = Date.parse(a.lastUserViewTime);
  const modified = Date.parse(row.lastModifiedTime);
  const unread = a.markedAsUnread === true || (Number.isFinite(viewed) && modified > viewed &&
    modified > Date.parse(row.lastUserInputTime) && row.status === 'CASCADE_RUN_STATUS_IDLE');
  const revision = createHash('sha256').update(JSON.stringify([row.trajectoryId, row.stepCount,
    row.lastModifiedTime, a.lastUserViewTime, a.markedAsUnread, unread])).digest('hex');
  return {revision, firstUnread: unread ? {type: 'threadStart'} : null};
}

function createAnnotationWriter({getOwners, onMutation, read = readOwner, load = loadOwnerTrajectory}) {
  return async (sessionId, patch, {onlyUntitled = false, expectedRevision} = {}) => {
    const stage = 'antigravity/annotations';
    const owners = await getOwners({allowStartPrivate: true, sessionId, forWrite: true});
    if (owners?.length !== 1) throw acpError(owners?.length ? 'AMBIGUOUS_DESKTOP_OWNER' : 'NATIVE_OFFLINE',
      'Cannot identify one AGY owner for this update', stage, undefined, {sessionId, notSubmitted: true});
    const owner = owners[0];
    const get = async () => (await read(owner)).trajectorySummaries?.[sessionId];
    let row = await get();
    if (!row) {
      await load(owner, sessionId);
      row = await get();
      if (!row) throw acpError('NATIVE_SESSION_NOT_FOUND', 'AGY did not load the requested conversation',
        stage + '/load', undefined, {sessionId, notSubmitted: true});
    }
    // Do not overwrite a desktop rename or a completed native title on late delivery.
    if (onlyUntitled && (row?.annotations?.title || row?.summary)) return {skipped: true, row};
    if (expectedRevision && nativeReadState(row).revision !== expectedRevision)
      return {skipped: true, row};
    await postOwnerRpc(owner, UPDATE_ANNOTATIONS_PATH, {
      cascadeId: sessionId, annotations: patch, mergeAnnotations: true,
    }, {stage, sessionId, authCode: 'NATIVE_AUTH_FAILED'});
    onMutation?.(sessionId, owner);
    const updated = await get();
    const mismatched = Object.keys(patch).filter(k => k === 'lastUserViewTime'
      ? !(Date.parse(updated?.annotations?.[k]) >= Date.parse(patch[k]))
      : (updated?.annotations?.[k] ?? (patch[k] === false ? false : undefined)) !== patch[k]);
    if (!updated || mismatched.length) throw acpError('ANNOTATION_UNCONFIRMED',
      'AGY did not confirm the conversation update', stage + '/verify', undefined,
      {sessionId, mismatched, outcomeUnknown: true});
    return {row: updated};
  };
}

function normalizeNativeCatalog(data, {activeBackgroundIds = null, activeBackgroundTasks = null, allRunningTasks = null,
  onInvalidRow} = {}) {
  const summaries = data?.trajectorySummaries;
  if (!summaries || typeof summaries !== 'object' || Array.isArray(summaries)) throw acpError('PROTOCOL_ERROR', 'Missing native AGY trajectory summaries', STAGE);
  const sessions = [];
  for (const [sessionId, row] of Object.entries(summaries)) {
    // Only list readers opt into partial results. Handoff must account for every active session.
    let cwd;
    try {
      if (!sessionId || !row || typeof row !== 'object' || Array.isArray(row)) throw new TypeError('Invalid native AGY summary row');
      if (row.trajectoryMetadata?.parentConversationId || row.trajectoryMetadata?.nestingDepth > 0) continue;
      if (!row.summary && !row.annotations?.title && !(row.createdTime && !row.stepCount &&
          row.trajectoryMetadata?.projectId)) continue;
      if ((row.summary != null && typeof row.summary !== 'string') ||
          (row.annotations?.title != null && typeof row.annotations.title !== 'string')) throw new TypeError('Invalid native AGY summary title');
      const workspace = row.workspaces?.[0]?.workspaceFolderAbsoluteUri;
      const metadataUri = row.trajectoryMetadata?.workspaceUris?.[0];
      if (workspace && metadataUri && workspacePath(workspace) !== workspacePath(metadataUri)) {
        throw new Error('AGY workspace disagrees with conversation metadata');
      }
      const uri = workspace || metadataUri;
      // A standalone desktop conversation has an explicit project identity but no workspace.
      // Never derive its cwd from the referring chat, the bridge process or an artifact path.
      const standalone = row.trajectoryMetadata?.projectId === 'outside-of-project' &&
        [row.workspaces, row.trajectoryMetadata.workspaceUris].every(list => list == null || (Array.isArray(list) && !list.length));
      cwd = standalone ? null : fileURLToPath(uri);
      if ((!standalone && (!path.isAbsolute(cwd) || cwd.includes('\0'))) || !Number.isFinite(Date.parse(row.lastModifiedTime ?? row.createdTime))) {
        throw new Error('Invalid workspace or modification time');
      }
    } catch (cause) {
      const error = acpError('PROTOCOL_ERROR', 'Invalid native AGY conversation metadata', STAGE, cause, {sessionId});
      if (!onInvalidRow) throw error;
      onInvalidRow(error);
      continue;
    }
    try {
      const times = [row.lastUserInputTime, row.annotations?.lastUserViewTime].map(Date.parse).filter(Number.isFinite);
      const {hasBackgroundTask, backgroundTaskStepIndices, daemonTaskStepIndices, runningTasks} = resolveRowBackgroundTaskState(
        sessionId, row, {activeBackgroundIds, activeBackgroundTasks, allRunningTasks},
      );
      const rawStatus = nativeStatus(row.status);
      const status = rawStatus === 'idle' && hasBackgroundTask ? 'active' : rawStatus;
      sessions.push({sessionId, cwd, ...(cwd === null ? {projectless: true} : {}), title: row.annotations?.title || row.summary || 'New chat', updatedAt: row.lastModifiedTime ?? row.createdTime,
        projectId: row.trajectoryMetadata?.projectId,
        annotations: row.annotations || {}, readState: nativeReadState(row),
        createdAt: row.createdTime, recencyAt: times.length ? Math.max(...times) : null,
        nativeStatus: row.status || null, status, hasBackgroundTask, backgroundTaskStepIndices, daemonTaskStepIndices, runningTasks,
        lastUserInputTime: typeof row.lastUserInputTime === 'string' ? row.lastUserInputTime : null,
        lastUserInputStepIndex: Number.isInteger(row.lastUserInputStepIndex) ? row.lastUserInputStepIndex : null,
        stepCount: Number.isInteger(row.stepCount) ? row.stepCount : null,
        trajectoryId: typeof row.trajectoryId === 'string' ? row.trajectoryId : null,
        waitingStepCount: Array.isArray(row.waitingSteps) ? row.waitingSteps.length : 0,
        waitingSteps: normalizeWaitingSteps(row.waitingSteps),
        interrupted: row.interrupted === true,
        latestTerminationReason: typeof row.latestExecutorTerminationReason === 'string' ? row.latestExecutorTerminationReason : null});
    } catch (cause) { throw acpError('PROTOCOL_ERROR', 'Invalid native AGY conversation metadata', STAGE, cause, {sessionId}); }
  }
  return {sessions};
}

function discoverAliveOwners({daemonDir, isAlive = pid => process.kill(pid, 0), stage = STAGE} = {}) {
  let files;
  try { files = fs.readdirSync(daemonDir).filter(f => /^ls_[\w-]+\.json$/.test(f)); }
  catch (cause) { if (cause.code === 'ENOENT') return null; throw acpError('NATIVE_DISCOVERY_FAILED', 'Cannot inspect AGY owner directory', stage, cause); }
  const owners = [];
  for (const name of files) {
    let owner;
    try {
      const file = path.join(daemonDir, name);
      if (fs.statSync(file).size > 16384) throw new Error('Owner metadata exceeds 16 KiB');
      try { owner = JSON.parse(fs.readFileSync(file, 'utf8')); }
      catch (cause) {
        // JSON.parse can quote credential-bearing source text. Keep the type,
        // location and stack frames, but never retain that source excerpt.
        if (cause instanceof SyntaxError) {
          const location = cause.message.match(/at position \d+(?: \(line \d+ column \d+\))?/);
          cause.message = `Invalid owner JSON${location ? ' ' + location[0] : ''} (source excerpt redacted)`;
          cause.stack = `${cause.name}: ${cause.message}\n${(cause.stack || '').split('\n').slice(1).join('\n')}`;
        }
        throw cause;
      }
      if (!Number.isSafeInteger(owner.pid) || owner.pid <= 0 || !Number.isSafeInteger(owner.httpPort) || owner.httpPort < 1 || owner.httpPort > 65535 ||
          typeof owner.csrfToken !== 'string' || !owner.csrfToken || /[\r\n]/.test(owner.csrfToken)) throw new Error('Invalid owner metadata');
      try { isAlive(owner.pid); } catch (cause) { if (cause.code === 'ESRCH') continue; throw cause; }
    } catch (cause) { throw acpError('NATIVE_DISCOVERY_FAILED', 'Cannot load AGY owner metadata', stage, cause); }
    owners.push({
      pid: owner.pid,
      httpPort: owner.httpPort,
      csrfToken: owner.csrfToken,
      lsVersion: typeof owner.lsVersion === 'string' && owner.lsVersion ? owner.lsVersion : null,
    });
  }
  return owners;
}

function createNativeCatalogReader({appDataDir = 'antigravity-cli', home = os.homedir(), read = readOwner,
  readBackgroundTasks,
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  getOwners, getSnapshot, onRowError = error => console.warn('[remodex] Antigravity catalog row skipped', diagnostic(error))} = {}) {
  const bgReader = defaultBgTaskReader(read, readBackgroundTasks);
  let lastRowFailure = null;
  return async () => {
    const owners = getOwners ? await getOwners({allowStartPrivate: true, forCatalog: true}) : discoverAliveOwners({daemonDir, isAlive, stage: STAGE});
    if (!owners || !owners.length) return null;
    const catalogs = [];
    const failures = [];
    let skipped = 0;
    function onInvalidRow(error) {
      skipped++;
      if (failures.length === 4) return;
      const rowHash = createHash('sha256').update(error.data.sessionId).digest('hex').slice(0, 12);
      error.data = {rowHash};
      failures.push(error);
    }
    const hasOfficial = owners.some(o => !o.managed);
    for (const owner of owners) {
      try {
        const {data, activeBackgroundTasks, allRunningTasks} = await readOwnerWithBackground(owner, read, bgReader);
        // Jetbox sends an initial index and deltas, GetAll only knows loaded trajectories.
        // Never replace live status/waiting steps with an older index entry.
        const index = getSnapshot?.(owner);
        const combined = index ? {trajectorySummaries: {...index, ...data.trajectorySummaries}} : data;
        catalogs.push(normalizeNativeCatalog(combined, {activeBackgroundTasks, allRunningTasks, onInvalidRow}));
      } catch (error) {
        const isManagedTeardown = owner.managed === true && hasOfficial &&
          ['ECONNREFUSED', 'ECONNRESET', 'EPIPE', 'READ_FAILED', 'NATIVE_REQUEST_FAILED'].includes(error?.code);
        if (!isManagedTeardown) throw error;
      }
    }
    if (!catalogs.length) return null;
    const sessions = new Map();
    for (const catalog of catalogs) for (const row of catalog.sessions) {
      const old = sessions.get(row.sessionId);
      if (old && old.cwd !== row.cwd) throw acpError('CWD_MISMATCH', 'AGY owners disagree about the conversation directory', STAGE, undefined, {sessionId: row.sessionId});
      const rowTime = Date.parse(row.updatedAt), oldTime = old ? Date.parse(old.updatedAt) : -Infinity;
      const newerIdle = old && old.status !== 'active' && (rowTime > oldTime || (rowTime === oldTime && (row.stepCount ?? -1) > (old.stepCount ?? -1)));
      if (!old || row.status === 'active' || newerIdle) sessions.set(row.sessionId, row);
    }
    if (skipped) {
      const [first, ...others] = failures;
      Object.assign(first.data, {skipped, truncated: skipped > failures.length});
      if (others.length) first.suppressed = others;
      if (!sessions.size) throw first;
      const signature = JSON.stringify([skipped, ...failures.map(e => [e.data.rowHash, e.cause.code, e.cause.message])]);
      if (signature !== lastRowFailure) onRowError(first);
      lastRowFailure = signature;
    } else {
      lastRowFailure = null;
    }
    return {sessions: [...sessions.values()]};
  };
}

function normalizeCancelRow(data, sessionId, {activeBackgroundIds = null, activeBackgroundTasks = null, allRunningTasks = null} = {}) {
  const summaries = data?.trajectorySummaries;
  if (!summaries || typeof summaries !== 'object' || Array.isArray(summaries)) {
    throw acpError('PROTOCOL_ERROR', 'Missing native AGY trajectory summaries', STAGE);
  }
  const row = summaries[sessionId];
  if (row === undefined) return null;
  if (!row || typeof row !== 'object' || Array.isArray(row)) {
    throw acpError('PROTOCOL_ERROR', 'Invalid native AGY summary row', STAGE, undefined, {sessionId});
  }
  const {hasBackgroundTask, backgroundTaskStepIndices, daemonTaskStepIndices, runningTasks} = resolveRowBackgroundTaskState(
    sessionId, row, {activeBackgroundIds, activeBackgroundTasks, allRunningTasks},
  );
  const rawStatus = nativeStatus(row.status);
  const status = rawStatus === 'idle' && hasBackgroundTask ? 'active' : rawStatus;
  return {
    sessionId,
    nativeStatus: row.status || null,
    status,
    hasBackgroundTask,
    backgroundTaskStepIndices,
    daemonTaskStepIndices,
    runningTasks,
    lastUserInputTime: typeof row.lastUserInputTime === 'string' ? row.lastUserInputTime : null,
    lastUserInputStepIndex: Number.isInteger(row.lastUserInputStepIndex) ? row.lastUserInputStepIndex : null,
    stepCount: Number.isInteger(row.stepCount) ? row.stepCount : null,
    trajectoryId: typeof row.trajectoryId === 'string' ? row.trajectoryId : null,
    waitingStepCount: Array.isArray(row.waitingSteps) ? row.waitingSteps.length : 0,
    waitingSteps: normalizeWaitingSteps(row.waitingSteps),
    interrupted: row.interrupted === true,
    latestTerminationReason: typeof row.latestExecutorTerminationReason === 'string' ? row.latestExecutorTerminationReason : null,
  };
}

function createNativeCanceller({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  read = readOwner, readBackgroundTasks, cancel = cancelOwnerCascade, readTimeoutMs = 5000, cancelTimeoutMs = 5000,
  confirmTimeoutMs = 3000, confirmPollMs = 150, sleep = ms => new Promise(r => setTimeout(r, ms)),
  getOwners} = {}) {
  const bgReader = defaultBgTaskReader(read, readBackgroundTasks);
  return async (sessionId, {expectedExecution = null} = {}) => {
    const discoverStage = `${CANCEL_STAGE}/discover`;
    const confirmStage = `${CANCEL_STAGE}/confirm`;
    let owners;
    try { owners = getOwners ? await getOwners({allowStartPrivate: false, sessionId}) : discoverAliveOwners({daemonDir, isAlive, stage: discoverStage}); }
    catch (error) {
      error.data = {...error.data, sessionId, notSubmitted: true};
      throw error;
    }
    if (!owners || !owners.length) {
      throw acpError('NATIVE_OWNER_UNAVAILABLE', 'No active Antigravity Desktop owner was found', discoverStage, undefined, {sessionId, notSubmitted: true});
    }
    const matches = [];
    const readErrors = [];
    for (const owner of owners) {
      try {
        const {data, activeBackgroundTasks} = await readOwnerWithBackground(owner, read, bgReader, {
          readOpts: {timeoutMs: readTimeoutMs},
          bgTimeoutMs: readTimeoutMs,
        });
        const row = normalizeCancelRow(data, sessionId, {activeBackgroundTasks});
        if (row) matches.push({owner, row});
      } catch (error) {
        readErrors.push(error);
      }
    }
    if (readErrors.length) {
      const primary = acpError(readErrors[0].code || 'NATIVE_DISCOVERY_FAILED', readErrors[0].message, discoverStage, readErrors[0], {sessionId, notSubmitted: true});
      if (readErrors.length > 1) primary.suppressed = readErrors.slice(1);
      throw primary;
    }
    const activeMatches = matches.filter(m => m.row.status === 'active');
    const idleMatches = matches.filter(m => m.row.status === 'idle');
    const unknownMatches = matches.filter(m => m.row.status === 'notLoaded');
    if (activeMatches.length > 1) {
      throw acpError('AMBIGUOUS_DESKTOP_OWNER', 'Multiple Antigravity Desktop owners report this chat as active', discoverStage, undefined,
        {sessionId, activeOwnerCount: activeMatches.length, notSubmitted: true});
    }
    if (activeMatches.length === 0) {
      if (unknownMatches.length > 0) {
        throw acpError('DESKTOP_STATE_UNKNOWN', 'Antigravity Desktop reported an unknown state for this chat', discoverStage, undefined,
          {sessionId, nativeStatus: unknownMatches[0].row.nativeStatus, notSubmitted: true});
      }
      if (idleMatches.length > 0) {
        const row = idleMatches[0].row;
        return {status: 'alreadyIdle', confirmed: true, submitted: false, nativeStatus: row.nativeStatus,
          interrupted: row.interrupted, latestTerminationReason: row.latestTerminationReason};
      }
      throw acpError('NATIVE_SESSION_NOT_FOUND', 'Antigravity Desktop does not report this chat', discoverStage, undefined, {sessionId, notSubmitted: true});
    }
    const target = activeMatches[0];
    // Best-effort execution identity guard before sending CancelCascadeInvocation.
    // Note: CancelCascadeInvocationRequest only carries cascadeId (no invocation ID),
    // so a same-millisecond race with a newly started desktop turn cannot be eliminated atomically.
    if (expectedExecution) {
      const timeChanged = expectedExecution.lastUserInputTime && target.row.lastUserInputTime &&
        target.row.lastUserInputTime !== expectedExecution.lastUserInputTime;
      const stepChanged = expectedExecution.lastUserInputStepIndex != null && target.row.lastUserInputStepIndex != null &&
        target.row.lastUserInputStepIndex !== expectedExecution.lastUserInputStepIndex;
      if (timeChanged || stepChanged) {
        throw acpError('EXECUTION_CHANGED', 'A newer Antigravity Desktop run started; tap Stop again if you want to stop it', discoverStage, undefined,
          {sessionId, notSubmitted: true});
      }
    }
    try { isAlive(target.owner.pid); }
    catch (cause) {
      throw acpError(cause.code === 'ESRCH' ? 'NATIVE_OWNER_EXITED' : 'NATIVE_DISCOVERY_FAILED',
        'Antigravity Desktop owner is no longer available before stop could be sent', discoverStage, cause, {sessionId, notSubmitted: true});
    }

    if (target.row.nativeStatus !== 'CASCADE_RUN_STATUS_CANCELING') {
      await cancel(target.owner, sessionId, {timeoutMs: cancelTimeoutMs});
    }

    const deadline = Date.now() + Math.max(0, confirmTimeoutMs);
    let lastNativeStatus = target.row.nativeStatus;
    while (true) {
      const remaining = deadline - Date.now();
      if (remaining > 0 && confirmPollMs > 0) await sleep(Math.min(confirmPollMs, remaining));
      try { isAlive(target.owner.pid); }
      catch (cause) {
        return {status: 'accepted', confirmed: false, submitted: true, reason: cause.code === 'ESRCH' ? 'owner_exited' : 'owner_check_failed',
          confirmDiagnostic: diagnostic(acpError('NATIVE_OWNER_EXITED', 'Antigravity Desktop owner exited during stop confirmation', confirmStage, cause, {sessionId}))};
      }
      try {
        const {data, activeBackgroundTasks} = await readOwnerWithBackground(target.owner, read, bgReader, {
          readOpts: {timeoutMs: readTimeoutMs},
          bgTimeoutMs: readTimeoutMs,
        });
        const row = normalizeCancelRow(data, sessionId, {activeBackgroundTasks});
        if (!row || row.status === 'notLoaded') {
          return {status: 'accepted', confirmed: false, submitted: true, nativeStatus: row?.nativeStatus || null, reason: 'state_unknown'};
        }
        lastNativeStatus = row.nativeStatus;
        if (row.status === 'idle') {
          return {status: 'stopped', confirmed: true, submitted: true, nativeStatus: row.nativeStatus,
            interrupted: row.interrupted, latestTerminationReason: row.latestTerminationReason};
        }
      } catch (confirmError) {
        return {status: 'accepted', confirmed: false, submitted: true, nativeStatus: lastNativeStatus, reason: 'confirm_failed',
          confirmDiagnostic: diagnostic(confirmError)};
      }
      if (Date.now() >= deadline) {
        return {status: 'accepted', confirmed: false, submitted: true, nativeStatus: lastNativeStatus};
      }
    }
  };
}

function createNativeStepReader({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  read = readOwner, readBackgroundTasks, readSteps = readOwnerSteps, timeoutMs = 15000, getOwners, getSnapshot} = {}) {
  const bgReader = defaultBgTaskReader(read, readBackgroundTasks);
  return async (sessionId, stepOffset = 0) => {
    const owners = getOwners ? await getOwners({allowStartPrivate: true, sessionId}) : discoverAliveOwners({daemonDir, isAlive, stage: STEPS_STAGE});
    if (!owners || !owners.length) return null;
    const matches = [];
    for (const owner of owners) {
      const {data, activeBackgroundTasks, allRunningTasks} = await readOwnerWithBackground(owner, read, bgReader, {
        readOpts: {timeoutMs},
        bgTimeoutMs: timeoutMs,
      });
      let row = normalizeCancelRow(getSnapshot && !data.trajectorySummaries ? {trajectorySummaries: {}} : data, sessionId, {activeBackgroundTasks, allRunningTasks});
      if (!row && owners.length === 1 && Object.hasOwn(getSnapshot?.(owner) || {}, sessionId)) {
        await loadOwnerTrajectory(owner, sessionId, {timeoutMs});
        row = normalizeCancelRow(await read(owner, {timeoutMs}), sessionId, {activeBackgroundTasks, allRunningTasks});
        if (!row) throw acpError('NATIVE_SESSION_NOT_FOUND', 'AGY could not restore this chat', STEPS_STAGE + '/load', undefined, {sessionId});
      }
      if (row) matches.push({owner, row});
    }
    const active = matches.filter(m => m.row.status === 'active');
    const target = active.length === 1 ? active[0] : (active.length === 0 && matches.length === 1 ? matches[0] : null);
    if (!target) return null;
    const res = await readSteps(target.owner, sessionId, stepOffset, {timeoutMs});
    const steps = Array.isArray(res?.steps) ? res.steps : [];
    return {steps, stepOffset, row: target.row};
  };
}

function createNativeInteractionResponder({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  read = readOwner, respond = respondOwnerInteraction, readTimeoutMs = 5000, respondTimeoutMs = 5000, getOwners} = {}) {
  return async (sessionId, {stepIndex, allow, forSession = false, waitingStep = null, askQuestion = null} = {}) => {
    const discoverStage = `${INTERACTION_STAGE}/discover`;
    const owners = getOwners ? await getOwners({allowStartPrivate: false, sessionId}) : discoverAliveOwners({daemonDir, isAlive, stage: discoverStage});
    if (!owners || !owners.length) {
      throw acpError('NATIVE_OWNER_UNAVAILABLE', 'No active Antigravity Desktop owner was found', discoverStage, undefined, {sessionId, stepIndex, notSubmitted: true});
    }
    const matches = [];
    const readErrors = [];
    for (const owner of owners) {
      try {
        const row = normalizeCancelRow(await read(owner, {timeoutMs: readTimeoutMs}), sessionId);
        if (row) matches.push({owner, row});
      } catch (error) { readErrors.push(error); }
    }
    if (readErrors.length) {
      const primary = acpError(readErrors[0].code || 'NATIVE_DISCOVERY_FAILED', readErrors[0].message, discoverStage, readErrors[0], {sessionId, stepIndex, notSubmitted: true});
      if (readErrors.length > 1) primary.suppressed = readErrors.slice(1);
      throw primary;
    }
    const activeMatches = matches.filter(m => m.row.status === 'active');
    if (activeMatches.length > 1) {
      throw acpError('AMBIGUOUS_DESKTOP_OWNER', 'Multiple Antigravity Desktop owners report this chat as active', discoverStage, undefined, {sessionId, stepIndex, notSubmitted: true});
    }
    if (activeMatches.length === 0) {
      throw acpError('STALE_APPROVAL', 'Antigravity Desktop approval is no longer pending', discoverStage, undefined, {sessionId, stepIndex, notSubmitted: true});
    }
    const target = activeMatches[0];
    const liveWaiting = target.row.waitingSteps.find(w => w.stepIndex === stepIndex) || waitingStep;
    if (!liveWaiting || !target.row.waitingSteps.some(w => w.stepIndex === stepIndex)) {
      throw acpError('STALE_APPROVAL', 'Antigravity Desktop step is no longer waiting for approval', discoverStage, undefined, {sessionId, stepIndex, notSubmitted: true});
    }
    const interaction = buildCascadeUserInteraction({
      trajectoryId: target.row.trajectoryId || '',
      stepIndex,
      allow,
      forSession,
      waitingStep: liveWaiting,
      askQuestion,
    });
    await respond(target.owner, sessionId, interaction, {timeoutMs: respondTimeoutMs});
    return {submitted: true, stepIndex, allow: allow === true};
  };
}

function createNativeSessionStarter({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  start = startOwnerCascade, timeoutMs = 5000, getOwners, onMutation, defaultResponseLanguage} = {}) {
  return async cwd => {
    const owners = getOwners ? await getOwners({allowStartPrivate: true}) : discoverAliveOwners({daemonDir, isAlive, stage: `${SEND_STAGE}/discover`});
    if (!owners || !owners.length) return null; // Desktop not running and no managed LS -> caller falls back to ACP.
    const desktop = appDataDir === 'antigravity';
    const owner = owners[0];
    const projectId = desktop ? await projectForDirectory(owner, cwd, timeoutMs) : null;
    const res = await start(owner, cwd, {timeoutMs, projectId, locale: defaultResponseLanguage});
    if (typeof res?.cascadeId !== 'string' || !res.cascadeId) {
      throw acpError('PROTOCOL_ERROR', 'Native AGY StartCascade omitted cascadeId', `${SEND_STAGE}/start`);
    }
    onMutation?.(res.cascadeId, owner);
    if (desktop) await verifyStartedWorkspace(owner, res.cascadeId, cwd, projectId, timeoutMs);
    return {sessionId: res.cascadeId};
  };
}

function createNativeMessageSender({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  read = readOwner, readModels = readOwnerModelConfigs, send = sendOwnerMessage,
  readTimeoutMs = 5000, sendTimeoutMs = 10000, modelCacheTtlMs = 60_000,
  defaultResponseLanguage = process.env.REMODEX_AGY_RESPONSE_LANGUAGE ?? 'zh-CN',
  getOwners, onMutation} = {}) {
  let cachedModelKey = null, cachedModelData = null, cachedModelAt = 0;
  return async (sessionId, blocks, {
    model = null,
    fullAccess = false,
    responseLanguage = defaultResponseLanguage,
    deliveryStrategy = null,
    clientMessageId = null,
  } = {}) => {
    const owners = getOwners ? await getOwners({allowStartPrivate: true, sessionId, forWrite: true}) : discoverAliveOwners({daemonDir, isAlive, stage: `${SEND_STAGE}/discover`});
    if (!owners || !owners.length) return null; // Desktop not running and no managed LS -> caller falls back to ACP.
    let target = owners[0];
    if (owners.length > 1) {
      const matched = [];
      for (const owner of owners) {
        const row = normalizeCancelRow(await read(owner, {timeoutMs: readTimeoutMs}), sessionId);
        if (row) matched.push({owner, row});
      }
      const activeMatches = matched.filter(m => m.row.status === 'active');
      if (activeMatches.length > 1) {
        throw acpError('AMBIGUOUS_DESKTOP_OWNER', 'Multiple Antigravity Desktop owners report this chat as active', `${SEND_STAGE}/discover`, undefined, {sessionId, notSubmitted: true});
      }
      if (activeMatches.length === 1) target = activeMatches[0].owner;
      else if (matched.length === 1) target = matched[0].owner;
    }
    const ownerKey = `${target.pid}:${target.httpPort}`;
    let modelConfigs;
    const usedCache = cachedModelKey === ownerKey && cachedModelData && Date.now() - cachedModelAt < modelCacheTtlMs;
    if (usedCache) {
      modelConfigs = cachedModelData;
    } else {
      modelConfigs = await readModels(target, {timeoutMs: readTimeoutMs});
      cachedModelKey = ownerKey;
      cachedModelData = modelConfigs;
      cachedModelAt = Date.now();
    }
    let planModel;
    try { planModel = resolveDesktopPlanModel(modelConfigs, model); }
    catch (error) {
      if (error.code !== 'MODEL_UNAVAILABLE' || !usedCache) throw error;
      modelConfigs = await readModels(target, {timeoutMs: readTimeoutMs});
      cachedModelData = modelConfigs;
      cachedModelKey = ownerKey;
      cachedModelAt = Date.now();
      planModel = resolveDesktopPlanModel(modelConfigs, model);
    }
    await send(target, sessionId, blocks, {
      planModel,
      fullAccess,
      responseLanguage,
      deliveryStrategy,
      clientMessageId,
      timeoutMs: sendTimeoutMs,
    });
    onMutation?.(sessionId, target);
    return {submitted: true, planModel};
  };
}

function cancelOwnerCascadeSteps(owner, cascadeId, stepIndices, {timeoutMs = 5000} = {}) {
  if (typeof cascadeId !== 'string' || !cascadeId.trim()) {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing native Antigravity cascadeId', `${BG_TASK_STAGE}/stop`, undefined, {notSubmitted: true}));
  }
  if (!Array.isArray(stepIndices) || !stepIndices.length || stepIndices.some(i => !Number.isInteger(i) || i < 0)) {
    return Promise.reject(acpError('INVALID_INPUT', 'Invalid native Antigravity background stepIndices', `${BG_TASK_STAGE}/stop`, undefined, {notSubmitted: true}));
  }
  return postOwnerRpc(owner, CANCEL_STEPS_PATH, {cascadeId, stepIndices}, {
    timeoutMs, stage: `${BG_TASK_STAGE}/stop`, sessionId: cascadeId, authCode: 'NATIVE_AUTH_FAILED',
  });
}

function readBoundedTaskLog(logUri, {home = os.homedir(), maxLogBytes = 16384} = {}) {
  if (typeof logUri !== 'string' || !logUri.startsWith('file://')) return null;
  let filePath;
  try {
    filePath = path.resolve(fileURLToPath(logUri));
  } catch {
    return null;
  }
  const geminiRoot = path.resolve(home, '.gemini') + path.sep;
  const requiredMarker = `${path.sep}.system_generated${path.sep}tasks${path.sep}`;
  if (!filePath.startsWith(geminiRoot) || !filePath.includes(requiredMarker)) {
    throw acpError('INVALID_INPUT', 'Refusing to read Antigravity task log outside authorized tasks directory', `${BG_TASK_STAGE}/log`);
  }
  let fd;
  try {
    const stat = fs.statSync(filePath);
    if (!stat.isFile() || stat.size === 0) return {content: '', truncated: false};
    const readSize = Math.min(stat.size, maxLogBytes);
    const startOffset = stat.size - readSize;
    const buffer = Buffer.alloc(readSize);
    fd = fs.openSync(filePath, 'r');
    const bytesRead = fs.readSync(fd, buffer, 0, readSize, startOffset);
    return {
      content: buffer.subarray(0, bytesRead).toString('utf8'),
      truncated: startOffset > 0,
    };
  } catch (cause) {
    if (cause?.code === 'ENOENT') return {content: '', truncated: false};
    throw acpError('READ_FAILED', 'Cannot read Antigravity task log', `${BG_TASK_STAGE}/log`, cause);
  } finally {
    if (fd !== undefined) {
      try { fs.closeSync(fd); } catch {}
    }
  }
}

function createNativeBackgroundTaskController({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  read = readOwner, readBackgroundTasks, cancelSteps = cancelOwnerCascadeSteps, timeoutMs = 5000,
  maxLogBytes = 16384, getOwners, onMutation} = {}) {
  const bgReader = defaultBgTaskReader(read, readBackgroundTasks);
  async function findTargets(sessionId, {allowStartPrivate = false} = {}) {
    const owners = getOwners
      ? await getOwners({allowStartPrivate, sessionId})
      : discoverAliveOwners({daemonDir, isAlive, stage: BG_TASK_STAGE});
    if (!owners || !owners.length) return [];
    const targets = [];
    for (const owner of owners) {
      try {
        // Observe both requests immediately. A fast rejection must not escape
        // while the other RPC is still pending. Do not report failed reads as empty tasks.
        const [data, payload] = await Promise.all([
          Promise.resolve().then(() => read(owner, {timeoutMs})),
          typeof bgReader === 'function' ? Promise.resolve().then(() => bgReader(owner, {timeoutMs})) : null,
        ]);
        const allMap = payload ? extractAllRunningTasksByConversation(payload) : new Map();
        const activeBgMap = payload ? extractActiveBackgroundTasksByConversation(payload) : new Map();
        const rawTasks = allMap.get(sessionId) || [];
        const rawRow = data?.trajectorySummaries?.[sessionId] || null;
        const normalizedRow = rawRow ? normalizeCancelRow(data, sessionId, {
          activeBackgroundTasks: activeBgMap,
          allRunningTasks: allMap,
        }) : null;
        if (normalizedRow || rawTasks.length) {
          targets.push({owner, row: normalizedRow, rawTasks});
        }
      } catch (error) {
        if (error?.name === 'AbortError' || error?.code === 'ABORT_ERR') throw error;
        if (!targets.length && owner === owners[owners.length - 1]) throw error;
      }
    }
    return targets;
  }
  function pickTarget(targets) {
    if (!targets.length) return null;
    const withTasks = targets.filter(t => t.rawTasks.length > 0);
    if (withTasks.length) {
      return withTasks.find(t => t.row?.status === 'active') || withTasks[0];
    }
    return targets.find(t => t.row?.status === 'active') || targets[0];
  }
  return {
    async readTasks(sessionId, {logTaskId = null} = {}) {
      const target = pickTarget(await findTargets(sessionId, {allowStartPrivate: true}));
      if (!target) return null;
      const tasks = classifyRunningTasksForRow(target.row, target.rawTasks);
      let taskLog = null;
      if (typeof logTaskId === 'string' && logTaskId.trim()) {
        const needle = logTaskId.trim();
        const matched = target.rawTasks.find(t =>
          t.taskId === needle || (Number.isInteger(t.stepIndex) && `step-${t.stepIndex}` === needle),
        );
        if (matched?.logUri) {
          const readResult = readBoundedTaskLog(matched.logUri, {home, maxLogBytes});
          if (readResult) {
            taskLog = {taskId: matched.taskId || needle, ...readResult};
          }
        }
      }
      return {tasks, ...(taskLog ? {taskLog} : {})};
    },
    async stopTask(sessionId, {taskId = null, stepIndex} = {}) {
      if (!Number.isInteger(stepIndex) || stepIndex < 0) {
        throw acpError('INVALID_INPUT', 'Missing valid stepIndex for background task stop', `${BG_TASK_STAGE}/stop`, undefined, {
          sessionId, notSubmitted: true,
        });
      }
      const targets = await findTargets(sessionId, {allowStartPrivate: false});
      const target = pickTarget(targets);
      if (!target) {
        throw acpError('NATIVE_OWNER_UNAVAILABLE', 'No Antigravity owner was found for this session', `${BG_TASK_STAGE}/stop`, undefined, {
          sessionId, taskId, stepIndex, notSubmitted: true,
        });
      }
      await cancelSteps(target.owner, sessionId, [stepIndex], {timeoutMs});
      onMutation?.(sessionId, target.owner);
      let refreshedRaw = [];
      let refreshedRow = target.row;
      if (typeof bgReader === 'function') {
        try {
          const [data, payload] = await Promise.all([
            read(target.owner, {timeoutMs}),
            bgReader(target.owner, {timeoutMs}),
          ]);
          const allMap = extractAllRunningTasksByConversation(payload);
          const activeBgMap = extractActiveBackgroundTasksByConversation(payload);
          refreshedRaw = allMap.get(sessionId) || [];
          if (data?.trajectorySummaries?.[sessionId]) {
            refreshedRow = normalizeCancelRow(data, sessionId, {
              activeBackgroundTasks: activeBgMap,
              allRunningTasks: allMap,
            });
          }
        } catch {}
      }
      return {
        stopped: true,
        stepIndex,
        tasks: classifyRunningTasksForRow(refreshedRow, refreshedRaw),
      };
    },
  };
}

function deleteOwnerCascade(owner, cascadeId, {timeoutMs = 10000} = {}) {
  if (typeof cascadeId !== 'string' || !cascadeId.trim()) {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing native Antigravity cascadeId', DELETE_STAGE, undefined, {notSubmitted: true}));
  }
  return postOwnerRpc(owner, DELETE_TRAJECTORY_PATH, {cascadeId: cascadeId.trim()}, {
    timeoutMs, stage: DELETE_STAGE, sessionId: cascadeId.trim(), authCode: 'NATIVE_AUTH_FAILED',
  });
}

function createNativeSessionDeleter({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  deleteCascade = deleteOwnerCascade, timeoutMs = 10000, getOwners, onMutation,
  read = readOwner, load = loadOwnerTrajectory} = {}) {
  return async sessionId => {
    const owners = getOwners
      ? await getOwners({allowStartPrivate: true, sessionId, forWrite: true})
      : discoverAliveOwners({daemonDir, isAlive, stage: `${DELETE_STAGE}/discover`});
    if (!owners || !owners.length) {
      throw acpError('NATIVE_OWNER_UNAVAILABLE', 'No Antigravity language_server is available to delete this chat',
        `${DELETE_STAGE}/discover`, undefined, {sessionId, notSubmitted: true});
    }
    if (owners.length !== 1) throw acpError('AMBIGUOUS_DESKTOP_OWNER', 'Cannot choose one AGY owner for deletion',
      DELETE_STAGE + '/discover', undefined, {sessionId, notSubmitted: true});
    const target = owners[0];
    const get = async () => {
      const data = await read(target);
      // Proto JSON can omit an empty summary map when deleting the last chat.
      if (!data || typeof data !== 'object' || Array.isArray(data) ||
          (Object.keys(data).length && (!data.trajectorySummaries || typeof data.trajectorySummaries !== 'object' ||
            Array.isArray(data.trajectorySummaries)))) {
        throw acpError('PROTOCOL_ERROR', 'Invalid AGY trajectory response', DELETE_STAGE + '/read', undefined, {sessionId});
      }
      return data.trajectorySummaries?.[sessionId];
    };
    let row = await get();
    if (!row) {
      await load(target, sessionId);
      row = await get();
    }
    if (!row) throw acpError('NATIVE_SESSION_NOT_FOUND', 'AGY could not load this conversation',
      DELETE_STAGE + '/load', undefined, {sessionId, notSubmitted: true});
    if (nativeStatus(row.status) !== 'idle') throw acpError(
      nativeStatus(row.status) === 'active' ? 'SESSION_BUSY' : 'UNKNOWN_SESSION_STATUS',
      'AGY did not confirm the conversation is idle', DELETE_STAGE + '/preflight', undefined,
      {sessionId, status: row.status, notSubmitted: true});
    await deleteCascade(target, sessionId, {timeoutMs});
    onMutation?.(sessionId, target);
    let remaining;
    try { remaining = await get(); }
    catch (cause) {
      throw acpError('DELETE_UNCONFIRMED', 'Cannot verify AGY deletion', DELETE_STAGE + '/verify', cause,
        {sessionId, outcomeUnknown: true});
    }
    if (remaining) throw acpError('DELETE_UNCONFIRMED', 'AGY still lists the deleted conversation',
      DELETE_STAGE + '/verify', undefined, {sessionId, outcomeUnknown: true});
    return {deleted: true};
  };
}

function forkOwnerConversation(owner, sourceCascadeId, {
  cwd = null,
  forkAtStepIndex = null,
  targetForkWorkspace = 'FORK_TARGET_CURRENT_WORKSPACE',
  timeoutMs = 15000,
} = {}) {
  if (typeof sourceCascadeId !== 'string' || !sourceCascadeId.trim()) {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing source Antigravity cascadeId for fork', FORK_STAGE, undefined, {notSubmitted: true}));
  }
  const payload = {
    sourceCascadeId: sourceCascadeId.trim(),
    targetForkWorkspace,
  };
  if (typeof cwd === 'string' && cwd.trim()) {
    payload.sourceWorkspaceUris = [pathToFileURL(cwd.trim()).href];
  }
  if (Number.isInteger(forkAtStepIndex) && forkAtStepIndex >= 0) {
    payload.forkAtStepIndex = forkAtStepIndex;
  }
  return postOwnerRpc(owner, FORK_CONVERSATION_PATH, payload, {
    timeoutMs, stage: FORK_STAGE, sessionId: sourceCascadeId.trim(), authCode: 'NATIVE_AUTH_FAILED',
  });
}

function createNativeSessionForker({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  forkConversation = forkOwnerConversation, timeoutMs = 15000, getOwners, onMutation} = {}) {
  return async (sessionId, {cwd = null, forkAtStepIndex = null, targetForkWorkspace = 'FORK_TARGET_CURRENT_WORKSPACE'} = {}) => {
    const owners = getOwners
      ? await getOwners({allowStartPrivate: true, sessionId, forWrite: true})
      : discoverAliveOwners({daemonDir, isAlive, stage: `${FORK_STAGE}/discover`});
    if (!owners || !owners.length) {
      throw acpError('NATIVE_OWNER_UNAVAILABLE', 'No Antigravity language_server is available to fork this chat',
        `${FORK_STAGE}/discover`, undefined, {sessionId, notSubmitted: true});
    }
    const target = owners[0];
    const res = await forkConversation(target, sessionId, {cwd, forkAtStepIndex, targetForkWorkspace, timeoutMs});
    const newCascadeId = typeof res?.newCascadeId === 'string' && res.newCascadeId.trim()
      ? res.newCascadeId.trim()
      : (typeof res?.newConversationId === 'string' && res.newConversationId.trim() ? res.newConversationId.trim() : null);
    if (!newCascadeId) {
      throw acpError('PROTOCOL_ERROR', 'Native AGY ForkConversation omitted newCascadeId', FORK_STAGE, undefined, {sessionId});
    }
    let resolvedCwd = cwd;
    if (typeof res?.newWorkspaceUri === 'string' && res.newWorkspaceUri.trim()) {
      try {
        const parsed = fileURLToPath(res.newWorkspaceUri.trim());
        if (path.isAbsolute(parsed)) resolvedCwd = parsed;
      } catch {}
    }
    onMutation?.(newCascadeId, target);
    return {
      sessionId: newCascadeId,
      cwd: resolvedCwd,
      projectId: typeof res?.newProjectId === 'string' && res.newProjectId.trim() ? res.newProjectId.trim() : null,
      forkedAtStepIndex: Number.isInteger(res?.forkedAtStepIndex) ? res.forkedAtStepIndex
        : (Number.isInteger(res?.forkedStepIndex) ? res.forkedStepIndex : null),
    };
  };
}

function revertOwnerCascadeStep(owner, cascadeId, stepIndex, {
  conversationOnly = false,
  suppressErrorStep = true,
  timeoutMs = 45000,
} = {}) {
  if (typeof cascadeId !== 'string' || !cascadeId.trim()) {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing Antigravity cascadeId for revert', REVERT_STAGE, undefined, {notSubmitted: true}));
  }
  if (!Number.isInteger(stepIndex) || stepIndex < 0) {
    return Promise.reject(acpError('INVALID_INPUT', 'Missing valid stepIndex for revert', REVERT_STAGE, undefined, {sessionId: cascadeId.trim(), notSubmitted: true}));
  }
  return postOwnerRpc(owner, REVERT_CASCADE_STEP_PATH, {
    cascadeId: cascadeId.trim(),
    stepIndex,
    conversationOnly: conversationOnly === true,
    suppressErrorStep: suppressErrorStep !== false,
  }, {
    timeoutMs, stage: REVERT_STAGE, sessionId: cascadeId.trim(), authCode: 'NATIVE_AUTH_FAILED',
  });
}

function createNativeSessionReverter({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  revertStep = revertOwnerCascadeStep, timeoutMs = 45000, getOwners, onMutation} = {}) {
  return async (sessionId, {stepIndex, conversationOnly = false, suppressErrorStep = true} = {}) => {
    const owners = getOwners
      ? await getOwners({allowStartPrivate: true, sessionId, forWrite: true})
      : discoverAliveOwners({daemonDir, isAlive, stage: `${REVERT_STAGE}/discover`});
    if (!owners || !owners.length) {
      throw acpError('NATIVE_OWNER_UNAVAILABLE', 'No Antigravity language_server is available to revert this chat',
        `${REVERT_STAGE}/discover`, undefined, {sessionId, notSubmitted: true});
    }
    const target = owners[0];
    const res = await revertStep(target, sessionId, stepIndex, {conversationOnly, suppressErrorStep, timeoutMs});
    onMutation?.(sessionId, target);
    return {
      reverted: true,
      stepIndex,
      sentAsPrompt: typeof res?.sentAsPrompt === 'string' ? res.sentAsPrompt : null,
    };
  };
}

function safeUriToPath(uri) {
  if (typeof uri !== 'string' || !uri.trim()) return null;
  const trimmed = uri.trim();
  if (trimmed.startsWith('file://')) {
    try { return fileURLToPath(trimmed); } catch { return trimmed; }
  }
  return trimmed;
}

function buildCompactUnifiedDiff(filePath, originalContent, modifiedContent, {maxChangedLines = 360} = {}) {
  const before = typeof originalContent === 'string' ? originalContent : '';
  const after = typeof modifiedContent === 'string' ? modifiedContent : '';
  const oldLines = before.length ? before.replace(/\r\n/g, '\n').split('\n') : [];
  const newLines = after.length ? after.replace(/\r\n/g, '\n').split('\n') : [];
  let prefix = 0;
  const minLen = Math.min(oldLines.length, newLines.length);
  while (prefix < minLen && oldLines[prefix] === newLines[prefix]) prefix++;
  let suffix = 0;
  while (
    suffix < oldLines.length - prefix &&
    suffix < newLines.length - prefix &&
    oldLines[oldLines.length - 1 - suffix] === newLines[newLines.length - 1 - suffix]
  ) {
    suffix++;
  }
  const removed = oldLines.slice(prefix, oldLines.length - suffix);
  const added = newLines.slice(prefix, newLines.length - suffix);
  const additions = added.length;
  const deletions = removed.length;
  if (additions === 0 && deletions === 0) {
    return {additions: 0, deletions: 0, unifiedDiff: '', truncated: false};
  }
  const ctxBeforeStart = Math.max(0, prefix - 3);
  const ctxAfterEnd = Math.min(newLines.length, newLines.length - suffix + 3);
  const ctxBefore = oldLines.slice(ctxBeforeStart, prefix);
  const ctxAfter = newLines.slice(newLines.length - suffix, ctxAfterEnd);
  const oldCount = ctxBefore.length + removed.length + ctxAfter.length;
  const newCount = ctxBefore.length + added.length + ctxAfter.length;
  const displayPath = filePath || 'file';
  const lines = [
    `--- a/${displayPath}`,
    `+++ b/${displayPath}`,
    `@@ -${ctxBeforeStart + 1},${oldCount} +${ctxBeforeStart + 1},${newCount} @@`,
  ];
  for (const l of ctxBefore) lines.push(` ${l}`);
  let emitted = 0;
  let truncated = false;
  for (const l of removed) {
    if (emitted >= maxChangedLines) { truncated = true; break; }
    lines.push(`-${l}`);
    emitted++;
  }
  for (const l of added) {
    if (emitted >= maxChangedLines) { truncated = true; break; }
    lines.push(`+${l}`);
    emitted++;
  }
  if (!truncated) {
    for (const l of ctxAfter) lines.push(` ${l}`);
  } else {
    lines.push(` ... (${additions} additions, ${deletions} deletions truncated)`);
  }
  return {additions, deletions, unifiedDiff: lines.join('\n'), truncated};
}

function normalizeArtifactSnapshots(rawSnapshots) {
  if (!Array.isArray(rawSnapshots)) return [];
  const out = [];
  for (const snap of rawSnapshots) {
    if (!snap || typeof snap !== 'object') continue;
    const uri = typeof snap.artifactAbsoluteUri === 'string' ? snap.artifactAbsoluteUri.trim()
      : (typeof snap.uri === 'string' ? snap.uri.trim() : '');
    const resolvedPath = safeUriToPath(uri);
    const name = typeof snap.artifactName === 'string' && snap.artifactName.trim()
      ? snap.artifactName.trim()
      : (resolvedPath ? path.basename(resolvedPath) : '');
    if (!resolvedPath && !name) continue;
    const content = typeof snap.content === 'string' ? snap.content : null;
    out.push({
      name: name || path.basename(resolvedPath),
      path: resolvedPath || name,
      ...(uri ? {uri} : {}),
      ...(snap.lastEdited ? {updatedAt: snap.lastEdited} : {}),
      ...(typeof snap.reviewState === 'string' ? {reviewState: snap.reviewState} : {}),
      sizeBytes: content != null ? Buffer.byteLength(content, 'utf8') : null,
      hasContent: content != null,
    });
  }
  return out;
}

function normalizeTrajectoryFileDiffs(rawDiffs) {
  if (!Array.isArray(rawDiffs)) return [];
  const out = [];
  for (const entry of rawDiffs) {
    if (!entry || typeof entry !== 'object') continue;
    if (entry.isNoop === true) continue;
    const uri = typeof entry.uri === 'string' ? entry.uri.trim()
      : (typeof entry.fileUri === 'string' ? entry.fileUri.trim() : '');
    const resolvedPath = safeUriToPath(uri) || (typeof entry.path === 'string' ? entry.path.trim() : null);
    if (!resolvedPath) continue;
    const orig = typeof entry.originalContent === 'string' ? entry.originalContent : '';
    const mod = typeof entry.modifiedContent === 'string' ? entry.modifiedContent : '';
    let status = 'modified';
    if (!orig && mod) status = 'added';
    else if (orig && !mod) status = 'deleted';
    const computed = buildCompactUnifiedDiff(resolvedPath, orig, mod);
    const additions = Number.isInteger(entry.additions) ? entry.additions : computed.additions;
    const deletions = Number.isInteger(entry.deletions) ? entry.deletions : computed.deletions;
    const unifiedDiff = typeof entry.unifiedDiff === 'string' && entry.unifiedDiff
      ? entry.unifiedDiff
      : computed.unifiedDiff;
    out.push({
      path: resolvedPath,
      ...(uri ? {uri} : {}),
      status,
      additions,
      deletions,
      isArtifactFile: entry.isArtifactFile === true,
      ...(Number.isInteger(entry.firstTouchedStepIndex) ? {firstStepIndex: entry.firstTouchedStepIndex} : {}),
      ...(Number.isInteger(entry.lastTouchedStepIndex) ? {lastStepIndex: entry.lastTouchedStepIndex} : {}),
      ...(entry.lastModifiedAt ? {updatedAt: entry.lastModifiedAt} : {}),
      unifiedDiff,
      truncated: computed.truncated,
    });
  }
  return out;
}

async function readOwnerArtifactsAndDiffs(owner, cascadeId, {stepIndex = null, timeoutMs = 10000} = {}) {
  if (typeof cascadeId !== 'string' || !cascadeId.trim()) {
    throw acpError('INVALID_INPUT', 'Missing Antigravity cascadeId for artifacts read', ARTIFACTS_STAGE, undefined, {notSubmitted: true});
  }
  const cleanId = cascadeId.trim();
  const tasks = [
    postOwnerRpc(owner, GET_ARTIFACT_SNAPSHOTS_PATH, {cascadeId: cleanId}, {
      timeoutMs, stage: `${ARTIFACTS_STAGE}/snapshots`, sessionId: cleanId, authCode: 'NATIVE_AUTH_FAILED',
    }),
    Number.isInteger(stepIndex) && stepIndex >= 0
      ? postOwnerRpc(owner, GET_TURN_DIFF_PATH, {conversationId: cleanId, stepIndex}, {
        timeoutMs, stage: `${ARTIFACTS_STAGE}/turn-diff`, sessionId: cleanId, authCode: 'NATIVE_AUTH_FAILED',
      })
      : postOwnerRpc(owner, GET_TRAJECTORY_FILE_DIFFS_PATH, {conversationId: cleanId}, {
        timeoutMs, stage: `${ARTIFACTS_STAGE}/diffs`, sessionId: cleanId, authCode: 'NATIVE_AUTH_FAILED', maxBytes: STEPS_MAX_BYTES,
      }),
  ];
  const [snapRes, diffRes] = await Promise.allSettled(tasks);
  if (snapRes.status === 'rejected' && diffRes.status === 'rejected') {
    const primary = snapRes.reason;
    (primary.suppressed ||= []).push(diffRes.reason);
    throw primary;
  }
  const partialErrors = [];
  const artifacts = snapRes.status === 'fulfilled'
    ? normalizeArtifactSnapshots(snapRes.value?.artifactSnapshots)
    : (partialErrors.push({stage: 'snapshots', message: snapRes.reason?.message || 'snapshots failed'}), []);
  const rawDiffs = diffRes.status === 'fulfilled'
    ? (diffRes.value?.diffs || diffRes.value?.fileDiffs || [])
    : (partialErrors.push({stage: 'diffs', message: diffRes.reason?.message || 'diffs failed'}), []);
  const diffs = normalizeTrajectoryFileDiffs(rawDiffs);
  const totalAdditions = Number.isInteger(diffRes.value?.totalAdditions)
    ? diffRes.value.totalAdditions
    : diffs.reduce((acc, d) => acc + (d.additions || 0), 0);
  const totalDeletions = Number.isInteger(diffRes.value?.totalDeletions)
    ? diffRes.value.totalDeletions
    : diffs.reduce((acc, d) => acc + (d.deletions || 0), 0);
  return {
    artifacts,
    diffs,
    totalAdditions,
    totalDeletions,
    ...(partialErrors.length ? {partialErrors} : {}),
  };
}

function createNativeArtifactsReader({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  readArtifactsAndDiffs = readOwnerArtifactsAndDiffs, timeoutMs = 10000, getOwners} = {}) {
  return async (sessionId, {stepIndex = null} = {}) => {
    const owners = getOwners
      ? await getOwners({allowStartPrivate: true, sessionId, forWrite: false})
      : discoverAliveOwners({daemonDir, isAlive, stage: `${ARTIFACTS_STAGE}/discover`});
    if (!owners || !owners.length) {
      throw acpError('NATIVE_OWNER_UNAVAILABLE', 'No Antigravity language_server is available to read artifacts',
        `${ARTIFACTS_STAGE}/discover`, undefined, {sessionId, notSubmitted: true});
    }
    return readArtifactsAndDiffs(owners[0], sessionId, {stepIndex, timeoutMs});
  };
}

async function readOwnerAutocompleteCatalog(owner, {cascadeId = null, cwd = null, timeoutMs = 5000} = {}) {
  const workspaceUris = typeof cwd === 'string' && cwd.trim() && path.isAbsolute(cwd.trim())
    ? [pathToFileURL(cwd.trim()).href]
    : [];
  const [slashRes, workflowRes, skillsRes, rulesRes] = await Promise.allSettled([
    postOwnerRpc(owner, GET_SLASH_COMMANDS_PATH, {
      ...(cascadeId ? {cascadeId} : {}),
      ...(workspaceUris.length ? {workspaceUris} : {}),
    }, {timeoutMs, stage: `${AUTOCOMPLETE_STAGE}/slash`, authCode: 'NATIVE_AUTH_FAILED'}),
    postOwnerRpc(owner, GET_ALL_WORKFLOWS_PATH, {
      ...(workspaceUris.length ? {workspaceUris} : {}),
    }, {timeoutMs, stage: `${AUTOCOMPLETE_STAGE}/workflows`, authCode: 'NATIVE_AUTH_FAILED'}),
    postOwnerRpc(owner, GET_ALL_SKILLS_PATH, {
      ...(workspaceUris.length ? {workspaceUris} : {}),
    }, {timeoutMs, stage: `${AUTOCOMPLETE_STAGE}/skills`, authCode: 'NATIVE_AUTH_FAILED'}),
    postOwnerRpc(owner, GET_ALL_RULES_PATH, {
      ...(workspaceUris.length ? {workspaceUris} : {}),
    }, {timeoutMs, stage: `${AUTOCOMPLETE_STAGE}/rules`, authCode: 'NATIVE_AUTH_FAILED'}),
  ]);
  const allRejected = [slashRes, workflowRes, skillsRes, rulesRes].every(r => r.status === 'rejected');
  if (allRejected) {
    const primary = slashRes.reason;
    (primary.suppressed ||= []).push(workflowRes.reason, skillsRes.reason, rulesRes.reason);
    throw primary;
  }
  const commandMap = new Map();
  const addCommand = (rawName, description, source, filePath = null) => {
    const clean = String(rawName || '').trim().replace(/^\/+/, '');
    if (!clean) return;
    const key = clean.toLowerCase();
    if (!commandMap.has(key)) {
      commandMap.set(key, {
        name: clean,
        description: typeof description === 'string' && description.trim() ? description.trim() : null,
        source,
        ...(filePath ? {path: filePath} : {}),
      });
    }
  };
  if (slashRes.status === 'fulfilled' && Array.isArray(slashRes.value?.commands)) {
    for (const c of slashRes.value.commands) {
      if (!c || typeof c !== 'object') continue;
      addCommand(c.name || c.info?.name || c.title, c.description || c.instructions || c.info?.description, 'slash');
    }
  }
  if (workflowRes.status === 'fulfilled' && Array.isArray(workflowRes.value?.workflows)) {
    for (const w of workflowRes.value.workflows) {
      if (!w || typeof w !== 'object') continue;
      const wPath = safeUriToPath(w.uri || w.path || w.filePath);
      const fallbackName = wPath ? path.basename(wPath, path.extname(wPath)) : '';
      addCommand(w.name || w.title || fallbackName, w.description || w.summary, 'workflow', wPath);
    }
  }
  const skillMap = new Map();
  const addSkill = (rawName, displayName, description, filePath, scope) => {
    const clean = String(rawName || '').trim();
    if (!clean) return;
    const key = clean.toLowerCase();
    if (!skillMap.has(key)) {
      skillMap.set(key, {
        name: clean,
        displayName: typeof displayName === 'string' && displayName.trim() ? displayName.trim() : clean,
        description: typeof description === 'string' && description.trim() ? description.trim() : null,
        path: filePath || null,
        scope,
      });
    }
  };
  if (skillsRes.status === 'fulfilled' && Array.isArray(skillsRes.value?.skills)) {
    for (const sk of skillsRes.value.skills) {
      if (!sk || typeof sk !== 'object') continue;
      const skPath = safeUriToPath(sk.path || sk.uri || sk.skillPath || sk.filePath);
      const name = sk.name || sk.id || (skPath ? path.basename(path.dirname(skPath)) : '');
      addSkill(name, sk.displayName || sk.title || name, sk.description, skPath, 'skill');
    }
  }
  const rules = [];
  if (rulesRes.status === 'fulfilled' && Array.isArray(rulesRes.value?.memories)) {
    for (const r of rulesRes.value.memories) {
      if (!r || typeof r !== 'object') continue;
      const rPath = safeUriToPath(r.uri || r.path || r.filePath);
      const name = String(r.name || r.title || (rPath ? path.basename(rPath) : '')).trim();
      if (!name) continue;
      rules.push({
        name,
        description: typeof r.description === 'string' && r.description.trim() ? r.description.trim() : null,
        path: rPath || null,
      });
    }
  }
  return {
    commands: [...commandMap.values()],
    skills: [...skillMap.values()],
    rules,
  };
}

async function searchOwnerFiles(owner, {query = '', cwd = null, conversationId = null, maxResults = 30, timeoutMs = 4000} = {}) {
  const payload = {
    query: String(query || ''),
    maxResults: Math.min(Math.max(1, Number(maxResults) || 30), 100),
    includeDirectories: false,
    userInitiated: true,
  };
  if (typeof cwd === 'string' && cwd.trim() && path.isAbsolute(cwd.trim())) {
    payload.workspaceUri = pathToFileURL(cwd.trim()).href;
  }
  if (typeof conversationId === 'string' && conversationId.trim()) {
    payload.conversationId = conversationId.trim();
  }
  const res = await postOwnerRpc(owner, SEARCH_FILES_PATH, payload, {
    timeoutMs, stage: `${AUTOCOMPLETE_STAGE}/search-files`, authCode: 'NATIVE_AUTH_FAILED',
  });
  const rawList = Array.isArray(res?.matches) ? res.matches : (Array.isArray(res?.results) ? res.results : []);
  const files = [];
  const seen = new Set();
  for (const item of rawList) {
    if (!item || typeof item !== 'object') continue;
    if (item.isDirectory === true) continue;
    const rel = typeof item.relativePath === 'string' && item.relativePath.trim() ? item.relativePath.trim() : null;
    const abs = safeUriToPath(item.path || item.uri);
    const chosen = rel || (abs && cwd && abs.startsWith(cwd + path.sep) ? path.relative(cwd, abs) : abs);
    if (!chosen || seen.has(chosen)) continue;
    seen.add(chosen);
    files.push({
      path: chosen,
      root: cwd || '',
      fileName: path.basename(chosen),
      ...(abs ? {absolutePath: abs} : {}),
    });
  }
  return {files, truncated: res?.truncated === true};
}

function createNativeAutocompleteReader({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  readCatalog = readOwnerAutocompleteCatalog, timeoutMs = 5000, getOwners} = {}) {
  return async ({sessionId = null, cwd = null} = {}) => {
    const owners = getOwners
      ? await getOwners({allowStartPrivate: true, sessionId, forWrite: false})
      : discoverAliveOwners({daemonDir, isAlive, stage: `${AUTOCOMPLETE_STAGE}/discover`});
    if (!owners || !owners.length) {
      throw acpError('NATIVE_OWNER_UNAVAILABLE', 'No Antigravity language_server is available for autocomplete',
        `${AUTOCOMPLETE_STAGE}/discover`, undefined, {notSubmitted: true});
    }
    return readCatalog(owners[0], {cascadeId: sessionId, cwd, timeoutMs});
  };
}

function createNativeFileSearcher({appDataDir = 'antigravity-cli', home = os.homedir(),
  daemonDir = path.join(home, '.gemini', appDataDir, 'daemon'), isAlive = pid => process.kill(pid, 0),
  searchFiles = searchOwnerFiles, timeoutMs = 4000, getOwners} = {}) {
  return async ({query = '', cwd = null, sessionId = null, maxResults = 30} = {}) => {
    const owners = getOwners
      ? await getOwners({allowStartPrivate: true, sessionId, forWrite: false})
      : discoverAliveOwners({daemonDir, isAlive, stage: `${AUTOCOMPLETE_STAGE}/discover`});
    if (!owners || !owners.length) {
      throw acpError('NATIVE_OWNER_UNAVAILABLE', 'No Antigravity language_server is available to search files',
        `${AUTOCOMPLETE_STAGE}/discover`, undefined, {notSubmitted: true});
    }
    return searchFiles(owners[0], {query, cwd, conversationId: sessionId, maxResults, timeoutMs});
  };
}

module.exports = {
  createNativeCatalogReader, createNativeCanceller, createNativeStepReader, createNativeInteractionResponder,
  createNativeSessionStarter, createNativeMessageSender, createNativeBackgroundTaskController,
  createNativeSessionDeleter, createNativeSessionForker, createNativeSessionReverter,
  createNativeArtifactsReader, createNativeAutocompleteReader, createNativeFileSearcher,
  resolveDesktopPlanModel, resolveLowEffortPredictionModel, callOwnerModelResponse,
  normalizeNativeCatalog, normalizeCancelRow, normalizeWaitingSteps, buildCascadeUserInteraction,
  normalizeArtifactSnapshots, normalizeTrajectoryFileDiffs, buildCompactUnifiedDiff,
  nativeStatus, readOwner, readOwnerBackgroundTasks, extractActiveBackgroundConversationIds,
  extractActiveBackgroundTasksByConversation, extractAllRunningTasksByConversation,
  classifyRunningTasksForRow, filterAwaitedBackgroundTasksForRow,
  isTruthyDaemonFlag, isStandingDaemonCommand, isDaemonBackgroundTaskEntry,
  readOwnerSteps, readOwnerModelConfigs, readOwnerUserStatus, readOwnerQuotaSummary,
  normalizeNativeQuotaSummary, normalizeNativeModels, resolveNativeModelIdFromEnum, loadOwnerTrajectory,
  openConnectStream, subscribeOwnerSummaries, subscribeOwnerAgentState, startOwnerCascade, sendOwnerMessage,
  deleteOwnerCascade, forkOwnerConversation, revertOwnerCascadeStep,
  readOwnerArtifactsAndDiffs, readOwnerAutocompleteCatalog, searchOwnerFiles,
  createAnnotationWriter, nativeReadState,
  cancelOwnerCascade, cancelOwnerCascadeSteps, respondOwnerInteraction, discoverAliveOwners,
};
