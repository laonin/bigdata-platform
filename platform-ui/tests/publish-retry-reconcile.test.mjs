// Verifies Gap #52 frontend behavior in Studio.tsx:
// 1) When POST /publish returns 503 WORKER_UNAVAILABLE, saved draft revision stays intact (no re-save PUT),
//    publish-retry-banner renders, and clicking Retry Publish reuses the exact same requestId and succeeds.
// 2) When POST /publish fails with an uncertain timeout/network error after server commit, retrying calls
//    reconcilePublish first, adopts the already-published version, and NEVER sends a duplicate POST /publish.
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
  `,
  'api/offline': `
    export const offlineApi = {
      action: (...p) => globalThis.__testApi.action(...p),
      reconcilePublish: (...p) => globalThis.__testApi.reconcilePublish(...p),
      tasks: (...p) => globalThis.__testApi.tasks(...p),
      save: (...p) => globalThis.__testApi.save(...p),
      lineage: (...p) => globalThis.__testApi.lineage(...p),
      runs: () => Promise.resolve([]),
    };
  `,
  'i18n/I18nContext': "export const useI18n = () => ({ locale: 'en', t: k => k, formatDateTime: String });",
  'security/PermissionGate': "export const usePermission = () => ({ act: () => true, has: () => true });",
};

const stubs = [
  'ConfirmDialog', 'WorkbenchDrawer', 'SettingsDiff', 'ScriptDiff', 'ScriptEditor',
  'PublishReview', 'ScriptAssistant', 'EditorRun', 'Properties', 'TaskTree',
  'RunLogs', 'HiveCheck', 'LineageReview', 'RunSummary', 'SavedTrialReceipt',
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
    if (!url.endsWith('/Studio.tsx') && !url.endsWith('/SavedTrialReceipt.tsx')) {
      return mock(stubs.map(name => `export function ${name}(){ return null; }`).join('\n'));
    }
    return mock(ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
      compilerOptions: {jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2020},
    }).outputText);
  },
});

globalThis.window = new EventTarget();
globalThis.document = Object.assign(new EventTarget(), {querySelector: () => null});
const {ApiError} = await import(new URL('src/api/client.ts', ui));
const {default: Studio} = await import(new URL('src/pages/offline/Studio.tsx', ui));

after(() => {
  hook.deregister();
  for (const k of ['window', 'document', '__testApi']) delete globalThis[k];
});

const source = {id: 3, type: 'MYSQL_SQL', name: 'Synthetic', database: 'qa', availability: 'MAPPED'};
function baseTask() {
  return {
    id: 39,
    code: 'NoSetBlock',
    revision: 1,
    publishedNo: 0,
    state: 'DRAFT',
    nextFire: null,
    draft: {
      type: 'MYSQL_SQL',
      name: 'NoSetBlock',
      owner: 'qa',
      datasourceId: 3,
      script: 'SELECT 1',
      cron: '0 0 * * * *',
      zone: 'UTC',
      tags: '',
      params: {},
      edges: [],
      confirmed: true,
    },
  };
}

function renderStudio(t, initialTask) {
  let lastJob;
  let tree;
  const data = {
    catalogReady: true,
    tasks: [initialTask],
    sources: [source],
    folders: [],
    cycle: [],
    runs: [],
    workers: [],
    enabled: true,
    busy: false,
    report: () => {},
    execute: f => { lastJob = Promise.resolve().then(f).catch(() => {}); return lastJob; },
    refresh: async () => {},
  };
  const recovery = {
    current: {scope: 'qa', actor: 'u', id: 1, buffers: [{task: initialTask, key: initialTask.id, dirty: false}], selected: initialTask.id},
  };
  const page = () => h(Studio, {actor: 'u', datasources: [], storageKey: 'qa-52', scope: 'qa', userId: 1, recovery, data: {...data}});
  act(() => { tree = create(page()); });
  t.after(() => act(() => tree.unmount()));

  const byTestId = id => tree.root.findAllByProps({'data-testid': id});
  const confirmDialog = () => tree.root.findAll(x => x.type?.name === 'ConfirmDialog').find(x => x.props.open);
  const publishBtn = () => tree.root.findAllByType('button').find(b => b.children.includes('off.publish'));
  const saveBtn = () => tree.root.findAllByType('button').find(b => b.children.includes('common.save'));
  return {byTestId, confirmDialog, publishBtn, saveBtn, job: () => lastJob};
}

test('503 WORKER_UNAVAILABLE keeps draft revision intact and allows direct Retry Publish without re-saving', async t => {
  const initial = baseTask();
  const published = {...initial, revision: 2, publishedNo: 1, state: 'ACTIVE'};
  const publishKeys = [];
  let saveCalls = 0;

  globalThis.__testApi = {
    save: async () => { saveCalls++; return initial; },
    tasks: async () => [published],
    reconcilePublish: async () => ({status: 'NOT_PUBLISHED', task: initial, publishedVersion: null}),
    action: async (task, type, requestId) => {
      assert.equal(type, 'publish');
      assert.equal(task.revision, 1);
      publishKeys.push(requestId);
      if (publishKeys.length === 1) {
        throw new ApiError('Worker temporarily unavailable', 'WORKER_UNAVAILABLE', null, 503);
      }
      return published;
    },
  };

  const u = renderStudio(t, initial);

  // 1. Click Publish -> confirm -> receives 503 WORKER_UNAVAILABLE
  act(() => u.publishBtn().props.onClick());
  assert.ok(u.confirmDialog());
  await act(async () => {
    u.confirmDialog().props.onConfirm();
    await u.job();
  });

  // Draft remains clean (Save button stays disabled), zero re-save calls, Retry banner appears!
  assert.equal(saveCalls, 0);
  assert.equal(u.saveBtn().props.disabled, true, 'Saved draft must remain clean after publish 503');
  assert.equal(u.byTestId('publish-retry-banner').length, 1);
  assert.equal(u.byTestId('publish-retry-btn').length, 1);

  // 2. Click Retry Publish directly without re-saving -> reuses exact same requestId and succeeds!
  act(() => u.byTestId('publish-retry-btn')[0].props.onClick());
  const retryDialog = u.confirmDialog();
  assert.ok(retryDialog);
  assert.equal(retryDialog.props.description.props.retryInfo?.requestId, publishKeys[0]);
  await act(async () => {
    retryDialog.props.onConfirm();
    await u.job();
  });

  assert.equal(saveCalls, 0, 'Must never require re-saving before retrying publish');
  assert.equal(publishKeys.length, 2);
  assert.equal(publishKeys[0], publishKeys[1], 'Retry publish must reuse the same idempotency requestId');
  assert.equal(u.byTestId('publish-retry-banner').length, 0, 'Retry banner clears once publish succeeds');
});

test('uncertain publish timeout reconciles already-committed version before blind re-publish (zero duplicate versions)', async t => {
  const initial = baseTask();
  const committedV1 = {...initial, revision: 2, publishedNo: 1, state: 'ACTIVE'};
  const publishCalls = [];
  const reconcileCalls = [];

  globalThis.__testApi = {
    save: async () => { throw new Error('Should never re-save'); },
    tasks: async () => [committedV1],
    action: async (task, type, requestId) => {
      publishCalls.push({id: task.id, rev: task.revision, requestId});
      // Simulate network timeout AFTER server already committed v1
      throw new Error('Network timeout');
    },
    reconcilePublish: async (id, rev, requestId) => {
      reconcileCalls.push({id, rev, requestId});
      return {status: 'PUBLISHED', task: committedV1, publishedVersion: 1, requestId};
    },
  };

  const u = renderStudio(t, initial);

  // 1. Initial publish times out with unknown outcome
  act(() => u.publishBtn().props.onClick());
  await act(async () => {
    u.confirmDialog().props.onConfirm();
    await u.job();
  });
  assert.equal(publishCalls.length, 1);
  assert.equal(u.byTestId('publish-retry-banner').length, 1);

  // 2. Retry Publish -> reconciles FIRST, discovers v1 already published, and NEVER calls POST /publish again!
  act(() => u.byTestId('publish-retry-btn')[0].props.onClick());
  const retryDialog = u.confirmDialog();
  assert.equal(retryDialog.props.description.props.retryInfo?.unknownOutcome, true);
  await act(async () => {
    retryDialog.props.onConfirm();
    await u.job();
  });

  assert.equal(reconcileCalls.length, 1, 'Must reconcile before re-publishing after unknown timeout');
  assert.equal(reconcileCalls[0].requestId, publishCalls[0].requestId);
  assert.equal(publishCalls.length, 1, 'Zero duplicate POST /publish calls once reconciled as PUBLISHED');
  assert.equal(u.byTestId('publish-retry-banner').length, 0);
});
