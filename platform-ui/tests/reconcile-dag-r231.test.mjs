// Verifies Acceptance #33 & #38 UI contracts:
// 1) EditorRun three-state disconnect recovery (ACCEPTED / NOT_ACCEPTED / UNKNOWN) via GET /editor-runs/reconcile
// 2) Studio whole-script testrun three-state disconnect recovery via GET /testrun-reconcile
// 3) CycleNotice & Studio human-readable cycle chain (task_a → task_b → task_a) + permission gate
// 4) PublishReview & Studio historical self-dependency (cycleOffset < 0) first-period bootstrap hint
import {createRequire, registerHooks} from 'node:module';
import {existsSync, readFileSync} from 'node:fs';
import assert from 'node:assert/strict';
import {after, test} from 'node:test';

const ui = new URL('../', import.meta.url);
const require = createRequire(new URL('package.json', ui));
const {createElement: h} = require('react');
const {act, create} = require('react-test-renderer');
const ts = require('typescript');

const fixtures = {
  'api/client': `
    export class ApiError extends Error {
      constructor(message, code, details, status) {
        super(message);
        this.code = code;
        this.details = details;
        this.status = status;
      }
    }
    export const isAbortError = () => false;
    export const request = (...args) => globalThis.__req(...args);
  `,
  'api/offline': `
    export const offlineApi = {
      action: (...p) => globalThis.__offline.action(...p),
      reconcileTrial: (...p) => globalThis.__offline.reconcileTrial(...p),
      reconcilePublish: (...p) => globalThis.__offline.reconcilePublish?.(...p),
      preview: () => Promise.resolve({fires: []}),
      lineage: () => Promise.resolve({inputs: [], outputs: [], warnings: []}),
      tasks: () => Promise.resolve([]),
      runs: () => Promise.resolve([]),
    };
  `,
  'i18n/I18nContext': "export const useI18n = () => ({ locale: globalThis.__locale ?? 'zh-TW', t: k => k, formatDateTime: String });",
  'security/PermissionGate': "export const usePermission = () => ({ act: p => globalThis.__perms?.has(p) ?? true, has: p => globalThis.__perms?.has(p) ?? true });",
};

const passthrough = new Set(['EditorRun.tsx', 'CycleNotice.tsx', 'PublishReview.tsx', 'Studio.tsx', 'SavedTrialReceipt.tsx']);
const stubs = [
  'ConfirmDialog', 'WorkbenchDrawer', 'SettingsDiff', 'ScriptDiff', 'ScriptEditor',
  'ScriptAssistant', 'Properties', 'TaskTree', 'RunLogs', 'HiveCheck', 'LineageReview', 'RunSummary',
];

const hook = registerHooks({
  resolve(n, ctx, next) {
    if (n.startsWith('.')) {
      for (const ext of ['.ts', '.tsx']) {
        const file = new URL(n + ext, ctx.parentURL);
        if (existsSync(file)) return next(file.href, ctx);
      }
    }
    return next(n, ctx);
  },
  load(url, ctx, next) {
    const mock = source => ({format: 'module', source, shortCircuit: true});
    for (const [k, src] of Object.entries(fixtures)) {
      if (url.endsWith('/' + k + '.ts') || url.endsWith('/' + k + '.tsx')) return mock(src);
    }
    if (!url.endsWith('.tsx')) return next(url, ctx);
    const file = url.split('/').pop();
    if (file === 'WorkbenchDrawer.tsx') {
      return mock('export function WorkbenchDrawer({children}){ return children; }');
    }
    if (!passthrough.has(file)) {
      return mock(stubs.map(name => `export function ${name}(){ return null; }`).join('\n'));
    }
    return mock(ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
      compilerOptions: {jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2020},
    }).outputText);
  },
});

globalThis.window = new EventTarget();
globalThis.document = Object.assign(new EventTarget(), {querySelector: () => null});

const {EditorRun} = await import(new URL('src/pages/offline/EditorRun.tsx', ui));
const {CycleNotice} = await import(new URL('src/pages/offline/CycleNotice.tsx', ui));
const {PublishReview} = await import(new URL('src/pages/offline/PublishReview.tsx', ui));
const {default: Studio} = await import(new URL('src/pages/offline/Studio.tsx', ui));

after(() => {
  hook.deregister();
  for (const k of ['window', 'document', '__req', '__offline', '__locale', '__perms']) delete globalThis[k];
});

