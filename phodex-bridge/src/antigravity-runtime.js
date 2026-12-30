// Adapts official agy ACP sessions to the phone protocol. Opt-in via REMODEX_AGY_BIN.
// Native history is discovered and replayed through the official ACP protocol.
const fs = require('node:fs');
const path = require('node:path');
const {fileURLToPath} = require('node:url');
const {randomUUID, createHash} = require('node:crypto');
const {constants: bufferConstants} = require('node:buffer');
const {AntigravityAcpClient} = require('./antigravity-acp-client');
const {acpError} = require('./acp-stdio-client');
const {createAntigravityAccount} = require('./antigravity-account');
const {diagnostic} = require('./ai-session-rpc');
const {createHistoryReplay, reconcileHistory} = require('./antigravity-history');
const {createAntigravityPredictor} = require('./antigravity-prediction');
const {createAntigravityTokenUsage} = require('./antigravity-token-usage');
const {
  createNativeCatalogReader, createNativeCanceller, createNativeStepReader, createNativeInteractionResponder,
  createNativeSessionStarter, createNativeMessageSender, createNativeBackgroundTaskController,
  createNativeSessionDeleter, createNativeSessionForker, createNativeSessionReverter,
  createNativeArtifactsReader, createNativeAutocompleteReader, createNativeFileSearcher,
  subscribeOwnerSummaries, subscribeOwnerAgentState, readOwnerUserStatus, createAnnotationWriter, nativeReadState,
  readOwnerQuotaSummary, readOwnerModelConfigs, normalizeNativeQuotaSummary, normalizeNativeModels,
  resolveNativeModelIdFromEnum, resolveDesktopPlanModel, resolveLowEffortPredictionModel, callOwnerModelResponse,
  isTruthyDaemonFlag, isStandingDaemonCommand,
} = require('./antigravity-native-catalog');
const {createLanguageServerManager} = require('./antigravity-ls-manager');
const os = require('node:os');
const PREFIX = 'antigravity:';
const MODEL_PREFIX = 'antigravity/';
const APPROVAL_PREFIX = 'antigravity-approval:';
const AGY_PINNED_SECTION_ID = '01984de2-8f74-7c91-a3b2-5c5e937cf318';
const HISTORY_FORMAT_VERSION = 10;
const INITIAL_HISTORY_STEP_WINDOW = 180;
const OLDER_HISTORY_STEP_CHUNK = 240;
const MAX_INCREMENTAL_TAIL_GAP_STEPS = 400;

function parseStepTurnIndex(turnId) {
  if (typeof turnId !== 'string') return null;
  const match = /:step:(\d+)$/.exec(turnId);
  return match ? Number(match[1]) : null;
}

function cleanCompletedTurnItems(items) {
  if (!Array.isArray(items)) return [];
  return items
    .filter(it => it && it.type !== 'plan')
    .map(it => (it.status === 'inProgress' && it.type !== 'userMessage' ? {...it, status: 'completed'} : it));
}

const NON_TERMINAL_CORTEX_STEP_STATUSES = new Set([
  'CORTEX_STEP_STATUS_RUNNING',
  'CORTEX_STEP_STATUS_GENERATING',
  'CORTEX_STEP_STATUS_PENDING',
  'CORTEX_STEP_STATUS_QUEUED',
  'CORTEX_STEP_STATUS_WAITING',
]);

const BYPASSABLE_WORK_STEP_TYPES = new Set([
  'CORTEX_STEP_TYPE_RUN_COMMAND',
  'CORTEX_STEP_TYPE_CODE_ACTION',
  'CORTEX_STEP_TYPE_VIEW_FILE',
  'CORTEX_STEP_TYPE_LIST_DIRECTORY',
  'CORTEX_STEP_TYPE_GREP_SEARCH',
  'CORTEX_STEP_TYPE_FIND',
  'CORTEX_STEP_TYPE_SEARCH_WEB',
  'CORTEX_STEP_TYPE_MCP_TOOL',
  'CORTEX_STEP_TYPE_GENERIC',
]);

const MAX_ORPHAN_BG_TRAILING_STEPS = 15;

function isNonTerminalCortexStep(step) {
  return Boolean(step && NON_TERMINAL_CORTEX_STEP_STATUSES.has(step.status));
}

function collectDaemonStepIndices(row, extraTasks = null) {
  const out = new Set();
  if (Array.isArray(row?.daemonTaskStepIndices)) {
    for (const idx of row.daemonTaskStepIndices) {
      if (Number.isInteger(idx)) out.add(idx);
    }
  }
  for (const list of [row?.runningTasks, extraTasks]) {
    if (!Array.isArray(list)) continue;
    for (const t of list) {
      if (t?.isDaemon && Number.isInteger(t.stepIndex)) out.add(t.stepIndex);
    }
  }
  return out;
}

function isDaemonCortexStep(step, daemonStepSet = null, stepIndex = null) {
  if (!step || typeof step !== 'object') return false;
  if (daemonStepSet && Number.isInteger(stepIndex) && daemonStepSet.has(stepIndex)) return true;
  if (isTruthyDaemonFlag(step.taskDetails?.isDaemon)) return true;
  if (isTruthyDaemonFlag(step.runCommand?.isDaemon)) return true;
  if (isTruthyDaemonFlag(step.schedule?.isDaemon)) return true;
  if (isTruthyDaemonFlag(step.generic?.args?.IsDaemon) || isTruthyDaemonFlag(step.generic?.args?.isDaemon)) return true;
  const rawArgsJson = step.metadata?.toolCall?.argumentsJson;
  if (typeof rawArgsJson === 'string' && /isdaemon/i.test(rawArgsJson)) {
    try {
      const parsed = JSON.parse(rawArgsJson);
      if (isTruthyDaemonFlag(parsed?.IsDaemon) || isTruthyDaemonFlag(parsed?.isDaemon)) return true;
    } catch {}
  }
  const toolName = typeof step.metadata?.toolCall?.name === 'string' ? step.metadata.toolCall.name.trim() : '';
  const isCommandStep = step.type === 'CORTEX_STEP_TYPE_RUN_COMMAND' ||
    (step.type === 'CORTEX_STEP_TYPE_GENERIC' && (!toolName || toolName === 'run_command'));
  if (isCommandStep && isNonTerminalCortexStep(step)) {
    const cmd = step.runCommand?.commandLine || step.runCommand?.proposedCommandLine ||
      step.generic?.args?.CommandLine || step.generic?.args?.commandLine ||
      step.taskDetails?.description || '';
    if (isStandingDaemonCommand(cmd, toolName || 'run_command')) return true;
  }
  return false;
}

function isBlockingNonTerminalCortexStep(step, daemonStepSet = null, stepIndex = null) {
  return isNonTerminalCortexStep(step) && !isDaemonCortexStep(step, daemonStepSet, stepIndex);
}

function isDaemonDetachedStep(step, daemonStepSet = null, stepIndex = null) {
  return isDaemonCortexStep(step, daemonStepSet, stepIndex) && Boolean(step?.taskDetails?.movedToBackgroundAt);
}

function isStepBypassedBySubsequentWork(steps, idx, totalStepCount = null, fetchOffset = 0) {
  if (!Array.isArray(steps) || idx < 0 || idx >= steps.length) return false;
  const absIdx = fetchOffset + idx;
  const stepsAfter = Number.isInteger(totalStepCount)
    ? (totalStepCount - 1 - absIdx)
    : (steps.length - 1 - idx);
  if (stepsAfter > MAX_ORPHAN_BG_TRAILING_STEPS) return true;
  let sawLaterPlanner = false;
  for (let j = idx + 1; j < steps.length; j++) {
    const next = steps[j];
    if (!next || typeof next !== 'object' || isNonTerminalCortexStep(next)) continue;
    if (next.type === 'CORTEX_STEP_TYPE_PLANNER_RESPONSE') {
      sawLaterPlanner = true;
      continue;
    }
    if (!sawLaterPlanner) continue;
    if (BYPASSABLE_WORK_STEP_TYPES.has(next.type)) {
      const toolName = next.type === 'CORTEX_STEP_TYPE_GENERIC' ? next?.metadata?.toolCall?.name : null;
      if (toolName === 'update_focus' || toolName === 'update_steps') continue;
      return true;
    }
  }
  return false;
}

function hasConcludedAllStepsInSlice(steps, cwd, {fetchOffset = 0, daemonStepSet = null} = {}) {
  if (!Array.isArray(steps) || !steps.length) return false;
  let planIdx = -1;
  let planResult = null;
  for (let i = steps.length - 1; i >= 0; i--) {
    const st = steps[i];
    if (st?.type !== 'CORTEX_STEP_TYPE_GENERIC') continue;
    const classified = classifyAgyGenericStep(st, cwd);
    if (classified?.kind === 'plan' && Array.isArray(classified.plan) && classified.plan.length > 0) {
      planIdx = i;
      planResult = classified.plan;
      break;
    }
  }
  if (planIdx === -1 || !planResult.every(item => item.status === 'completed')) return false;
  let sawTerminalPlannerAfter = false;
  for (let i = planIdx + 1; i < steps.length; i++) {
    const st = steps[i];
    if (!st || typeof st !== 'object') continue;
    if (isBlockingNonTerminalCortexStep(st, daemonStepSet, fetchOffset + i)) return false;
    if (st.type === 'CORTEX_STEP_TYPE_PLANNER_RESPONSE') sawTerminalPlannerAfter = true;
  }
  return sawTerminalPlannerAfter || planIdx === steps.length - 1;
}

function hasAwaitedNonTerminalStep(steps, fetchOffset = 0, totalStepCount = null, daemonStepSet = null) {
  if (!Array.isArray(steps) || !steps.length) return false;
  for (let i = 0; i < steps.length; i++) {
    if (!isBlockingNonTerminalCortexStep(steps[i], daemonStepSet, fetchOffset + i)) continue;
    if (!isStepBypassedBySubsequentWork(steps, i, totalStepCount, fetchOffset)) return true;
  }
  return false;
}

function isRecentPlanHandoffPending(steps, nowMs = Date.now()) {
  if (!Array.isArray(steps) || !steps.length) return false;
  for (let i = steps.length - 1; i >= 0; i--) {
    const step = steps[i];
    if (!step || typeof step !== 'object') continue;
    if (step.type !== 'CORTEX_STEP_TYPE_GENERIC' || step?.metadata?.toolCall?.name !== 'exit_plan_mode') {
      return false;
    }
    const ts = parseStepTimestampMs(step.metadata?.completedAt)
      ?? parseStepTimestampMs(step.metadata?.finishedGeneratingAt)
      ?? parseStepTimestampMs(step.metadata?.createdAt);
    return ts != null && (nowMs - ts) < 2500;
  }
  return false;
}

function parseStepTimestampMs(value) {
  if (typeof value === 'number' && Number.isFinite(value) && value > 0) {
    return value < 100_000_000_000 ? Math.round(value * 1000) : Math.round(value);
  }
  if (typeof value === 'string' && value) {
    const parsed = Date.parse(value);
    if (Number.isFinite(parsed)) return parsed;
  }
  return null;
}

function uriToDisplayPath(uri, cwd) {
  if (typeof uri !== 'string' || !uri) return null;
  let full = uri;
  if (uri.startsWith('file://')) {
    try { full = fileURLToPath(uri); } catch {}
  }
  if (cwd && path.isAbsolute(cwd) && path.isAbsolute(full)) {
    const rel = path.relative(cwd, full);
    if (rel && !rel.startsWith('..') && !path.isAbsolute(rel)) return rel;
  }
  return full;
}

function parseAgyStepsChecklist(renderInfo) {
  const md = typeof renderInfo?.markdown === 'string' ? renderInfo.markdown : '';
  if (!md) return null;
  const plan = [];
  for (const line of md.split('\n')) {
    const m = /^\s*-\s*\[(x|X|>| |-|!)\]\s+(.+?)\s*$/.exec(line);
    if (!m) continue;
    const mark = m[1];
    const status = (mark === 'x' || mark === 'X') ? 'completed' : mark === '>' ? 'inProgress' : 'pending';
    plan.push({step: m[2], status});
  }
  if (!plan.length) return null;
  return {
    explanation: typeof renderInfo.title === 'string' && renderInfo.title ? renderInfo.title : '',
    plan,
    text: md.trim(),
  };
}

function formatTitleParts(parts) {
  if (!Array.isArray(parts)) return '';
  return parts.map(p => {
    if (typeof p === 'string') return p;
    if (!p || typeof p !== 'object') return '';
    return p.text || p.code || p.label || (p.filePath ? path.basename(String(p.filePath)) : '') || '';
  }).filter(Boolean).join(' ').trim();
}

function classifyAgyGenericStep(step, cwd) {
  const renderInfo = step?.generic?.result?.stepRenderInfo || step?.generic?.stepRenderInfo || null;
  if (renderInfo && typeof renderInfo === 'object') {
    const checklist = parseAgyStepsChecklist(renderInfo);
    if (checklist) return {kind: 'plan', ...checklist};
    if (renderInfo.hidden && typeof renderInfo.title === 'string' && renderInfo.title.trim()) {
      return {kind: 'focus', title: renderInfo.title.trim()};
    }
    if (renderInfo.hidden) return null;
    const prefix = typeof renderInfo.titlePrefix === 'string' ? renderInfo.titlePrefix.trim() : '';
    const parts = formatTitleParts(renderInfo.titleParts);
    const label = [prefix, parts].filter(Boolean).join(' ').trim()
      || (typeof renderInfo.title === 'string' ? renderInfo.title.trim() : '');
    return label ? {kind: 'tool', label} : null;
  }
  const tc = step?.metadata?.toolCall;
  if (!tc || typeof tc !== 'object' || typeof tc.name !== 'string' || !tc.name.trim()) return null;
  const toolName = tc.name.trim();
  let args = {};
  if (typeof tc.argumentsJson === 'string' && tc.argumentsJson.trim()) {
    try {
      const parsed = JSON.parse(tc.argumentsJson);
      if (parsed && typeof parsed === 'object') args = parsed;
    } catch {}
  }
  if (toolName === 'update_focus') {
    const title = typeof args.focus === 'string' ? args.focus.trim() : '';
    return title ? {kind: 'focus', title} : null;
  }
  if (toolName === 'update_steps' && Array.isArray(args.steps)) {
    const plan = args.steps
      .filter(st => st && typeof st === 'object' && typeof st.title === 'string' && st.title.trim())
      .map(st => ({
        step: st.title.trim(),
        status: st.status === 'done' || st.status === 'completed' ? 'completed'
          : st.status === 'in_progress' || st.status === 'inProgress' ? 'inProgress' : 'pending',
      }));
    if (plan.length) {
      return {kind: 'plan', explanation: '', plan, text: ''};
    }
  }
  if (toolName === 'exit_plan_mode') {
    return {kind: 'focus', title: '正在切换至执行阶段…'};
  }
  if (toolName === 'run_command') {
    const command = (typeof args.CommandLine === 'string' && args.CommandLine.trim())
      || (typeof args.command === 'string' && args.command.trim())
      || (typeof args.toolSummary === 'string' && args.toolSummary.trim())
      || 'run_command';
    const rawProgress = typeof step?.taskDetails?.progress === 'string' && step.taskDetails.progress
      ? step.taskDetails.progress
      : undefined;
    const output = rawProgress != null && rawProgress.length > 65536
      ? rawProgress.slice(0, 65536) + '\n...[truncated]'
      : rawProgress;
    return {kind: 'command', command, ...(output != null ? {output} : {})};
  }
  const targetPath = args.Path || args.AbsolutePath || args.DirectoryPath || args.SearchPath || args.ScriptPath;
  const displayPath = targetPath ? uriToDisplayPath(String(targetPath), cwd) : null;
  const detail = (typeof args.Role === 'string' && args.Role.trim())
    || (typeof args.toolSummary === 'string' && args.toolSummary.trim())
    || (typeof args.Description === 'string' && args.Description.trim())
    || (typeof args.query === 'string' && args.query.trim())
    || displayPath
    || '';
  const label = detail ? `${toolName} ${detail}` : toolName;
  return {kind: 'tool', label};
}

function extractAgyCodeAction(step, cwd) {
  const ca = step?.codeAction;
  if (!ca || typeof ca !== 'object') return null;
  const spec = ca.actionSpec || {};
  const edit = ca.actionResult?.edit || {};
  const uri = edit.absoluteUri || spec.createFile?.path?.absoluteUri || spec.editFile?.path?.absoluteUri || spec.command?.absoluteUri || null;
  const displayPath = uriToDisplayPath(uri, cwd);
  if (!displayPath) return null;
  const kind = spec.createFile ? 'add' : 'update';
  const additions = Number.isInteger(ca.diffStats?.additions) ? ca.diffStats.additions : undefined;
  const deletions = Number.isInteger(ca.diffStats?.deletions) ? ca.diffStats.deletions : undefined;
  return {
    path: displayPath,
    kind,
    ...(additions != null ? {additions} : {}),
    ...(deletions != null ? {deletions} : {}),
  };
}

function formatAgySimpleToolCommand(step, cwd) {
  if (step.type === 'CORTEX_STEP_TYPE_VIEW_FILE' && step.viewFile) {
    const p = uriToDisplayPath(step.viewFile.absolutePathUri, cwd);
    if (!p) return null;
    const range = Number.isInteger(step.viewFile.startLine) && Number.isInteger(step.viewFile.endLine)
      ? ` L${step.viewFile.startLine}-${step.viewFile.endLine}`
      : '';
    return `view_file ${p}${range}`;
  }
  if (step.type === 'CORTEX_STEP_TYPE_LIST_DIRECTORY' && step.listDirectory) {
    const p = uriToDisplayPath(step.listDirectory.directoryPathUri || step.listDirectory.absolutePathUri, cwd) || '.';
    return `ls ${p}`;
  }
  if (step.type === 'CORTEX_STEP_TYPE_GREP_SEARCH' && step.grepSearch) {
    const q = step.grepSearch.query || step.grepSearch.pattern || '';
    return q ? `grep ${q}` : 'grep search';
  }
  if (step.type === 'CORTEX_STEP_TYPE_FIND' && step.find) {
    const q = step.find.pattern || step.find.query || '';
    return q ? `find ${q}` : 'find files';
  }
  if (step.type === 'CORTEX_STEP_TYPE_SEARCH_WEB' && step.searchWeb) {
    const q = step.searchWeb.query || '';
    return q ? `web_search ${q}` : 'web_search';
  }
  if (step.type === 'CORTEX_STEP_TYPE_MCP_TOOL' && step.mcpTool) {
    const name = step.mcpTool.toolName || step.mcpTool.name || 'tool';
    return `mcp ${name}`;
  }
  return null;
}

const HAS_CJK_RE = /[\u3400-\u9FFF\uF900-\uFAFF]/;
const AGY_SYSTEM_MESSAGE_HEADER =
  'The following is a <SYSTEM_MESSAGE> not actually sent by the user. It is provided by the system as important information to pay attention to.';
const AGY_SYSTEM_MESSAGE_STREAM_PREFIX = 'The following is a <SYSTEM_MESSAGE>';
const AGY_ROLE_LINE_RE = /^(?:用户|User|USER)$/;

function sanitizeAgyAssistantReply(raw) {
  if (typeof raw !== 'string' || !raw) return {text: '', leaked: false};
  if (!raw.includes('<SYSTEM_MESSAGE')) return {text: raw, leaked: false};

  let inFence = false;
  let fenceMarker = null;
  let fenceLength = 0;
  let prevLineOffset = 0;
  let prevLineTrimmedRight = '';
  let prevLineInFence = true;

  let offset = 0;
  while (offset <= raw.length) {
    const nl = raw.indexOf('\n', offset);
    const lineEnd = nl === -1 ? raw.length : nl;
    const rawLine = raw.slice(offset, lineEnd);
    const lineTrimmedRight = rawLine.replace(/\r$/, '');
    const lineStartInFence = inFence;

    const trimmedStart = lineTrimmedRight.trimStart();
    let markerChar = null;
    if (trimmedStart.startsWith('```')) markerChar = '`';
    else if (trimmedStart.startsWith('~~~')) markerChar = '~';
    if (markerChar !== null) {
      let runLen = 0;
      while (runLen < trimmedStart.length && trimmedStart[runLen] === markerChar) runLen++;
      if (!inFence && runLen >= 3) {
        inFence = true;
        fenceMarker = markerChar;
        fenceLength = runLen;
      } else if (inFence && markerChar === fenceMarker && runLen >= fenceLength) {
        inFence = false;
        fenceMarker = null;
        fenceLength = 0;
      }
    }

    if (!lineStartInFence) {
      if (lineTrimmedRight === AGY_SYSTEM_MESSAGE_HEADER || lineTrimmedRight.startsWith(AGY_SYSTEM_MESSAGE_HEADER)) {
        const cutOffset = (!prevLineInFence && AGY_ROLE_LINE_RE.test(prevLineTrimmedRight))
          ? prevLineOffset
          : offset;
        return {text: raw.slice(0, cutOffset).trimEnd(), leaked: true};
      }
      const isLastLine = nl === -1;
      if (
        isLastLine &&
        lineTrimmedRight.length >= AGY_SYSTEM_MESSAGE_STREAM_PREFIX.length - 1 &&
        AGY_SYSTEM_MESSAGE_HEADER.startsWith(lineTrimmedRight)
      ) {
        const cutOffset = (!prevLineInFence && AGY_ROLE_LINE_RE.test(prevLineTrimmedRight))
          ? prevLineOffset
          : offset;
        return {text: raw.slice(0, cutOffset).trimEnd(), leaked: false};
      }
    }

    prevLineOffset = offset;
    prevLineTrimmedRight = lineTrimmedRight;
    prevLineInFence = lineStartInFence;
    if (nl === -1) break;
    offset = nl + 1;
  }

  return {text: raw, leaked: false};
}

