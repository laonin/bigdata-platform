import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import ts from 'typescript';
import { createElement as h } from 'react';
import renderer from 'react-test-renderer';
import { ApiError, bdpApi } from '../src/api/client.ts';
import {
  compareFeatureVersions,
  computeLineDiff,
  validateRollbackDraft,
} from '../src/utils/featureVersionDiff.ts';
import { zhTW } from '../src/i18n/locales/zhTW.ts';
import { zhCN } from '../src/i18n/locales/zhCN.ts';
import { en } from '../src/i18n/locales/en.ts';
import { ja } from '../src/i18n/locales/ja.ts';

const { create, act } = renderer;
const hooks = registerHooks({
  resolve(id, context, next) {
    if (id.startsWith('.')) {
      for (const ext of ['.ts', '.tsx']) {
        const url = new URL(id + ext, context.parentURL);
        if (existsSync(url)) return next(url.href, context);
      }
    }
    return next(id, context);
  },
  load(url, context, next) {
    if (!url.endsWith('.tsx')) return next(url, context);
    const { outputText } = ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
      compilerOptions: { jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2020 },
    });
    return { format: 'module', source: outputText, shortCircuit: true };
  },
});
after(() => hooks.deregister());

const { FeatureVersionHistoryPanel } = await import('../src/components/FeatureVersionHistoryPanel.tsx');
const { PermissionContext } = await import('../src/security/PermissionGate.tsx');
const { I18nProvider } = await import('../src/i18n/I18nContext.tsx');

const baseSnapshot = (overrides = {}) => ({
  snapshotId: 'fver-10-v1',
  featureId: 10,
  version: 1,
  active: false,
  operation: 'INITIAL_PUBLISH',
  restoredFromVersion: null,
  reason: null,
  cutoffTs: 1766400000000,
  scriptOrigin: 'COMPILER_TEMPLATE',
  templateDigest: 'abc123',
  sinkDatasourceId: 12,
  targetTable: 'feature_values',
  storageType: 'DORIS',
  coreLogicSummary: {
    featureCode: 'user_usd_withdraw_sum',
    featureName: 'USD Withdraw Sum',
    sourceDatasourceCode: 'kafka_fin_ledger',
    sourceTable: 'fin_ledger',
    dimensions: ['user_id'],
    filterConditions: ["biz_type == 'WITHDRAW'"],
    hbaseLookups: [],
    metricType: 'SUM',
    accumulatorType: 'SUM',
    windowType: 'LIFETIME',
    windowDescription: 'Lifetime',
    formulaDescription: 'SUM(amount * fx_rate)',
    cutoffStrategy: 'cutoffTs',
    requiresOfflineBackfill: true,
    targetStorage: 'DORIS',
    targetTable: 'feature_values',
  },
  groovyScript: 'def extract(e) {\n  return e.amount\n}',
  pythonScript: 'def build_sql():\n  return "SELECT SUM(amount)"',
  actor: 'admin',
  createdAt: '2026-01-01T00:00:00Z',
  ...overrides,
});

test('computeLineDiff and compareFeatureVersions detect script and metadata differences accurately', () => {
  const identical = computeLineDiff('a\nb', 'a\nb');
  assert.equal(identical.identical, true);
  assert.equal(identical.added, 0);
  assert.equal(identical.removed, 0);
  assert.equal(identical.unchanged, 2);

  const v1 = baseSnapshot({ version: 1, cutoffTs: 1766400000000, scriptOrigin: 'COMPILER_TEMPLATE' });
  const v3 = baseSnapshot({
    snapshotId: 'fver-10-v3',
    version: 3,
    active: true,
    operation: 'REBUILD',
    cutoffTs: 1766572800000,
    scriptOrigin: 'ADMIN_CUSTOM',
    coreLogicSummary: {
      ...v1.coreLogicSummary,
      formulaDescription: 'SUM(amount * custom_fx_rate)',
    },
    groovyScript: 'def extract(e) {\n  // v3 custom override\n  return e.amount * 2\n}',
    pythonScript: 'def build_sql():\n  return "SELECT SUM(amount * 2)"',
  });

  const diff = compareFeatureVersions(v3, v1);
  assert.equal(diff.hasAnyDifference, true);
  assert.equal(diff.cutoffTs.changed, true);
  assert.equal(diff.cutoffTs.current, 1766572800000);
  assert.equal(diff.cutoffTs.target, 1766400000000);
  assert.equal(diff.scriptOrigin.changed, true);
  assert.equal(diff.scriptOrigin.current, 'ADMIN_CUSTOM');
  assert.equal(diff.scriptOrigin.target, 'COMPILER_TEMPLATE');
  assert.equal(diff.formulaDescription.changed, true);
  assert.equal(diff.groovy.identical, false);
  assert.ok(diff.groovy.added > 0);
  assert.ok(diff.groovy.removed > 0);
  assert.equal(diff.python.identical, false);
});