const source = {id: 19, name: 'doris_qa', database: 'dw', type: 'MYSQL_SQL', physicalClusterId: 'p1', availability: 'MAPPED'};
const baseTask = {
  id: 8, code: 'task_a', revision: 3, publishedNo: 1, state: 'ACTIVE', nextFire: null,
  draft: {
    name: 'Task A', folderId: 0, owner: 'qa', type: 'MYSQL_SQL', datasourceId: 19,
    script: 'SELECT 1', cron: '0 0 0 * * *', zone: 'UTC', priority: 5, timeoutSeconds: 60,
    maxRetries: 0, retrySeconds: 10, exponential: false, maxParallel: 1, idempotent: true,
    params: {}, description: '', tags: '', edges: [], confirmed: true,
  },
};

test('#33 EditorRun three-state disconnect recovery: UNKNOWN -> ACCEPTED links instance without re-submit, NOT_ACCEPTED allows safe retry', async t => {
  globalThis.__locale = 'zh-TW';
  globalThis.__perms = undefined;
  const pending = new Map();
  const submittedIds = [];
  const postCalls = [];
  const reconcileCalls = [];

  let reconcileMode = 'ERROR';
  globalThis.__req = async (url, opts) => {
    if (url.includes('/editor-runs/reconcile?requestId=')) {
      const reqId = decodeURIComponent(url.split('requestId=')[1]);
      reconcileCalls.push(reqId);
      if (reconcileMode === 'ERROR') throw new Error('network down');
      if (reconcileMode === 'ACCEPTED') {
        return {status: 'ACCEPTED', taskId: 8, requestId: reqId, instanceId: 77, instanceState: 'QUEUED'};
      }
      return {status: 'NOT_ACCEPTED', taskId: 8, requestId: reqId, instanceId: null, instanceState: null};
    }
    if (url.endsWith('/editor-runs')) {
      const body = JSON.parse(opts.body);
      postCalls.push(body);
      if (postCalls.length === 1) throw new Error('disconnect after send');
      return 88;
    }
    throw new Error('Unexpected URL: ' + url);
  };

  let tree;
  act(() => {
    tree = create(h(EditorRun, {
      task: baseTask, saved: baseTask, source, selected: true, getSql: () => 'SELECT 1',
      busy: false, blocked: false, uncertain: pending,
      onSubmitted: id => submittedIds.push(id),
    }));
  });
  t.after(() => act(() => tree.unmount()));

  // Open drawer and submit -> transport disconnect leaves unknown outcome with retained requestId
  act(() => tree.root.findByProps({'data-testid': 'editor-run'}).props.onClick());
  await act(async () => { await tree.root.findByProps({'data-testid': 'confirm-sql'}).props.onClick(); });
  assert.equal(postCalls.length, 1);
  assert.equal(pending.size, 1);
  const retainedKey = postCalls[0].requestId;

  // 1. Reconcile while network still down -> UNKNOWN, no auto-resubmit, requestId retained
  await act(async () => { await tree.root.findByProps({'data-testid': 'editor-reconcile'}).props.onClick(); });
  assert.equal(reconcileCalls.length, 1);
  assert.equal(reconcileCalls[0], retainedKey);
  assert.equal(postCalls.length, 1, 'Must never auto-submit on UNKNOWN');
  const unknownEl = tree.root.findByProps({'data-testid': 'editor-reconcile-status'});
  assert.equal(unknownEl.props['data-reconcile-status'], 'UNKNOWN');
  assert.match(String(unknownEl.children.join('')), /狀態未知/);

  // 2. Network recovers -> reconcile returns ACCEPTED -> links directly to #77 without duplicate POST
  reconcileMode = 'ACCEPTED';
  await act(async () => { await tree.root.findByProps({'data-testid': 'editor-reconcile'}).props.onClick(); });
  assert.equal(postCalls.length, 1, 'ACCEPTED must never trigger a second POST');
  assert.equal(pending.size, 0);
  const acceptedEl = tree.root.findByProps({'data-testid': 'editor-reconcile-status'});
  assert.equal(acceptedEl.props['data-reconcile-status'], 'ACCEPTED');
  assert.equal(tree.root.findByProps({'data-testid': 'confirm-sql'}).props.disabled, true);
  act(() => tree.root.findByProps({'data-testid': 'editor-reconcile-open'}).props.onClick());
  assert.deepEqual(submittedIds, [77]);

  // 3. New submission disconnects BEFORE enqueue -> reconcile returns NOT_ACCEPTED -> explicit safe retry succeeds
  postCalls.length = 0;
  reconcileCalls.length = 0;
  reconcileMode = 'NOT_ACCEPTED';
  act(() => tree.root.findByProps({'data-testid': 'editor-run'}).props.onClick());
  await act(async () => { await tree.root.findByProps({'data-testid': 'confirm-sql'}).props.onClick(); });
  assert.equal(postCalls.length, 1);
  const secondKey = postCalls[0].requestId;
  await act(async () => { await tree.root.findByProps({'data-testid': 'editor-reconcile'}).props.onClick(); });
  const notAccEl = tree.root.findByProps({'data-testid': 'editor-reconcile-status'});
  assert.equal(notAccEl.props['data-reconcile-status'], 'NOT_ACCEPTED');
  assert.equal(tree.root.findByProps({'data-testid': 'confirm-sql'}).props.disabled, false);
  await act(async () => { await tree.root.findByProps({'data-testid': 'confirm-sql'}).props.onClick(); });
  assert.equal(postCalls.length, 2);
  assert.equal(postCalls[1].requestId, secondKey, 'Explicit safe retry reuses exact requestId');
  assert.deepEqual(submittedIds, [77, 88]);
});