// Title creation must not invoke Codex for an AGY conversation or include upload metadata.
function agyTitleSeed(text) {
  const line = String(text || '').split(/(?:^|\n)(?:Attached files:|# Files mentioned by the user:)/i)[0]
    .replace(/!\[[^\]]*\]\([^)]*\)/g, '').replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .trim().split(/[\r\n。！？!?]/)[0].replace(/^[#>*\s-]+/, '').replace(/\s+/g, ' ').trim();
  const short = line.replace(/^(?:请你|请|帮我|你帮我|麻烦你|你能不能|你看一下)\s*/, '');
  return Array.from(short.length >= 4 ? short : line).slice(0, 32).join('').trim();
}

function shouldAcceptNativeTitle(session, nativeTitle) {
  if (!nativeTitle || session.localTitle) return false;
  if (HAS_CJK_RE.test(session.title || '') && !HAS_CJK_RE.test(nativeTitle)) return false;
  return true;
}

function extractAgyUserInputContent(userInput) {
  const ui = userInput && typeof userInput === 'object' ? userInput : {};
  const content = [];
  const media = Array.isArray(ui.media) ? ui.media : Array.isArray(ui.images) ? ui.images : [];
  for (const m of media) {
    if (!m || typeof m !== 'object') continue;
    const uri = typeof m.uri === 'string' && m.uri.trim() ? m.uri.trim().replace(/^file:\/\//i, '') : null;
    const mimeType = typeof m.mimeType === 'string' && m.mimeType.trim() ? m.mimeType.trim() : null;
    if (uri) {
      content.push({type: 'localImage', path: uri, ...(mimeType ? {mimeType} : {})});
    } else if (typeof m.base64Data === 'string' && m.base64Data && mimeType) {
      content.push({type: 'image', url: `data:${mimeType};base64,${m.base64Data}`, mimeType});
    }
  }
  const items = Array.isArray(ui.items) ? ui.items : [];
  const text = items.map(it => it?.text || '').filter(Boolean).join('\n') || ui.userResponse || ui.query || '';
  if (text || !content.length) {
    content.push({type: 'text', text});
  }
  return content;
}

function promptBlocks(input) {
  if (!Array.isArray(input) || !input.length) throw acpError('INVALID_INPUT', 'Prompt input is empty', 'turn/start');
  return input.map(item => {
    if (item.type === 'text' && typeof item.text === 'string') return {type: 'text', text: item.text};
    if (item.type === 'image') {
      const match = /^data:(image\/[\w.+-]+);base64,([A-Za-z0-9+/=\r\n]+)$/.exec(item.url || item.image_url || '');
      if (match) {
        return {
          type: 'image',
          mimeType: match[1],
          data: match[2],
          ...(typeof item.description === 'string' && item.description.trim() ? {description: item.description.trim()} : {}),
        };
      }
    }
    throw acpError('UNSUPPORTED_INPUT', `Antigravity does not support input type ${item.type}`, 'turn/start');
  });
}

// Keep uploaded images out of the session JSON. Bind each reference to the
// bytes accepted at enqueue time so a replacement cannot silently be sent.
function queuedPrompt(input, original) {
  if (!Array.isArray(original) || original.length !== input.length) return {input};
  const uploads = [];
  const compact = input.map((item, index) => {
    if (item.type !== 'image' || original[index]?.type !== 'localImage') return item;
    uploads.push({index, digest: createHash('sha256').update(item.url).digest('hex')});
    return original[index];
  });
  return uploads.length ? {input: compact, uploads} : {input, echoInput: original};
}

async function queuedTurnInput(entry) {
  const {inlineUploadedTurnImages} = require('./workspace-handler');
  let request;
  try {
    request = await inlineUploadedTurnImages(
      {method: 'turn/start', params: {input: entry.input}}, undefined, {includeDescription: true});
  } catch (cause) {
    throw acpError(cause.errorCode || 'image_upload_read_failed', cause.message, 'queue/image', cause,
      {notSubmitted: true, attachmentStage: cause.attachmentStage, queuedSubmissionId: entry.id});
  }
  for (const {index, digest} of entry.uploads) {
    const image = request.params.input[index];
    if (image?.type !== 'image' || createHash('sha256').update(image.url).digest('hex') !== digest) {
      throw acpError('uploaded_image_changed', 'The queued image changed before sending.', 'queue/image', undefined,
        {notSubmitted: true, index});
    }
  }
  return request.params.input;
}

function resolveAccessMode(params) {
  if (!params || typeof params !== 'object') return null;
  const approval = typeof params.approvalPolicy === 'string' ? params.approvalPolicy : null;
  const sandbox = typeof params.sandboxPolicy === 'string'
    ? params.sandboxPolicy
    : (typeof params.sandboxPolicy?.type === 'string' ? params.sandboxPolicy.type : null);
  if (approval === 'never' || sandbox === 'dangerFullAccess' || sandbox === 'danger-full-access') return 'full-access';
  if (approval === 'on-request' || approval === 'onRequest' || sandbox === 'workspaceWrite' || sandbox === 'workspace-write') return 'on-request';
  return null;
}

function executionFields(s) {
  const base = {environments: [{environmentId: 'local', ...(s.projectless ? {} : {cwd: s.cwd})}]};
  if (s.accessMode === 'full-access') return {...base, approvalPolicy: 'never', sandboxPolicy: {type: 'dangerFullAccess'}};
  if (s.accessMode === 'on-request') return {...base, approvalPolicy: 'on-request', sandboxPolicy: {type: 'workspaceWrite'}};
  return base;
}

function createAntigravitySource({command = process.env.REMODEX_AGY_BIN, stateDir, env = process.env,
  idPrefix = PREFIX, appDataDir, discover = true,
  readNativeCatalog, cancelNativeSession, readNativeSteps, respondNativeInteraction,
  startNativeSession, sendNativeMessage, callNativeModelResponse, backgroundTaskController, lsManager, writeAnnotations,
  deleteNativeSession, forkNativeSession, revertNativeSession,
  readNativeArtifacts, readNativeAutocomplete, searchNativeFiles,
  pollIntervalMs = 3000, stepPollIntervalMs = 350,
  onNotification = () => {}, onError = error => console.warn('[remodex] Antigravity', diagnostic(error)),
  createClient = options => new AntigravityAcpClient(options), account = createAntigravityAccount({command, env}),
  promptTimeoutMs = 30 * 60 * 1000} = {}) {
  const customNativeCatalog = readNativeCatalog !== undefined;
  const envDisabled = /^(0|false|off|no)$/i.test(String(env.REMODEX_AGY_ENABLED ?? '').trim());
  const managedLs = lsManager !== undefined
    ? lsManager
    : (!envDisabled && !customNativeCatalog && appDataDir === 'antigravity' ? createLanguageServerManager({appDataDir, env, onError}) : null);
  const nativeOnly = Boolean(managedLs);
  const enabled = !envDisabled && Boolean(command || managedLs || customNativeCatalog);
  let summaryIndex = null;
  const sharedOwnerOpts = managedLs
    ? {
      appDataDir,
      defaultResponseLanguage: env.REMODEX_AGY_RESPONSE_LANGUAGE ?? 'zh-CN',
      getOwners: opts => managedLs.getOwners(opts),
      getSnapshot: owner => summaryStreamOwnerKey === owner.pid + ':' + owner.httpPort ? summaryIndex : null,
      onMutation: (cascadeId, owner) => { if (owner?.managed) managedLs.markDirty(cascadeId); },
    }
    : {appDataDir, defaultResponseLanguage: env.REMODEX_AGY_RESPONSE_LANGUAGE ?? 'zh-CN'};
  if (managedLs && !customNativeCatalog && writeAnnotations === undefined) {
    writeAnnotations = createAnnotationWriter(sharedOwnerOpts);
  }
  if (!customNativeCatalog) readNativeCatalog = createNativeCatalogReader(sharedOwnerOpts);
  if (cancelNativeSession === undefined) {
    cancelNativeSession = customNativeCatalog ? null : createNativeCanceller(sharedOwnerOpts);
  }
  if (readNativeSteps === undefined) {
    readNativeSteps = customNativeCatalog ? null : createNativeStepReader(sharedOwnerOpts);
  }
  if (respondNativeInteraction === undefined) {
    respondNativeInteraction = customNativeCatalog ? null : createNativeInteractionResponder(sharedOwnerOpts);
  }
  if (startNativeSession === undefined) {
    startNativeSession = customNativeCatalog ? null : createNativeSessionStarter(sharedOwnerOpts);
  }
  if (sendNativeMessage === undefined) {
    sendNativeMessage = customNativeCatalog ? null : createNativeMessageSender(sharedOwnerOpts);
  }
  if (deleteNativeSession === undefined) {
    deleteNativeSession = customNativeCatalog ? null : createNativeSessionDeleter(sharedOwnerOpts);
  }
  if (forkNativeSession === undefined) {
    forkNativeSession = customNativeCatalog ? null : createNativeSessionForker(sharedOwnerOpts);
  }
  if (revertNativeSession === undefined) {
    revertNativeSession = customNativeCatalog ? null : createNativeSessionReverter(sharedOwnerOpts);
  }
  if (readNativeArtifacts === undefined) {
    readNativeArtifacts = customNativeCatalog ? null : createNativeArtifactsReader(sharedOwnerOpts);
  }
  if (readNativeAutocomplete === undefined) {
    readNativeAutocomplete = customNativeCatalog ? null : createNativeAutocompleteReader(sharedOwnerOpts);
  }
  if (searchNativeFiles === undefined) {
    searchNativeFiles = customNativeCatalog ? null : createNativeFileSearcher(sharedOwnerOpts);
  }
  const bgTaskController = backgroundTaskController !== undefined
    ? backgroundTaskController
    : (customNativeCatalog ? null : createNativeBackgroundTaskController(sharedOwnerOpts));
  const sessions = new Map(), loaded = new Map(), active = new Map(), approvals = new Map(), locks = new Map();
  const desktopApprovals = new Map(), desktopMirrors = new Map(), finalizedMirrors = new Map();
  const desktopSessionAutoApproved = new Set(), desktopAutoApproving = new Set();
  const replays = new Map(), pendingDesktopCancels = new Map();
  const connections = new Map(), allClients = new Set(), stoppingClients = new WeakSet();
  const nativeStates = new Map(), settledIdleSignatures = new Map(), runningTaskSignatures = new Map();
  let pollTimer, stepPollTimer, stepPollTimerIntervalMs = null, summaryStream = null, summaryStreamOwnerKey = null, summaryRefreshDebounce = null;
  let summaryReconnectTimer = null, summaryReconnectAttempt = 0;
  const agentStateStreams = new Map();
  let agentStatePushDebounce = null;
  let agentStateStreamUnsupported = false;
  let lastPollFailure, stepPollInFlight = false;
  let catalogRefresh, catalogRefreshedAt = 0;
  // Only the currently outstanding read can still contain a pre-delete row.
  let deletedDuringRefresh = null;
  let storageRead = false, storageFailure, shuttingDown = false;
  const emit = (method, params, id) => onNotification({method, params, ...(id == null ? {} : {id})});
  const handlesThreadId = id => typeof id === 'string' && id.startsWith(idPrefix);
  const tokenUsage = new Map();
  function usageFor(id) {
    const state = tokenUsage.get(id) || {tracker: createAntigravityTokenUsage(id)};
    tokenUsage.delete(id);
    tokenUsage.set(id, state);
    if (tokenUsage.size > 64) tokenUsage.delete(tokenUsage.keys().next().value);
    return state;
  }
  function publishUsage(id, state, running) {
    const usage = state.tracker.snapshot(running);
    if (!usage) return;
    const key = JSON.stringify(usage);
    if (key === state.sent) return;
    state.sent = key;
    emit('thread/tokenUsage/updated', {threadId: id, usage});
  }
  async function readUsage(s) {
    const id = s.id;
    const native = nativeStates.get(id);
    if (!native || !readNativeSteps) return null;
    const state = usageFor(id);
    const running = native.type === 'active';
    const version = [s.nativeUpdatedAt, native.stepCount, native.trajectoryId].join('/');
    if (state.tracker.complete && (running
      ? agentStateStreams.get(id)?.usageReady && state.tracker.length >= native.stepCount
      : state.version === version)) return state.tracker.snapshot(running);
    const previous = state.tracker;
    const revision = previous.revision;
    let result;
    try {
      result = await readNativeSteps(s.nativeId, 0);
    } catch (error) {
      // The native reader caps each response. A tail can still provide whole recent
      // turns, but must never be labelled as the conversation total.
      const offset = Math.max(0, (native.stepCount || 0) - INITIAL_HISTORY_STEP_WINDOW);
      if (error.code !== 'RESPONSE_LIMIT' || !offset) throw error;
      onError(error);
      result = await readNativeSteps(s.nativeId, offset);
      if (result) result = {...result, stepOffset: result.stepOffset ?? offset};
    }
    if (tokenUsage.get(id) !== state || sessions.get(id) !== s) return null;
    const activeNow = nativeStates.get(id)?.type === 'active';
    if (state.tracker !== previous || previous.revision !== revision || running !== activeNow) {
      return state.tracker.snapshot(activeNow);
    }
    if (!result) return null;
    if (!Array.isArray(result.steps)) throw acpError('PROTOCOL_ERROR', 'Missing AGY usage steps', 'thread/contextWindow/read');
    const tracker = createAntigravityTokenUsage(id);
    tracker.observe(result.steps, result.stepOffset ?? 0);
    state.tracker = tracker;
    const inProgress = activeNow || result.row?.status === 'active';
    state.version = inProgress ? null : version;
    return tracker.snapshot(inProgress);
  }
  function persist(s) {
    try {
      fs.mkdirSync(stateDir, {recursive: true, mode: 0o700});
      const json = JSON.stringify(s);
      if (Buffer.byteLength(json) > 16 * 1024 * 1024) throw acpError('HISTORY_LIMIT', 'Antigravity history exceeds 16 MiB; start a new chat', 'persist');
      // Older builds require absolute directories. Keep standalone records outside their filename pattern.
      const suffix = s.projectless ? '.projectless.json' : '.json';
      const file = path.join(stateDir, createHash('sha256').update(s.id).digest('hex') + suffix);
      const tmp = file + '.tmp';
      fs.writeFileSync(tmp, json, {mode: 0o600});
      fs.renameSync(tmp, file);
    } catch (cause) { throw acpError('STORAGE_FAILED', 'Cannot save Antigravity session', 'persist', cause, {threadId: s.id}); }
  }
  function unpersist(s) {
    const base = path.join(stateDir, createHash('sha256').update(s.id).digest('hex'));
    for (const suffix of ['.json', '.projectless.json']) {
      try { fs.unlinkSync(base + suffix); }
      catch (cause) {
        if (cause.code !== 'ENOENT') throw acpError('STORAGE_FAILED', 'Cannot remove persisted Antigravity session',
          'unpersist', cause, {threadId: s.id});
      }
    }
  }
  function resolveForkStepIndexForTurn(s, lastTurnId) {
    const turns = Array.isArray(s.turns) ? s.turns : [];
    const idx = turns.findIndex(t => t && t.id === lastTurnId);
    if (idx === -1) return null;
    const targetTurn = turns[idx];
    const nextTurn = idx + 1 < turns.length ? turns[idx + 1] : null;
    const nextTurnStep = nextTurn ? parseStepTurnIndex(nextTurn.id) : null;
    if (Number.isInteger(nextTurnStep) && nextTurnStep >= 0) return nextTurnStep;
    let maxItemStep = null;
    for (const item of Array.isArray(targetTurn.items) ? targetTurn.items : []) {
      const m = typeof item?.id === 'string' ? /:step:(\d+):/.exec(item.id) : null;
      if (m) {
        const parsed = Number.parseInt(m[1], 10);
        if (Number.isInteger(parsed) && (maxItemStep == null || parsed > maxItemStep)) {
          maxItemStep = parsed;
        }
      }
    }
    if (maxItemStep != null) return maxItemStep + 1;
    const turnStartStep = parseStepTurnIndex(targetTurn.id);
    return Number.isInteger(turnStartStep) && turnStartStep >= 0 ? turnStartStep + 1 : null;
  }
  function resolveRevertStepIndexForTurn(s, beforeTurnId) {
    const turns = Array.isArray(s.turns) ? s.turns : [];
    const targetTurn = turns.find(t => t && t.id === beforeTurnId);
    if (!targetTurn) return null;
    const turnStartStep = parseStepTurnIndex(targetTurn.id);
    if (Number.isInteger(turnStartStep) && turnStartStep >= 0) return turnStartStep;
    for (const item of Array.isArray(targetTurn.items) ? targetTurn.items : []) {
      const m = typeof item?.id === 'string' ? /:step:(\d+):user$/.exec(item.id) : null;
      if (m) {
        const parsed = Number.parseInt(m[1], 10);
        if (Number.isInteger(parsed) && parsed >= 0) return parsed;
      }
    }
    return null;
  }
  function persistLocation(s, previous) {
    persist(s);
    if (previous && Boolean(previous.projectless) !== Boolean(s.projectless)) {
      const base = path.join(stateDir, createHash('sha256').update(s.id).digest('hex'));
      try { fs.unlinkSync(base + (previous.projectless ? '.projectless.json' : '.json')); }
      catch (cause) {
        if (cause.code !== 'ENOENT') throw acpError('STORAGE_FAILED', 'Cannot retire the previous AGY location',
          'persist/location', cause, {threadId: s.id});
      }
    }
  }
  function readStorage() {
    if (storageFailure) throw storageFailure;
    if (storageRead) return;
    try {
      if (!fs.existsSync(stateDir)) { storageRead = true; return; }
      for (const file of fs.readdirSync(stateDir).filter(f => /^[a-f0-9]{64}\.json$/.test(f) ||
        (nativeOnly && /^[a-f0-9]{64}\.projectless\.json$/.test(f)))) {
        const full = path.join(stateDir, file);
        if (fs.statSync(full).size > 16 * 1024 * 1024) throw acpError('HISTORY_LIMIT', 'Stored Antigravity history exceeds limit', 'load');
        const s = JSON.parse(fs.readFileSync(full, 'utf8'));
        const validLocation = file.endsWith('.projectless.json')
          ? s.projectless === true && s.cwd === null && s.imported === true
          : !s.projectless && typeof s.cwd === 'string' && path.isAbsolute(s.cwd);
        if (s.version !== 1 || !handlesThreadId(s.id) || s.id !== idPrefix + s.nativeId || !validLocation || !Array.isArray(s.turns)) {
          throw acpError('PROTOCOL_ERROR', 'Invalid stored Antigravity session', 'load', undefined, {file});
        }
        let dirty = false;
        for (const turn of s.turns) {
          if (turn.status === 'inProgress') {
            turn.status = 'failed';
            turn.error = {message: 'Bridge stopped before the turn outcome was confirmed',
              diagnostic: {code: 'OUTCOME_UNKNOWN', stage: 'recovery', threadId: s.id, turnId: turn.id}};
            dirty = true;
          }
          if (Array.isArray(turn.items)) {
            for (const item of turn.items) {
              if (item?.type === 'agentMessage' && typeof item.text === 'string') {
                const cleaned = sanitizeAgyAssistantReply(item.text);
                if (cleaned.leaked && cleaned.text !== item.text) {
                  item.text = cleaned.text;
                  dirty = true;
                }
              }
            }
          }
        }
        if (dirty) persist(s);
        sessions.set(s.id, s);
      }
      storageRead = true;
    } catch (cause) { storageFailure = acpError('STORAGE_FAILED', 'Cannot load Antigravity sessions', 'load', cause); throw storageFailure; }
  }
  function reconcileSessionRunningTasks(id, rawTasks, isSessionActive) {
    const list = Array.isArray(rawTasks)
      ? rawTasks
          .filter(t => t && typeof t === 'object')
          .map(t => ({
            ...t,
            mode: !t.isDaemon && isSessionActive && t.mode === 'foreground' ? 'foreground' : 'background',
          }))
      : [];
    const sig = JSON.stringify(list);
    const prevSig = runningTaskSignatures.get(id);
    if (prevSig === undefined) {
      runningTaskSignatures.set(id, sig);
      if (list.length > 0) {
        emit('thread/backgroundTasks/updated', {threadId: id, tasks: list});
      }
    } else if (prevSig !== sig) {
      runningTaskSignatures.set(id, sig);
      emit('thread/backgroundTasks/updated', {threadId: id, tasks: list});
    }
    return list;
  }
  // A native question blocks the executor only while its step is WAITING.
  // Neither a history item nor an outstanding asynchronous prompt is a wait signal.
  let nativeReadSequence = 0;
  function waitingForAnswer(state) {
    return state?.type === 'active' && Boolean(state.waitingSteps?.some(w => w.interactionKind === 'askQuestion'));
  }
  function runtimeStatus(s) {
    const state = nativeStates.get(s.id);
    const type = active.has(s.id) ? 'active' : state?.type || (s.imported ? 'notLoaded' : 'idle');
    return type === 'active'
      ? {type, activeFlags: !active.has(s.id) && waitingForAnswer(state) ? ['waitingOnUserInput'] : []}
      : {type};
  }
  function thread(s, includeTurns = false) {
    const resolvedModel = s.model || defaultNativeModelId || null;
    const runningTasks = nativeStates.get(s.id)?.runningTasks || [];
    return {id: s.id, ...(s.projectless ? {projectless: true} : {cwd: s.cwd}), title: s.title, name: s.title, model: resolvedModel,
      modelProvider: 'antigravity', runtimeProvider: 'antigravity', createdAt: s.createdAt, updatedAt: s.updatedAt,
      recencyAt: Math.max(s.visitedAt || 0, s.nativeRecencyAt || 0) || null,
      ...(s.readState ? {readState: s.readState} : {}),
      sectionId: s.pinnedAt ? AGY_PINNED_SECTION_ID : null, sectionPosition: s.pinnedAt || null,
      ...executionFields(s),
      runtimeSettings: {epoch: s.nativeId, model: resolvedModel, reasoningEffort: null, serviceTier: null, revision: s.revision || 0,
        updatedAt: s.updatedAt, source: 'runtime'},
      status: runtimeStatus(s),
      backgroundTasks: runningTasks,
      ...(s.archived ? {syncState: 'archivedLocal'} : {}), ...(includeTurns ? {turns: s.turns.map(t => normalizeTurnTiming(t))} : {})};
  }
  function resolveApprovals(threadId) {
    for (const [id, p] of approvals) if (p.threadId === threadId) {
      approvals.delete(id);
      emit('serverRequest/resolved', {threadId, requestId: id});
    }
  }
  function syncDesktopApprovals(threadId, row) {
    const waiting = row?.status === 'active' && Array.isArray(row.waitingSteps) ? row.waitingSteps : [];
    const activeIds = new Set();
    const s = sessions.get(threadId);
    const desktopTurnId = desktopMirrors.get(threadId)?.turnId || `${threadId}:step:${row?.lastUserInputStepIndex ?? 0}`;
    for (const w of waiting) {
      if (!w.interactionKind) continue;
      const reqId = `${APPROVAL_PREFIX}desktop:${threadId}:${w.stepIndex}`;
      if (w.interactionKind !== 'askQuestion' && (desktopSessionAutoApproved.has(threadId) || s?.accessMode === 'full-access') && respondNativeInteraction) {
        if (!desktopAutoApproving.has(reqId)) {
          desktopAutoApproving.add(reqId);
          respondNativeInteraction(s?.nativeId || row.sessionId, {
            trajectoryId: row.trajectoryId || null,
            stepIndex: w.stepIndex,
            allow: true,
            forSession: true,
            waitingStep: w,
          }).catch(onError).finally(() => { desktopAutoApproving.delete(reqId); });
        }
        continue;
      }
      activeIds.add(reqId);
      if (desktopApprovals.has(reqId)) continue;
      let method, params;
      if (w.interactionKind === 'askQuestion') {
        method = 'item/tool/requestUserInput';
        params = {
          threadId,
          turnId: desktopTurnId,
          itemId: `${desktopTurnId}:step:${w.stepIndex}`,
          runtimeProvider: 'antigravity',
          desktopStepIndex: w.stepIndex,
          blocking: true,
          questions: (w.questions || []).map((q, idx) => ({
            id: `q${idx}`,
            header: '',
            question: q.question,
            isSecret: false,
            options: (q.options || []).map(opt => ({label: opt.text, description: ''})),
          })),
        };
      } else {
        const isCommandKind = w.interactionKind === 'runCommand' || w.interactionKind === 'sendCommandInput';
        const isFileKind = w.interactionKind === 'filePermission';
        method = isFileKind
          ? 'item/fileChange/requestApproval'
          : isCommandKind
            ? 'item/commandExecution/requestApproval'
            : 'item/tool/requestApproval';
        const approvalPermissions = {
          interactionKind: w.interactionKind,
          ...(w.filePath ? {filePath: w.filePath} : {}),
          ...(w.browserUrl ? {browserUrl: w.browserUrl} : {}),
          ...(w.toolTarget ? {toolTarget: w.toolTarget} : {}),
          ...(w.mcpServer ? {mcpServer: w.mcpServer} : {}),
          ...(w.mcpTool ? {mcpTool: w.mcpTool} : {}),
        };
        params = {
          threadId,
          turnId: desktopTurnId,
          itemId: `${desktopTurnId}:step:${w.stepIndex}`,
          ...(isCommandKind && w.command ? {command: w.command} : {}),
          ...(!isCommandKind && !isFileKind && w.toolTarget ? {command: w.toolTarget} : {}),
          reason: w.reason,
          permissions: approvalPermissions,
          runtimeProvider: 'antigravity',
          desktopStepIndex: w.stepIndex,
        };
      }
      desktopApprovals.set(reqId, {
        threadId,
        nativeId: s?.nativeId || row.sessionId,
        trajectoryId: row.trajectoryId || null,
        stepIndex: w.stepIndex,
        waitingStep: w,
        message: {method, params},
      });
      emit(method, params, reqId);
    }
    for (const [reqId, pending] of desktopApprovals) {
      if (pending.threadId === threadId && !activeIds.has(reqId)) {
        desktopApprovals.delete(reqId);
        emit('serverRequest/resolved', {threadId, requestId: reqId});
      }
    }
  }
  function emitMirrorItemCompleted(threadId, mirror, item, {finalized = item.status === 'completed' || item.status === 'failed'} = {}) {
    emit('item/completed', {threadId, turnId: mirror.turnId, item: {...item}});
    if (finalized) (mirror.finalizedItemIds ||= new Set()).add(item.id);
  }
  function finalizeDesktopMirror(threadId, status = 'completed') {
    const mirror = desktopMirrors.get(threadId);
    if (!mirror) return;
    desktopMirrors.delete(threadId);
    const finalizedIds = mirror.finalizedItemIds ||= new Set();
    for (const item of mirror.items.values()) {
      if (item.type === 'userMessage') continue;
      if (item.status === 'inProgress') {
        item.status = status === 'interrupted' ? 'failed' : 'completed';
        emitMirrorItemCompleted(threadId, mirror, item, {finalized: true});
      } else if (!finalizedIds.has(item.id)) {
        emitMirrorItemCompleted(threadId, mirror, item, {finalized: true});
      }
    }
    finalizedMirrors.set(threadId, {
      baseOffset: mirror.baseOffset,
      fetchOffset: mirror.fetchOffset,
      startedAtMs: mirror.startedAtMs,
      items: new Map(mirror.items),
      texts: new Map(mirror.texts),
      finalizedItemIds: new Set(finalizedIds),
      settledStepIndices: new Set(mirror.settledStepIndices || []),
      lastPlanStepIdx: mirror.lastPlanStepIdx ?? -1,
      lastFocusStepIdx: mirror.lastFocusStepIdx ?? -1,
      lastPlanKey: mirror.lastPlanKey,
      lastPlanItem: mirror.lastPlanItem,
    });
    const s = sessions.get(threadId);
    if (s) {
      s.historyVersion = null;
      s.updatedAt = Math.max(s.updatedAt || 0, Date.now());
    }
    if (mirror.started) {
      const usage = tokenUsage.get(threadId);
      if (usage?.tracker.snapshot(true)?.turnUsage[mirror.turnId]?.completed === false) {
        publishUsage(threadId, usage, false);
      }
      const completedAt = Date.now();
      const startedAt = mirror.startedAtMs || completedAt;
      const durationMs = Math.max(0, completedAt - startedAt);
      emit('turn/completed', {
        threadId,
        turnId: mirror.turnId,
        turn: {id: mirror.turnId, status, startedAt, completedAt, durationMs},
      });
    }
  }
  // The trajectory, not the separately read catalog, defines the turn boundary.
  // Use the same identity for history, submit acknowledgements and live events.
  function nativeUserItem(threadId, index, step, submission) {
    const nativeId = step.userInput?.clientMessageId?.trim?.();
    const clientId = nativeId || submission?.clientId;
    const startedAtMs = parseStepTimestampMs(step.metadata?.createdAt);
    return {
      id: `${threadId}:step:${index}:step:${index}:user`,
      type: 'userMessage',
      content: submission?.content ?? extractAgyUserInputContent(step.userInput),
      ...(clientId ? {clientId, clientUserMessageId: clientId} : {}),
      ...(startedAtMs != null ? {startedAtMs} : {}),
    };
  }
  function applyDesktopSteps(threadId, steps, baseOffset, fetchOffset, cwd, options = {}) {
    // Several inputs can arrive between two reads. Finish each preceding slice
    // before opening the next mirror, including replies just before an interrupt.
    let start = 0;
    for (let i = 0; i < steps.length; i++) {
      if (steps[i]?.type !== 'CORTEX_STEP_TYPE_USER_INPUT') continue;
      if (i > start) applyTurnSteps(threadId, steps.slice(start, i), baseOffset, fetchOffset + start, cwd, options);
      start = i;
      baseOffset = fetchOffset + i;
    }
    if (start < steps.length) applyTurnSteps(threadId, start ? steps.slice(start) : steps, baseOffset, fetchOffset + start, cwd, options);
  }
  function applyTurnSteps(threadId, steps, baseOffset, fetchOffset, cwd, {daemonStepSet = null, submission = null} = {}) {
    let mirror = desktopMirrors.get(threadId);
    const turnId = `${threadId}:step:${baseOffset}`;
    const firstStepMs = (() => {
      const first = Array.isArray(steps) ? steps.find(st => Number.isFinite(Date.parse(st?.metadata?.createdAt))) : null;
      return first ? Date.parse(first.metadata.createdAt) : null;
    })();
    const priorInputMs = (() => {
      const raw = nativeStates.get(threadId)?.lastUserInputTime;
      return raw && Number.isFinite(Date.parse(raw)) ? Date.parse(raw) : null;
    })();
    if (!mirror || mirror.baseOffset !== baseOffset) {
      if (mirror) finalizeDesktopMirror(threadId, 'completed');
      const resumed = finalizedMirrors.get(threadId);
      if (resumed && resumed.baseOffset === baseOffset) {
        const startedAtMs = resumed.startedAtMs ?? firstStepMs ?? priorInputMs ?? Date.now();
        mirror = {
          baseOffset,
          fetchOffset: Math.max(baseOffset, resumed.fetchOffset),
          turnId,
          startedAtMs,
          started: false,
          items: new Map(resumed.items),
          texts: new Map(resumed.texts),
          finalizedItemIds: new Set(resumed.finalizedItemIds),
          settledStepIndices: new Set(resumed.settledStepIndices || []),
          lastPlanStepIdx: resumed.lastPlanStepIdx ?? -1,
          lastFocusStepIdx: resumed.lastFocusStepIdx ?? -1,
          lastPlanKey: resumed.lastPlanKey,
          lastPlanItem: resumed.lastPlanItem,
        };
      } else {
        if (resumed && baseOffset > resumed.baseOffset) finalizedMirrors.delete(threadId);
        const startedAtMs = firstStepMs ?? priorInputMs ?? Date.now();
        mirror = {
          baseOffset, fetchOffset: baseOffset, turnId, startedAtMs, started: false,
          items: new Map(), texts: new Map(), finalizedItemIds: new Set(), settledStepIndices: new Set(),
          lastPlanStepIdx: -1, lastFocusStepIdx: -1,
        };
      }
      desktopMirrors.set(threadId, mirror);
    } else if (firstStepMs && (!mirror.startedAtMs || firstStepMs < mirror.startedAtMs)) {
      mirror.startedAtMs = firstStepMs;
    }
    mirror.settledStepIndices ||= new Set();
    if (!Number.isInteger(mirror.lastPlanStepIdx)) mirror.lastPlanStepIdx = -1;
    if (!Number.isInteger(mirror.lastFocusStepIdx)) mirror.lastFocusStepIdx = -1;
    if (!mirror.started) {
      mirror.started = true;
      predictor.invalidate(threadId);
      const startedAt = mirror.startedAtMs || Date.now();
      emit('turn/started', {
        threadId,
        turnId: mirror.turnId,
        turn: {id: mirror.turnId, status: 'inProgress', startedAt, startedAtMs: startedAt, items: []},
      });
    }
    const usage = usageFor(threadId);
    if (!agentStateStreams.get(threadId)?.usageReady && usage.tracker.observe(steps, fetchOffset)) {
      usage.version = null;
      publishUsage(threadId, usage, true);
    }
    let leadingTerminal = 0;
    let sawNonTerminal = false;
    let pendingPlan = null;
    let pendingFocus = null;
    for (let i = 0; i < steps.length; i++) {
      const step = steps[i];
      if (!step || typeof step !== 'object') {
        if (!sawNonTerminal) leadingTerminal++;
        continue;
      }
      const idx = fetchOffset + i;
      const daemonDetached = isDaemonDetachedStep(step, daemonStepSet, idx);
      const isTerminal = daemonDetached ||
        step.status === 'CORTEX_STEP_STATUS_DONE' ||
        step.status === 'CORTEX_STEP_STATUS_ERROR' ||
        step.status === 'CORTEX_STEP_STATUS_CANCELED';
      if (!sawNonTerminal) {
        if (isTerminal) leadingTerminal++;
        else sawNonTerminal = true;
      }
      // Terminal steps already projected cleanly into this mirror need no re-emission when
      // fetchOffset is pinned behind an orphaned RUNNING background step.
      if (isTerminal && mirror.settledStepIndices.has(idx)) {
        continue;
      }
      const stepStatus = (daemonDetached || step.status === 'CORTEX_STEP_STATUS_DONE') ? 'completed'
        : step.status === 'CORTEX_STEP_STATUS_ERROR' || step.status === 'CORTEX_STEP_STATUS_CANCELED' ? 'failed'
        : 'inProgress';
      if (step.type === 'CORTEX_STEP_TYPE_USER_INPUT') {
        const item = nativeUserItem(threadId, idx, step, submission?.index === idx ? submission : null);
        const itemId = item.id;
        if (!mirror.items.has(itemId)) {
          mirror.items.set(itemId, item);
          emit('item/completed', {threadId, turnId: mirror.turnId, item: {...item}});
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_PLANNER_RESPONSE' && step.plannerResponse) {
        const pr = step.plannerResponse;
        const thinking = typeof pr.thinking === 'string' ? pr.thinking : '';
        if (thinking) {
          const itemId = `${mirror.turnId}:step:${idx}:reasoning`;
          const prev = mirror.texts.get(itemId) || '';
          const preferChineseSummary = /^zh\b/i.test(String(env.REMODEX_AGY_RESPONSE_LANGUAGE ?? 'zh-CN'));
          const showInLiveSummary = !preferChineseSummary || HAS_CJK_RE.test(thinking);
          if (!mirror.items.has(itemId)) {
            const item = {id: itemId, type: 'reasoning', text: '', content: [], ...(showInLiveSummary ? {summary: []} : {})};
            mirror.items.set(itemId, item);
            emit('item/started', {threadId, turnId: mirror.turnId, item: {...item}});
          }
          const item = mirror.items.get(itemId);
          if (thinking.length > prev.length && thinking.startsWith(prev)) {
            const delta = thinking.slice(prev.length);
            item.text = thinking;
            item.content = [{type: 'text', text: thinking}];
            if (showInLiveSummary) item.summary = [thinking];
            mirror.texts.set(itemId, thinking);
            if (showInLiveSummary) {
              emit('item/reasoning/summaryTextDelta', {threadId, turnId: mirror.turnId, itemId, summaryIndex: 0, delta});
            }
            emit('item/reasoning/textDelta', {threadId, turnId: mirror.turnId, itemId, delta});
          } else if (thinking !== prev) {
            item.text = thinking;
            item.content = [{type: 'text', text: thinking}];
            if (showInLiveSummary) item.summary = [thinking];
            mirror.texts.set(itemId, thinking);
            emitMirrorItemCompleted(threadId, mirror, item, {finalized: stepStatus !== 'inProgress'});
          }
          if (stepStatus !== 'inProgress' && item.status !== stepStatus) {
            item.status = stepStatus;
            emitMirrorItemCompleted(threadId, mirror, item, {finalized: true});
          }
        }
        const rawReply = typeof pr.modifiedResponse === 'string' && pr.modifiedResponse ? pr.modifiedResponse
          : typeof pr.response === 'string' ? pr.response : '';
        const {text: reply, leaked: replyLeaked} = sanitizeAgyAssistantReply(rawReply);
        const effectiveReplyStatus = replyLeaked && stepStatus === 'inProgress' ? 'completed' : stepStatus;
        if (reply) {
          const itemId = `${mirror.turnId}:step:${idx}:message`;
          const prev = mirror.texts.get(itemId) || '';
          if (!mirror.items.has(itemId)) {
            const item = {id: itemId, type: 'agentMessage', text: '', status: 'inProgress'};
            mirror.items.set(itemId, item);
            emit('item/started', {threadId, turnId: mirror.turnId, item: {...item}});
          }
          const item = mirror.items.get(itemId);
          let completedEmitted = false;
          if (reply.length > prev.length && reply.startsWith(prev)) {
            const delta = reply.slice(prev.length);
            item.text = reply;
            mirror.texts.set(itemId, reply);
            emit('item/agentMessage/delta', {threadId, turnId: mirror.turnId, itemId, delta});
          } else if (reply !== prev) {
            item.text = reply;
            mirror.texts.set(itemId, reply);
            if (effectiveReplyStatus !== 'inProgress') item.status = effectiveReplyStatus;
            emitMirrorItemCompleted(threadId, mirror, item, {finalized: effectiveReplyStatus !== 'inProgress'});
            completedEmitted = true;
          }
          if (effectiveReplyStatus !== 'inProgress' && item.status !== effectiveReplyStatus) {
            item.status = effectiveReplyStatus;
            if (!completedEmitted) {
              emitMirrorItemCompleted(threadId, mirror, item, {finalized: true});
            }
          }
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_RUN_COMMAND' && step.runCommand) {
        const rc = step.runCommand;
        const itemId = `${mirror.turnId}:step:${idx}:cmd`;
        const fresh = !mirror.items.has(itemId);
        const output = typeof rc.combinedOutput?.full === 'string' ? rc.combinedOutput.full
          : typeof rc.combinedOutputSnapshot?.full === 'string' ? rc.combinedOutputSnapshot.full
          : typeof rc.stdout === 'string' ? rc.stdout : undefined;
        const item = {
          id: itemId,
          type: 'commandExecution',
          command: rc.commandLine || rc.proposedCommandLine || rc.command || 'Antigravity command',
          cwd: rc.cwd || cwd,
          status: stepStatus,
          ...(output != null ? {aggregatedOutput: output} : {}),
          ...(rc.exitCode != null ? {exitCode: rc.exitCode} : {}),
        };
        const prev = mirror.items.get(itemId);
        mirror.items.set(itemId, item);
        if (fresh) emit('item/started', {threadId, turnId: mirror.turnId, item: {...item}});
        if ((fresh && stepStatus !== 'inProgress') || (!fresh && (prev.status !== item.status || prev.aggregatedOutput !== item.aggregatedOutput))) {
          emitMirrorItemCompleted(threadId, mirror, item, {finalized: stepStatus !== 'inProgress'});
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_CHECKPOINT') {
        const itemId = `${mirror.turnId}:step:${idx}:compact`;
        const fresh = !mirror.items.has(itemId);
        const prev = mirror.items.get(itemId);
        const label = stepStatus === 'inProgress' ? '正在压缩上下文…' : '已压缩上下文';
        const item = {id: itemId, type: 'commandExecution', command: label, cwd, status: stepStatus};
        mirror.items.set(itemId, item);
        if (fresh) {
          emit('item/started', {threadId, turnId: mirror.turnId, item: {...item}});
          if (stepStatus === 'inProgress') {
            emit('item/reasoning/summaryTextDelta', {threadId, turnId: mirror.turnId, itemId: `${itemId}:note`, summaryIndex: 0, delta: label});
          } else {
            emitMirrorItemCompleted(threadId, mirror, item, {finalized: true});
          }
        } else if (prev.status !== item.status) {
          emitMirrorItemCompleted(threadId, mirror, item, {finalized: stepStatus !== 'inProgress'});
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_TASK_BOUNDARY' && step.taskBoundary) {
        const tb = step.taskBoundary;
        const label = [tb.taskName, tb.taskStatus].filter(Boolean).join(' · ').trim();
        if (label) {
          const itemId = `${mirror.turnId}:step:${idx}:task`;
          const prev = mirror.texts.get(itemId);
          if (prev !== label) {
            mirror.texts.set(itemId, label);
            const item = {id: itemId, type: 'reasoning', text: label, content: [{type: 'text', text: label}], summary: [label], status: stepStatus};
            mirror.items.set(itemId, item);
            emitMirrorItemCompleted(threadId, mirror, item, {finalized: stepStatus !== 'inProgress'});
          }
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_GENERIC') {
        const g = classifyAgyGenericStep(step, cwd);
        if (g?.kind === 'plan') {
          if (idx >= mirror.lastPlanStepIdx) {
            pendingPlan = {idx, g};
          }
        } else if (g?.kind === 'focus') {
          // Coalesce focus updates across a single batch and emit only the latest after the loop
          // so scanning historical focus steps never flickers backwards.
          if (idx >= mirror.lastFocusStepIdx) {
            pendingFocus = {idx, g, stepStatus};
          }
        } else if (g?.kind === 'command') {
          const itemId = `${mirror.turnId}:step:${idx}:cmd`;
          const fresh = !mirror.items.has(itemId);
          const prev = mirror.items.get(itemId);
          const item = {
            id: itemId,
            type: 'commandExecution',
            command: g.command,
            cwd,
            status: stepStatus,
            ...(g.output != null ? {aggregatedOutput: g.output} : {}),
          };
          mirror.items.set(itemId, item);
          if (fresh) emit('item/started', {threadId, turnId: mirror.turnId, item: {...item}});
          if ((fresh && stepStatus !== 'inProgress') || (!fresh && (prev.status !== item.status || prev.aggregatedOutput !== item.aggregatedOutput))) {
            emitMirrorItemCompleted(threadId, mirror, item, {finalized: stepStatus !== 'inProgress'});
          }
        } else if (g?.kind === 'tool') {
          const itemId = `${mirror.turnId}:step:${idx}:tool`;
          const fresh = !mirror.items.has(itemId);
          const prev = mirror.items.get(itemId);
          const item = {id: itemId, type: 'commandExecution', command: g.label, cwd, status: stepStatus};
          mirror.items.set(itemId, item);
          if (fresh) emit('item/started', {threadId, turnId: mirror.turnId, item: {...item}});
          if (fresh && stepStatus !== 'inProgress') emitMirrorItemCompleted(threadId, mirror, item, {finalized: true});
          else if (!fresh && prev.status !== item.status) emitMirrorItemCompleted(threadId, mirror, item, {finalized: stepStatus !== 'inProgress'});
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_CODE_ACTION') {
        const change = extractAgyCodeAction(step, cwd);
        if (change) {
          const itemId = `${mirror.turnId}:step:${idx}:edit`;
          const fresh = !mirror.items.has(itemId);
          const prev = mirror.items.get(itemId);
          const item = {id: itemId, type: 'fileChange', status: stepStatus, changes: [change]};
          mirror.items.set(itemId, item);
          if (fresh) emit('item/started', {threadId, turnId: mirror.turnId, item: {...item}});
          if ((fresh && stepStatus !== 'inProgress') || (!fresh && prev.status !== item.status)) {
            emitMirrorItemCompleted(threadId, mirror, item, {finalized: stepStatus !== 'inProgress'});
          }
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_ASK_QUESTION' && stepStatus !== 'inProgress') {
        const responses = step.completedInteractions?.[0]?.response?.askQuestion?.responses
          || step.askQuestion?.questions
          || step.completedInteractions?.[0]?.request?.askQuestion?.questions;
        if (Array.isArray(responses) && responses.length) {
          const itemId = `${mirror.turnId}:step:${idx}:question`;
          if (!mirror.items.has(itemId)) {
            const lines = responses.map((q, qIdx) => {
              const opts = Array.isArray(q.options) ? q.options : [];
              const selected = Array.isArray(q.selectedOptionIds)
                ? q.selectedOptionIds.map(oid => opts.find(o => o.id === oid)?.text || oid).filter(Boolean)
                : [];
              const writeIn = typeof q.writeInResponse === 'string' && q.writeInResponse.trim() ? q.writeInResponse.trim() : null;
              const answer = q.skipped
                ? '（本次未作答）'
                : [selected.join('；'), writeIn].filter(Boolean).join(' / ') || null;
              return answer ? `${qIdx + 1}. ${q.question}\n答：${answer}` : `${qIdx + 1}. ${q.question}`;
            });
            const item = {id: itemId, type: 'agentMessage', text: lines.join('\n\n')};
            mirror.items.set(itemId, item);
            emitMirrorItemCompleted(threadId, mirror, item, {finalized: true});
          }
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_ERROR_MESSAGE' && step.errorMessage?.error?.shortError) {
        const itemId = `${mirror.turnId}:step:${idx}:err`;
        if (!mirror.items.has(itemId)) {
          const item = {id: itemId, type: 'commandExecution', command: step.errorMessage.error.shortError, cwd, status: 'failed'};
          mirror.items.set(itemId, item);
          emitMirrorItemCompleted(threadId, mirror, item, {finalized: true});
        }
      } else {
        const simpleCmd = formatAgySimpleToolCommand(step, cwd);
        if (simpleCmd) {
          const itemId = `${mirror.turnId}:step:${idx}:tool`;
          const fresh = !mirror.items.has(itemId);
          const prev = mirror.items.get(itemId);
          const item = {id: itemId, type: 'commandExecution', command: simpleCmd, cwd, status: stepStatus};
          mirror.items.set(itemId, item);
          if (fresh) emit('item/started', {threadId, turnId: mirror.turnId, item: {...item}});
          if ((fresh && stepStatus !== 'inProgress') || (!fresh && prev.status !== item.status)) {
            emitMirrorItemCompleted(threadId, mirror, item, {finalized: stepStatus !== 'inProgress'});
          }
        }
      }
      if (isTerminal) {
        mirror.settledStepIndices.add(idx);
      }
    }
    if (pendingPlan) {
      mirror.lastPlanStepIdx = pendingPlan.idx;
      const planKey = JSON.stringify(pendingPlan.g.plan);
      if (mirror.lastPlanKey !== planKey) {
        mirror.lastPlanKey = planKey;
        mirror.lastPlanItem = {
          id: `${mirror.turnId}:plan`,
          type: 'plan',
          explanation: pendingPlan.g.explanation,
          plan: pendingPlan.g.plan,
          text: pendingPlan.g.text,
        };
        emit('turn/plan/updated', {
          threadId,
          turnId: mirror.turnId,
          explanation: pendingPlan.g.explanation,
          plan: pendingPlan.g.plan,
          text: pendingPlan.g.text,
        });
      }
    }
    if (pendingFocus) {
      mirror.lastFocusStepIdx = pendingFocus.idx;
      const focusItemId = `${mirror.turnId}:focus`;
      if (mirror.texts.get(focusItemId) !== pendingFocus.g.title) {
        mirror.texts.set(focusItemId, pendingFocus.g.title);
        const focusItem = {
          id: focusItemId,
          type: 'reasoning',
          text: pendingFocus.g.title,
          content: [{type: 'text', text: pendingFocus.g.title}],
          summary: [pendingFocus.g.title],
          status: pendingFocus.stepStatus,
        };
        mirror.items.set(focusItemId, focusItem);
        emitMirrorItemCompleted(threadId, mirror, focusItem, {finalized: pendingFocus.stepStatus !== 'inProgress'});
      }
    }
    if (leadingTerminal > 0) {
      mirror.fetchOffset = Math.max(mirror.fetchOffset, fetchOffset + leadingTerminal);
    }
  }
  function computeDesktopFetchOffset(threadId, baseOffset) {
    const existingMirror = desktopMirrors.get(threadId);
    if (existingMirror && existingMirror.baseOffset === baseOffset && Number.isInteger(existingMirror.fetchOffset)) {
      return existingMirror.fetchOffset;
    }
    const resumed = finalizedMirrors.get(threadId);
    if (resumed && resumed.baseOffset === baseOffset && Number.isInteger(resumed.fetchOffset)) {
      return resumed.fetchOffset;
    }
    return baseOffset;
  }
  function desktopCursor(id, state, row = state, checkIdle = false) {
    if (state?.awaitingInput) return {baseOffset: null, fetchOffset: state.awaitingInput.from};
    // Once subscribed, consume from our own cursor. The catalog may already
    // point at a later input or still point at the preceding one.
    const baseOffset = Math.max(0, desktopMirrors.get(id)?.baseOffset ?? row?.lastUserInputStepIndex ?? state?.lastUserInputStepIndex ?? 0);
    return {baseOffset, fetchOffset: checkIdle ? baseOffset : computeDesktopFetchOffset(id, baseOffset)};
  }
  function desktopBatch(state, cursor, result) {
    const offset = result.stepOffset ?? cursor.fetchOffset;
    const steps = result.steps || [];
    let first = Math.max(0, cursor.fetchOffset - offset);
    let base = cursor.baseOffset;
    if (base == null) {
      // No step from the old turn is part of the newly submitted turn.
      while (first < steps.length && steps[first]?.type !== 'CORTEX_STEP_TYPE_USER_INPUT') first++;
      if (first < steps.length) {
        base = offset + first;
        delete state.awaitingInput;
      }
    }
    if (state) {
      state.stepCount = Math.max(state.stepCount ?? 0, offset + steps.length);
      for (let i = steps.length - 1; i >= first; i--) {
        if (steps[i]?.type !== 'CORTEX_STEP_TYPE_USER_INPUT') continue;
        state.lastUserInputStepIndex = offset + i;
        state.lastUserInputTime = steps[i].metadata?.createdAt ?? null;
        break;
      }
    }
    return {effectiveBase: base, effectiveFetch: offset + first, effectiveSteps: first ? steps.slice(first) : steps};
  }
  // An idle snapshot can still describe the previous turn immediately after
  // submission. Keep the normal reader alive until the owner catches up. This
  // deadline bounds an unconfirmed submission, never assigns it a step ID.
  function awaitingNativeInput(id, state, row) {
    if (!state?.awaitingInput || row?.interrupted) return false;
    if (Date.now() - state.awaitingInput.since < 15000) return true;
    onError(acpError('NATIVE_INPUT_UNCONFIRMED', 'Antigravity is idle without the submitted input',
      'observeSubmission', undefined, {threadId: id, submitted: true, offset: state.awaitingInput.from}));
    delete state.awaitingInput;
    return false;
  }
  function isSessionStillRunningFromNative(row, observedSteps, {fetchOffset = 0, cwd = null} = {}) {
    const ns = row?.nativeStatus;
    const executorActive = ns
      ? (ns === 'CASCADE_RUN_STATUS_RUNNING' || ns === 'CASCADE_RUN_STATUS_BUSY' || ns === 'CASCADE_RUN_STATUS_CANCELING')
      : (row?.status === 'active');
    if (executorActive) return true;
    if (row?.interrupted === true) return false;
    // A catalog snapshot can precede the final step payload. Never settle a partial tail.
    if (Number.isInteger(row?.stepCount) && fetchOffset + observedSteps.length < row.stepCount) return true;
    // After an async command AGY can issue another tool call and an interim reply
    // while the same command still owns the final validation phase.
    // Standing daemon tasks (e.g. dev servers, socat/SSH tunnels, HTTP servers) are never awaited
    // and must never prolong an idle session's active execution state.
    const daemonStepSet = collectDaemonStepIndices(row);
    const total = row?.stepCount ?? (fetchOffset + observedSteps.length);
    const background = row?.backgroundTaskStepIndices || [];
    for (let i = observedSteps.length - 1; i >= 0 && total - 1 - (fetchOffset + i) <= MAX_ORPHAN_BG_TRAILING_STEPS; i--) {
      const step = observedSteps[i];
      const absIdx = fetchOffset + i;
      if (!isBlockingNonTerminalCortexStep(step, daemonStepSet, absIdx)) continue;
      if (background.includes(absIdx) || step.taskDetails?.movedToBackgroundAt) return true;
    }
    if (Array.isArray(observedSteps) && observedSteps.length > 0 && hasConcludedAllStepsInSlice(observedSteps, cwd, {fetchOffset, daemonStepSet})) {
      return false;
    }
    if (isRecentPlanHandoffPending(observedSteps)) return true;
    if (hasAwaitedNonTerminalStep(observedSteps, fetchOffset, row?.stepCount ?? null, daemonStepSet)) return true;
    if (row?.hasBackgroundTask === true) {
      const bgIndices = (Array.isArray(row.backgroundTaskStepIndices) ? row.backgroundTaskStepIndices : [])
        .filter(absIdx => !daemonStepSet.has(absIdx));
      if (bgIndices.length > 0 && Array.isArray(observedSteps) && observedSteps.length > 0) {
        return bgIndices.some(absIdx => {
          const localIdx = absIdx - fetchOffset;
          if (localIdx >= 0 && localIdx < observedSteps.length) {
            if (isDaemonCortexStep(observedSteps[localIdx], daemonStepSet, absIdx)) return false;
            return !isStepBypassedBySubsequentWork(observedSteps, localIdx, total, fetchOffset);
          }
          return (total - 1 - absIdx) <= MAX_ORPHAN_BG_TRAILING_STEPS;
        });
      }
      if (Array.isArray(row.backgroundTaskStepIndices) && row.backgroundTaskStepIndices.length > 0 && bgIndices.length === 0) {
        return false;
      }
      return true;
    }
    return false;
  }
  async function pollDesktopMirrorsOnce() {
    if (!readNativeSteps || shuttingDown || stepPollInFlight) return;
    const activeDesktopIds = [];
    for (const [id, st] of nativeStates) {
      if (st?.type === 'active' && !active.has(id)) activeDesktopIds.push([id, st]);
    }
    if (!activeDesktopIds.length) {
      if (stepPollTimer) { clearInterval(stepPollTimer); stepPollTimer = null; stepPollTimerIntervalMs = null; }
      closeAllAgentStateStreams();
      return;
    }
    stepPollInFlight = true;
    try {
      for (const [id] of activeDesktopIds) {
        await serial(id, async () => {
          const s = sessions.get(id);
          const st = nativeStates.get(id);
          if (!s || active.has(id) || st?.type !== 'active') return;
          if (st.stepLimitCooldownUntil && Date.now() < st.stepLimitCooldownUntil) return;
          const cursor = desktopCursor(id, st);
          const {baseOffset, fetchOffset} = cursor;
          try {
            const readSequence = ++nativeReadSequence;
            const res = await readNativeSteps(s.nativeId, fetchOffset);
            if (!res || active.has(id) || nativeStates.get(id)?.type !== 'active') return;
            st.lastStepErrorSig = null;
            st.stepLimitCooldownUntil = 0;
            const {effectiveBase, effectiveFetch, effectiveSteps} = desktopBatch(st, cursor, res);
            if (managedLs && !s.pendingModel && effectiveSteps.some(step => step?.userInput)) {
              const model = await inferModelFromNativeSteps(s, effectiveSteps);
              if (model && model !== s.model) persistObservedSession(s, {...s, model});
            }
            const executorIdle = res.row?.status === 'idle' || res.row?.nativeStatus === 'CASCADE_RUN_STATUS_IDLE';
            const continuing = executorIdle && (awaitingNativeInput(id, st, res.row) ||
              isSessionStillRunningFromNative(res.row, effectiveSteps, {fetchOffset: effectiveFetch, cwd: s.cwd}));
            if (res.row) {
              if (Number.isInteger(res.row.stepCount)) st.stepCount = Math.max(st.stepCount, res.row.stepCount);
              st.nativeStatus = res.row.nativeStatus || st.nativeStatus;
              st.hasBackgroundTask = Boolean(res.row.hasBackgroundTask);
              st.backgroundTaskStepIndices = res.row.backgroundTaskStepIndices || [];
              if (Array.isArray(res.row.runningTasks)) {
                st.runningTasks = res.row.runningTasks;
              }
              st.trajectoryId = res.row.trajectoryId || st.trajectoryId;
              const wasWaiting = waitingForAnswer(st);
              st.readSequence = readSequence;
              const stillActive = !executorIdle || continuing;
              st.waitingSteps = stillActive ? res.row.waitingSteps || [] : [];
              if (stillActive && wasWaiting !== waitingForAnswer(st)) {
                emit('thread/status/changed', {threadId: id, status: runtimeStatus(s)});
              }
              syncDesktopApprovals(id, {...res.row, status: stillActive ? 'active' : 'idle'});
            }
            if (effectiveSteps.length) {
              const daemonStepSet = collectDaemonStepIndices(res.row, st.runningTasks);
              applyDesktopSteps(id, effectiveSteps, effectiveBase, effectiveFetch, s.cwd, {daemonStepSet});
              s.updatedAt = Math.max(s.updatedAt || 0, Date.now());
            }
            if (executorIdle) {
              if (continuing) {
                const syncedTasks = reconcileSessionRunningTasks(
                  id,
                  Array.isArray(res.row?.runningTasks) ? res.row.runningTasks : st.runningTasks,
                  true,
                );
                nativeStates.set(id, {
                  ...st,
                  type: 'active',
                  nativeStatus: res.row.nativeStatus || st.nativeStatus || 'CASCADE_RUN_STATUS_BUSY',
                  hasBackgroundTask: Boolean(res.row.hasBackgroundTask),
                  backgroundTaskStepIndices: res.row.backgroundTaskStepIndices || [],
                  runningTasks: syncedTasks,
                  waitingSteps: res.row.waitingSteps || [],
                });
                ensureStepPoller();
              } else {
                const sig = `${s.nativeUpdatedAt || ''}:${res.row?.stepCount ?? st.stepCount ?? ''}`;
                settledIdleSignatures.set(id, sig);
                const syncedTasks = reconcileSessionRunningTasks(
                  id,
                  Array.isArray(res.row?.runningTasks) ? res.row.runningTasks : st.runningTasks,
                  false,
                );
                nativeStates.set(id, {
                  ...st,
                  type: 'idle',
                  nativeStatus: res.row.nativeStatus || 'CASCADE_RUN_STATUS_IDLE',
                  hasBackgroundTask: false,
                  backgroundTaskStepIndices: [],
                  runningTasks: syncedTasks,
                  waitingSteps: [],
                });
                emit('thread/status/changed', {threadId: id, status: {type: 'idle'}});
                closeAgentStateStream(id);
                updateStepPollerCadence();
                finalizeDesktopMirror(id, res.row.interrupted ? 'interrupted' : 'completed');
                await syncHistory(s, {force: true}).catch(onError);
                if (!res.row.interrupted && s.queued?.length) scheduleDrainQueue(id);
              }
            } else {
              if (Array.isArray(res.row?.runningTasks)) {
                st.runningTasks = reconcileSessionRunningTasks(id, res.row.runningTasks, true);
              }
              if (res.row?.nativeStatus && res.row.nativeStatus !== 'CASCADE_RUN_STATUS_IDLE') {
                settledIdleSignatures.delete(id);
              }
            }
          } catch (error) {
            if (error?.code === 'RESPONSE_LIMIT') {
              const jumpedOffset = Number.isInteger(st.stepCount) && st.stepCount > fetchOffset + 2
                ? st.stepCount - 2
                : null;
              if (jumpedOffset != null && baseOffset != null) {
                const mirror = desktopMirrors.get(id) || {
                  baseOffset, fetchOffset: jumpedOffset, turnId: `${id}:step:${baseOffset}`,
                  started: false, items: new Map(), texts: new Map(),
                };
                mirror.fetchOffset = jumpedOffset;
                desktopMirrors.set(id, mirror);
              } else {
                st.stepLimitCooldownUntil = Date.now() + 5000;
              }
            }
            const sig = `${error?.code}:${error?.message}`;
            if (st.lastStepErrorSig !== sig) {
              st.lastStepErrorSig = sig;
              onError(error);
            }
          }
        });
      }
    } finally {
      stepPollInFlight = false;
    }
  }
  function closeAgentStateStream(id) {
    const entry = agentStateStreams.get(id);
    if (!entry) return;
    agentStateStreams.delete(id);
    entry.stream?.close();
  }
  function closeAllAgentStateStreams() {
    if (agentStatePushDebounce) { clearTimeout(agentStatePushDebounce); agentStatePushDebounce = null; }
    for (const entry of agentStateStreams.values()) entry.stream?.close();
    agentStateStreams.clear();
  }
  function scheduleAgentStatePushRefresh() {
    if (shuttingDown || agentStatePushDebounce) return;
    agentStatePushDebounce = setTimeout(() => {
      agentStatePushDebounce = null;
      if (shuttingDown) return;
      pollDesktopMirrorsOnce().catch(onError);
    }, 30);
    agentStatePushDebounce.unref?.();
  }
  function desiredStepPollIntervalMs() {
    if (stepPollIntervalMs <= 0) return 0;
    let activeDesktopCount = 0;
    let healthyStreamCount = 0;
    for (const [id, st] of nativeStates) {
      if (st?.type === 'active' && !active.has(id)) {
        activeDesktopCount++;
        if (agentStateStreams.get(id)?.healthy) healthyStreamCount++;
      }
    }
    if (activeDesktopCount > 0 && activeDesktopCount === healthyStreamCount) {
      return Math.max(stepPollIntervalMs * 5, 1800);
    }
    return stepPollIntervalMs;
  }
  function updateStepPollerCadence() {
    if (!readNativeSteps || stepPollIntervalMs <= 0 || shuttingDown) return;
    const targetMs = desiredStepPollIntervalMs();
    if (stepPollTimer && stepPollTimerIntervalMs === targetMs) return;
    if (stepPollTimer) { clearInterval(stepPollTimer); stepPollTimer = null; stepPollTimerIntervalMs = null; }
    stepPollTimerIntervalMs = targetMs;
    stepPollTimer = setInterval(() => { pollDesktopMirrorsOnce().catch(onError); }, targetMs);
    stepPollTimer.unref?.();
  }
  async function syncActiveAgentStateStreams() {
    if (!managedLs || shuttingDown || customNativeCatalog || agentStateStreamUnsupported) return;
    const activeDesktopIds = new Set();
    for (const [id, st] of nativeStates) {
      if (st?.type === 'active' && !active.has(id)) activeDesktopIds.add(id);
    }
    for (const id of [...agentStateStreams.keys()]) {
      if (!activeDesktopIds.has(id)) closeAgentStateStream(id);
    }
    if (!activeDesktopIds.size) return;
    const owners = await managedLs.getOwners({allowStartPrivate: false, forCatalog: true}).catch(() => null);
    if (shuttingDown || owners?.length !== 1) return;
    const owner = owners[0];
    const ownerKey = owner.pid + ':' + owner.httpPort;
    for (const id of activeDesktopIds) {
      const s = sessions.get(id);
      if (!s?.nativeId) continue;
      const existing = agentStateStreams.get(id);
      if (existing && existing.ownerKey === ownerKey) continue;
      closeAgentStateStream(id);
      const entry = {ownerKey, healthy: false, stream: null};
      const stream = subscribeOwnerAgentState(owner, s.nativeId, {
        onMessage(message) {
          if (agentStateStreams.get(id) !== entry) return;
          if (!entry.healthy) {
            entry.healthy = true;
            updateStepPollerCadence();
          }
          if (message?.update) {
            const delta = message.update.mainTrajectoryUpdate?.stepsUpdate;
            if (Array.isArray(delta?.indices) && nativeStates.get(id)?.type === 'active') {
              const usage = usageFor(id);
              if (usage.tracker.observe(delta.steps, 0, delta.indices, delta.totalLength)) {
                usage.version = null;
                publishUsage(id, usage, true);
              }
              entry.usageReady = usage.tracker.complete && usage.tracker.length === delta.totalLength;
            }
            scheduleAgentStatePushRefresh();
          }
        },
        onClose() {
          if (agentStateStreams.get(id) === entry) {
            agentStateStreams.delete(id);
            updateStepPollerCadence();
          }
        },
        onError(error) {
          if (agentStateStreams.get(id) !== entry) return;
          const status = error?.data?.httpStatus;
          if (status === 404 || status === 405 || status === 501) {
            agentStateStreamUnsupported = true;
            closeAllAgentStateStreams();
          } else {
            agentStateStreams.delete(id);
          }
          updateStepPollerCadence();
        },
      });
      entry.stream = stream;
      agentStateStreams.set(id, entry);
    }
  }
  function ensureStepPoller() {
    if (!readNativeSteps || stepPollIntervalMs <= 0 || shuttingDown) return;
    updateStepPollerCadence();
    syncActiveAgentStateStreams().catch(() => {});
  }
  function removeDeletedSession(s) {
    const id = s.id;
    tokenUsage.delete(id);
    deletedDuringRefresh?.add(id);
    if (summaryIndex) delete summaryIndex[s.nativeId];
    syncDesktopApprovals(id, null);
    closeAgentStateStream(id);
    const existingClient = connections.get(id);
    connections.delete(id);
    loaded.delete(id);
    if (existingClient) {
      closeClient(existingClient).catch(() => {});
    }
    sessions.delete(id);
    nativeStates.delete(id);
    desktopMirrors.delete(id);
    finalizedMirrors.delete(id);
    settledIdleSignatures.delete(id);
    runningTaskSignatures.delete(id);
    replays.delete(id);
    pendingDesktopCancels.delete(id);
    predictor.invalidate(id);
    try {
      unpersist(s);
    } catch (cleanupError) {
      onError(cleanupError);
    }
    emit('thread/deleted', {threadId: id});
  }
  function closeSummaryStream({clearReconnect = true} = {}) {
    if (summaryRefreshDebounce) { clearTimeout(summaryRefreshDebounce); summaryRefreshDebounce = null; }
    if (clearReconnect && summaryReconnectTimer) { clearTimeout(summaryReconnectTimer); summaryReconnectTimer = null; }
    const stream = summaryStream;
    summaryStream = null;
    summaryStreamOwnerKey = null;
    summaryIndex = null;
    stream?.close();
  }
  function scheduleSummaryStreamReconnect() {
    if (shuttingDown || !managedLs || customNativeCatalog || summaryReconnectTimer) return;
    const delayMs = Math.min(1000 * Math.pow(2, Math.min(summaryReconnectAttempt, 5)), 30_000);
    summaryReconnectAttempt = Math.min(summaryReconnectAttempt + 1, 6);
    summaryReconnectTimer = setTimeout(() => {
      summaryReconnectTimer = null;
      if (shuttingDown) return;
      ensureSummaryStream().catch(onError);
    }, delayMs);
    summaryReconnectTimer.unref?.();
  }
  function scheduleStreamRefresh() {
    if (shuttingDown || summaryRefreshDebounce) return;
    summaryRefreshDebounce = setTimeout(() => {
      summaryRefreshDebounce = null;
      if (shuttingDown) return;
      refreshThreadCatalog({force: true}).catch(onError);
      pollDesktopMirrorsOnce().catch(onError);
    }, 50);
    summaryRefreshDebounce.unref?.();
  }
  async function ensureSummaryStream() {
    if (!managedLs || shuttingDown || customNativeCatalog) return;
    const owners = await managedLs.getOwners({allowStartPrivate: true, forCatalog: true});
    if (shuttingDown) return;
    if (owners?.length !== 1) { closeSummaryStream(); return; }
    const owner = owners[0];
    const key = owner.pid + ':' + owner.httpPort;
    if (summaryStream && summaryStreamOwnerKey === key) return;
    closeSummaryStream();
    summaryStreamOwnerKey = key;
    summaryIndex = Object.create(null);
    let ready;
    const first = new Promise(resolve => { ready = resolve; });
    const stream = subscribeOwnerSummaries(owner, {
      onMessage(message) {
        if (stream !== summaryStream) return;
        summaryReconnectAttempt = 0;
        const {updates = {}, deletes = []} = message;
        if (!updates || typeof updates !== 'object' || Array.isArray(updates) || !Array.isArray(deletes)) {
          onError(acpError('PROTOCOL_ERROR', 'Invalid AGY summary update', 'antigravity/summary-stream'));
          return;
        }
        Object.assign(summaryIndex, updates);
        for (const nativeId of deletes) {
          delete summaryIndex[nativeId];
          const id = idPrefix + nativeId;
          // An explicit native deletion is authoritative. Missing rows on a
          // partial/offline read never imply deletion.
          serial(id, () => {
            const s = sessions.get(id);
            if (s && stream === summaryStream && !Object.hasOwn(summaryIndex, nativeId) &&
                !active.has(id) && !s.queued?.length) removeDeletedSession(s);
          }).catch(onError);
        }
        ready();
        scheduleStreamRefresh();
      },
      onClose() {
        ready();
        if (stream === summaryStream) {
          closeSummaryStream({clearReconnect: false});
          scheduleSummaryStreamReconnect();
        }
      },
      onError(error) { if (stream === summaryStream) onError(error); },
    });
    summaryStream = stream;
    // Slow or older servers can still serve the live catalog while the index connects.
    const timer = setTimeout(ready, 800);
    try { await first; } finally { clearTimeout(timer); }
  }
  if (managedLs) {
    managedLs.on('ownerChanged', event => {
      if (shuttingDown) return;
      if (event?.mode === 'official' && Array.isArray(event.rehydrated)) {
        for (const nativeId of event.rehydrated) {
          const s = sessions.get(idPrefix + nativeId);
          if (s && !active.has(s.id)) s.historyVersion = null;
        }
      }
      closeSummaryStream();
      closeAllAgentStateStreams();
      agentStateStreamUnsupported = false;
      summaryReconnectAttempt = 0;
      cachedNativeModelConfigs = cachedNativeModels = defaultNativeModelId = null;
      cachedNativeModelsAt = 0;
      scheduleStreamRefresh();
    });
  }
  const predictor = createAntigravityPredictor({
    cacheDir: stateDir ? path.join(stateDir, 'predictions') : null,
    env,
    getSessionSnapshot: async (threadId, sourceTurnId) => {
      const s = sessions.get(threadId);
      if (!s) return null;
      const isLive = active.has(threadId) || nativeStates.get(threadId)?.type === 'active';
      if (isLive) return {isActive: true, model: s.model, turns: s.turns};
      const st = nativeStates.get(threadId);
      const targetVersion = s.nativeUpdatedAt
        ? `${s.nativeUpdatedAt}:${st?.stepCount ?? ''}:${st?.nativeStatus || ''}`
        : null;
      const versionStale = Boolean(readNativeSteps && nativeStates.has(threadId)) && (
        s.historyFormatVersion !== HISTORY_FORMAT_VERSION ||
        (Boolean(targetVersion) && s.historyVersion !== targetVersion)
      );
      const latest = s.turns.at(-1);
      if (!latest || latest.id !== sourceTurnId || latest.status !== 'completed' || versionStale) {
        await serial(threadId, () => syncHistory(s));
      }
      const stillLive = active.has(threadId) || nativeStates.get(threadId)?.type === 'active';
      return {
        isActive: stillLive,
        model: s.model || defaultNativeModelId || null,
        turns: s.turns.slice(-4),
      };
    },
    callModel: callNativeModelResponse || (managedLs ? async ({sessionModel, overrideModel, systemPrompt, prompt}) => {
      const owner = await readNativeOwnerForAccount('composer/prediction/model');
      const configs = await ensureNativeModelConfigs();
      const targetModel = overrideModel
        ? (/^MODEL_/i.test(overrideModel) ? overrideModel : resolveDesktopPlanModel(configs, overrideModel))
        : resolveLowEffortPredictionModel(configs, sessionModel);
      if (!targetModel) {
        throw acpError('UNSUPPORTED_MODEL', 'No Antigravity model is available for composer prediction', 'composer/prediction/model');
      }
      return callOwnerModelResponse(owner, {model: targetModel, systemPrompt, prompt, timeoutMs: 20000});
    } : null),
  });
  let cachedNativeModels = null, cachedNativeModelsAt = 0, cachedNativeModelConfigs = null, defaultNativeModelId = null;
  async function ensureNativeModelConfigs() {
    if (!managedLs || !enabled) return null;
    if (cachedNativeModelConfigs && Date.now() - cachedNativeModelsAt < 60_000) return cachedNativeModelConfigs;
    const owner = await readNativeOwnerForAccount('antigravity/native-models');
    const configs = await readOwnerModelConfigs(owner, {timeoutMs: 5000});
    const normalized = normalizeNativeModels(configs);
    cachedNativeModelConfigs = configs;
    cachedNativeModels = normalized;
    cachedNativeModelsAt = Date.now();
    defaultNativeModelId = normalized.data.find(m => m.isDefault)?.id || normalized.data[0]?.id || defaultNativeModelId;
    return configs;
  }
  async function readNativeOwnerForAccount(stage) {
    if (!managedLs) return null;
    const owners = await managedLs.getOwners({allowStartPrivate: true});
    if (!owners || !owners.length) {
      throw acpError('NATIVE_OFFLINE', 'Antigravity language_server is not running on this host', stage);
    }
    return owners[0];
  }
  async function readNativeAccountProfile() {
    if (!managedLs) return null;
    try {
      const owner = await readNativeOwnerForAccount('antigravity/native-account');
      const res = await readOwnerUserStatus(owner, {timeoutMs: 4000});
      const us = res?.userStatus;
      if (!us || typeof us !== 'object') return null;
      const tierName = typeof us.userTier?.name === 'string' && us.userTier.name ? us.userTier.name : null;
      const rawPlanName = typeof us.planStatus?.planInfo?.planName === 'string' && us.planStatus.planInfo.planName ? us.planStatus.planInfo.planName : null;
      return {
        accountName: typeof us.name === 'string' && us.name ? us.name : null,
        accountEmail: typeof us.email === 'string' && us.email ? us.email : null,
        tierName,
        // planStatus.planInfo.planName is a legacy compatibility bucket (e.g. "Pro" even on Ultra);
        // only fall back to it when userTier.name is absent.
        planName: tierName ? null : rawPlanName,
      };
    } catch {
      return null;
    }
  }
  async function readNativeAccountStatus() {
    if (!enabled) return {enabled: false, provider: 'antigravity'};
    if (!managedLs) return null;
    const owner = await readNativeOwnerForAccount('antigravity/native-account');
    const [quotaRes, userRes] = await Promise.all([
      readOwnerQuotaSummary(owner, {timeoutMs: 6000}),
      readOwnerUserStatus(owner, {timeoutMs: 5000}).catch(() => null),
    ]);
    const groups = normalizeNativeQuotaSummary(quotaRes);
    const us = userRes?.userStatus && typeof userRes.userStatus === 'object' ? userRes.userStatus : null;
    const tierName = typeof us?.userTier?.name === 'string' && us.userTier.name ? us.userTier.name : null;
    const rawPlanName = typeof us?.planStatus?.planInfo?.planName === 'string' && us.planStatus.planInfo.planName ? us.planStatus.planInfo.planName : null;
    return {
      enabled: true,
      provider: 'antigravity',
      authenticated: true,
      observedAt: new Date().toISOString(),
      accountSwitchSupported: false,
      groups,
      ...(typeof us?.name === 'string' && us.name ? {accountName: us.name} : {}),
      ...(typeof us?.email === 'string' && us.email ? {accountEmail: us.email} : {}),
      ...(tierName ? {tierName} : {}),
      ...(!tierName && rawPlanName ? {planName: rawPlanName} : {}),
    };
  }
  async function readNativeModels() {
    if (!enabled) return {data: [], enabled: false};
    if (!managedLs) return null;
    if (cachedNativeModels && Date.now() - cachedNativeModelsAt < 60_000) return cachedNativeModels;
    await ensureNativeModelConfigs();
    return cachedNativeModels;
  }
  async function newClient() {
    if (!command) throw acpError('AGY_DISABLED', 'Configure REMODEX_AGY_BIN to enable Antigravity', 'initialize');
    if (shuttingDown) throw acpError('SYSTEM_STOPPED', 'Bridge is shutting down', 'initialize');
    const next = createClient({command, env, maxImagePromptBytes: bufferConstants.MAX_STRING_LENGTH,
      args: appDataDir ? ['acp', '--app-data-dir', appDataDir] : ['acp']});
    allClients.add(next);
    next.on('notification', message => receive(message, next));
    next.on('permission', permission => permissionRequest(permission, next));
    next.on('failure', error => { if (!shuttingDown && !stoppingClients.has(next)) onError(error); });
    try {
      await next.initialize();
      if (shuttingDown) throw acpError('SYSTEM_STOPPED', 'Bridge stopped during Antigravity initialization', 'initialize');
      return next;
    } catch (error) { await closeClient(next, error); throw error; }
  }
  async function closeClient(c, primary) {
    stoppingClients.add(c);
    for (const [id, owner] of connections) if (owner === c) { connections.delete(id); loaded.delete(id); }
    try { await c.close(); }
    catch (error) { if (primary) (primary.suppressed ||= []).push(error); else throw error; }
    finally { allClients.delete(c); }
  }
  async function refreshThreadCatalog({force = false} = {}) {
    readStorage();
    if (!enabled || !discover || shuttingDown) return;
    if (catalogRefresh) return catalogRefresh;
    if (!force && Date.now() - catalogRefreshedAt < 2000) return;
    const deleted = new Set();
    deletedDuringRefresh = deleted;
    catalogRefresh = (async () => {
      // The official process caches summaries and trajectories. A fresh reader is
      // essential to observe changes from the desktop without stopping phone turns.
      const readSequence = ++nativeReadSequence;
      if (managedLs) await ensureSummaryStream();
      const native = await readNativeCatalog();
      // Only native desktop transport can resume a thread without a working directory.
      const rows = (native?.sessions || []).filter(row => nativeOnly || !row.projectless), cursors = new Set();
      if (native && !pollTimer && pollIntervalMs > 0) {
        pollTimer = setInterval(() => {
          refreshThreadCatalog({force: true}).then(() => { lastPollFailure = null; }).catch(error => {
            const signature = `${error.code}:${error.message}`;
            if (signature !== lastPollFailure) { lastPollFailure = signature; onError(error); }
          });
        }, pollIntervalMs);
        pollTimer.unref?.();
      }
      if (native && managedLs) {
        if (!defaultNativeModelId) ensureNativeModelConfigs().catch(() => {});
      }
      if (!native && pollTimer) { clearInterval(pollTimer); pollTimer = null; closeSummaryStream(); }
      if (!native && nativeOnly) {
        throw acpError('NATIVE_OFFLINE', 'Antigravity language_server is not available on this host', 'session/list');
      }
      if (!native) {
      const c = await newClient();
      let primary;
      try {
      let cursor;
      do {
        const page = await c.listSessions(cursor ? {cursor} : {});
        if (!Array.isArray(page?.sessions)) throw acpError('PROTOCOL_ERROR', 'Missing Antigravity sessions', 'session/list');
        for (const row of page.sessions) {
          if (typeof row.sessionId !== 'string' || !row.sessionId || !path.isAbsolute(row.cwd || '') ||
              !Number.isFinite(Date.parse(row.updatedAt))) {
            throw acpError('PROTOCOL_ERROR', 'Invalid Antigravity session summary', 'session/list', undefined, {sessionId: row.sessionId});
          }
          rows.push(row);
        }
        cursor = page.nextCursor;
        if (cursor != null && (typeof cursor !== 'string' || !cursor || cursors.has(cursor) || cursors.size >= 1000)) {
          throw acpError('PROTOCOL_ERROR', 'Invalid Antigravity catalog cursor', 'session/list');
        }
        cursors.add(cursor);
      } while (cursor);
      } catch (error) { primary = error; throw error; }
      finally { await closeClient(c, primary); }
      }
      if (shuttingDown) throw acpError('SYSTEM_STOPPED', 'Bridge stopped during Antigravity synchronization', 'session/list');
      // Validate the complete catalog before changing any known rows.
      for (const row of rows) {
        const existing = sessions.get(idPrefix + row.sessionId);
        if (existing && existing.cwd !== row.cwd && !(nativeOnly && row.projectId && (row.projectless || path.isAbsolute(row.cwd || '')))) throw acpError('CWD_MISMATCH', 'Native Antigravity session directory changed', 'session/list', undefined, {threadId: existing.id});
      }
      for (const row of rows) await serial(idPrefix + row.sessionId, async () => {
        const id = idPrefix + row.sessionId, old = sessions.get(id);
        if (deleted.has(id)) return;
        if (active.has(id)) return; // A catalog snapshot must never overwrite an ongoing phone turn.
        const priorStatus = old ? thread(old).status.type : null;
        const priorRecency = old ? thread(old).recencyAt : null;
        const priorPinned = Boolean(old?.pinnedAt), priorArchived = Boolean(old?.archived);
        const priorRevision = old?.readState?.revision;
        const priorNativeState = nativeStates.get(id);
        // Catalog I/O happens outside serial(). A newer live read may already
        // have answered or replaced the question while this row was in flight.
        if (priorNativeState?.readSequence > readSequence) return;
        let waitingSteps = row.waitingSteps || [];
        let effectiveRowStatus = row.status || 'notLoaded';
        let effectiveNativeStatus = row.nativeStatus || null;
        let effectiveHasBgTask = Boolean(row.hasBackgroundTask);
        let effectiveBgStepIndices = Array.isArray(row.backgroundTaskStepIndices) ? row.backgroundTaskStepIndices : [];
        let effectiveRunningTasks = Array.isArray(row.runningTasks) ? row.runningTasks : [];
        const rowSig = `${row.updatedAt || ''}:${row.stepCount ?? ''}`;
        if (effectiveNativeStatus && effectiveNativeStatus !== 'CASCADE_RUN_STATUS_IDLE') {
          settledIdleSignatures.delete(id);
        } else if (effectiveNativeStatus === 'CASCADE_RUN_STATUS_IDLE' && settledIdleSignatures.get(id) === rowSig) {
          effectiveRowStatus = 'idle';
          effectiveHasBgTask = false;
          effectiveBgStepIndices = [];
        } else if (readNativeSteps && (
          (old && (priorStatus === 'active' || desktopMirrors.has(id)) && effectiveRowStatus === 'idle') ||
          (effectiveNativeStatus === 'CASCADE_RUN_STATUS_IDLE' && effectiveRowStatus === 'active')
        )) {
          const rowCwd = old?.cwd || row.cwd;
          const checkingIdleOverride = effectiveNativeStatus === 'CASCADE_RUN_STATUS_IDLE' && effectiveRowStatus === 'active';
          const cursor = desktopCursor(id, priorNativeState, row, checkingIdleOverride);
          const {fetchOffset} = cursor;
          let tailSteps = [];
          let tailFetchOffset = fetchOffset;
          let tailRow = row;
          let tailAvailable = false;
          try {
            const tailRes = await readNativeSteps(row.sessionId, fetchOffset);
            if (tailRes && Array.isArray(tailRes.steps)) {
              tailAvailable = true;
              const sliced = desktopBatch(priorNativeState, cursor, tailRes);
              tailSteps = sliced.effectiveSteps;
              tailFetchOffset = sliced.effectiveFetch;
              tailRow = tailRes.row ? {
                ...row,
                ...tailRes.row,
                backgroundTaskStepIndices: tailRes.row.backgroundTaskStepIndices ?? effectiveBgStepIndices,
                daemonTaskStepIndices: tailRes.row.daemonTaskStepIndices ?? row.daemonTaskStepIndices,
                runningTasks: tailRes.row.runningTasks ?? effectiveRunningTasks,
              } : row;
              if (old && sliced.effectiveSteps.length && (priorStatus === 'active' || desktopMirrors.has(id))) {
                const daemonStepSet = collectDaemonStepIndices(tailRow, effectiveRunningTasks);
                applyDesktopSteps(id, sliced.effectiveSteps, sliced.effectiveBase, sliced.effectiveFetch, rowCwd, {daemonStepSet});
              }
            }
          } catch (error) {
            onError(error);
          }
          // Keep polling an existing turn on an unavailable tail. An explicit
          // interruption remains authoritative, including during a read failure.
          if ((!tailAvailable && !row.interrupted) || awaitingNativeInput(id, priorNativeState, tailRow) ||
              isSessionStillRunningFromNative(tailRow, tailSteps, {fetchOffset: tailFetchOffset, cwd: rowCwd})) {
            effectiveRowStatus = 'active';
            waitingSteps = tailRow?.waitingSteps || waitingSteps;
            effectiveNativeStatus = tailRow?.nativeStatus || effectiveNativeStatus || 'CASCADE_RUN_STATUS_BUSY';
            effectiveHasBgTask = Boolean(tailRow?.hasBackgroundTask);
            effectiveBgStepIndices = tailRow?.backgroundTaskStepIndices || effectiveBgStepIndices;
            effectiveRunningTasks = Array.isArray(tailRow?.runningTasks) ? tailRow.runningTasks : effectiveRunningTasks;
          } else {
            effectiveRowStatus = 'idle';
            effectiveHasBgTask = false;
            effectiveBgStepIndices = [];
            effectiveRunningTasks = Array.isArray(tailRow?.runningTasks) ? tailRow.runningTasks : effectiveRunningTasks;
            if (effectiveNativeStatus === 'CASCADE_RUN_STATUS_IDLE') settledIdleSignatures.set(id, rowSig);
          }
        }
        const syncedRunningTasks = reconcileSessionRunningTasks(id, effectiveRunningTasks, effectiveRowStatus === 'active');
        nativeStates.set(id, {
          type: effectiveRowStatus,
          nativeStatus: effectiveNativeStatus,
          hasBackgroundTask: effectiveHasBgTask,
          backgroundTaskStepIndices: effectiveBgStepIndices,
          runningTasks: syncedRunningTasks,
          awaitingInput: effectiveRowStatus === 'active' ? priorNativeState?.awaitingInput : undefined,
          lastUserInputTime: desktopMirrors.has(id) ? priorNativeState?.lastUserInputTime : row.lastUserInputTime || null,
          lastUserInputStepIndex: desktopMirrors.get(id)?.baseOffset ?? row.lastUserInputStepIndex ?? null,
          stepCount: desktopMirrors.has(id) ? Math.max(priorNativeState?.stepCount ?? 0, row.stepCount ?? 0) : row.stepCount ?? null,
          trajectoryId: row.trajectoryId || null,
          readSequence,
          waitingSteps: effectiveRowStatus === 'active' ? waitingSteps : [],
          stepLimitCooldownUntil: priorNativeState?.stepLimitCooldownUntil || 0,
          lastStepErrorSig: priorNativeState?.lastStepErrorSig || null,
        });
        const updatedAt = Date.parse(row.updatedAt);
        const s = old ? {...old} : {version: 1, id, nativeId: row.sessionId, cwd: row.cwd,
          ...(row.projectless ? {projectless: true} : {}),
          title: row.title || 'Antigravity', createdAt: updatedAt, updatedAt, model: null, turns: [], imported: true};
        if (s.pendingModel && Number.isInteger(row.lastUserInputStepIndex) &&
            row.lastUserInputStepIndex > s.pendingModel.lastUserStep) s.pendingModel = null;
        s.nativeUpdatedAt = row.updatedAt;
        if (Number.isFinite(Date.parse(row.createdAt))) s.createdAt = Date.parse(row.createdAt);
        if (Number.isFinite(row.recencyAt)) s.nativeRecencyAt = row.recencyAt;
        if (writeAnnotations && row.annotations) {
          const ann = row.annotations;
          if (ann.title || row.title !== 'New chat') {
            s.title = ann.title || row.title;
            delete s.localTitle;
          }
          if (row.projectId) {
            s.cwd = row.cwd;
            s.projectless = Boolean(row.projectless);
          }
          if ('archived' in ann || s.nativeArchiveSeen) {
            s.archived = Boolean(ann.archived);
            s.nativeArchiveSeen = true;
          }
          if ('pinned' in ann || s.nativePinSeen) {
            s.pinnedAt = ann.pinned ? s.pinnedAt || s.createdAt : null;
            s.nativePinSeen = true;
          }
          if (row.readState) s.readState = row.readState;
        } else if (shouldAcceptNativeTitle(s, row.title)) s.title = row.title;
        s.updatedAt = Math.max(s.updatedAt, updatedAt);
        if (!old || JSON.stringify(s) !== JSON.stringify(old)) {
          const renamed = old && old.title !== s.title;
          const moved = old && old.cwd !== s.cwd;
          persistLocation(s, old);
          if (old) { Object.assign(old, s); if (!s.localTitle) delete old.localTitle; }
          else sessions.set(id, s);
          if (!old || moved) emit('thread/started', {thread: thread(s), remodexDesktopMirror: true});
          else if (renamed) emit('thread/name/updated', {threadId: id, threadName: s.title});
          if (old && priorPinned !== Boolean(s.pinnedAt)) emit('thread/section/changed', {threadId: id, sectionId: thread(s).sectionId});
          if (old && priorArchived !== Boolean(s.archived)) emit(s.archived ? 'thread/archived' : 'thread/unarchived', {threadId: id});
          if (old && s.readState && priorRevision !== s.readState.revision) emit('thread/readState/changed', {threadId: id, readState: s.readState});
        }
        if (old && priorRecency !== thread(s).recencyAt) emit('thread/recency/changed', {threadId: id, recencyAt: thread(s).recencyAt});
        if (priorStatus !== effectiveRowStatus || waitingForAnswer(priorNativeState) !== waitingForAnswer(nativeStates.get(id))) {
          emit('thread/status/changed', {threadId: id, status: runtimeStatus(s)});
        }
        syncDesktopApprovals(id, {...row, waitingSteps, status: effectiveRowStatus});
        if (effectiveRowStatus === 'active') {
          predictor.invalidate(id);
          ensureStepPoller();
        } else if (priorStatus === 'active' && effectiveRowStatus === 'idle') {
          finalizeDesktopMirror(id, row.interrupted ? 'interrupted' : 'completed');
          if (readNativeSteps) await syncHistory(s, {force: true}).catch(onError);
          if (!row.interrupted && s.queued?.length) scheduleDrainQueue(id);
        } else if (effectiveRowStatus !== 'active') {
          finalizeDesktopMirror(id, 'completed');
        }
      });
      const seen = new Set(rows.map(r => idPrefix + r.sessionId));
      for (const [id, value] of nativeStates) if (!seen.has(id) && !active.has(id) && value.type !== 'notLoaded') {
        nativeStates.set(id, {type: 'notLoaded'});
        syncDesktopApprovals(id, null);
        emit('thread/status/changed', {threadId: id, status: {type: 'notLoaded'}});
      }
      catalogRefreshedAt = Date.now();
    })().catch(error => {
      for (const [id, value] of nativeStates) if (!active.has(id) && value.type !== 'notLoaded') {
        nativeStates.set(id, {type: 'notLoaded'});
        emit('thread/status/changed', {threadId: id, status: {type: 'notLoaded'}, diagnostic: diagnostic(error)});
      }
      throw error;
    }).finally(() => { catalogRefresh = null; deletedDuringRefresh = null; });
    return catalogRefresh;
  }
  function desktopStepsToTurns(threadId, steps, cwd, options = {}) {
    return projectDesktopStepSlice(threadId, steps, cwd, options).turns;
  }
  function projectDesktopStepSlice(threadId, steps, cwd, {activeSession = false, baseStepOffset = 0, initialTurnStepIndex = null} = {}) {
    const turns = [];
    let current = null;
    let effectiveStartStep = baseStepOffset === 0 ? 0 : null;
    const noteStepEnd = (turn, step) => {
      if (!turn || !step?.metadata) return;
      const candidates = [step.metadata.completedAt, step.metadata.finishedGeneratingAt, step.metadata.createdAt]
        .map(parseStepTimestampMs)
        .filter(v => v != null);
      if (!candidates.length) return;
      const maxMs = Math.max(...candidates);
      if (turn.completedAt == null || maxMs > turn.completedAt) turn.completedAt = maxMs;
    };
    for (let i = 0; i < steps.length; i++) {
      const step = steps[i];
      if (!step || typeof step !== 'object') continue;
      const stepIdx = baseStepOffset + i;
      const stepCreatedAt = parseStepTimestampMs(step.metadata?.createdAt);
      if (step.type === 'CORTEX_STEP_TYPE_USER_INPUT') {
        if (effectiveStartStep == null) effectiveStartStep = stepIdx;
        const turnId = `${threadId}:step:${stepIdx}`;
        current = {
          id: turnId,
          status: 'completed',
          startedAt: stepCreatedAt,
          startedAtMs: stepCreatedAt,
          completedAt: stepCreatedAt,
          items: [nativeUserItem(threadId, stepIdx, step)],
        };
        turns.push(current);
        noteStepEnd(current, step);
        continue;
      }
      if (!current) {
        if (baseStepOffset > 0 && Number.isInteger(initialTurnStepIndex)) {
          const turnId = `${threadId}:step:${initialTurnStepIndex}`;
          current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
          turns.push(current);
          if (effectiveStartStep == null) effectiveStartStep = stepIdx;
        } else if (baseStepOffset > 0) {
          // Skip leading steps belonging to a prior partial turn unless its turnId anchor is known.
          continue;
        } else if (effectiveStartStep == null) {
          effectiveStartStep = stepIdx;
        }
      } else if (current.startedAtMs == null && stepCreatedAt != null) {
        current.startedAtMs = stepCreatedAt;
      }
      if (current) noteStepEnd(current, step);
      if (step.type === 'CORTEX_STEP_TYPE_PLANNER_RESPONSE' && step.plannerResponse) {
        if (!current) {
          const turnId = `${threadId}:step:${stepIdx}`;
          current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
          turns.push(current);
        }
        const pr = step.plannerResponse;
        if (typeof pr.thinking === 'string' && pr.thinking) {
          current.items.push({
            id: `${current.id}:step:${stepIdx}:reasoning`,
            type: 'reasoning',
            text: pr.thinking,
            content: [{type: 'text', text: pr.thinking}],
            summary: [pr.thinking],
            ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
          });
        }
        const rawReply = typeof pr.modifiedResponse === 'string' && pr.modifiedResponse ? pr.modifiedResponse
          : typeof pr.response === 'string' ? pr.response : '';
        const {text: reply} = sanitizeAgyAssistantReply(rawReply);
        if (reply) {
          current.items.push({
            id: `${current.id}:step:${stepIdx}:message`,
            type: 'agentMessage',
            text: reply,
            ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt + 1} : {}),
          });
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_RUN_COMMAND' && step.runCommand) {
        if (!current) {
          const turnId = `${threadId}:step:${stepIdx}`;
          current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
          turns.push(current);
        }
        const rc = step.runCommand;
        const rawOutput = typeof rc.combinedOutput?.full === 'string' ? rc.combinedOutput.full
          : typeof rc.combinedOutputSnapshot?.full === 'string' ? rc.combinedOutputSnapshot.full
          : typeof rc.stdout === 'string' ? rc.stdout : undefined;
        const output = typeof rawOutput === 'string' && rawOutput.length > 65536
          ? rawOutput.slice(0, 65536) + '\n...[truncated]'
          : rawOutput;
        const daemonDetached = isDaemonDetachedStep(step);
        current.items.push({
          id: `${current.id}:step:${stepIdx}:cmd`,
          type: 'commandExecution',
          command: rc.commandLine || rc.proposedCommandLine || rc.command || 'Antigravity command',
          cwd: rc.cwd || cwd,
          status: (daemonDetached || step.status === 'CORTEX_STEP_STATUS_DONE') ? 'completed' : step.status === 'CORTEX_STEP_STATUS_ERROR' ? 'failed' : 'inProgress',
          ...(output != null ? {aggregatedOutput: output} : {}),
          ...(rc.exitCode != null ? {exitCode: rc.exitCode} : {}),
          ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
        });
      } else if (step.type === 'CORTEX_STEP_TYPE_CHECKPOINT') {
        if (!current) {
          const turnId = `${threadId}:step:${stepIdx}`;
          current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
          turns.push(current);
        }
        const compactStatus = step.status === 'CORTEX_STEP_STATUS_DONE' ? 'completed'
          : step.status === 'CORTEX_STEP_STATUS_ERROR' || step.status === 'CORTEX_STEP_STATUS_CANCELED' ? 'failed'
          : 'inProgress';
        current.items.push({
          id: `${current.id}:step:${stepIdx}:compact`,
          type: 'contextCompaction',
          status: compactStatus,
          ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
        });
      } else if (step.type === 'CORTEX_STEP_TYPE_TASK_BOUNDARY' && step.taskBoundary) {
        const tb = step.taskBoundary;
        const label = [tb.taskName, tb.taskStatus].filter(Boolean).join(' · ').trim();
        if (label) {
          if (!current) {
            const turnId = `${threadId}:step:${stepIdx}`;
            current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
            turns.push(current);
          }
          current.items.push({
            id: `${current.id}:step:${stepIdx}:task`,
            type: 'reasoning',
            text: label,
            content: [{type: 'text', text: label}],
            summary: [label],
            ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
          });
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_GENERIC') {
        const g = classifyAgyGenericStep(step, cwd);
        if (g?.kind === 'plan') {
          if (!current) {
            const turnId = `${threadId}:step:${stepIdx}`;
            current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
            turns.push(current);
          }
          const planId = `${current.id}:plan`;
          const planItem = {
            id: planId,
            type: 'plan',
            explanation: g.explanation,
            plan: g.plan,
            text: g.text,
            ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
          };
          const existingIdx = current.items.findIndex(it => it.id === planId);
          // Keep the latest checklist at its update position, not the first plan's old page.
          if (existingIdx >= 0) current.items.splice(existingIdx, 1);
          current.items.push(planItem);
        } else if (g?.kind === 'focus') {
          if (!current) {
            const turnId = `${threadId}:step:${stepIdx}`;
            current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
            turns.push(current);
          }
          const focusId = `${current.id}:focus`;
          const focusItem = {
            id: focusId,
            type: 'reasoning',
            text: g.title,
            content: [{type: 'text', text: g.title}],
            summary: [g.title],
            ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
          };
          const existingIdx = current.items.findIndex(it => it.id === focusId);
          if (existingIdx >= 0) current.items.splice(existingIdx, 1);
          current.items.push(focusItem);
        } else if (g?.kind === 'command') {
          if (!current) {
            const turnId = `${threadId}:step:${stepIdx}`;
            current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
            turns.push(current);
          }
          const daemonDetached = isDaemonDetachedStep(step);
          current.items.push({
            id: `${current.id}:step:${stepIdx}:cmd`,
            type: 'commandExecution',
            command: g.command,
            cwd,
            status: (daemonDetached || step.status === 'CORTEX_STEP_STATUS_DONE') ? 'completed' : step.status === 'CORTEX_STEP_STATUS_ERROR' ? 'failed' : 'inProgress',
            ...(g.output != null ? {aggregatedOutput: g.output} : {}),
            ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
          });
        } else if (g?.kind === 'tool') {
          if (!current) {
            const turnId = `${threadId}:step:${stepIdx}`;
            current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
            turns.push(current);
          }
          const daemonDetached = isDaemonDetachedStep(step);
          current.items.push({
            id: `${current.id}:step:${stepIdx}:tool`,
            type: 'commandExecution',
            command: g.label,
            cwd,
            status: (daemonDetached || step.status === 'CORTEX_STEP_STATUS_DONE') ? 'completed' : step.status === 'CORTEX_STEP_STATUS_ERROR' ? 'failed' : 'inProgress',
            ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
          });
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_CODE_ACTION') {
        const change = extractAgyCodeAction(step, cwd);
        if (change) {
          if (!current) {
            const turnId = `${threadId}:step:${stepIdx}`;
            current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
            turns.push(current);
          }
          current.items.push({
            id: `${current.id}:step:${stepIdx}:edit`,
            type: 'fileChange',
            status: step.status === 'CORTEX_STEP_STATUS_DONE' ? 'completed' : step.status === 'CORTEX_STEP_STATUS_ERROR' ? 'failed' : 'inProgress',
            changes: [change],
            ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
          });
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_ASK_QUESTION') {
        const responses = step.completedInteractions?.[0]?.response?.askQuestion?.responses
          || step.askQuestion?.questions
          || step.completedInteractions?.[0]?.request?.askQuestion?.questions;
        if (Array.isArray(responses) && responses.length) {
          if (!current) {
            const turnId = `${threadId}:step:${stepIdx}`;
            current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
            turns.push(current);
          }
          const lines = responses.map((q, qIdx) => {
            const opts = Array.isArray(q.options) ? q.options : [];
            const selected = Array.isArray(q.selectedOptionIds)
              ? q.selectedOptionIds.map(oid => opts.find(o => o.id === oid)?.text || oid).filter(Boolean)
              : [];
            const writeIn = typeof q.writeInResponse === 'string' && q.writeInResponse.trim() ? q.writeInResponse.trim() : null;
            const answer = q.skipped
              ? '（本次未作答）'
              : [selected.join('；'), writeIn].filter(Boolean).join(' / ') || null;
            return answer ? `${qIdx + 1}. ${q.question}\n答：${answer}` : `${qIdx + 1}. ${q.question}`;
          });
          current.items.push({
            id: `${current.id}:step:${stepIdx}:question`,
            type: 'agentMessage',
            text: lines.join('\n\n'),
            ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
          });
        }
      } else if (step.type === 'CORTEX_STEP_TYPE_ERROR_MESSAGE' && step.errorMessage?.error?.shortError) {
        if (!current) {
          const turnId = `${threadId}:step:${stepIdx}`;
          current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
          turns.push(current);
        }
        current.items.push({
          id: `${current.id}:step:${stepIdx}:err`,
          type: 'commandExecution',
          command: step.errorMessage.error.shortError,
          cwd,
          status: 'failed',
          ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
        });
      } else {
        const simpleCmd = formatAgySimpleToolCommand(step, cwd);
        if (simpleCmd) {
          if (!current) {
            const turnId = `${threadId}:step:${stepIdx}`;
            current = {id: turnId, status: 'unknown', startedAtMs: stepCreatedAt, items: []};
            turns.push(current);
          }
          current.items.push({
            id: `${current.id}:step:${stepIdx}:tool`,
            type: 'commandExecution',
            command: simpleCmd,
            cwd,
            status: step.status === 'CORTEX_STEP_STATUS_DONE' ? 'completed' : step.status === 'CORTEX_STEP_STATUS_ERROR' ? 'failed' : 'inProgress',
            ...(stepCreatedAt != null ? {startedAtMs: stepCreatedAt} : {}),
          });
        }
      }
    }
    const preferChineseSummary = /^zh\b/i.test(String(env.REMODEX_AGY_RESPONSE_LANGUAGE ?? 'zh-CN'));
    for (let tIdx = 0; tIdx < turns.length; tIdx++) {
      const t = turns[tIdx];
      const isActiveLast = activeSession && tIdx === turns.length - 1;
      if (t.startedAt == null && t.startedAtMs != null) t.startedAt = t.startedAtMs;
      if (isActiveLast) {
        t.status = 'inProgress';
        delete t.completedAt;
        delete t.durationMs;
        if (preferChineseSummary) {
          t.items = t.items.map(it => {
            if (it.type !== 'reasoning' || it.id?.endsWith(':focus') || typeof it.text !== 'string' || HAS_CJK_RE.test(it.text)) {
              return it;
            }
            return {...it, summary: []};
          });
        }
      } else {
        // Antigravity task checklists and floating focus summaries are transient live indicators; omit them from settled history turns.
        t.items = cleanCompletedTurnItems(t.items);
        if (t.startedAt != null && t.completedAt != null && t.completedAt >= t.startedAt) {
          t.durationMs = t.completedAt - t.startedAt;
        }
      }
    }
    return {
      turns,
      effectiveStartStep: effectiveStartStep ?? (baseStepOffset + steps.length),
      sawUserTurn: turns.some(t => t.items.some(it => it.type === 'userMessage')),
    };
  }
  function persistObservedSession(s, next) {
    const changed = next.model && next.model !== s.model;
    if (changed) next.revision = (s.revision || 0) + 1;
    persist(next);
    Object.assign(s, next);
    if (changed) emit('remodex/runtimeSettings/updated', {threadId: s.id, runtimeSettings: thread(s).runtimeSettings});
  }
  async function inferModelFromNativeSteps(s, steps) {
    if (s.pendingModel || !managedLs) return s.model;
    const configs = await ensureNativeModelConfigs().catch(error => { onError(error); return cachedNativeModelConfigs; });
    for (let i = steps.length - 1; i >= 0; i--) {
      const selection = steps[i]?.userInput?.userConfig?.plannerConfig?.planModel;
      const selected = resolveNativeModelIdFromEnum(configs, selection);
      if (selected) return selected;
      if (steps[i]?.userInput) break;
    }
    for (let i = steps.length - 1; i >= 0; i--) {
      if (steps[i]?.userInput) break;
      const mapped = resolveNativeModelIdFromEnum(configs, steps[i]?.metadata?.generatorModel);
      if (mapped) return mapped;
    }
    return s.model || defaultNativeModelId || null;
  }
  async function syncHistory(s, {force = false, requireFull = false, targetStartStep = null} = {}) {
    const st = nativeStates.get(s.id);
    const hasNativeTrack = Boolean(readNativeSteps && nativeStates.has(s.id));
    const isNativeActive = st?.type === 'active';
    const totalSteps = Number.isInteger(st?.stepCount) ? st.stepCount : null;
    const targetVersion = s.nativeUpdatedAt
      ? `${s.nativeUpdatedAt}:${st?.stepCount ?? ''}:${st?.nativeStatus || ''}`
      : null;
    const curStart = Number.isInteger(s.loadedStartStep)
      ? s.loadedStartStep
      : (s.historyFormatVersion === HISTORY_FORMAT_VERSION ? 0 : null);
    if (active.has(s.id)) return;
    if (!force && !isNativeActive) {
      const versionReady = hasNativeTrack
        ? (s.historyFormatVersion === HISTORY_FORMAT_VERSION && Boolean(targetVersion) && s.historyVersion === targetVersion)
        : (!targetVersion || s.historyVersion === targetVersion);
      if (versionReady) {
        const satisfiesScope = !hasNativeTrack || (requireFull
          ? curStart === 0
          : (targetStartStep != null ? (curStart != null && curStart <= targetStartStep) : true));
        if (satisfiesScope) return;
      }
    }
    if (readNativeSteps && nativeStates.has(s.id)) {
      try {
        // Incremental tail sync: when the window is already loaded on current format, only fetch from the latest turn.
        const lastCachedTurnStep = Array.isArray(s.turns) && s.turns.length > 0 ? parseStepTurnIndex(s.turns.at(-1)?.id) : null;
        if (!force && !requireFull && targetStartStep == null &&
            s.historyFormatVersion === HISTORY_FORMAT_VERSION && curStart != null &&
            lastCachedTurnStep != null && totalSteps != null) {
          const lastUserStep = Number.isInteger(st?.lastUserInputStepIndex) ? st.lastUserInputStepIndex : lastCachedTurnStep;
          const reloadFrom = Math.max(curStart, Math.min(lastCachedTurnStep, lastUserStep));
          if (totalSteps > reloadFrom && (totalSteps - reloadFrom) <= MAX_INCREMENTAL_TAIL_GAP_STEPS) {
            const tailRes = await readNativeSteps(s.nativeId, reloadFrom);
            if (tailRes && Array.isArray(tailRes.steps) && tailRes.steps.length > 0) {
              const actualReload = Number.isInteger(tailRes.stepOffset) ? tailRes.stepOffset : reloadFrom;
              const initTurn = (actualReload > 0 && actualReload >= lastCachedTurnStep && tailRes.steps[0]?.type !== 'CORTEX_STEP_TYPE_USER_INPUT')
                ? lastCachedTurnStep
                : null;
              const tailSlice = projectDesktopStepSlice(s.id, tailRes.steps, s.cwd, {
                activeSession: isNativeActive,
                baseStepOffset: actualReload,
                initialTurnStepIndex: initTurn,
              });
              if (tailSlice.turns.length > 0) {
                const tailTurnIds = new Set(tailSlice.turns.map(t => t.id));
                const replaceCutoff = Math.min(lastCachedTurnStep, actualReload);
                const prefixTurns = s.turns
                  .filter(t => {
                    if (tailTurnIds.has(t.id)) return false;
                    const ts = parseStepTurnIndex(t.id);
                    return ts != null && ts < replaceCutoff;
                  })
                  .map(t => ({
                    ...t,
                    status: t.status === 'inProgress' ? 'completed' : t.status,
                    items: cleanCompletedTurnItems(t.items),
                  }));
                const mergedTurns = [...prefixTurns, ...tailSlice.turns];
                const inferredModel = await inferModelFromNativeSteps(s, tailRes.steps);
                const next = {
                  ...s,
                  ...(inferredModel ? {model: inferredModel} : {}),
                  turns: mergedTurns,
                  loadedStartStep: prefixTurns.length > 0 ? curStart : (actualReload === 0 ? 0 : tailSlice.effectiveStartStep),
                  loadedEndStep: actualReload + tailRes.steps.length,
                  historyVersion: isNativeActive ? null : targetVersion,
                  historyFormatVersion: HISTORY_FORMAT_VERSION,
                };
                persistObservedSession(s, next);
                return;
              }
            }
          }
        }

        // Tail-windowed load, backward expansion, or full load when required.
        let fetchOffset;
        if (requireFull || targetStartStep === 0 || totalSteps == null || totalSteps <= INITIAL_HISTORY_STEP_WINDOW) {
          fetchOffset = 0;
        } else if (targetStartStep != null) {
          fetchOffset = Math.max(0, targetStartStep);
        } else {
          const lastUser = Number.isInteger(st?.lastUserInputStepIndex) ? st.lastUserInputStepIndex : null;
          fetchOffset = (lastUser != null && (totalSteps - lastUser) <= 320)
            ? Math.max(0, Math.min(lastUser, totalSteps - INITIAL_HISTORY_STEP_WINDOW))
            : Math.max(0, totalSteps - INITIAL_HISTORY_STEP_WINDOW);
        }

        let nativeRes = null;
        let projected = null;
        let actualOffset = fetchOffset;
        for (let attempt = 0; attempt < 4; attempt++) {
          nativeRes = await readNativeSteps(s.nativeId, fetchOffset);
          if (!nativeRes || !Array.isArray(nativeRes.steps)) break;
          actualOffset = Number.isInteger(nativeRes.stepOffset) ? nativeRes.stepOffset : fetchOffset;
          if (!nativeRes.steps.length) {
            projected = {turns: [], effectiveStartStep: actualOffset, sawUserTurn: false};
            break;
          }
          const rowLastUser = Number.isInteger(nativeRes.row?.lastUserInputStepIndex)
            ? nativeRes.row.lastUserInputStepIndex
            : (Number.isInteger(st?.lastUserInputStepIndex) ? st.lastUserInputStepIndex : null);
          const firstCachedTurnStep = parseStepTurnIndex(s.turns?.[0]?.id);
          let continuationTurnStep = null;
          if (actualOffset > 0) {
            if (rowLastUser != null && actualOffset > rowLastUser) continuationTurnStep = rowLastUser;
            else if (targetStartStep != null && firstCachedTurnStep != null && actualOffset > firstCachedTurnStep) continuationTurnStep = firstCachedTurnStep;
          }
          projected = projectDesktopStepSlice(s.id, nativeRes.steps, s.cwd, {
            activeSession: isNativeActive,
            baseStepOffset: actualOffset,
            initialTurnStepIndex: continuationTurnStep,
          });
          if (actualOffset > 0 && attempt < 3) {
            const totalItems = projected.turns.reduce((sum, t) => sum + t.items.length, 0);
            const needMoreForExpansion = targetStartStep != null && curStart != null && projected.effectiveStartStep >= curStart;
            const needMoreForInitial = targetStartStep == null && (projected.turns.length === 0 || totalItems < 10);
            if (projected.turns.length === 0 || needMoreForExpansion || needMoreForInitial) {
              fetchOffset = Math.max(0, actualOffset - OLDER_HISTORY_STEP_CHUNK);
              continue;
            }
          }
          break;
        }

        if (nativeRes && Array.isArray(nativeRes.steps) && nativeRes.steps.length && projected) {
          const nextLoadedStart = actualOffset === 0 ? 0 : projected.effectiveStartStep;
          const canCommit = projected.turns.length > 0 && (
            force ||
            targetStartStep != null ||
            s.historyFormatVersion !== HISTORY_FORMAT_VERSION ||
            s.loadedStartStep == null ||
            nextLoadedStart <= s.loadedStartStep ||
            isNativeActive ||
            (actualOffset === 0 && projected.turns.length >= s.turns.length)
          );
          if (canCommit) {
            const inferredModel = actualOffset + nativeRes.steps.length < (s.loadedEndStep || 0)
              ? s.model : await inferModelFromNativeSteps(s, nativeRes.steps);
            // Desktop steps already carry deterministic step-index turn/item IDs.
            // Never pass them through positional ACP reconcileHistory, which shifts IDs across steps
            // whenever tool extraction changes and causes duplicate item IDs / corrupted pagination.
            const next = {
              ...s,
              ...(inferredModel ? {model: inferredModel} : {}),
              turns: projected.turns,
              loadedStartStep: nextLoadedStart,
              loadedEndStep: actualOffset + nativeRes.steps.length,
              historyVersion: isNativeActive ? null : targetVersion,
              historyFormatVersion: HISTORY_FORMAT_VERSION,
            };
            persistObservedSession(s, next);
            return;
          }
        }
        if (nativeOnly) {
          if (s.turns.length === 0) {
            const next = {...s, loadedStartStep: 0, loadedEndStep: 0, historyVersion: targetVersion, historyFormatVersion: HISTORY_FORMAT_VERSION};
            persist(next);
            Object.assign(s, next);
          }
          return;
        }
      } catch (error) {
        if (nativeOnly) throw error;
        onError(error);
      }
    }
    if (nativeOnly) {
      throw acpError('NATIVE_OFFLINE', 'Antigravity language_server is not available to sync history', 'history', undefined, {threadId: s.id});
    }
    const previous = connections.get(s.id);
    if (previous) await closeClient(previous);
    const c = await newClient(), replay = createHistoryReplay(s.id);
    replays.set(s.id, {client: c, replay});
    let primary;
    try {
      const version = s.nativeUpdatedAt;
      const info = await c.restoreSession(s.nativeId, s.cwd, {replay: true});
      if (replay.error) throw replay.error;
      const turns = reconcileHistory(s.turns, replay.turns);
      const next = {...s, turns, historyVersion: version, historyFormatVersion: HISTORY_FORMAT_VERSION};
      if (info.models?.currentModelId) next.model = MODEL_PREFIX + info.models.currentModelId;
      if (next.model !== s.model) next.revision = (s.revision || 0) + 1;
      persist(next); // Publish only a complete, durable replay, never a partial successful history.
      Object.assign(s, next);
    } catch (error) {
      primary = replay.error || error;
      if (primary !== error) (primary.suppressed ||= []).push(error);
      throw primary;
    } finally { replays.delete(s.id); await closeClient(c, primary); }
  }
  async function applyAccessMode(s, c) {
    const info = loaded.get(s.id);
    if (!info?.modes?.availableModes || !s.accessMode) return;
    const targetMode = s.accessMode === 'full-access' ? 'accept-edits' : 'default';
    const available = info.modes.availableModes.some(m => m.id === targetMode);
    if (available && info.modes.currentModeId !== targetMode) {
      await c.client.request('session/set_mode', {sessionId: s.nativeId, modeId: targetMode});
      info.modes.currentModeId = targetMode;
    }
  }
  async function open(s) {
    let c = connections.get(s.id);
    if (c?.client?.failure) { await closeClient(c); c = null; }
    if (!c) { c = await newClient(); connections.set(s.id, c); }
    if (!loaded.has(s.id)) {
      let info;
      try { info = await c.restoreSession(s.nativeId, s.cwd, {replay: false}); }
      catch (error) { await closeClient(c, error); throw error; }
      loaded.set(s.id, info);
      if (info.models?.currentModelId) {
        const observedModel = MODEL_PREFIX + info.models.currentModelId;
        if (s.model !== observedModel) {
          s.model = observedModel; s.revision = (s.revision || 0) + 1; s.updatedAt = Date.now(); persist(s);
        }
      }
    }
    // Respect native desktop mode when accessMode is unset; apply only an explicit session policy.
    await applyAccessMode(s, c);
    return c;
  }
  function serial(id, action) {
    const before = locks.get(id) || Promise.resolve();
    const next = before.catch(() => {}).then(action);
    locks.set(id, next);
    return next.finally(() => { if (locks.get(id) === next) locks.delete(id); });
  }
  async function setModel(s, model) {
    if (!model || model === s.model) return;
    if (!model.startsWith(MODEL_PREFIX)) throw acpError('RUNTIME_MISMATCH', 'Choose an Antigravity model for this chat', 'model');
    const c = await open(s);
    const native = model.slice(MODEL_PREFIX.length);
    const info = loaded.get(s.id);
    if (!info.models?.availableModels?.some(m => m.modelId === native)) {
      throw acpError('UNSUPPORTED_MODEL', `Model is not available for this Antigravity session: ${native}`, 'model');
    }
    try { await c.client.request('session/set_model', {sessionId: s.nativeId, modelId: native}); }
    catch (error) {
      // Never reuse an unconfirmed selection, including a delayed RPC acknowledgement.
      await closeClient(c, error);
      throw error;
    }
    s.model = model; s.revision = (s.revision || 0) + 1; s.updatedAt = Date.now(); persist(s);
  }
  function receive(message, c) {
    if (message.method !== 'session/update') return;
    const id = idPrefix + message.params?.sessionId;
    const replay = replays.get(id);
    if (replay?.client === c) { replay.replay.receive(message.params.update); return; }
    const state = active.get(id);
    if (!state || state.client !== c || state.failure) return;
    try {
      const update = message.params.update;
      if (update.sessionUpdate === 'agent_message_chunk' || update.sessionUpdate === 'agent_thought_chunk') {
        if (update.content?.type !== 'text') throw acpError('UNSUPPORTED_OUTPUT', 'Unsupported Antigravity message content', 'session/update', undefined, {type: update.content?.type});
        const reasoning = update.sessionUpdate === 'agent_thought_chunk';
        const type = reasoning ? 'reasoning' : 'agentMessage';
        let item = state.turn.items.at(-1);
        if (item?.type !== type) {
          item = {id: `${state.turn.id}:${state.turn.items.length}`, type, ...(reasoning ? {content: []} : {text: ''})};
          state.turn.items.push(item);
          emit('item/started', {threadId: id, turnId: state.turn.id, item: {...item}});
        }
        const delta = update.content.text;
        if (reasoning) {
          item.text = (item.text || '') + delta;
          item.content = [{type: 'text', text: item.text}];
          item.summary = [item.text];
          emit('item/reasoning/summaryTextDelta', {threadId: id, turnId: state.turn.id, itemId: item.id, summaryIndex: 0, delta});
        } else item.text += delta;
        emit(reasoning ? 'item/reasoning/textDelta' : 'item/agentMessage/delta', {threadId: id, turnId: state.turn.id, itemId: item.id, delta});
      } else if (update.sessionUpdate === 'tool_call' || update.sessionUpdate === 'tool_call_update') {
        let item = state.turn.items.find(i => i.id === update.toolCallId);
        const fresh = !item;
        if (!item) {
          item = {id: update.toolCallId, type: update.kind === 'edit' ? 'fileChange' : 'commandExecution', status: 'inProgress'};
          state.turn.items.push(item);
        }
        const raw = update.rawInput || {};
        if (item.type === 'commandExecution') {
          item.command = raw.CommandLine || update.title || item.command || 'Antigravity tool';
          item.cwd = state.session.cwd;
          if (update.rawOutput != null) item.aggregatedOutput = typeof update.rawOutput === 'string' ? update.rawOutput
            : update.rawOutput.output || JSON.stringify(update.rawOutput);
          if (update.rawOutput?.exit_code != null) item.exitCode = update.rawOutput.exit_code;
        } else if (update.content) {
          item.changes = update.content.filter(c => c.type === 'diff').map(c => ({path: c.path, kind: c.oldText == null ? 'add' : 'update', diff: c.newText || ''}));
        }
        item.status = update.status === 'completed' ? 'completed' : update.status === 'failed' ? 'failed' : 'inProgress';
        // Retain original tool evidence even when the phone uses a compact projection.
        item.acp = {...item.acp, ...update};
        if (fresh || item.status !== 'inProgress') emit(fresh ? 'item/started' : 'item/completed', {threadId: id, turnId: state.turn.id, item: {...item}});
      }
      persist(state.session);
    } catch (error) {
      state.failure ||= error;
      try { state.client.cancel(state.session.nativeId); } catch (secondary) { (state.failure.suppressed ||= []).push(secondary); }
    }
  }
  function permissionRequest(p, c) {
    const threadId = idPrefix + p.sessionId, state = active.get(threadId);
    if (!state || state.client !== c) { c.answerPermission(p.id, null); return; }
    if (state.session.accessMode === 'full-access') {
      const autoOption = p.options?.find(o => o.kind === 'allow_always') || p.options?.find(o => o.kind === 'allow_once');
      if (autoOption?.optionId) {
        c.answerPermission(p.id, autoOption.optionId);
        return;
      }
    }
    const id = APPROVAL_PREFIX + randomUUID();
    const method = p.toolCall?.kind === 'edit' ? 'item/fileChange/requestApproval' : 'item/commandExecution/requestApproval';
    const params = {
      threadId, turnId: state.turn.id, itemId: p.toolCall?.toolCallId,
      command: p.toolCall?.rawInput?.CommandLine || p.toolCall?.title,
      reason: p.toolCall?.title || 'Antigravity requests permission', runtimeProvider: 'antigravity',
      acp: {toolCall: p.toolCall, options: p.options},
    };
    approvals.set(id, {...p, client: c, threadId, message: {method, params}});
    emit(method, params, id);
  }
  function ownsClientResponse(message) { return typeof message?.id === 'string' && message.id.startsWith(APPROVAL_PREFIX); }
  async function answerDesktopQuestion(id, dp, message) {
    const answers = message.result?.answers;
    const cancelled = Boolean(message.error) || !answers || typeof answers !== 'object' || !Object.keys(answers).length;
    let failure;
    try {
      if (!respondNativeInteraction) throw acpError('NATIVE_OWNER_UNAVAILABLE', 'Native question responder unavailable',
        'item/tool/requestUserInput', undefined, {notSubmitted: true, stepIndex: dp.stepIndex});
      await respondNativeInteraction(dp.nativeId, {
        trajectoryId: dp.trajectoryId, stepIndex: dp.stepIndex, waitingStep: dp.waitingStep,
        askQuestion: {answers, cancelled},
      });
    } catch (error) {
      failure = error;
      onError(error);
    }
    // A WebSocket reply (or even a successful submission) does not mean
    // the executor has resumed. Only syncDesktopApprovals resolves the form.
    if (shuttingDown || desktopApprovals.get(id) !== dp) return;
    try {
      if (catalogRefresh) await catalogRefresh;
      if (!shuttingDown && desktopApprovals.get(id) === dp) await refreshThreadCatalog({force: true});
    } catch (error) { onError(error); }
    if (shuttingDown || desktopApprovals.get(id) !== dp) return;
    // A successful submission may still be visible in a stale owner snapshot.
    // Do not resend it or invite a second answer on reconnect.
    if (failure) {
      dp.submitting = false;
      emit(dp.message.method, dp.message.params, id);
    }
  }
  function handleClientResponse(message) {
    const dp = desktopApprovals.get(message.id);
    if (dp) {
      if (dp.waitingStep?.interactionKind === 'askQuestion') {
        if (!dp.submitting) {
          dp.submitting = true;
          answerDesktopQuestion(message.id, dp, message).catch(onError);
        }
        return true;
      }
      desktopApprovals.delete(message.id);
      emit('serverRequest/resolved', {requestId: message.id, threadId: dp.threadId});
      if (respondNativeInteraction) {
        const decision = message.result?.decision;
        const allow = !message.error && (decision === 'accept' || decision === 'acceptForSession');
        const forSession = !message.error && decision === 'acceptForSession';
        if (forSession) desktopSessionAutoApproved.add(dp.threadId);
        respondNativeInteraction(dp.nativeId, {
          trajectoryId: dp.trajectoryId, stepIndex: dp.stepIndex, allow, forSession, waitingStep: dp.waitingStep,
        }).catch(onError);
      }
      return true;
    }
    const p = approvals.get(message.id);
    if (!p) return false; // Late responses never reach the Codex runtime.
    const decision = message.result?.decision;
    const kind = decision === 'accept' ? 'allow_once' : decision === 'acceptForSession' ? 'allow_always' : 'reject_once';
    const option = !message.error && (p.options?.find(o => o.kind === kind) ||
      (decision === 'acceptForSession' ? p.options?.find(o => o.kind === 'allow_once') : null));
    p.client.answerPermission(p.id, option?.optionId || null);
    approvals.delete(message.id);
    emit('serverRequest/resolved', {requestId: message.id, threadId: p.threadId});
    return true;
  }
  // Submission is an acknowledgement, not an input step. Project the first
  // available native batch now, or let the regular live reader do it later.
  async function observeSubmission(s, prior, {clientId, content, steer = false}) {
    const id = s.id;
    // Empty trajectories can report zero for both the count and the last
    // index. Step zero is then the first input, not one we have already read.
    const from = prior.stepCount === 0 ? 0 : Math.max(0, prior.stepCount ?? 0, (prior.lastUserInputStepIndex ?? -1) + 1);
    const now = Date.now();
    s.updatedAt = s.visitedAt = now;
    s.historyVersion = null;
    persist(s);
    const state = {
      ...prior, type: 'active', nativeStatus: 'CASCADE_RUN_STATUS_RUNNING',
      waitingSteps: [], readSequence: ++nativeReadSequence,
      ...(!steer && readNativeSteps ? {awaitingInput: {from, since: now}} : {}),
    };
    nativeStates.set(id, state);
    settledIdleSignatures.delete(id);
    predictor.invalidate(id);
    if (!steer) {
      emit('thread/name/updated', {threadId: id, threadName: s.title});
      emit('thread/status/changed', {threadId: id, status: runtimeStatus(s)});
    }
    ensureStepPoller();
    if (!readNativeSteps) return null;
    setImmediate(() => { pollDesktopMirrorsOnce().catch(onError); });
    const cursor = desktopCursor(id, state);
    let result;
    try {
      result = await readNativeSteps(s.nativeId, cursor.fetchOffset);
    } catch (cause) {
      // Already submitted. A read failure must not invite a second send.
      onError(acpError('NATIVE_STEP_READ_FAILED', 'Cannot read submitted Antigravity input',
        'observeSubmission', cause, {threadId: id, submitted: true, offset: cursor.fetchOffset}));
      return null;
    }
    if (!result?.steps?.length) return null;
    const {effectiveSteps, effectiveFetch, effectiveBase} = desktopBatch(state, cursor, result);
    const inputs = [];
    for (const [i, step] of effectiveSteps.entries()) {
      if (step?.type === 'CORTEX_STEP_TYPE_USER_INPUT' && effectiveFetch + i >= from)
        inputs.push({index: effectiveFetch + i, clientId: step.userInput?.clientMessageId});
    }
    // Older native owners can omit clientMessageId. Only associate original
    // upload paths when the acknowledgement identifies an unambiguous input.
    const match = inputs.find(input => clientId && input.clientId === clientId) ??
      (inputs.length === 1 && !inputs[0].clientId ? inputs[0] : null);
    applyDesktopSteps(id, effectiveSteps, effectiveBase, effectiveFetch, s.cwd, {
      daemonStepSet: collectDaemonStepIndices(result.row, state.runningTasks),
      submission: match ? {index: match.index, clientId, content} : null,
    });
    return match ? `${id}:step:${match.index}` : null;
  }
  // Called within the session's serial queue. Do not publish an optimistic annotation.
  async function annotate(s, patch, options = {}) {
    const result = await writeAnnotations(s.nativeId, patch, options);
    const row = result.row;
    const ann = row.annotations || {};
    const next = {...s, readState: nativeReadState(row)};
    if (ann.title || row.summary) next.title = ann.title || row.summary;
    // Proto JSON can omit a confirmed false value when restoring or unpinning.
    if ('archived' in ann || s.nativeArchiveSeen || (!result.skipped && 'archived' in patch)) {
      next.archived = Boolean(ann.archived);
      next.nativeArchiveSeen = true;
    }
    if ('pinned' in ann || s.nativePinSeen || (!result.skipped && 'pinned' in patch)) {
      next.pinnedAt = ann.pinned ? s.pinnedAt || Date.now() : null;
      next.nativePinSeen = true;
    }
    const state = nativeStates.get(s.id);
    if (state) state.readSequence = ++nativeReadSequence;
    if (summaryIndex && Object.hasOwn(summaryIndex, s.nativeId)) summaryIndex[s.nativeId] = row;
    persist(next);
    const previous = {...s};
    Object.assign(s, next);
    if (previous.title !== s.title) emit('thread/name/updated', {threadId: s.id, threadName: s.title});
    if (Boolean(previous.archived) !== Boolean(s.archived)) emit(s.archived ? 'thread/archived' : 'thread/unarchived', {threadId: s.id});
    if (Boolean(previous.pinnedAt) !== Boolean(s.pinnedAt)) emit('thread/section/changed', {threadId: s.id, sectionId: thread(s).sectionId});
    if (previous.readState?.revision !== next.readState.revision)
      emit('thread/readState/changed', {threadId: s.id, readState: next.readState});
    return result;
  }
  async function startTurnForSession(s, params, method = 'turn/start', {echoInput = null} = {}) {
    const id = s.id;
    if (active.has(id)) throw acpError('SESSION_BUSY', 'Antigravity already has a running turn', method);
    if (s.archived) throw acpError('SESSION_ARCHIVED', 'Restore this Antigravity chat before using it', method);
    const blocks = promptBlocks(params.input);
    const userContent = Array.isArray(echoInput) && echoInput.length ? echoInput : params.input;
    if (params.collaborationMode?.mode === 'plan') throw acpError('UNSUPPORTED_MODE', 'Plan mode is not yet supported in the Antigravity adapter', method);
    if (sendNativeMessage) {
      const requestedModel = params.model || s.model || null;
      const priorNative = nativeStates.get(id) || {};
      const clientId = params.clientUserMessageId?.trim?.() || null;
      const nativeSent = await sendNativeMessage(s.nativeId, blocks, {
        ...(clientId ? {clientMessageId: clientId} : {}),
        model: requestedModel,
        fullAccess: s.accessMode === 'full-access',
      });
      if (nativeSent?.submitted) {
        delete s.pendingModel;
        if (params.model && params.model !== s.model) {
          s.model = params.model;
          s.revision = (s.revision || 0) + 1;
        }
        if (!s.turns.length && s.title === 'New chat') {
          const text = blocks.filter(b => b.type === 'text').map(b => b.text).join(' ').trim();
          const seed = writeAnnotations ? agyTitleSeed(text) : text.slice(0, 80);
          s.title = seed || 'New chat';
          if (writeAnnotations && s.createdFromPhone && (priorNative.stepCount ?? 0) === 0 &&
              (priorNative.lastUserInputStepIndex ?? -1) < 0 && HAS_CJK_RE.test(seed)) {
            // The turn was already accepted. A title error must never invite a duplicate send.
            serial(id, async () => {
              if (!shuttingDown && s.title === seed) await annotate(s, {title: seed}, {onlyUntitled: true});
            }).catch(onError);
          }
        }
        delete s.createdFromPhone;
        const turnId = await observeSubmission(s, priorNative, {clientId, content: userContent});
        return turnId ? {turn: {id: turnId, status: 'inProgress'}}
          : {submitted: true, pendingUserInput: true};
      }
      if (nativeOnly) {
        throw acpError('NATIVE_OFFLINE', 'Antigravity language_server is not available to submit turn', method, undefined, {threadId: id, notSubmitted: true});
      }
    }
    const client = await open(s);
    if (blocks.some(b => b.type === 'image') && client.info?.agentCapabilities?.promptCapabilities?.image !== true) throw acpError('UNSUPPORTED_INPUT', 'This Antigravity runtime does not accept images', method);
    await setModel(s, params.model);
    const turnStartMs = Date.now();
    const turn = {id: 'agy-turn:' + randomUUID(), status: 'inProgress', startedAt: turnStartMs, startedAtMs: turnStartMs, items: []};
    turn.items.push({id: turn.id + ':user', type: 'userMessage', content: userContent});
    const previous = {title: s.title, updatedAt: s.updatedAt, visitedAt: s.visitedAt};
    if (!s.turns.length && s.title === 'New chat') {
      s.title = blocks.filter(b => b.type === 'text').map(b => b.text).join(' ').trim().slice(0, 80) || 'New chat';
    }
    s.turns.push(turn); s.updatedAt = Date.now(); s.visitedAt = Date.now();
    try { persist(s); } catch (error) {
      s.turns.pop(); Object.assign(s, previous);
      error.data = {...error.data, notSubmitted: true};
      throw error;
    }
    emit('thread/name/updated', {threadId: id, threadName: s.title});
    predictor.invalidate(id, turn.id);
    const state = {session: s, turn, client}; active.set(id, state);
    emit('turn/started', {threadId: id, turnId: turn.id, turn: {...turn, items: []}});
    emit('item/completed', {threadId: id, turnId: turn.id, item: turn.items[0]});
    state.done = runTurn(state, blocks);
    return {turn: {id: turn.id, status: 'inProgress'}};
  }
  async function steerTurnForSession(s, params, method = 'turn/steer', {echoInput = null} = {}) {
    const id = s.id;
    if (s.archived) {
      throw acpError('SESSION_ARCHIVED', 'Restore this Antigravity chat before using it', method, undefined, {notSubmitted: true});
    }
    let blocks;
    try {
      blocks = promptBlocks(params.input);
    } catch (error) {
      error.data = {...error.data, notSubmitted: true};
      throw error;
    }
    if (params.collaborationMode?.mode === 'plan') {
      throw acpError('UNSUPPORTED_MODE', 'Plan mode is not yet supported in the Antigravity adapter', method, undefined, {notSubmitted: true});
    }
    if (!sendNativeMessage || active.has(id)) {
      throw acpError('STEER_UNSUPPORTED', 'In-flight steering requires the native Antigravity language_server runtime', method, undefined, {notSubmitted: true});
    }
    const priorNative = nativeStates.get(id);
    if (priorNative?.type !== 'active') {
      throw acpError('TURN_NOT_ACTIVE', 'The active Antigravity turn has already finished', method, undefined, {notSubmitted: true});
    }
    if (waitingForAnswer(priorNative)) {
      throw acpError('WAITING_ON_USER_INPUT', 'Answer the pending Antigravity question before steering', method, undefined, {notSubmitted: true});
    }
    const expectedTurnId = typeof params.expectedTurnId === 'string' && params.expectedTurnId.trim()
      ? params.expectedTurnId.trim()
      : (typeof params.expected_turn_id === 'string' && params.expected_turn_id.trim() ? params.expected_turn_id.trim() : null);
    const nativeTurnId = Number.isInteger(priorNative.lastUserInputStepIndex)
      ? `${id}:step:${priorNative.lastUserInputStepIndex}`
      : (s.turns.at(-1)?.id || `${id}:step:0`);
    const candidateTurnIds = new Set([desktopMirrors.get(id)?.turnId, nativeTurnId].filter(Boolean));
    if (expectedTurnId && !candidateTurnIds.has(expectedTurnId)) {
      throw acpError('TURN_MISMATCH', 'The active Antigravity turn changed before steering', method, undefined, {notSubmitted: true, expectedTurnId});
    }
    const userContent = Array.isArray(echoInput) && echoInput.length ? echoInput : params.input;
    const requestedModel = params.model || s.model || null;
    const clientMessageId = typeof params.clientUserMessageId === 'string' && params.clientUserMessageId.trim()
      ? params.clientUserMessageId.trim()
      : null;
    const nativeSent = await sendNativeMessage(s.nativeId, blocks, {
      model: requestedModel,
      fullAccess: s.accessMode === 'full-access',
      deliveryStrategy: 'MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION',
      ...(clientMessageId ? {clientMessageId} : {}),
    });
    if (!nativeSent?.submitted) {
      throw acpError('NATIVE_OFFLINE', 'Antigravity language_server is not available to submit steer', method, undefined, {threadId: id, notSubmitted: true});
    }
    if (params.model && params.model !== s.model) {
      s.model = params.model;
      s.revision = (s.revision || 0) + 1;
    }
    const turnId = await observeSubmission(s, priorNative, {clientId: clientMessageId, content: userContent, steer: true});
    return turnId ? {turnId, steered: true}
      : {turnId: desktopMirrors.get(id)?.turnId || nativeTurnId, steered: true, pendingNextInvocation: true};
  }
  function notifyQueueChanged(id) {
    // Android reconciles its outbox by receipt against thread/queue/list.
    // Never turn a notification failure into a second submission.
    try { emit('thread/queue/changed', {threadId: id}); }
    catch (cause) { onError(acpError('NOTIFICATION_FAILED', 'Cannot notify AGY queue change', 'thread/queue/changed', cause, {threadId: id})); }
  }
  function commitQueue(s, queued) {
    persist({...s, queued});
    s.queued = queued;
    notifyQueueChanged(s.id);
  }
  function scheduleDrainQueue(id) {
    if (shuttingDown) return;
    setImmediate(() => {
      serial(id, async () => {
        if (shuttingDown) return;
        const s = sessions.get(id);
        if (!s || !s.queued?.length || active.has(id) || nativeStates.get(id)?.type === 'active' || s.archived) return;
        const [next, ...remaining] = s.queued;
        // Resolve before reserving. A missing or changed file leaves the
        // pending entry intact for the phone to edit or remove.
        const input = next.uploads?.length ? await queuedTurnInput(next) : next.input;
        if (shuttingDown || sessions.get(id) !== s || s.queued?.[0] !== next || s.archived ||
            active.has(id) || nativeStates.get(id)?.type === 'active') return;
        const echoInput = next.uploads?.length ? next.input : next.echoInput;
        // Reserve before submission, but do not expose a temporary removal to the phone.
        persist({...s, queued: remaining});
        s.queued = remaining;
        try {
          await startTurnForSession(s, {input, model: next.model, clientUserMessageId: next.clientUserMessageId}, 'turn/start', {echoInput});
        } catch (error) {
          if (error.data?.notSubmitted) {
            s.queued.unshift(next);
            try { persist(s); } catch (secondary) { (error.suppressed ||= []).push(secondary); }
          }
          onError(error);
          return;
        }
        notifyQueueChanged(id);
      }).catch(onError);
    });
  }
  async function runTurn(state, blocks) {
    const {session: s, turn} = state;
    try {
      const result = await state.client.prompt(s.nativeId, blocks, {timeoutMs: promptTimeoutMs});
      if (state.failure) throw state.failure;
      turn.stopReason = result.stopReason;
      if (result.stopReason === 'cancelled') turn.cancelSource = state.cancelSource || 'agent';
      turn.status = result.stopReason === 'cancelled' ? 'interrupted' : result.stopReason === 'end_turn' ? 'completed' : 'failed';
      if (turn.status === 'failed') turn.error = {message: `Antigravity stopped: ${result.stopReason}`, diagnostic: {stage: 'session/prompt', result}};
    } catch (error) {
      if (state.failure && error !== state.failure) (state.failure.suppressed ||= []).push(error);
      const primary = state.failure || error;
      turn.status = 'failed'; turn.error = {message: primary.message, diagnostic: diagnostic(primary)};
      onError(primary);
      // A timeout does not confirm that the agent stopped. Retire its transport
      // before another request can run; other affected turns retain their failure.
      if (primary.code === 'RPC_TIMEOUT' || state.failure) {
        await closeClient(state.client, primary);
        turn.error.diagnostic = diagnostic(primary);
      }
    } finally {
      resolveApprovals(s.id);
      s.updatedAt = Date.now();
      turn.completedAt = s.updatedAt;
      if (turn.startedAtMs != null && turn.completedAt >= turn.startedAtMs) {
        turn.startedAt = turn.startedAtMs;
        turn.durationMs = turn.completedAt - turn.startedAtMs;
      }
      try { persist(s); } catch (error) {
        turn.status = 'failed';
        if (turn.error) turn.error.storageDiagnostic = diagnostic(error);
        else turn.error = {message: error.message, diagnostic: diagnostic(error)};
        onError(error);
      }
      for (const item of turn.items) emit('item/completed', {threadId: s.id, turnId: turn.id, item});
      active.delete(s.id);
      // Items have their own stable completion events; do not resend the whole
      // potentially large history in one terminal frame.
      const {items, ...terminal} = turn;
      emit('turn/completed', {threadId: s.id, turnId: turn.id, turn: terminal});
      if (turn.status === 'completed' && s.queued?.length) scheduleDrainQueue(s.id);
    }
  }
  function normalizeReasoningItem(item) {
    if (item?.type === 'reasoning' && typeof item.text === 'string' && item.text && !Array.isArray(item.summary)) {
      return {...item, summary: [item.text]};
    }
    return item;
  }
  function normalizeTurnTiming(t, {omitItems = false, includeSummary = omitItems} = {}) {
    const startedAt = t.startedAt ?? t.startedAtMs ?? null;
    const completedAt = t.completedAt ?? null;
    const durationMs = t.durationMs ?? (startedAt != null && completedAt != null && completedAt >= startedAt ? completedAt - startedAt : null);
    const itemCount = Array.isArray(t.items) ? t.items.length : 0;
    const lastItemId = itemCount > 0 ? t.items.at(-1)?.id : null;
    return {
      ...t,
      ...(startedAt != null ? {startedAt} : {}),
      ...(completedAt != null ? {completedAt} : {}),
      ...(durationMs != null ? {durationMs} : {}),
      ...(includeSummary ? {itemCount, ...(lastItemId ? {lastItemId} : {})} : {}),
      items: omitItems ? [] : t.items.map(normalizeReasoningItem),
    };
  }
  function buildOrderedPageRows(s, items, omitItems = false, includeSummary = omitItems) {
    const turnRows = items ? null : s.turns.map(t => normalizeTurnTiming(t, {omitItems, includeSummary}));
    const mirror = desktopMirrors.get(s.id);
    if (!items) {
      const isNativeActive = active.has(s.id) || nativeStates.get(s.id)?.type === 'active';
      if (mirror?.started) {
        const startedAt = mirror.startedAtMs || Date.now();
        const liveIdx = turnRows.findIndex(t => t.id === mirror.turnId);
        const liveHeader = {
          id: mirror.turnId,
          status: 'inProgress',
          startedAt,
          startedAtMs: startedAt,
          items: liveIdx >= 0 && !omitItems ? turnRows[liveIdx].items : [],
        };
        if (liveIdx >= 0) turnRows[liveIdx] = liveHeader;
        else turnRows.push(liveHeader);
      } else if (isNativeActive && !nativeStates.get(s.id)?.awaitingInput) {
        const stepIdx = nativeStates.get(s.id)?.lastUserInputStepIndex;
        const liveTurnId = Number.isInteger(stepIdx)
          ? `${s.id}:step:${stepIdx}`
          : (turnRows.at(-1)?.id || `${s.id}:step:0`);
        const liveIdx = turnRows.findIndex(t => t.id === liveTurnId);
        const existingTurn = liveIdx >= 0 ? turnRows[liveIdx] : null;
        const startedAt = existingTurn?.startedAt || Date.now();
        const liveHeader = {
          id: liveTurnId,
          status: 'inProgress',
          startedAt,
          startedAtMs: startedAt,
          items: existingTurn && !omitItems ? existingTurn.items : [],
        };
        if (liveIdx >= 0) turnRows[liveIdx] = liveHeader;
        else turnRows.push(liveHeader);
      }
      return turnRows;
    }
    const turnsView = s.turns.map(t => ({...t, items: Array.isArray(t.items) ? [...t.items] : []}));
    if (mirror?.started && (mirror.items?.size > 0 || mirror.lastPlanItem)) {
      let liveTurn = turnsView.find(t => t.id === mirror.turnId);
      if (!liveTurn) {
        liveTurn = {id: mirror.turnId, status: 'inProgress', startedAtMs: mirror.startedAtMs || Date.now(), items: []};
        turnsView.push(liveTurn);
      }
      for (const mItem of mirror.items.values()) {
        if (!mItem || mItem.type === 'plan') continue;
        const idx = liveTurn.items.findIndex(it => it.id === mItem.id);
        if (idx >= 0) {
          if (mItem.id?.endsWith(':focus')) {
            liveTurn.items.splice(idx, 1);
            liveTurn.items.push({...mItem});
          } else {
            liveTurn.items[idx] = {...liveTurn.items[idx], ...mItem};
          }
        } else {
          liveTurn.items.push({...mItem});
        }
      }
      // A long active turn can put the checklist outside the phone's initial
      // page. Carry one current copy without replacing a newer history snapshot.
      const planIdx = liveTurn.items.findIndex(it => it.id === mirror.turnId + ':plan');
      const plan = planIdx >= 0 ? liveTurn.items.splice(planIdx, 1)[0] : mirror.lastPlanItem;
      if (plan) liveTurn.items.push(plan);
    }
    const seenKeys = new Set();
    const out = [];
    for (const t of turnsView) {
      t.items.forEach((item, idx) => {
        const k = `${t.id}/${item.id}`;
        if (seenKeys.has(k)) return;
        seenKeys.add(k);
        out.push({
          turnId: t.id,
          item: normalizeReasoningItem(item),
          startedAtMs: item.startedAtMs ?? (t.startedAtMs != null ? t.startedAtMs + idx : null),
        });
      });
    }
    return out;
  }
  function page(s, params, items) {
    const omitItems = !items && params?.itemsView === 'notLoaded';
    const includeSummary = !items && (omitItems || params?.itemsView === 'summary');
    const rawRows = buildOrderedPageRows(s, items, omitItems, includeSummary);
    const turnFilter = items && typeof params?.turnId === 'string' && params.turnId.trim() ? params.turnId.trim() : null;
    const rows = turnFilter ? rawRows.filter(row => row.turnId === turnFilter) : rawRows;
    const key = row => items ? `${row.turnId}/${row.item.id}` : row.id;
    const descending = params.sortDirection !== 'asc';
    const ordered = descending ? [...rows].reverse() : rows;
    let offset = 0;
    if (params.cursor != null) {
      const prefix = `${s.id}/${items ? 'items' : 'turns'}/${descending ? 'desc' : 'asc'}/`;
      if (typeof params.cursor !== 'string' || !params.cursor.startsWith(prefix)) throw acpError('INVALID_CURSOR', 'Invalid Antigravity history cursor', 'history');
      offset = ordered.findIndex(row => key(row) === params.cursor.slice(prefix.length)) + 1;
      if (!offset) throw acpError('INVALID_CURSOR', 'Antigravity history cursor no longer exists', 'history');
    }
    const limit = Math.max(1, Math.min(Number(params.limit) || 30, 200));
    const baseSliceEnd = Math.min(ordered.length, offset + limit);
    let sliceEnd = baseSliceEnd;
    if (items && descending && !turnFilter && sliceEnd > offset + 1) {
      const targetBytes = 384 * 1024;
      const maxDialogueTurns = 3;
      const maxScanEnd = Math.min(ordered.length, Math.max(baseSliceEnd, offset + 240));
      const seenDialogueTurns = new Set();
      let bytes = 0;
      let count = 0;
      for (let i = offset; i < maxScanEnd; i++) {
        const row = ordered[i];
        const isDialogue = row.item?.type === 'userMessage' || row.item?.type === 'agentMessage';
        if (i >= baseSliceEnd) {
          const sameTurnTail = count > 0 && row.turnId === ordered[i - 1].turnId;
          if (!sameTurnTail && seenDialogueTurns.size > 0) {
            break;
          }
        }
        if (count > 0 && !seenDialogueTurns.has(row.turnId) && seenDialogueTurns.size >= maxDialogueTurns) {
          break;
        }
        const entryBytes = Buffer.byteLength(JSON.stringify(row));
        if (count > 0 && bytes + entryBytes > targetBytes) {
          break;
        }
        if (isDialogue) seenDialogueTurns.add(row.turnId);
        bytes += entryBytes;
        count++;
      }
      sliceEnd = offset + Math.max(1, count);
    }
    const data = ordered.slice(offset, sliceEnd);
    const hasMoreOlderWindow = descending && !turnFilter && Number.isInteger(s.loadedStartStep) && s.loadedStartStep > 0;
    const hasMore = offset + data.length < ordered.length || (hasMoreOlderWindow && data.length > 0);
    return {data, nextCursor: hasMore ? `${s.id}/${items ? 'items' : 'turns'}/${descending ? 'desc' : 'asc'}/${key(data.at(-1))}` : null};
  }
  function shouldHandleRequest(request) {
    // Files, Git, terminals, project discovery, and idempotent message edit receipts belong to shared host handlers.
    if (/^(workspace|git|terminal|project|remodex\/message)\//.test(request?.method || '')) return false;
    return request?.method?.startsWith('remodex/antigravity/') ||
      (request?.method === 'thread/generateTitle' && request.params?.model?.startsWith(MODEL_PREFIX)) ||
      (request?.method === 'thread/start' && (request.params?.runtimeProvider === 'antigravity' || request.params?.model?.startsWith(MODEL_PREFIX))) ||
      handlesThreadId(request?.params?.threadId || request?.params?.id || request?.params?.conversationId);
  }
  async function handleRequest({method, params = {}, _originalInput = null}) {
    if (method === 'remodex/antigravity/models') return account.models();
    if (method === 'remodex/antigravity/account/read') return account.status();
    if (method === 'remodex/antigravity/autocomplete/list') {
      if (!readNativeAutocomplete) {
        return {commands: [], skills: [], rules: []};
      }
      readStorage();
      const targetId = params.threadId || params.id || params.conversationId || null;
      const session = targetId ? sessions.get(targetId) : null;
      const cwd = typeof params.cwd === 'string' && params.cwd.trim() ? params.cwd.trim() : (session?.cwd || null);
      return readNativeAutocomplete({sessionId: session?.nativeId || null, cwd});
    }
    if (method === 'remodex/antigravity/files/search') {
      if (!searchNativeFiles) {
        throw acpError('UNSUPPORTED_OPERATION', 'Antigravity native file search requires language_server support', method, undefined, {notSubmitted: true});
      }
      readStorage();
      const targetId = params.threadId || params.id || params.conversationId || null;
      const session = targetId ? sessions.get(targetId) : null;
      const cwd = typeof params.cwd === 'string' && params.cwd.trim() ? params.cwd.trim() : (session?.cwd || null);
      return searchNativeFiles({
        query: typeof params.query === 'string' ? params.query : '',
        cwd,
        sessionId: session?.nativeId || null,
        maxResults: params.maxResults,
      });
    }
    readStorage();
    if (method === 'thread/start') {
      if (managedLs && params.model) resolveDesktopPlanModel(await ensureNativeModelConfigs(), params.model);
      const cwd = params.cwd || (appDataDir === 'antigravity' ? null : process.cwd());
      if (typeof cwd !== 'string' || !path.isAbsolute(cwd)) throw acpError('INVALID_CWD', 'Choose an absolute workspace directory before starting an AGY chat', method, undefined, {notSubmitted: true});
      if (startNativeSession) {
        const nativeStarted = await startNativeSession(cwd);
        if (nativeStarted?.sessionId) {
          const s = {version: 1, id: idPrefix + nativeStarted.sessionId, nativeId: nativeStarted.sessionId, cwd,
            title: 'New chat', createdAt: Date.now(), updatedAt: Date.now(), visitedAt: Date.now(), turns: [],
            model: params.model || null, accessMode: resolveAccessMode(params) || 'on-request', imported: true, createdFromPhone: true};
          sessions.set(s.id, s);
          nativeStates.set(s.id, {type: 'idle', nativeStatus: 'CASCADE_RUN_STATUS_IDLE'});
          persist(s);
          emit('thread/started', {thread: thread(s)});
          return {thread: thread(s)};
        }
        if (nativeOnly) {
          throw acpError('NATIVE_OFFLINE', 'Antigravity language_server is not available to start chat', method, undefined, {notSubmitted: true});
        }
      }
      const c = await newClient();
      let result;
      try { result = await c.newSession(cwd); }
      catch (error) { await closeClient(c, error); throw error; }
      const s = {version: 1, id: idPrefix + result.sessionId, nativeId: result.sessionId, cwd,
        title: 'New chat', createdAt: Date.now(), updatedAt: Date.now(), visitedAt: Date.now(), turns: [],
        accessMode: resolveAccessMode(params) || 'on-request',
        model: result.models?.currentModelId ? MODEL_PREFIX + result.models.currentModelId : null};
      sessions.set(s.id, s); connections.set(s.id, c); loaded.set(s.id, result); persist(s);
      await applyAccessMode(s, c);
      await setModel(s, params.model);
      emit('thread/started', {thread: thread(s)});
      return {thread: thread(s)};
    }
    const id = params.threadId || params.id || params.conversationId;
    // Older Android builds omitted the thread ID on title generation.
    if (method === 'thread/generateTitle' && !id) return {title: agyTitleSeed(params.message)};
    const forceRefresh = params.forceRefresh === true;
    const isCursorPage = ['thread/items/list', 'thread/turns/list'].includes(method) && params.cursor != null;
    const needsFreshCatalog = forceRefresh || ['thread/delete', 'thread/archive', 'thread/unarchive'].includes(method) || (
      !isCursorPage && (
        ['thread/items/list', 'thread/turns/list'].includes(method) ||
        (['thread/read', 'thread/resume'].includes(method) &&
          (nativeStates.get(id)?.type === 'active' || sessions.get(id)?.historyVersion == null))
      )
    );
    if (['thread/read', 'thread/resume', 'thread/items/list', 'thread/turns/list', 'turn/start', 'thread/settings/update', 'thread/archive', 'thread/unarchive', 'thread/delete', 'thread/fork', 'thread/revert'].includes(method) && !active.has(id)) {
      await refreshThreadCatalog({force: needsFreshCatalog});
    }
    if (method === 'thread/contextWindow/read' && !nativeStates.has(id) && !active.has(id)) {
      await refreshThreadCatalog();
    }
    if (method === 'composer/prediction/read' && !active.has(id)) {
      await refreshThreadCatalog({force: true});
    } else if (method === 'turn/steer' && !active.has(id)) {
      // Other clients may not have performed the phone's latest-turn preflight.
      try { await refreshThreadCatalog({force: true}); }
      catch (error) {
        throw acpError('STEER_STATUS_UNAVAILABLE', 'Could not verify the Antigravity turn before steering',
          method, error, {notSubmitted: true, threadId: id});
      }
    } else if (method === 'turn/interrupt' && !active.has(id) && !sessions.has(id)) {
      await refreshThreadCatalog();
    }
    const s = sessions.get(id);
    if (!s) throw acpError('UNKNOWN_SESSION', 'Antigravity session was not found on this host', method);
    // A large trajectory read must not block turn headers, steering or interrupts.
    if (method === 'thread/contextWindow/read') return {threadId: id, usage: await readUsage(s)};
    if (method === 'remodex/antigravity/artifacts/read') {
      if (!readNativeArtifacts) {
        throw acpError('UNSUPPORTED_OPERATION', 'Reading Antigravity artifacts requires native language_server support', method, undefined, {threadId: id, notSubmitted: true});
      }
      let stepIndex = Number.isInteger(params.stepIndex) && params.stepIndex >= 0 ? params.stepIndex : null;
      if (stepIndex == null && typeof params.turnId === 'string' && params.turnId.trim()) {
        stepIndex = parseStepTurnIndex(params.turnId.trim());
      }
      const data = await readNativeArtifacts(s.nativeId, {stepIndex});
      return {threadId: id, ...data};
    }
    if (method === 'remodex/antigravity/backgroundTasks/read') {
      if (!active.has(id)) {
        await refreshThreadCatalog({force: true}).catch(() => {});
      }
      const logTaskId = typeof params.logTaskId === 'string' && params.logTaskId.trim() ? params.logTaskId.trim() : null;
      const ctrlRes = bgTaskController ? await bgTaskController.readTasks(s.nativeId, {logTaskId}) : null;
      const isActive = active.has(id) || nativeStates.get(id)?.type === 'active';
      const candidateTasks = ctrlRes?.tasks ?? nativeStates.get(id)?.runningTasks ?? [];
      const tasks = reconcileSessionRunningTasks(id, candidateTasks, isActive);
      const st = nativeStates.get(id);
      if (st) {
        nativeStates.set(id, {...st, runningTasks: tasks});
      }
      return {threadId: id, tasks, ...(ctrlRes?.taskLog ? {taskLog: ctrlRes.taskLog} : {})};
    }
    if (method === 'remodex/antigravity/backgroundTasks/stop') {
      if (!Number.isInteger(params.stepIndex) || params.stepIndex < 0) {
        throw acpError('INVALID_INPUT', 'Missing valid stepIndex for background task stop', method, undefined, {threadId: id, notSubmitted: true});
      }
      if (!bgTaskController) {
        throw acpError('UNSUPPORTED_OPERATION', 'Stopping individual background tasks requires native Antigravity language_server', method, undefined, {threadId: id, notSubmitted: true});
      }
      const ctrlRes = await bgTaskController.stopTask(s.nativeId, {
        taskId: typeof params.taskId === 'string' && params.taskId.trim() ? params.taskId.trim() : null,
        stepIndex: params.stepIndex,
      });
      await refreshThreadCatalog({force: true}).catch(() => {});
      const isActive = active.has(id) || nativeStates.get(id)?.type === 'active';
      const tasks = reconcileSessionRunningTasks(
        id,
        nativeStates.get(id)?.runningTasks ?? ctrlRes?.tasks ?? [],
        isActive,
      );
      return {threadId: id, stopped: true, stepIndex: params.stepIndex, tasks};
    }
    if (method === 'composer/prediction/read') {
      return predictor.read({
        threadId: id,
        sourceTurnId: params.sourceTurnId,
        trigger: params.trigger || 'catch_up',
      });
    }
    if (method === 'turn/interrupt') {
      predictor.invalidate(id);
      const state = active.get(id);
      if (state) {
        if (params.turnId && params.turnId !== state.turn.id) {
          throw acpError('STALE_TURN_ID', 'The requested turn is no longer active', method, undefined,
            {threadId: id, turnId: params.turnId, activeTurnId: state.turn.id, notSubmitted: true});
        }
        state.cancelSource = 'user';
        let primary;
        try { state.client.cancel(s.nativeId); }
        catch (error) { primary = error; }
        try { resolveApprovals(id); }
        catch (secondary) { if (primary) (primary.suppressed ||= []).push(secondary); else throw secondary; }
        if (primary) throw primary;
        return {status: 'accepted', confirmed: false, scope: 'acp', turnId: state.turn.id};
      }
      if (params.turnId) {
        const currentNative = nativeStates.get(id);
        const mirrorTurnId = desktopMirrors.get(id)?.turnId || null;
        const nativeStepTurnId = Number.isInteger(currentNative?.lastUserInputStepIndex)
          ? `${id}:step:${currentNative.lastUserInputStepIndex}`
          : null;
        const matchesCurrentNativeTurn =
          currentNative?.type === 'active' &&
          (params.turnId === mirrorTurnId || params.turnId === nativeStepTurnId);
        if (!matchesCurrentNativeTurn) {
          if (currentNative?.type === 'active') {
            throw acpError('STALE_TURN_ID', 'The requested mobile turn is no longer active', method, undefined,
              {threadId: id, turnId: params.turnId, notSubmitted: true});
          }
          return {status: 'alreadyIdle', confirmed: true, scope: 'acp', turnId: params.turnId};
        }
      }
      if (pendingDesktopCancels.has(id)) return pendingDesktopCancels.get(id);
      if (!cancelNativeSession) {
        if (nativeStates.get(id)?.type === 'active') {
          throw acpError('EXTERNAL_SESSION_RUNNING', 'This chat is running in Antigravity Desktop; stop it in that client', method, undefined, {threadId: id, notSubmitted: true});
        }
        return {status: 'alreadyIdle', confirmed: true, scope: 'desktop'};
      }
      const priorNative = nativeStates.get(id);
      const expectedExecution = priorNative?.type === 'active'
        ? {lastUserInputTime: priorNative.lastUserInputTime || null, lastUserInputStepIndex: priorNative.lastUserInputStepIndex ?? null}
        : null;
      const task = (async () => {
        const result = await cancelNativeSession(s.nativeId, {expectedExecution, appDataDir, threadId: id});
        if (active.has(id)) {
          return {status: 'accepted', confirmed: false, scope: 'desktop'};
        }
        if (result?.confirmed === true) {
          const nextNativeStatus = result.nativeStatus || 'CASCADE_RUN_STATUS_IDLE';
          const previousType = nativeStates.get(id)?.type;
          nativeStates.set(id, {
            type: 'idle',
            nativeStatus: nextNativeStatus,
            lastUserInputTime: priorNative?.lastUserInputTime || null,
            lastUserInputStepIndex: priorNative?.lastUserInputStepIndex ?? null,
          });
          syncDesktopApprovals(id, null);
          if (previousType !== 'idle') {
            emit('thread/status/changed', {threadId: id, status: {type: 'idle'}});
          }
          finalizeDesktopMirror(id, 'interrupted');
          if (readNativeSteps) serial(id, () => syncHistory(s, {force: true})).catch(onError);
          return {
            status: result.status || 'stopped',
            confirmed: true,
            scope: 'desktop',
            nativeStatus: nextNativeStatus,
          };
        }
        if (result?.nativeStatus) {
          nativeStates.set(id, {
            ...(nativeStates.get(id) || priorNative || {}),
            type: 'active',
            nativeStatus: result.nativeStatus,
          });
        }
        return {
          status: result?.status || 'accepted',
          confirmed: false,
          scope: 'desktop',
          ...(result?.nativeStatus ? {nativeStatus: result.nativeStatus} : {}),
          ...(result?.reason ? {reason: result.reason} : {}),
          ...(result?.confirmDiagnostic ? {diagnostic: result.confirmDiagnostic} : {}),
        };
      })().finally(() => { pendingDesktopCancels.delete(id); });
      pendingDesktopCancels.set(id, task);
      return task;
    }
    return serial(id, async () => {
      if (sessions.get(id) !== s) throw acpError('UNKNOWN_SESSION', 'Antigravity session changed before submission',
        method, undefined, {threadId: id, notSubmitted: true});
      if (!writeAnnotations && (params.requireNative || method === 'thread/readState/update') &&
          ['thread/name/set', 'thread/archive', 'thread/unarchive', 'thread/section/move', 'thread/readState/update'].includes(method)) {
        throw acpError('UNSUPPORTED_OPERATION', 'Native AGY conversation annotations are unavailable',
          method, undefined, {threadId: id, notSubmitted: true});
      }
      if (method === 'remodex/queue/add') {
        promptBlocks(params.input);
        s.queued ||= [];
        const clientId = typeof params.clientUserMessageId === 'string' && params.clientUserMessageId ? params.clientUserMessageId : null;
        const existing = clientId ? s.queued.find(q => q.clientUserMessageId === clientId) : null;
        if (existing) return {queuedSubmissionId: existing.id};
        const entry = {
          id: 'agy-q:' + randomUUID(),
          clientUserMessageId: clientId,
          ...queuedPrompt(params.input, _originalInput),
          model: params.model || null,
          createdAt: Date.now(),
        };
        commitQueue(s, [...s.queued, entry]);
        if (!active.has(id) && nativeStates.get(id)?.type !== 'active') scheduleDrainQueue(id);
        return {queuedSubmissionId: entry.id};
      }
      if (method === 'thread/queue/list') {
        return {data: (s.queued || []).map(q => ({id: q.id, input: q.echoInput || q.input})), nextCursor: null};
      }
      if (method === 'thread/queue/delete') {
        s.queued ||= [];
        const idx = s.queued.findIndex(q => q.id === params.queuedSubmissionId);
        if (idx === -1) return {deleted: false};
        commitQueue(s, s.queued.filter((_, index) => index !== idx));
        return {deleted: true};
      }
      if (method === 'remodex/queue/cancelPending') {
        s.queued ||= [];
        const idx = s.queued.findIndex(q => q.clientUserMessageId === params.clientUserMessageId);
        if (idx === -1) return {deleted: false};
        commitQueue(s, s.queued.filter((_, index) => index !== idx));
        return {deleted: true};
      }
      if (method === 'thread/section/move') {
        if (params.sectionId != null && params.sectionId !== AGY_PINNED_SECTION_ID) throw acpError('UNSUPPORTED_SECTION', 'Only the shared Pinned section is supported for AGY', method);
        if (writeAnnotations) {
          await annotate(s, {pinned: Boolean(params.sectionId)});
          return {thread: thread(s)};
        }
        const pinnedAt = params.sectionId ? s.pinnedAt || Date.now() : null;
        const next = {...s, pinnedAt}; persist(next); Object.assign(s, next);
        emit('thread/section/changed', {threadId: id, sectionId: params.sectionId || null});
        return {thread: thread(s)};
      }
      if (method === 'thread/readState/update' && writeAnnotations) {
        const type = params.operation?.type;
        if (!['read', 'unread'].includes(type) || !params.expectedRevision)
          throw acpError('INVALID_INPUT', 'AGY needs a read operation and expected revision', method);
        const patch = type === 'unread' ? {markedAsUnread: true}
          : {markedAsUnread: false, lastUserViewTime: new Date().toISOString()};
        const result = await annotate(s, patch, {expectedRevision: params.expectedRevision});
        if (result.skipped) throw acpError('READ_STATE_CONFLICT', 'AGY has newer content. Refresh before marking read.',
          method, undefined, {notSubmitted: true, threadId: s.id});
        return {readState: s.readState};
      }
      if (method === 'remodex/antigravity/thread/visit') {
        if (writeAnnotations && s.readState && !s.readState.firstUnread) {
          await annotate(s, {lastUserViewTime: new Date().toISOString()}, {expectedRevision: s.readState?.revision});
        }
        const next = {...s, visitedAt: Date.now()}; persist(next); Object.assign(s, next);
        emit('thread/recency/changed', {threadId: id, recencyAt: thread(s).recencyAt});
        return {thread: thread(s)};
      }
      if (method === 'turn/steer') {
        return steerTurnForSession(s, params, method, {echoInput: _originalInput});
      }
      if (['turn/start', 'thread/settings/update'].includes(method) && nativeStates.get(id)?.type === 'active') {
        throw acpError('EXTERNAL_SESSION_RUNNING', 'This chat is running in Antigravity Desktop; wait for it to finish', method, undefined, {notSubmitted: true});
      }
      if ((method === 'thread/read' || method === 'thread/resume') && params.cwd && (!s.cwd || path.resolve(params.cwd) !== path.resolve(s.cwd))) {
        throw acpError('CWD_MISMATCH', 'Start a new Antigravity chat to change its folder', method);
      }
      const isPagedMethod = method === 'thread/items/list' || method === 'thread/turns/list';
      const wantsFullTurns = (method === 'thread/read' || method === 'thread/resume') &&
        params.excludeTurns !== true && params.includeTurns !== false;
      if (wantsFullTurns || (method === 'turn/start' && !sendNativeMessage)) {
        await syncHistory(s, {force: forceRefresh, requireFull: true});
      } else if (isPagedMethod) {
        if (params.cursor == null) {
          await syncHistory(s, {force: forceRefresh, requireFull: false});
        } else {
          if (s.turns.length === 0) {
            await syncHistory(s, {force: false, requireFull: false});
          }
          if (params.sortDirection !== 'asc' && Number.isInteger(s.loadedStartStep) && s.loadedStartStep > 0) {
            const isItems = method === 'thread/items/list';
            const prefix = `${s.id}/${isItems ? 'items' : 'turns'}/desc/`;
            if (typeof params.cursor === 'string' && params.cursor.startsWith(prefix)) {
              const cursorKey = params.cursor.slice(prefix.length);
              const requestedLimit = Math.max(1, Math.min(Number(params.limit) || 30, 200));
              const rowKey = row => isItems ? `${row.turnId}/${row.item.id}` : row.id;
              for (let expand = 0; expand < 4 && Number.isInteger(s.loadedStartStep) && s.loadedStartStep > 0; expand++) {
                const ordered = [...buildOrderedPageRows(s, isItems)].reverse();
                const cursorIdx = ordered.findIndex(row => rowKey(row) === cursorKey);
                const remainingRows = cursorIdx >= 0 ? ordered.slice(cursorIdx + 1) : [];
                let hasCompleteThreeTurns = !isItems;
                if (isItems && cursorIdx >= 0) {
                  const dialogueTurns = [];
                  const dialogueTurnSet = new Set();
                  const userMessageTurns = new Set();
                  for (const row of remainingRows) {
                    const type = row.item?.type;
                    if (type === 'userMessage' || type === 'agentMessage') {
                      if (!dialogueTurnSet.has(row.turnId)) {
                        dialogueTurnSet.add(row.turnId);
                        dialogueTurns.push(row.turnId);
                      }
                      if (type === 'userMessage') userMessageTurns.add(row.turnId);
                    }
                  }
                  hasCompleteThreeTurns = dialogueTurns.length >= 4 ||
                    (dialogueTurns.length === 3 && userMessageTurns.has(dialogueTurns[2]));
                }
                if (cursorIdx >= 0 && remainingRows.length >= requestedLimit && hasCompleteThreeTurns) break;
                const prevStart = s.loadedStartStep;
                const nextStart = Math.max(0, prevStart - OLDER_HISTORY_STEP_CHUNK * (expand + 1));
                await syncHistory(s, {targetStartStep: nextStart});
                if (s.loadedStartStep >= prevStart && nextStart > 0) {
                  await syncHistory(s, {targetStartStep: Math.max(0, nextStart - OLDER_HISTORY_STEP_CHUNK)});
                }
                if (s.loadedStartStep >= prevStart) break;
              }
            }
          }
        }
      }
      if (method === 'thread/read' || method === 'thread/resume') {
        if (method === 'thread/resume') {
          if (!s.nativeUpdatedAt && !nativeOnly) await open(s);
          for (const [requestId, p] of approvals) if (p.threadId === id) emit(p.message.method, p.message.params, requestId);
          for (const [requestId, p] of desktopApprovals) if (p.threadId === id && !p.submitting) emit(p.message.method, p.message.params, requestId);
        }
        const t = thread(s, params.excludeTurns !== true && params.includeTurns !== false);
        return {
          thread: t,
          model: t.model,
          ...(s.projectless ? {} : {cwd: s.cwd}),
          ...executionFields(s),
          ...(s.readState ? {readState: s.readState} : {}),
        };
      }
      if (method === 'thread/items/list' || method === 'thread/turns/list') return page(s, params, method === 'thread/items/list');
      if (method === 'thread/generateTitle') {
        const seed = agyTitleSeed(params.message);
        return {title: s.title && s.title !== 'New chat' ? s.title : seed || s.title};
      }
      if (method === 'thread/name/set') {
        const title = String(params.name || params.title || '').trim().slice(0, 256);
        if (!title) throw acpError('INVALID_INPUT', 'Empty AGY conversation title', method);
        if (writeAnnotations) await annotate(s, {title});
        else { const next = {...s, title, localTitle: true}; persist(next); Object.assign(s, next); }
        return {thread: thread(s)};
      }
      if (method === 'thread/archive' || method === 'thread/unarchive') {
        if (thread(s).status.type === 'active') throw acpError('SESSION_BUSY', 'Stop the active Antigravity turn before archiving', method);
        if (writeAnnotations) {
          await annotate(s, {archived: method === 'thread/archive'});
          return {};
        }
        s.archived = method === 'thread/archive'; persist(s);
        emit(s.archived ? 'thread/archived' : 'thread/unarchived', {threadId: id}); return {};
      }
      if (method === 'thread/delete') {
        if (thread(s).status.type === 'active') {
          throw acpError('SESSION_BUSY', 'Stop the active Antigravity turn before deleting', method, undefined, {threadId: id, notSubmitted: true});
        }
        if (!deleteNativeSession) {
          throw acpError('UNSUPPORTED_OPERATION', 'Deleting Antigravity chats requires native language_server support', method, undefined, {threadId: id, notSubmitted: true});
        }
        if (s.queued?.length) throw acpError('SESSION_BUSY', 'This chat has queued messages', method,
          undefined, {threadId: id, notSubmitted: true});
        const receipt = await deleteNativeSession(s.nativeId);
        if (receipt?.deleted !== true) throw acpError('DELETE_UNCONFIRMED', 'Missing AGY deletion confirmation',
          method, undefined, {threadId: id, outcomeUnknown: true});
        // The existing Jetbox subscription can keep the old summary indefinitely.
        // Drop its generation as well as any in-flight catalog snapshot.
        if (summaryStream) {
          closeSummaryStream();
          scheduleStreamRefresh();
        }
        removeDeletedSession(s);
        return {deleted: true, threadId: id};
      }
      if (method === 'thread/fork') {
        if (thread(s).status.type === 'active') {
          throw acpError('SESSION_BUSY', 'Stop the active Antigravity turn before forking', method, undefined, {threadId: id, notSubmitted: true});
        }
        if (s.archived) {
          throw acpError('SESSION_ARCHIVED', 'Restore this Antigravity chat before forking', method, undefined, {threadId: id, notSubmitted: true});
        }
        if (!forkNativeSession) {
          throw acpError('UNSUPPORTED_OPERATION', 'Forking Antigravity chats requires native language_server support', method, undefined, {threadId: id, notSubmitted: true});
        }
        const lastTurnId = typeof params.lastTurnId === 'string' && params.lastTurnId.trim() ? params.lastTurnId.trim() : null;
        let forkAtStepIndex = null;
        if (lastTurnId) {
          if (s.loadedStartStep == null || s.loadedStartStep > 0 || !Array.isArray(s.turns) || !s.turns.length) {
            await syncHistory(s, {force: false, requireFull: true});
          }
          forkAtStepIndex = resolveForkStepIndexForTurn(s, lastTurnId);
          if (!Number.isInteger(forkAtStepIndex) || forkAtStepIndex < 0) {
            throw acpError('FORK_TURN_NOT_FOUND', 'Could not locate the requested Antigravity turn to fork from', method, undefined, {
              threadId: id, lastTurnId, notSubmitted: true,
            });
          }
        }
        const forked = await forkNativeSession(s.nativeId, {
          cwd: s.cwd || null,
          forkAtStepIndex,
        });
        const newId = idPrefix + forked.sessionId;
        const now = Date.now();
        const forkedCwd = forked.cwd ?? s.cwd ?? null;
        const next = {
          version: 1,
          id: newId,
          nativeId: forked.sessionId,
          cwd: forkedCwd,
          ...(forkedCwd === null ? {projectless: true} : {}),
          title: s.title || 'New chat',
          createdAt: now,
          updatedAt: now,
          visitedAt: now,
          turns: [],
          model: s.model || null,
          accessMode: s.accessMode || 'on-request',
          imported: true,
          createdFromPhone: true,
          forkedFromThreadId: id,
        };
        sessions.set(newId, next);
        nativeStates.set(newId, {type: 'idle', nativeStatus: 'CASCADE_RUN_STATUS_IDLE'});
        persist(next);
        emit('thread/started', {thread: thread(next)});
        return {thread: thread(next)};
      }
      if (method === 'thread/revert') {
        if (thread(s).status.type === 'active') {
          throw acpError('SESSION_BUSY', 'Stop the active Antigravity turn before reverting', method, undefined, {threadId: id, notSubmitted: true});
        }
        if (s.archived) {
          throw acpError('SESSION_ARCHIVED', 'Restore this Antigravity chat before reverting', method, undefined, {threadId: id, notSubmitted: true});
        }
        if (!revertNativeSession) {
          throw acpError('UNSUPPORTED_OPERATION', 'Reverting Antigravity turns requires native language_server support', method, undefined, {threadId: id, notSubmitted: true});
        }
        const beforeTurnId = typeof params.beforeTurnId === 'string' && params.beforeTurnId.trim() ? params.beforeTurnId.trim() : null;
        if (!beforeTurnId) {
          throw acpError('INVALID_INPUT', 'Missing beforeTurnId for Antigravity revert', method, undefined, {threadId: id, notSubmitted: true});
        }
        if (s.loadedStartStep == null || !Array.isArray(s.turns) || !s.turns.some(t => t && t.id === beforeTurnId)) {
          await syncHistory(s, {force: true, requireFull: true});
        }
        const turnStartStep = resolveRevertStepIndexForTurn(s, beforeTurnId);
        if (!Number.isInteger(turnStartStep) || turnStartStep < 0) {
          throw acpError('REVERT_TURN_NOT_FOUND', 'Could not locate the requested Antigravity turn to revert', method, undefined, {
            threadId: id, beforeTurnId, notSubmitted: true,
          });
        }
        // Native RevertToCascadeStep(step_index) keeps steps 0..step_index (inclusive) and drops
        // step_index+1..end; removing the turn starting at turnStartStep requires step_index = turnStartStep - 1.
        if (turnStartStep === 0) {
          throw acpError('REVERT_FIRST_TURN_UNSUPPORTED', 'Cannot revert the first message of an Antigravity chat', method, undefined, {
            threadId: id, beforeTurnId, notSubmitted: true,
          });
        }
        const revertToStepIndex = turnStartStep - 1;
        const result = await revertNativeSession(s.nativeId, {
          stepIndex: revertToStepIndex,
          conversationOnly: params.conversationOnly === true,
        });
        tokenUsage.delete(id);
        desktopMirrors.delete(id);
        finalizedMirrors.delete(id);
        settledIdleSignatures.delete(id);
        predictor.invalidate(id);
        const targetIdx = Array.isArray(s.turns) ? s.turns.findIndex(t => t && t.id === beforeTurnId) : -1;
        if (targetIdx >= 0) {
          s.turns = s.turns.slice(0, targetIdx);
        }
        s.historyVersion = null;
        s.updatedAt = Date.now();
        const prevState = nativeStates.get(id);
        nativeStates.set(id, {
          ...(prevState || {}),
          type: 'idle',
          nativeStatus: 'CASCADE_RUN_STATUS_IDLE',
          stepCount: turnStartStep,
          lastUserInputStepIndex: Math.max(-1, revertToStepIndex),
          waitingSteps: [],
        });
        persist(s);
        await syncHistory(s, {force: true}).catch(() => {});
        return {
          reverted: true,
          threadId: id,
          beforeTurnId,
          stepIndex: revertToStepIndex,
          removedFromStepIndex: turnStartStep,
          ...(result?.sentAsPrompt != null ? {sentAsPrompt: result.sentAsPrompt} : {}),
        };
      }
      if (method === 'thread/settings/update') {
        if (active.has(id)) throw acpError('SESSION_BUSY', 'Antigravity already has a running turn', method);
        if (s.archived) throw acpError('SESSION_ARCHIVED', 'Restore this Antigravity chat before using it', method);
        const allowedKeys = ['threadId', 'model', 'approvalPolicy', 'sandboxPolicy'];
        if (Object.keys(params).some(k => !allowedKeys.includes(k))) {
          throw acpError('UNSUPPORTED_SETTING', 'Only model and access mode selection are available for Antigravity', method);
        }
        const wantsAccess = 'approvalPolicy' in params || 'sandboxPolicy' in params;
        const nextAccess = wantsAccess ? resolveAccessMode(params) : null;
        if (wantsAccess && !nextAccess) {
          throw acpError('UNSUPPORTED_SETTING', 'Unsupported Antigravity access mode', method);
        }
        const useFastDesktopSettings = Boolean(sendNativeMessage) && !connections.has(id) && (nativeStates.has(id) || nativeOnly);
        if (useFastDesktopSettings) {
          let changed = false;
          if (params.model && managedLs) {
            const configs = await ensureNativeModelConfigs();
            resolveDesktopPlanModel(configs, params.model);
          }
          if (nextAccess && s.accessMode !== nextAccess) {
            s.accessMode = nextAccess;
            changed = true;
          }
          if (params.model && params.model !== s.model) {
            if (!params.model.startsWith(MODEL_PREFIX)) throw acpError('RUNTIME_MISMATCH', 'Choose an Antigravity model for this chat', 'model');
            s.model = params.model;
            s.pendingModel = {lastUserStep: nativeStates.get(s.id)?.lastUserInputStepIndex ?? -1};
            s.revision = (s.revision || 0) + 1;
            changed = true;
          }
          if (changed) {
            s.updatedAt = Date.now();
            persist(s);
          }
          return {runtimeSettings: thread(s).runtimeSettings, threadSettings: executionFields(s)};
        }
        const c = await open(s);
        if (nextAccess && s.accessMode !== nextAccess) {
          s.accessMode = nextAccess;
          s.updatedAt = Date.now();
          persist(s);
          await applyAccessMode(s, c);
        }
        if (params.model) await setModel(s, params.model);
        return {runtimeSettings: thread(s).runtimeSettings, threadSettings: executionFields(s)};
      }
      if (method === 'turn/start') {
        return startTurnForSession(s, params, method, {echoInput: _originalInput});
      }
      throw acpError(-32601, `Antigravity does not support ${method}`, method, undefined, {errorCode: 'UNSUPPORTED_METHOD', notSubmitted: true});
    });
  }
  return {handlesThreadId, shouldHandleRequest, handleRequest, ownsClientResponse, handleClientResponse, refreshThreadCatalog,
    hasNativeLs: Boolean(managedLs), readNativeAccountProfile, readNativeAccountStatus, readNativeModels,
    listThreadCatalog() { readStorage(); const all = [...sessions.values()]; return {active: all.filter(s => !s.archived).map(s => thread(s)), archived: all.filter(s => s.archived).map(s => thread(s))}; },
    async shutdown() {
      shuttingDown = true;
      if (pollTimer) clearInterval(pollTimer);
      if (stepPollTimer) { clearInterval(stepPollTimer); stepPollTimer = null; stepPollTimerIntervalMs = null; }
      closeAllAgentStateStreams();
      closeSummaryStream();
      for (const state of active.values()) state.cancelSource ||= 'system_shutdown';
      await Promise.all([...allClients].map(c => closeClient(c)));
      await Promise.all([...active.values()].map(s => s.done));
      if (managedLs) await managedLs.shutdown();
    },
  };
}

function createAntigravityRuntime(options = {}) {
  const env = options.env || process.env;
  // Operator-owned sync exclusions; original AGY sessions and private caches stay intact.
  const hidden = new Set(options.hiddenThreadIds || (env.REMODEX_AGY_HIDDEN_THREADS || '').split(',').map(s => s.trim()).filter(Boolean));
  for (const id of hidden) if (typeof id !== 'string' || !id.startsWith(PREFIX) || id.length <= PREFIX.length) {
    throw acpError('CONFIG_INVALID', 'Invalid Antigravity hidden thread ID', 'configure');
  }
  const notify = options.onNotification || (() => {});
  let hiddenNotified = false;
  const sourceOptions = {...options, onNotification(message) {
    const id = message.params?.threadId || message.params?.thread?.id;
    if (!hidden.has(id)) notify(message);
  }};
  const desktopDataDir = options.desktopDataDir === undefined
    ? (fs.existsSync(path.join(os.homedir(), '.gemini', 'antigravity')) ? 'antigravity' : null)
    : options.desktopDataDir;
  const desktop = desktopDataDir ? createAntigravitySource({...sourceOptions, env,
    stateDir: path.join(options.stateDir, 'desktop'), idPrefix: PREFIX + 'desktop:', appDataDir: desktopDataDir}) : null;
  const includeCliSource = options.enableCliSource !== undefined
    ? Boolean(options.enableCliSource)
    : (Boolean(options.createClient) || desktop == null || /^(1|true|yes)$/i.test(String(env.REMODEX_AGY_CLI ?? '').trim()));
  const cli = includeCliSource ? createAntigravitySource(sourceOptions) : null;
  const sources = [...(cli ? [cli] : []), ...(desktop ? [desktop] : [])];
  const primary = desktop || cli;
  // Older Android releases use thread_id. Resolve it before choosing a
  // runtime or checking exclusions, and leave unrelated RPCs untouched.
  function normalizeRename(request) {
    const params = request?.params;
    if (request?.method !== 'thread/name/set' || params?.threadId || !params?.thread_id) return request;
    return {...request, params: {...params, threadId: params.thread_id}};
  }
  const owner = request => {
    const id = request?.params?.threadId || request?.params?.id || request?.params?.conversationId;
    if (desktop?.handlesThreadId(id)) return desktop;
    if (desktop && !id && ['remodex/antigravity/autocomplete/list', 'remodex/antigravity/files/search'].includes(request?.method)) return desktop;
    if (desktop && !id && request?.method === 'thread/generateTitle' && request.params?.model?.startsWith(MODEL_PREFIX)) return desktop;
    if (desktop && request?.method === 'thread/start' && (!cli || request?.params?.runtimeSource !== 'cli')) return desktop;
    return cli || desktop;
  };
  return {
    handlesThreadId: id => sources.some(s => s.handlesThreadId(id)),
    shouldHandleRequest: req => sources.some(s => s.shouldHandleRequest(normalizeRename(req))),
    async handleRequest(request) {
      request = normalizeRename(request);
      const id = request?.params?.threadId || request?.params?.id || request?.params?.conversationId;
      if (hidden.has(id)) throw acpError('SESSION_EXCLUDED', 'This Antigravity session is excluded from mobile synchronization', request.method, undefined, {threadId: id, notSubmitted: true});
      if (request?.method === 'remodex/antigravity/account/read') {
        if (desktop?.hasNativeLs && desktop.readNativeAccountStatus) {
          return desktop.readNativeAccountStatus();
        }
        if (!cli) return {enabled: false, provider: 'antigravity'};
        const [status, profile] = await Promise.all([
          cli.handleRequest(request),
          desktop?.readNativeAccountProfile ? desktop.readNativeAccountProfile() : Promise.resolve(null),
        ]);
        return profile ? {...status, ...profile} : status;
      }
      if (request?.method === 'remodex/antigravity/models') {
        if (desktop?.hasNativeLs && desktop.readNativeModels) {
          return desktop.readNativeModels();
        }
        if (!cli) return {data: [], enabled: false};
        return cli.handleRequest(request);
      }
      return owner(request).handleRequest(request);
    },
    ownsClientResponse: msg => sources.some(s => s.ownsClientResponse(msg)),
    handleClientResponse: response => sources.some(source => source.handleClientResponse(response)),
    listThreadCatalog({includeHidden = false} = {}) {
      const catalogs = sources.map(source => source.listThreadCatalog());
      return {active: catalogs.flatMap(c => c.active).filter(s => includeHidden || !hidden.has(s.id)),
        archived: catalogs.flatMap(c => c.archived).filter(s => includeHidden || !hidden.has(s.id))};
    },
    resetCatalogNotifications() { hiddenNotified = false; },
    notifyHiddenThreads() {
      if (hiddenNotified) return;
      hiddenNotified = true;
      // A phone may retain rows from the previous catalog. Remove only their mobile
      // projections once per connection, without deleting native conversations.
      for (const threadId of hidden) notify({method: 'thread/deleted', params: {threadId, reason: 'excluded_from_sync'}});
    },
    async refreshThreadCatalog(params) {
      const results = await Promise.allSettled(sources.map(source => source.refreshThreadCatalog(params)));
      const errors = results.filter(r => r.status === 'rejected').map(r => r.reason);
      if (errors.length) {
        const error = acpError('CATALOG_SYNC_FAILED', 'Cannot synchronize all Antigravity sources', 'session/list', errors[0]);
        if (errors.length > 1) error.suppressed = errors.slice(1);
        throw error;
      }
    },
    async shutdown() { await Promise.all(sources.map(source => source.shutdown())); },
  };
}
module.exports = {createAntigravityRuntime, createAntigravitySource, promptBlocks, AGY_PINNED_SECTION_ID};