test('validateRollbackDraft enforces approval, reason, target version, cutoff, and ADMIN_CUSTOM guard', () => {
  const emptyCheck = validateRollbackDraft({
    currentVersion: 3,
    targetVersion: 3,
    cutoffTsInput: '',
    reason: '   ',
    approvalConfirmed: false,
    targetScriptOrigin: 'ADMIN_CUSTOM',
    isAdmin: false,
  });
  assert.equal(emptyCheck.valid, false);
  assert.deepEqual(emptyCheck.issues, [
    'SAME_VERSION',
    'CUTOFF_REQUIRED',
    'REASON_REQUIRED',
    'APPROVAL_REQUIRED',
    'CUSTOM_SCRIPT_ADMIN_ONLY',
  ]);

  const tooLong = validateRollbackDraft({
    currentVersion: 3,
    targetVersion: 1,
    cutoffTsInput: '1766400000000',
    reason: 'x'.repeat(501),
    approvalConfirmed: true,
    targetScriptOrigin: 'COMPILER_TEMPLATE',
    isAdmin: false,
  });
  assert.equal(tooLong.valid, false);
  assert.deepEqual(tooLong.issues, ['REASON_TOO_LONG']);

  const operatorTemplateOk = validateRollbackDraft({
    currentVersion: 3,
    targetVersion: 1,
    cutoffTsInput: '1766400000000',
    reason: 'Revert broken v3 back to verified v1',
    approvalConfirmed: true,
    targetScriptOrigin: 'COMPILER_TEMPLATE',
    isAdmin: false,
  });
  assert.equal(operatorTemplateOk.valid, true);
  assert.equal(operatorTemplateOk.parsedCutoffTs, 1766400000000);

  const adminCustomOk = validateRollbackDraft({
    currentVersion: 4,
    targetVersion: 3,
    cutoffTsInput: '1766572800000',
    reason: 'Admin approved restore of v3 custom rule',
    approvalConfirmed: true,
    targetScriptOrigin: 'ADMIN_CUSTOM',
    isAdmin: true,
  });
  assert.equal(adminCustomOk.valid, true);
});

test('bdpApi version history & rollback client enforces expectedVersion and propagates 409 / 502 reversal details', async (t) => {
  await assert.rejects(
    bdpApi.rollbackFeature(10, {
      expectedVersion: 0,
      targetVersion: 1,
      cutoffTs: 1766400000000,
      approvalConfirmed: true,
      reason: 'invalid version',
    }),
    (err) => err instanceof ApiError && err.code === 'FEATURE_VERSION_REQUIRED' && err.status === 400,
  );

  let lastCall = null;
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    lastCall = { url, method: init?.method, body: init?.body ? JSON.parse(String(init.body)) : null };
    if (url === '/api/v1/features/10/versions') {
      return Response.json({ success: true, data: [baseSnapshot({ version: 2, active: true }), baseSnapshot()] });
    }
    if (url === '/api/v1/features/10/rollback' && lastCall.body?.expectedVersion === 1) {
      return Response.json(
        { success: false, code: 'FEATURE_VERSION_CONFLICT', message: 'Feature changed' },
        { status: 409 },
      );
    }
    if (url === '/api/v1/features/10/rollback' && lastCall.body?.reason === 'trigger-backfill-fail') {
      return Response.json(
        {
          success: false,
          code: 'ROLLBACK_BACKFILL_FAILED',
          message: 'Backfill failed; restored prior v2',
          details: { revertedToPrevious: true, restoredPreviousVersion: 2 },
        },
        { status: 502 },
      );
    }
    return Response.json({
      success: true,
      data: {
        id: 10,
        version: 3,
        backfillStatus: 'READY',
        coreLogicSummary: { versionOperation: 'ROLLBACK', restoredFromVersion: 1 },
      },
    });
  });

  const list = await bdpApi.listFeatureVersions(10);
  assert.equal(list.length, 2);
  assert.equal(list[0].version, 2);
  assert.equal(list[0].active, true);

  // Stale expectedVersion -> 409 FEATURE_VERSION_CONFLICT
  await assert.rejects(
    bdpApi.rollbackFeature(10, {
      expectedVersion: 1,
      targetVersion: 1,
      cutoffTs: 1766400000000,
      approvalConfirmed: true,
      reason: 'stale',
    }),
    (err) => err instanceof ApiError && err.code === 'FEATURE_VERSION_CONFLICT' && err.status === 409,
  );

  // Backfill failure reversal -> 502 ROLLBACK_BACKFILL_FAILED with details
  await assert.rejects(
    bdpApi.rollbackFeature(10, {
      expectedVersion: 2,
      targetVersion: 1,
      cutoffTs: 1766400000000,
      approvalConfirmed: true,
      reason: 'trigger-backfill-fail',
    }),
    (err) =>
      err instanceof ApiError &&
      err.code === 'ROLLBACK_BACKFILL_FAILED' &&
      err.status === 502 &&
      err.details?.revertedToPrevious === true &&
      err.details?.restoredPreviousVersion === 2,
  );

  // Happy path rollback -> v3 restoring v1
  const updated = await bdpApi.rollbackFeature(10, {
    expectedVersion: 2,
    targetVersion: 1,
    cutoffTs: 1766400000000,
    approvalConfirmed: true,
    reason: 'Approved rollback to v1',
  });
  assert.equal(updated.version, 3);
  assert.equal(updated.coreLogicSummary?.versionOperation, 'ROLLBACK');
  assert.equal(updated.coreLogicSummary?.restoredFromVersion, 1);
});