test('#33 Studio whole-script testrun three-state reconcile: UNKNOWN -> NOT_ACCEPTED -> ACCEPTED', async t => {
  globalThis.__locale = 'zh-TW';
  globalThis.__perms = undefined;
  const trialCalls = [];
  const reconcileCalls = [];
  let reconcileMode = 'ERROR';

  globalThis.__offline = {
    action: async (task, type, requestId) => {
      trialCalls.push({id: task.id, type, requestId});
      throw new Error('disconnect');
    },
    reconcileTrial: async (taskId, requestId) => {
      reconcileCalls.push({taskId, requestId});
      if (reconcileMode === 'ERROR') throw new Error('still offline');
      if (reconcileMode === 'NOT_ACCEPTED') {
        return {status: 'NOT_ACCEPTED', taskId, requestId, instanceId: null, instanceState: null};
      }
      return {status: 'ACCEPTED', taskId, requestId, instanceId: 91, instanceState: 'RUNNING'};
    },
  };

  let lastJob;
  const data = {
    catalogReady: true, tasks: [baseTask], sources: [source], folders: [], cycle: [],
    runs: [], workers: [], enabled: true, busy: false,
    report: () => {},
    execute: f => { lastJob = Promise.resolve().then(f).catch(() => {}); return lastJob; },
    refresh: async () => {},
  };
  const recovery = {current: {scope: 'qa', actor: 'u', id: 1, buffers: [{task: baseTask, key: 8, dirty: false}], selected: 8}};

  let tree;
  act(() => {
    tree = create(h(Studio, {actor: 'u', datasources: [], storageKey: 'qa-33', scope: 'qa', userId: 1, recovery, data: {...data}}));
  });
  t.after(() => act(() => tree.unmount()));

  // Launch whole-script testrun -> fails with transport error -> trial-reconcile-banner appears
  const runBtn = tree.root.findAllByType('button').find(b => b.children.includes('執行已存全稿'));
  act(() => runBtn.props.onClick());
  const dialog = tree.root.findAll(x => x.type?.name === 'ConfirmDialog').find(x => x.props.open);
  await act(async () => { dialog.props.onConfirm(); await lastJob; });
  assert.equal(trialCalls.length, 1);
  const key = trialCalls[0].requestId;

  const banner = () => tree.root.findByProps({'data-testid': 'trial-reconcile-banner'});
  assert.equal(banner().props['data-reconcile-status'], 'PENDING');

  // 1. Reconcile while still offline -> UNKNOWN, no duplicate POST
  await act(async () => { await tree.root.findByProps({'data-testid': 'trial-reconcile-btn'}).props.onClick(); });
  assert.equal(reconcileCalls.length, 1);
  assert.equal(reconcileCalls[0].requestId, key);
  assert.equal(trialCalls.length, 1);
  assert.equal(banner().props['data-reconcile-status'], 'UNKNOWN');

  // 2. Reconcile returns NOT_ACCEPTED -> safe explicit retry button appears
  reconcileMode = 'NOT_ACCEPTED';
  await act(async () => { await tree.root.findByProps({'data-testid': 'trial-reconcile-btn'}).props.onClick(); });
  assert.equal(banner().props['data-reconcile-status'], 'NOT_ACCEPTED');
  assert.ok(tree.root.findByProps({'data-testid': 'trial-reconcile-retry'}));

  // 3. Reconcile returns ACCEPTED -> links directly to #91 without re-submitting
  reconcileMode = 'ACCEPTED';
  await act(async () => { await tree.root.findByProps({'data-testid': 'trial-reconcile-btn'}).props.onClick(); });
  assert.equal(banner().props['data-reconcile-status'], 'ACCEPTED');
  assert.equal(trialCalls.length, 1, 'ACCEPTED must never trigger duplicate testrun POST');
  assert.ok(tree.root.findByProps({'data-testid': 'trial-reconcile-open'}));
});

test('#38 CycleNotice, Studio, and PublishReview render cycle chain (permission-gated) and historical self-dep bootstrap hint', t => {
  globalThis.__locale = 'zh-TW';
  const taskB = {...baseTask, id: 9, code: 'task_b', draft: {...baseTask.draft, name: 'Task B'}};
  const selfTask = {
    ...baseTask, id: 10, code: 'daily_rollup',
    draft: {...baseTask.draft, name: 'Daily Rollup', edges: [{upstreamId: 10, cycleOffset: -1, decision: 'MANUAL_PINNED'}]},
  };

  // 1. CycleNotice with lineage:view shows exact chain "task_a → task_b → task_a"
  globalThis.__perms = new Set(['scheduler:lineage:view', 'scheduler:lineage:manage', 'scheduler:task:edit', 'scheduler:task:publish']);
  let cTree;
  act(() => {
    cTree = create(h(CycleNotice, {
      tasks: [baseTask, taskB],
      path: [{id: 8, name: 'task_a'}, {id: 9, name: 'task_b'}, {id: 8, name: 'task_a'}],
      publishId: 9,
    }));
  });
  t.after(() => act(() => cTree.unmount()));
  const chainText = cTree.root.findByProps({'data-testid': 'cycle-chain'}).children.join('');
  assert.equal(chainText, 'task_a → task_b → task_a');

  // 2. CycleNotice WITHOUT lineage:view must NOT leak task names
  globalThis.__perms = new Set(['scheduler:task:view']);
  let hiddenTree;
  act(() => {
    hiddenTree = create(h(CycleNotice, {
      tasks: [baseTask, taskB],
      path: [{id: 8, name: 'task_a'}, {id: 9, name: 'task_b'}, {id: 8, name: 'task_a'}],
      publishId: 9,
    }));
  });
  t.after(() => act(() => hiddenTree.unmount()));
  assert.equal(hiddenTree.root.findAllByProps({'data-testid': 'cycle-chain'}).length, 0);

  // 3. PublishReview shows historical self-dependency bootstrap hint when cycleOffset < 0 on self
  globalThis.__perms = undefined;
  let prTree;
  act(() => {
    prTree = create(h(PublishReview, {task: selfTask, sources: [source], lineage: false}));
  });
  t.after(() => act(() => prTree.unmount()));
  const hint = prTree.root.findByProps({'data-testid': 'self-dep-bootstrap-hint'}).children.join('');
  assert.match(hint, /歷史自依賴首期起點提示/);
  assert.match(hint, /WAITING_DEPENDENCY/);
  assert.match(hint, /version_no = 0/);

  // 4. Studio renders both studio-cycle-chain and studio-self-dep-hint when applicable
  const data = {
    catalogReady: true, tasks: [baseTask, taskB, selfTask], sources: [source], folders: [],
    cycle: [{id: 8, name: 'task_a'}, {id: 9, name: 'task_b'}, {id: 8, name: 'task_a'}],
    runs: [], workers: [], enabled: true, busy: false, report: () => {}, execute: async () => {}, refresh: async () => {},
  };
  const recovery = {current: {scope: 'qa', actor: 'u', id: 1, buffers: [{task: selfTask, key: 10, dirty: false}], selected: 10}};
  let sTree;
  act(() => {
    sTree = create(h(Studio, {actor: 'u', datasources: [], storageKey: 'qa-38', scope: 'qa', userId: 1, recovery, data}));
  });
  t.after(() => act(() => sTree.unmount()));
  assert.equal(sTree.root.findByProps({'data-testid': 'studio-cycle-chain'}).children.join(''), 'task_a → task_b → task_a');
  assert.match(sTree.root.findByProps({'data-testid': 'studio-self-dep-hint'}).children.join(''), /歷史自依賴首期起點提示/);
});