test('all four locales contain complete version history and rollback translation keys', () => {
  const requiredKeys = [
    'inspect.tabVersions',
    'feat.actionVersions',
    'version.distinctionNotice',
    'version.timelineTitle',
    'version.opInitial',
    'version.opRebuild',
    'version.opRollback',
    'version.restoredFrom',
    'version.diffTitle',
    'version.rollbackTitle',
    'version.rollbackSubmit',
    'version.rollbackConflictTitle',
    'version.rollbackRevertedNotice',
    'version.rollbackAdminRequired',
    'version.toastRollbackOk',
    'version.toastRollbackFail',
  ];
  for (const [name, dict] of [
    ['zhTW', zhTW],
    ['zhCN', zhCN],
    ['en', en],
    ['ja', ja],
  ]) {
    for (const key of requiredKeys) {
      assert.ok(typeof dict[key] === 'string' && dict[key].trim().length > 0, `Missing ${key} in ${name}`);
    }
  }
});

test('FeatureVersionHistoryPanel renders versions/diff, preserves inputs on 409 & 502 reversal, blocks non-admin ADMIN_CUSTOM, and succeeds on approval', async (t) => {
  globalThis.document = { documentElement: {} };
  globalThis.window = { localStorage: { getItem: () => 'zh-TW' } };
  let tree;
  t.after(() => {
    act(() => tree?.unmount());
    delete globalThis.window;
    delete globalThis.document;
  });

  const v3 = baseSnapshot({
    snapshotId: 'fver-10-v3',
    version: 3,
    active: true,
    operation: 'REBUILD',
    cutoffTs: 1766572800000,
    scriptOrigin: 'ADMIN_CUSTOM',
    groovyScript: 'def extract(e) {\n  return e.amount * 2\n}',
    pythonScript: 'def build_sql():\n  return "SELECT SUM(amount * 2)"',
  });
  const v2 = baseSnapshot({
    snapshotId: 'fver-10-v2',
    version: 2,
    active: false,
    operation: 'REBUILD',
    cutoffTs: 1766486400000,
    scriptOrigin: 'ADMIN_CUSTOM',
  });
  const v1 = baseSnapshot({
    snapshotId: 'fver-10-v1',
    version: 1,
    active: false,
    operation: 'INITIAL_PUBLISH',
    cutoffTs: 1766400000000,
    scriptOrigin: 'COMPILER_TEMPLATE',
  });

  let currentVersions = [v3, v2, v1];
  let rollbackMode = 'CONFLICT';
  const updates = [];
  const notices = [];

  t.mock.method(bdpApi, 'listFeatureVersions', async () => currentVersions);
  t.mock.method(bdpApi, 'getFeature', async () => ({
    id: 10,
    featureCode: 'user_usd_withdraw_sum',
    featureName: 'USD Withdraw Sum',
    version: 3,
    datasourceId: 11,
    sourceTable: 'fin_ledger',
    dimensions: ['user_id'],
    lookupDatasourceIds: [],
    metricType: 'SUM',
    windowType: 'LIFETIME',
    cutoffTs: 1766572800000,
    storageType: 'DORIS',
    targetTable: 'feature_values',
    groovyScript: v3.groovyScript,
    pythonScript: v3.pythonScript,
    status: 1,
    backfillStatus: 'READY',
    ackedSubtasks: 2,
    totalSubtasks: 2,
  }));
  t.mock.method(bdpApi, 'rollbackFeature', async (_id, body) => {
    if (rollbackMode === 'CONFLICT') {
      throw new ApiError('Feature changed', 'FEATURE_VERSION_CONFLICT', undefined, 409);
    }
    if (rollbackMode === 'BACKFILL_FAILED') {
      throw new ApiError('Backfill failed', 'ROLLBACK_BACKFILL_FAILED', {
        revertedToPrevious: true,
        restoredPreviousVersion: 3,
      }, 502);
    }
    const v4 = baseSnapshot({
      snapshotId: 'fver-10-v4',
      version: 4,
      active: true,
      operation: 'ROLLBACK',
      restoredFromVersion: body.targetVersion,
      reason: body.reason,
      cutoffTs: body.cutoffTs,
    });
    currentVersions = [v4, { ...v3, active: false }, v2, v1];
    return {
      id: 10,
      featureCode: 'user_usd_withdraw_sum',
      featureName: 'USD Withdraw Sum',
      version: 4,
      datasourceId: 11,
      sourceTable: 'fin_ledger',
      dimensions: ['user_id'],
      lookupDatasourceIds: [],
      metricType: 'SUM',
      windowType: 'LIFETIME',
      cutoffTs: body.cutoffTs,
      storageType: 'DORIS',
      targetTable: 'feature_values',
      groovyScript: v1.groovyScript,
      pythonScript: v1.pythonScript,
      status: 0,
      backfillStatus: 'READY',
      ackedSubtasks: 0,
      totalSubtasks: 2,
    };
  });

  const feature = {
    id: 10,
    featureCode: 'user_usd_withdraw_sum',
    featureName: 'USD Withdraw Sum',
    version: 3,
    datasourceId: 11,
    sourceTable: 'fin_ledger',
    dimensions: ['user_id'],
    lookupDatasourceIds: [],
    metricType: 'SUM',
    windowType: 'LIFETIME',
    cutoffTs: 1766572800000,
    storageType: 'DORIS',
    targetTable: 'feature_values',
    groovyScript: v3.groovyScript,
    pythonScript: v3.pythonScript,
    status: 1,
    backfillStatus: 'READY',
    ackedSubtasks: 2,
    totalSubtasks: 2,
  };

  const grants = new Set(['features:feature:view', 'features:feature:backfill', 'button:features:feature:backfill']);
  await act(async () => {
    tree = create(
      h(
        PermissionContext.Provider,
        { value: grants },
        h(
          I18nProvider,
          null,
          h(FeatureVersionHistoryPanel, {
            feature,
            userRole: 'OPERATOR',
            onFeatureUpdated: (u) => updates.push(u),
            onNotify: (...args) => notices.push(args),
          }),
        ),
      ),
    );
  });

  const byId = (id) => tree.root.findAllByProps({ 'data-testid': id })[0];
  assert.ok(byId('version-item-v3'));
  assert.ok(byId('version-item-v2'));
  assert.ok(byId('version-item-v1'));
  // Auto-selected v2 is ADMIN_CUSTOM, so OPERATOR sees admin warning & submit is disabled
  assert.ok(byId('rollback-admin-warning'));
  assert.equal(byId('rollback-submit-btn').props.disabled, true);

  // Select v1 (COMPILER_TEMPLATE) -> admin warning disappears, diff renders
  await act(async () => {
    byId('version-item-v1').props.onClick();
  });
  assert.equal(byId('rollback-admin-warning'), undefined);
  assert.ok(byId('version-diff-panel'));
  assert.ok(byId('version-diff-code'));

  // Fill reason + check approval
  await act(async () => {
    byId('rollback-reason-input').props.onChange({ target: { value: 'Revert broken v3 to verified v1' } });
    byId('rollback-approval-checkbox').props.onChange({ target: { checked: true } });
  });
  assert.equal(byId('rollback-submit-btn').props.disabled, false);

  // 409 conflict preserves user input & renders conflict alert
  await act(async () => {
    await byId('version-rollback-form').props.onSubmit({ preventDefault() {} });
  });
  assert.ok(byId('rollback-conflict-alert'));
  assert.equal(byId('rollback-reason-input').props.value, 'Revert broken v3 to verified v1');
  assert.equal(byId('rollback-approval-checkbox').props.checked, true);

  // Click reload latest -> clears conflict, still preserves reason
  await act(async () => {
    await byId('rollback-reload-latest-btn').props.onClick();
  });
  assert.equal(byId('rollback-conflict-alert'), undefined);
  assert.equal(byId('rollback-reason-input').props.value, 'Revert broken v3 to verified v1');

  // 502 rollback backfill failure preserves user input & shows clean reversal alert
  rollbackMode = 'BACKFILL_FAILED';
  await act(async () => {
    await byId('version-rollback-form').props.onSubmit({ preventDefault() {} });
  });
  assert.ok(byId('rollback-error-alert'));
  assert.equal(byId('rollback-reason-input').props.value, 'Revert broken v3 to verified v1');

  // Successful rollback -> calls onFeatureUpdated(v4), notifies success, resets reason & checkbox
  rollbackMode = 'SUCCESS';
  await act(async () => {
    await byId('version-rollback-form').props.onSubmit({ preventDefault() {} });
  });
  assert.equal(updates.at(-1)?.version, 4);
  assert.equal(notices.at(-1)?.[0], 'success');
  assert.equal(byId('rollback-reason-input')?.props.value ?? '', '');
});
