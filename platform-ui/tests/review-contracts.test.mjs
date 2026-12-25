import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { existsSync, readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import ts from 'typescript';
import { launchRequest, flinkForm, matchSourceJobs, missingApplicationFields } from '../src/utils/jobContracts.ts';
import { bdpApi, combineSignals, getActiveEnvironment, getActiveEnvironmentSignal, reconcileEnvironment, switchEnvironmentContext } from '../src/api/client.ts';
import {
  backfillErrorDetail, classifyConfirmationResult, confirmationResult, defaultDryRun, needsBackfillRetry, rebackfillRequest,
} from '../src/utils/featureConfirmation.ts';

test('audit logs send encoded keyword, actor, filters and selected limit to the server', async t => {
  const fetchMock = t.mock.method(globalThis, 'fetch', async () => Response.json(
    { success: true, data: [{ requestId: 'older-request' }] }, { headers: { 'X-Total-Count': '1001' } }));
  for (const limit of [200, 500, 1000]) {
    let total;
    const rows = await bdpApi.listAuditLogs({
      keyword: '  older + 請求 & #201  ', limit, actorUsername: '  admin+qa  ', outcome: 'SUCCESS', resourceType: 'USER',
    }, { onTotal: count => { total = count; } });
    const url = new URL(fetchMock.mock.calls.at(-1).arguments[0], 'https://control.test');
    assert.equal(url.pathname, '/api/v1/audit-logs');
    assert.deepEqual(Object.fromEntries(url.searchParams), {
      keyword: 'older + 請求 & #201', limit: String(limit), actorUsername: 'admin+qa', outcome: 'SUCCESS', resourceType: 'USER',
    });
    assert.equal(total, 1001);
    assert.deepEqual(rows, [{ requestId: 'older-request' }]);
  }
  await bdpApi.listAuditLogs({ keyword: ' ', actorUsername: ' ', outcome: 'ALL', resourceType: 'ALL', limit: 200 });
  assert.equal(fetchMock.mock.calls.at(-1).arguments[0], '/api/v1/audit-logs?limit=200');
});

test('a superseded audit search cannot publish stale rows or match counts', async t => {
  const controller = new AbortController();
  let total;
  t.mock.method(globalThis, 'fetch', async () => {
    controller.abort();
    return Response.json({ success: true, data: [{ requestId: 'stale' }] }, { headers: { 'X-Total-Count': '7' } });
  });
  await assert.rejects(bdpApi.listAuditLogs({ keyword: 'older', limit: 200 },
    { signal: controller.signal, onTotal: count => { total = count; } }), { name: 'AbortError' });
  assert.equal(total, undefined);
});

test('launch sends only backend-supported options and cluster selector', () => {
  const request = launchRequest({jobCode:' a ', jobName:' Job ', datasourceIds:[1], sinkIds:[2],
    flinkClusterId:3, parallelism:2, flinkRestUrl:'ignored', jobConfig:{autoUploadJar:true}});
  assert.deepEqual(request, {jobCode:'a', jobName:'Job', datasourceIds:[1], sinkIds:[2],
    flinkClusterId:3, parallelism:2, jobConfig:{pollIntervalMs:5000}});
});

test('Application form requires explicit connector confirmation and mode-specific settings', () => {
  for (const mode of ['YARN_APPLICATION', 'KUBERNETES_APPLICATION']) {
    const schema = flinkForm({properties:{deploymentMode:{},restUrl:{}},required:['restUrl']},mode);
    assert.equal(schema.properties.providedConnectorsVerified.type, 'boolean');
    assert.equal(schema.properties.deploymentMode, undefined);
    assert.ok(!schema.required.includes('restUrl'));
    const values = Object.fromEntries(schema.required.map(key => [key,'true']));
    assert.deepEqual(missingApplicationFields(mode, values), ['providedConnectorsVerified']);
    values.providedConnectorsVerified = true;
    assert.deepEqual(missingApplicationFields(mode, values), []);
    delete values[mode.startsWith('YARN') ? 'yarnQueue' : 'k8sNamespace'];
    assert.equal(missingApplicationFields(mode, values).length, 1);
  }
});

test('disabled or deleted environment rotates signal and never falls back to disabled', () => {
  switchEnvironmentContext('old');
  const caller = new AbortController();
  const old = combineSignals(caller.signal, getActiveEnvironmentSignal());
  const next = reconcileEnvironment([{envCode:'old', status:'DISABLED'},
    {envCode:'new', status:'ACTIVE', defaultEnv:true}], 'old');
  assert.equal(next,'new');
  switchEnvironmentContext(next);
  assert.ok(old.aborted);
  const live = combineSignals(caller.signal, getActiveEnvironmentSignal());
  assert.ok(!live.aborted);
  caller.abort();
  assert.ok(live.aborted);
  assert.ok(!getActiveEnvironmentSignal().aborted);
  assert.equal(reconcileEnvironment([], 'old'), '');
  assert.equal(reconcileEnvironment([{envCode:'old',status:'DISABLED'}],'old'), '');
});

test('previews and invalid IDs never publish or permit a formal retry', () => {
  assert.equal(defaultDryRun, false);
  for (const id of [undefined, null, 42]) {
    assert.equal(confirmationResult({ id, backfillStatus: 'DRY_RUN_COMPLETED' }).kind, 'preview');
    assert.equal(classifyConfirmationResult({ id, backfillStatus: 'DRY_RUN_COMPLETED' }, true).kind, 'preview');
    assert.equal(confirmationResult({ id, lifecycleStage: 'DRY_RUN_COMPLETED' }).kind, 'preview');
    const failedPreview = { id, backfillStatus: 'DRY_RUN_FAILED', status: 2, windowType: 'LIFETIME' };
    assert.equal(confirmationResult(failedPreview).kind, 'failed');
    assert.equal(needsBackfillRetry(failedPreview), false);
  }
  for (const id of [undefined, null, 0, -1, 2.5, '42']) {
    assert.equal(confirmationResult({ id, backfillStatus: 'READY' }).kind, 'failed');
  }
  assert.equal(classifyConfirmationResult({ id: 42, backfillStatus: 'READY' }, true).kind, 'failed');
  assert.equal(classifyConfirmationResult({ id: 42, backfillStatus: 'RUNNING' }).kind, 'failed');
});

test('a persisted formal failure wins over contradictory success fields and keeps the retry ID', () => {
  for (const failure of [{ backfillStatus: 'FAILED' }, { status: 2 }, { lifecycleStage: 'FAILED' }]) {
    const feature = { id: 42, status: 1, backfillStatus: 'READY', lifecycleStage: 'ONLINE', ...failure };
    assert.deepEqual(classifyConfirmationResult(feature, false), { kind: 'backfill_failed', feature });
    assert.equal(needsBackfillRetry(feature), true);
  }
  assert.equal(backfillErrorDetail({ backfillMessage: 'Worker failed', errorMessage: 'Timeout' }), 'Worker failed · Timeout');
  assert.equal(backfillErrorDetail({ backfillMessage: ' ', errorMessage: 'Timeout' }), 'Timeout');
});

test('non-failed READY and NONE confirmations publish', () => {
  for (const backfillStatus of ['READY', 'NONE']) {
    const feature = { id: 42, status: 0, lifecycleStage: 'PENDING_LOAD', backfillStatus };
    assert.deepEqual(confirmationResult(feature), { kind: 'published', feature });
    assert.equal(needsBackfillRetry(feature), false);
  }
});

test('storage identity drift invalidates a READY baseline even at the same cutoff', () => {
  const feature = { id: 42, windowType: 'LIFETIME', cutoffTs: 1234, backfillStatus: 'READY',
    coreLogicSummary: { verifiedCutoverTs: 1234 }, baselineValid: false };
  assert.equal(needsBackfillRetry(feature), true);
  assert.equal(needsBackfillRetry({ ...feature, baselineValid: true }), false);
});

test('LIFETIME retries require missing or mismatched baseline evidence, excluding live runs and previews', () => {
  const feature = { id: 42, windowType: 'LIFETIME', cutoffTs: 1234, backfillStatus: 'READY' };
  assert.equal(needsBackfillRetry(feature), true);
  assert.equal(needsBackfillRetry({ ...feature, coreLogicSummary: { verifiedCutoverTs: 1233 } }), true);
  assert.equal(needsBackfillRetry({ ...feature, coreLogicSummary: { verifiedCutoverTs: 1234 } }), false);
  assert.equal(needsBackfillRetry({ ...feature, cutoffTs: null, coreLogicSummary: null }), true);
  assert.equal(needsBackfillRetry({ ...feature, backfillStatus: 'NONE' }), true);
  assert.equal(needsBackfillRetry({ ...feature, backfillStatus: 'RUNNING' }), false);
  assert.equal(needsBackfillRetry({ ...feature, lifecycleStage: 'DRY_RUN_COMPLETED' }), false);
});

test('a running backfill with revoked proof shows progress and only offers retry after failure', async t => {
  const running = { id: 7, featureCode: 'f', windowType: 'LIFETIME', status: 0,
    lifecycleStage: 'PENDING_LOAD', backfillStatus: 'RUNNING', baselineValid: false };
  const failed = { ...running, status: 2, lifecycleStage: 'FAILED', backfillStatus: 'FAILED' };
  assert.equal(needsBackfillRetry(running), false);
  assert.equal(needsBackfillRetry({ ...running, status: 2, lifecycleStage: 'FAILED' }), false);
  assert.equal(needsBackfillRetry(failed), true);

  // Load the actual TSX component and locale provider in Node without a dev server.
  const hooks = registerHooks({
    resolve(specifier, context, next) {
      if (specifier.startsWith('.')) {
        for (const suffix of ['.ts', '.tsx']) {
          const file = new URL(specifier + suffix, context.parentURL);
          if (existsSync(file)) return next(file.href, context);
        }
      }
      return next(specifier, context);
    },
    load(url, context, next) {
      if (!url.endsWith('.tsx')) return next(url, context);
      const { outputText } = ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
        compilerOptions: { jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2020 },
      });
      return { format: 'module', source: outputText, shortCircuit: true };
    },
  });
  t.after(() => hooks.deregister());
  const { I18nProvider } = await import('../src/i18n/I18nContext.tsx');
  const { FeatureBackfillNotice } = await import('../src/components/FeatureBackfillNotice.tsx');
  const render = feature => renderToStaticMarkup(createElement(I18nProvider, null,
    createElement(FeatureBackfillNotice, { feature, jobs: [], retryingId: null, onRetry() {} })));
  const notice = render(running);
  assert.match(notice, /role="status"/);
  assert.match(notice, /正在回補/);
  assert.doesNotMatch(notice, /<button|<form/);
  assert.match(render(failed), /<button[^>]+data-testid="feature-rebackfill-btn-7"/);
});

test('job binding filters by environment and Kafka subscription and resolves only unique or explicit matches', () => {
  const source = { id: 7, environmentId: 2 };
  const wrongEnv = { id: 1, environmentId: 3, datasourceIds: [7] };
  const wrongSource = { id: 2, environmentId: 2, datasourceIds: [4] };
  const a = { id: 3, environmentId: 2, datasourceIds: [4, 7] };
  const b = { id: 4, environmentId: 2, datasourceIds: [7] };
  const jobs = [wrongEnv, wrongSource, a, b];
  assert.deepEqual(matchSourceJobs(jobs, source, wrongSource.id), { matches: [a, b], job: undefined });
  assert.equal(matchSourceJobs(jobs, source, b.id).job, b);
  assert.equal(matchSourceJobs([wrongEnv, a], source).job, a);
  assert.equal(matchSourceJobs(jobs, undefined, a.id).job, undefined);
  assert.equal(matchSourceJobs(jobs, { ...source, id: 8 }, a.id).job, undefined);
});

test('rebackfillFeature posts to the existing feature, preserves the environment and returns business failures', async t => {
  const previous = getActiveEnvironment();
  t.after(() => switchEnvironmentContext(previous));
  switchEnvironmentContext('ui-test');
  const feature = { id: 42, jobId: 7, cutoffTs: 1234, backfillStatus: 'FAILED' };
  const fetchMock = t.mock.method(globalThis, 'fetch', async () => Response.json({ success: true, data: feature }));
  const result = await bdpApi.rebackfillFeature(42, rebackfillRequest(feature, 7));
  assert.equal(classifyConfirmationResult(result).kind, 'backfill_failed');
  const [url, init] = fetchMock.mock.calls[0].arguments;
  assert.equal(url, '/api/v1/features/42/rebackfill');
  assert.equal(init.method, 'POST');
  assert.equal(init.headers.get('Content-Type'), 'application/json');
  assert.equal(init.headers.get('X-BDP-Environment'), 'ui-test');
  assert.deepEqual(JSON.parse(init.body), { cutoffTs: 1234 });
  await bdpApi.rebackfillFeature(42, rebackfillRequest({ ...feature, jobId: null }, 9, 5678));
  assert.deepEqual(JSON.parse(fetchMock.mock.calls[1].arguments[1].body), { cutoffTs: 5678, jobId: 9 });
  assert.ok(rebackfillRequest({ ...feature, cutoffTs: null }, 7).cutoffTs > 0);
  await bdpApi.rebackfillFeature(42);
  assert.deepEqual(JSON.parse(fetchMock.mock.calls[2].arguments[1].body), {});
});

test('a rejected retry propagates the server error instead of reporting completion', async t => {
  t.mock.method(globalThis, 'fetch', async () => Response.json({
    success: false, code: 'JOB_ACTIVE_ATTEMPT_EXISTS', message: 'Stop the job before rebuilding its baseline',
  }, { status: 409 }));
  await assert.rejects(bdpApi.rebackfillFeature(42, { cutoffTs: 1234 }), {
    status: 409, code: 'JOB_ACTIVE_ATTEMPT_EXISTS', message: 'Stop the job before rebuilding its baseline',
  });
});

test('Doris explorer APIs encode cluster/database/table segments and propagate X-BDP-Environment', async t => {
  const previous = getActiveEnvironment();
  t.after(() => switchEnvironmentContext(previous));
  switchEnvironmentContext('doris-env');
  const fetchMock = t.mock.method(globalThis, 'fetch', async () => Response.json({
    success: true,
    data: { statementType: 'SELECT', database: 'feat_db', columns: ['v'], rows: [{ v: '1' }], rowCount: 1, truncated: false, elapsedMs: 4 },
  }));

  await bdpApi.dorisDatabases('doris-5.0/a', true);
  assert.equal(fetchMock.mock.calls[0].arguments[0], '/api/v1/explorer/doris/doris-5.0%2Fa/databases?includeSystem=true');
  assert.equal(fetchMock.mock.calls[0].arguments[1].headers.get('X-BDP-Environment'), 'doris-env');

  await bdpApi.dorisTables('doris-5.0', 'feat_db');
  assert.equal(fetchMock.mock.calls[1].arguments[0], '/api/v1/explorer/doris/doris-5.0/databases/feat_db/tables');

  await bdpApi.dorisTableSchema('doris-5.0', 'feat_db', 'user_stats');
  assert.equal(fetchMock.mock.calls[2].arguments[0], '/api/v1/explorer/doris/doris-5.0/databases/feat_db/tables/user_stats/schema');

  await bdpApi.dorisExecuteSql('doris-5.0', 'SELECT 1 AS v', { database: '  feat_db  ', limit: 500 });
  const [sqlUrl, sqlInit] = fetchMock.mock.calls[3].arguments;
  assert.equal(sqlUrl, '/api/v1/explorer/doris/doris-5.0/sql');
  assert.equal(sqlInit.method, 'POST');
  assert.equal(sqlInit.headers.get('X-BDP-Environment'), 'doris-env');
  assert.deepEqual(JSON.parse(sqlInit.body), { sql: 'SELECT 1 AS v', database: 'feat_db', limit: 500 });

  await bdpApi.dorisExecuteSql('doris-5.0', 'SHOW FRONTENDS', { database: '   ' });
  assert.deepEqual(JSON.parse(fetchMock.mock.calls[4].arguments[1].body), { sql: 'SHOW FRONTENDS', database: '' });

  await bdpApi.dorisExecuteSql('doris-5.0', 'SHOW BACKENDS');
  assert.deepEqual(JSON.parse(fetchMock.mock.calls[5].arguments[1].body), { sql: 'SHOW BACKENDS' });
});

test('all four locale dictionaries maintain exact key-set parity', async () => {
  const [{ zhTW }, { zhCN }, { en }, { ja }] = await Promise.all([
    import('../src/i18n/locales/zhTW.ts'),
    import('../src/i18n/locales/zhCN.ts'),
    import('../src/i18n/locales/en.ts'),
    import('../src/i18n/locales/ja.ts'),
  ]);
  const baseKeys = Object.keys(zhTW).sort();
  for (const [name, dict] of [['zhCN', zhCN], ['en', en], ['ja', ja]]) {
    assert.deepEqual(Object.keys(dict).sort(), baseKeys, `Locale ${name} keys diverged from zhTW`);
  }
});

test('multi-SQL splitter and target resolver handle quotes, comments, selection, and cursor statement', async () => {
  const { splitSqlStatements, resolveTargetSql } = await import('../src/utils/dorisSqlEditor.ts');
  const worksheet = [
    '-- header comment ; ignored',
    "SELECT 'a;b' AS txt, `col;1` FROM tbl1;",
    '/* mid ; comment */ SELECT COUNT(*) FROM tbl2;',
    'SHOW BACKENDS;',
  ].join('\n');

  const stmts = splitSqlStatements(worksheet);
  assert.equal(stmts.length, 3);
  assert.equal(stmts[0].text, "SELECT 'a;b' AS txt, `col;1` FROM tbl1");
  assert.equal(stmts[1].text, 'SELECT COUNT(*) FROM tbl2');
  assert.equal(stmts[2].text, 'SHOW BACKENDS');

  // 1. Explicit selection of statement #2 (including trailing semicolon)
  const selStart = worksheet.indexOf('SELECT COUNT(*)');
  const selEnd = selStart + 'SELECT COUNT(*) FROM tbl2;'.length;
  const fromSelection = resolveTargetSql(worksheet, selStart, selEnd);
  assert.equal(fromSelection.mode, 'selection');
  assert.equal(fromSelection.executableSql, 'SELECT COUNT(*) FROM tbl2');

  // 2. No selection: cursor inside statement #1, #2, and #3
  const c1 = worksheet.indexOf('FROM tbl1');
  assert.equal(resolveTargetSql(worksheet, c1, c1).executableSql, "SELECT 'a;b' AS txt, `col;1` FROM tbl1");
  assert.equal(resolveTargetSql(worksheet, c1, c1).activeIndex, 0);

  const c2 = worksheet.indexOf('COUNT(*)');
  const res2 = resolveTargetSql(worksheet, c2, c2);
  assert.equal(res2.mode, 'cursor');
  assert.equal(res2.activeIndex, 1);
  assert.equal(res2.totalStatements, 3);
  assert.equal(res2.executableSql, 'SELECT COUNT(*) FROM tbl2');

  const c3 = worksheet.length;
  assert.equal(resolveTargetSql(worksheet, c3, c3).executableSql, 'SHOW BACKENDS');
  assert.equal(resolveTargetSql(worksheet, c3, c3).activeIndex, 2);

  // 3. Comment-only selection, multi-statement selection, and comment-only worksheet (Round 2 P2-02)
  const commentOnlyEnd = worksheet.indexOf('\n');
  assert.equal(resolveTargetSql(worksheet, 0, commentOnlyEnd).mode, 'invalid_selection');
  assert.equal(resolveTargetSql(worksheet, 0, commentOnlyEnd).executableSql, '');
  assert.equal(resolveTargetSql(worksheet, 0, worksheet.length).mode, 'multi_selection');
  assert.equal(resolveTargetSql(worksheet, 0, worksheet.length).executableSql, '');
  assert.equal(resolveTargetSql('-- only comment\n/* block */', 5, 5).mode, 'empty');
  assert.equal(resolveTargetSql('-- only comment\n/* block */', 5, 5).executableSql, '');
});

test('Doris SQL autocomplete suggests keywords, variables, db.tables, FROM tables, and alias.columns', async () => {
  const { computeSqlCompletions } = await import('../src/utils/dorisSqlEditor.ts');
  const catalog = {
    databases: [
      { name: 'bdp_demo', system: false },
      { name: 'other_db', system: false },
      { name: 'information_schema', system: true },
    ],
    selectedDb: 'bdp_demo',
    tablesByDb: {
      bdp_demo: [
        { name: 'fin_ledger', database: 'bdp_demo', tableType: 'BASE TABLE' },
        { name: 'v_daily_kpi', database: 'bdp_demo', tableType: 'VIEW' },
      ],
    },
    columnsByTable: {
      'bdp_demo.fin_ledger': [
        { field: 'user_id', type: 'BIGINT', nullable: 'NO', key: 'true', defaultValue: null, extra: '' },
        { field: 'amount', type: 'DECIMAL(38,8)', nullable: 'YES', key: 'false', defaultValue: '0', extra: '' },
      ],
    },
  };

  // Keyword & system variable completion
  const kw = computeSqlCompletions('SEL', 3, catalog);
  assert.equal(kw.items[0].label, 'SELECT');
  const sysVar = computeSqlCompletions('SELECT @@ver', 12, catalog);
  assert.equal(sysVar.items[0].label, '@@version_comment');

  // Table context right after `FROM `
  const afterFrom = computeSqlCompletions('SELECT * FROM ', 14, catalog);
  assert.equal(afterFrom.items[0].kind, 'TABLE');
  assert.ok(afterFrom.items.some(i => i.label === 'fin_ledger'));

  // Database dot completion (`bdp_demo.fi` and uncached `other_db.`)
  const dbDot = computeSqlCompletions('SELECT * FROM bdp_demo.fi', 25, catalog);
  assert.equal(dbDot.items[0].label, 'fin_ledger');
  const uncachedDbDot = computeSqlCompletions('SELECT * FROM other_db.', 23, catalog);
  assert.equal(uncachedDbDot.prefetchDb, 'other_db');

  // Table alias dot completion (`SELECT f.am FROM fin_ledger AS f`)
  const aliasSql = 'SELECT f.am FROM fin_ledger AS f';
  const aliasDot = computeSqlCompletions(aliasSql, 'SELECT f.am'.length, catalog);
  assert.equal(aliasDot.items[0].kind, 'COLUMN');
  assert.equal(aliasDot.items[0].label, 'amount');

  // JOIN alias completion without AS & ignoring adjacent `--` commented-out aliases (Round 3 P2-05)
  const joinSql = '-- FROM fake_tbl c\nSELECT c. FROM v_daily_kpi JOIN fin_ledger c ON c.user_id = v_daily_kpi.user_id-- JOIN v_daily_kpi c\nWHERE 1=1';
  const joinCaret = joinSql.indexOf('c.') + 2;
  const joinComp = computeSqlCompletions(joinSql, joinCaret, catalog);
  assert.equal(joinComp.items[0].kind, 'COLUMN');
  assert.ok(joinComp.items.some(i => i.label === 'amount'));

  // Mid-token, balanced backtick, unclosed backtick before WHERE, and closed backtick at caret (Round 3 P2-04)
  const midSql = 'SELECT * FROM fin_lger WHERE 1=1';
  const midCaret = midSql.indexOf('fin_l') + 'fin_l'.length;
  const midComp = computeSqlCompletions(midSql, midCaret, catalog);
  assert.equal(midSql.slice(0, midComp.replaceStart) + midComp.items[0].insertText + midSql.slice(midComp.replaceEnd),
    'SELECT * FROM fin_ledger WHERE 1=1');

  const quotedSql = 'SELECT * FROM `fin_l` WHERE 1=1';
  const quotedCaret = quotedSql.indexOf('`fin_l') + '`fin_l'.length;
  const quotedComp = computeSqlCompletions(quotedSql, quotedCaret, catalog);
  assert.equal(quotedSql.slice(0, quotedComp.replaceStart) + quotedComp.items[0].insertText + quotedSql.slice(quotedComp.replaceEnd),
    'SELECT * FROM `fin_ledger` WHERE 1=1');

  const unclosedBtSql = 'SELECT * FROM `fin_l WHERE active = 1; SELECT 2;';
  const unclosedBtCaret = unclosedBtSql.indexOf('`fin_l') + '`fin_l'.length;
  const unclosedBtComp = computeSqlCompletions(unclosedBtSql, unclosedBtCaret, catalog);
  assert.equal(
    unclosedBtSql.slice(0, unclosedBtComp.replaceStart) + unclosedBtComp.items[0].insertText + unclosedBtSql.slice(unclosedBtComp.replaceEnd),
    'SELECT * FROM `fin_ledger` WHERE active = 1; SELECT 2;',
  );

  const afterClosedBtSql = 'SELECT * FROM `fin_ledger` WHERE active = 1;';
  const afterClosedBtCaret = afterClosedBtSql.indexOf('`fin_ledger`') + '`fin_ledger`'.length;
  assert.equal(computeSqlCompletions(afterClosedBtSql, afterClosedBtCaret, catalog).items.length, 0);

  // Suppress suggestions inside string literals and comments
  assert.equal(computeSqlCompletions("SELECT 'SEL", 11, catalog).items.length, 0);
  assert.equal(computeSqlCompletions('-- SEL', 6, catalog).items.length, 0);
});

test('DorisSqlExplorer ignores stale out-of-order SQL/table responses, resets on cluster switch, and preserves tables on system DB toggle', async t => {
  const { act } = await import('react');
  const { createRoot } = await import('react-dom/client');

  // Minimal DOM shim for React 18 createRoot in pure Node test runner
  const byTestId = {};
  class MiniNode {
    constructor(tag) {
      this.nodeType = tag === '#text' ? 3 : 1;
      this.tagName = tag.toUpperCase();
      this.nodeName = this.tagName;
      this.namespaceURI = 'http://www.w3.org/1999/xhtml';
      this.children = [];
      this.childNodes = this.children;
      this.parentNode = null;
      this.style = {};
      this.dataset = {};
      this.attributes = {};
      this.listeners = {};
      this.ownerDocument = doc;
      this.value = '';
      this.checked = false;
      this.disabled = false;
      this.selectionStart = 0;
      this.selectionEnd = 0;
    }
    get firstChild() { return this.children[0] ?? null; }
    get options() { return this.children.filter(c => c.tagName === 'OPTION'); }
    get nextSibling() {
      if (!this.parentNode) return null;
      const i = this.parentNode.children.indexOf(this);
      return i >= 0 ? (this.parentNode.children[i + 1] ?? null) : null;
    }
    set textContent(v) {
      this._text = String(v ?? '');
      this.children.length = 0;
    }
    get textContent() {
      if (this.nodeType === 3) return this._text ?? '';
      return (this._text ?? '') + this.children.map(c => c.textContent).join('');
    }
    appendChild(child) {
      if (child.parentNode) child.parentNode.removeChild(child);
      child.parentNode = this;
      this.children.push(child);
      return child;
    }
    removeChild(child) {
      const idx = this.children.indexOf(child);
      if (idx >= 0) this.children.splice(idx, 1);
      child.parentNode = null;
      if (child.attributes?.['data-testid'] && byTestId[child.attributes['data-testid']] === child) {
        delete byTestId[child.attributes['data-testid']];
      }
      return child;
    }
    insertBefore(child, refNode) {
      if (!refNode) return this.appendChild(child);
      if (child.parentNode) child.parentNode.removeChild(child);
      const idx = this.children.indexOf(refNode);
      child.parentNode = this;
      if (idx >= 0) this.children.splice(idx, 0, child);
      else this.children.push(child);
      return child;
    }
    setAttribute(k, v) {
      this.attributes[k] = String(v);
      if (k === 'data-testid') byTestId[String(v)] = this;
    }
    removeAttribute(k) {
      if (k === 'data-testid' && byTestId[this.attributes[k]] === this) delete byTestId[this.attributes[k]];
      delete this.attributes[k];
    }
    addEventListener(ev, fn) { (this.listeners[ev] ??= []).push(fn); }
    removeEventListener(ev, fn) {
      this.listeners[ev] = (this.listeners[ev] ?? []).filter(f => f !== fn);
    }
    focus() {}
    setSelectionRange(s, e) { this.selectionStart = s; this.selectionEnd = e; }
  }
  const doc = {
    nodeType: 9,
    documentElement: null,
    body: null,
    activeElement: null,
    createElement: tag => new MiniNode(tag),
    createElementNS: (_ns, tag) => new MiniNode(tag),
    createTextNode: txt => { const n = new MiniNode('#text'); n._text = String(txt); return n; },
    addEventListener() {},
    removeEventListener() {},
  };
  doc.documentElement = new MiniNode('html');
  doc.body = new MiniNode('body');
  doc.documentElement.appendChild(doc.body);

  const prevGlobals = {
    window: globalThis.window,
    document: globalThis.document,
    HTMLIFrameElement: globalThis.HTMLIFrameElement,
    IS_REACT_ACT_ENVIRONMENT: globalThis.IS_REACT_ACT_ENVIRONMENT,
  };
  class FakeIFrame {}
  const win = {
    document: doc,
    HTMLIFrameElement: FakeIFrame,
    localStorage: { getItem: () => null, setItem() {}, removeItem() {} },
    addEventListener() {},
    removeEventListener() {},
    requestAnimationFrame: cb => cb(),
    setTimeout,
    clearTimeout,
    navigator: { language: 'zh-TW' },
  };
  doc.defaultView = win;
  globalThis.window = win;
  globalThis.document = doc;
  globalThis.HTMLIFrameElement = FakeIFrame;
  globalThis.IS_REACT_ACT_ENVIRONMENT = true;

  const hooks = registerHooks({
    resolve(specifier, context, next) {
      if (specifier.startsWith('.')) {
        for (const suffix of ['.ts', '.tsx']) {
          const file = new URL(specifier + suffix, context.parentURL);
          if (existsSync(file)) return next(file.href, context);
        }
      }
      return next(specifier, context);
    },
    load(url, context, next) {
      if (!url.endsWith('.tsx')) return next(url, context);
      const { outputText } = ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
        compilerOptions: { jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2020 },
      });
      return { format: 'module', source: outputText, shortCircuit: true };
    },
  });

  const pending = [];
  const defer = (kind, args) => {
    let resolve, reject;
    const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
    const entry = { kind, args, resolve, reject };
    pending.push(entry);
    return promise;
  };
  const origDbs = bdpApi.dorisDatabases;
  const origTbls = bdpApi.dorisTables;
  const origSql = bdpApi.dorisExecuteSql;
  bdpApi.dorisDatabases = (...a) => defer('dbs', a);
  bdpApi.dorisTables = (...a) => defer('tables', a);
  bdpApi.dorisExecuteSql = (...a) => defer('sql', a);

  const container = doc.createElement('div');
  doc.body.appendChild(container);
  let root;

  t.after(async () => {
    if (root) await act(async () => root.unmount());
    bdpApi.dorisDatabases = origDbs;
    bdpApi.dorisTables = origTbls;
    bdpApi.dorisExecuteSql = origSql;
    hooks.deregister();
    globalThis.window = prevGlobals.window;
    globalThis.document = prevGlobals.document;
    globalThis.HTMLIFrameElement = prevGlobals.HTMLIFrameElement;
    globalThis.IS_REACT_ACT_ENVIRONMENT = prevGlobals.IS_REACT_ACT_ENVIRONMENT;
  });

  const { StrictMode } = await import('react');
  const { I18nProvider } = await import('../src/i18n/I18nContext.tsx');
  const { DorisSqlExplorer } = await import('../src/pages/explorer/DorisSqlExplorer.tsx');

  const findProps = node => {
    const key = Object.keys(node).find(k => k.startsWith('__reactProps$'));
    return key ? node[key] : {};
  };
  const collectByTestId = (node, out = {}) => {
    if (node.attributes?.['data-testid']) out[node.attributes['data-testid']] = node;
    for (const ch of node.children ?? []) collectByTestId(ch, out);
    return out;
  };

  root = createRoot(container);
  const renderCluster = async clusterId => {
    await act(async () => {
      root.render(
        createElement(
          StrictMode,
          null,
          createElement(I18nProvider, null, createElement(DorisSqlExplorer, { clusterId, onNotify() {} })),
        ),
      );
    });
  };

  // 1. Mount cluster A (under React StrictMode!), load databases ['aaa'], start SQL on A, switch to cluster B before A finishes (P1-02 & P2-06)
  await renderCluster('A');
  const dbsA = pending.filter(p => p.kind === 'dbs' && p.args[0] === 'A').at(-1);
  assert.equal(dbsA.args[2]?.signal?.aborted, false);
  await act(async () => dbsA.resolve([{ name: 'aaa', system: false }]));
  const tblA = pending.filter(p => p.kind === 'tables' && p.args[0] === 'A' && p.args[1] === 'aaa').at(-1);
  assert.ok(tblA, 'StrictMode initial database discovery must issue initial table load');
  await act(async () => tblA.resolve([{ name: 'a_tbl', database: 'aaa', tableType: 'BASE TABLE' }]));

  let els = collectByTestId(container);
  await act(async () => findProps(els['doris-sql-run-btn']).onClick());
  const sqlA = pending.filter(p => p.kind === 'sql' && p.args[0] === 'A').at(-1);
  assert.ok(sqlA);

  // Switch to cluster B while sqlA is still in-flight
  await renderCluster('B');
  // B must NOT prematurely query tables for A's 'aaa' database!
  assert.equal(pending.some(p => p.kind === 'tables' && p.args[0] === 'B' && p.args[1] === 'aaa'), false);
  // Complete A's late SQL -> Run button on B must remain enabled!
  await act(async () => sqlA.resolve({ statementType: 'SELECT', database: 'aaa', columns: ['v'], rows: [{ v: 'staleA' }], rowCount: 1, truncated: false, elapsedMs: 5 }));
  els = collectByTestId(container);
  assert.equal(Boolean(findProps(els['doris-sql-run-btn']).disabled), false);
  assert.equal(els['doris-sql-result'], undefined);

  // 2. Load B's databases ['aaa', 'bbb'], populate 'aaa' tables first, then switch DB aaa -> bbb (Round 2 P2-01)
  const dbsB = pending.filter(p => p.kind === 'dbs' && p.args[0] === 'B').at(-1);
  await act(async () => dbsB.resolve([{ name: 'aaa', system: false }, { name: 'bbb', system: false }]));
  const tblB_aaa_initial = pending.filter(p => p.kind === 'tables' && p.args[0] === 'B' && p.args[1] === 'aaa').at(-1);
  assert.ok(tblB_aaa_initial);
  await act(async () => tblB_aaa_initial.resolve([{ name: 'aaa_visible_tbl', database: 'aaa', tableType: 'BASE TABLE' }]));
  els = collectByTestId(container);
  assert.match(els['doris-table-list'].textContent, /aaa_visible_tbl/);

  // Switch to 'bbb' -> 'aaa_visible_tbl' MUST be cleared immediately while 'bbb' is still loading!
  await act(async () => findProps(els['doris-database-select']).onChange({ target: { value: 'bbb' } }));
  els = collectByTestId(container);
  assert.equal(els['doris-table-list']?.textContent ?? '', '');

  // Also verify out-of-order table responses (switch back to 'aaa', then quickly to 'bbb', and resolve 'aaa' after 'bbb')
  await act(async () => findProps(els['doris-database-select']).onChange({ target: { value: 'aaa' } }));
  const tblB_aaa_late = pending.filter(p => p.kind === 'tables' && p.args[0] === 'B' && p.args[1] === 'aaa').at(-1);
  await act(async () => findProps(els['doris-database-select']).onChange({ target: { value: 'bbb' } }));
  const tblB_bbb = pending.filter(p => p.kind === 'tables' && p.args[0] === 'B' && p.args[1] === 'bbb').at(-1);
  await act(async () => tblB_bbb.resolve([{ name: 'bbb_only_tbl', database: 'bbb', tableType: 'BASE TABLE' }]));
  await act(async () => tblB_aaa_late.resolve([{ name: 'stale_aaa_tbl', database: 'aaa', tableType: 'BASE TABLE' }]));
  els = collectByTestId(container);
  assert.match(els['doris-table-list'].textContent, /bbb_only_tbl/);
  assert.doesNotMatch(els['doris-table-list'].textContent, /stale_aaa_tbl/);

  // 3. Toggling includeSystem keeps bbb's table list mounted (P2-02)
  await act(async () => findProps(els['doris-include-system-checkbox']).onChange({ target: { checked: true } }));
  const dbsBSys = pending.filter(p => p.kind === 'dbs' && p.args[0] === 'B').at(-1);
  await act(async () => dbsBSys.resolve([
    { name: 'aaa', system: false },
    { name: 'bbb', system: false },
    { name: 'information_schema', system: true },
  ]));
  // 3b. Failed database rediscovery clears stale selectedDb/schema/tables and reloads tables on successful retry (Round 3 P2-01)
  els = collectByTestId(container);
  assert.ok(els['doris-table-list']);
  assert.match(els['doris-table-list'].textContent, /bbb_only_tbl/);

  await act(async () => findProps(els['doris-include-system-checkbox']).onChange({ target: { checked: false } }));
  const dbsBFail = pending.filter(p => p.kind === 'dbs' && p.args[0] === 'B').at(-1);
  await act(async () => dbsBFail.reject(new Error('FE timeout')));
  els = collectByTestId(container);
  assert.equal(findProps(els['doris-database-select']).value, '');
  assert.equal(Boolean(els['doris-table-list']), false);

  // Retry rediscovery -> restores 'bbb' and triggers fresh table load for 'bbb'
  await act(async () => findProps(els['doris-include-system-checkbox']).onChange({ target: { checked: true } }));
  const dbsBRecover = pending.filter(p => p.kind === 'dbs' && p.args[0] === 'B').at(-1);
  const tableCountBeforeRecover = pending.filter(p => p.kind === 'tables' && p.args[0] === 'B' && p.args[1] === 'bbb').length;
  await act(async () => dbsBRecover.resolve([{ name: 'aaa', system: false }, { name: 'bbb', system: false }]));
  const tblBRecover = pending.filter(p => p.kind === 'tables' && p.args[0] === 'B' && p.args[1] === 'bbb');
  assert.equal(tblBRecover.length, tableCountBeforeRecover + 1);
  await act(async () => tblBRecover.at(-1).resolve([{ name: 'bbb_recovered_tbl', database: 'bbb', tableType: 'BASE TABLE' }]));
  els = collectByTestId(container);
  assert.match(els['doris-table-list'].textContent, /bbb_recovered_tbl/);

  // 4. Overlapping SQL queries completing out-of-order: latest query wins (P1-01) & multi-SQL cursor execution
  const multiSql = 'SELECT 1 AS v;\nSELECT 2 AS v;';
  els = collectByTestId(container);
  await act(async () => {
    findProps(els['doris-sql-editor']).onChange({ target: { value: multiSql, selectionStart: 3 } });
  });
  els = collectByTestId(container);
  // Trigger statement #1 via Ctrl+Enter at cursor 3
  await act(async () => {
    findProps(els['doris-sql-editor']).onKeyDown({
      ctrlKey: true, key: 'Enter', preventDefault() {}, currentTarget: { selectionStart: 3, selectionEnd: 3 },
    });
  });
  const q1 = pending.filter(p => p.kind === 'sql' && p.args[0] === 'B').at(-1);
  assert.equal(q1.args[1], 'SELECT 1 AS v');

  // Immediately trigger statement #2 via Ctrl+Enter at cursor near end before q1 resolves
  await act(async () => {
    findProps(els['doris-sql-editor']).onKeyDown({
      ctrlKey: true, key: 'Enter', preventDefault() {}, currentTarget: { selectionStart: multiSql.length - 2, selectionEnd: multiSql.length - 2 },
    });
  });
  const q2 = pending.filter(p => p.kind === 'sql' && p.args[0] === 'B').at(-1);
  assert.equal(q2.args[1], 'SELECT 2 AS v');

  // Resolve q2 FIRST -> banner and grid update atomically; when a 3rd query starts, banner still matches q2 until q3 resolves (Round 2 P1)
  await act(async () => q2.resolve({ statementType: 'SELECT', database: 'bbb', columns: ['v'], rows: [{ v: 'row_from_q2' }], rowCount: 1, truncated: false, elapsedMs: 3 }));
  await act(async () => q1.resolve({ statementType: 'SELECT', database: 'bbb', columns: ['v'], rows: [{ v: 'stale_from_q1' }], rowCount: 1, truncated: false, elapsedMs: 9 }));
  els = collectByTestId(container);
  assert.match(els['doris-sql-grid'].textContent, /row_from_q2/);
  assert.doesNotMatch(els['doris-sql-grid'].textContent, /stale_from_q1/);
  assert.match(els['doris-executed-sql-banner'].textContent, /SELECT 2 AS v/);

  // Start q3 (statement #1) and verify banner still displays `SELECT 2 AS v` alongside `row_from_q2` while q3 is pending!
  await act(async () => {
    findProps(els['doris-sql-editor']).onKeyDown({
      ctrlKey: true, key: 'Enter', preventDefault() {}, currentTarget: { selectionStart: 2, selectionEnd: 2 },
    });
  });
  els = collectByTestId(container);
  assert.match(els['doris-sql-grid'].textContent, /row_from_q2/);
  assert.match(els['doris-executed-sql-banner'].textContent, /SELECT 2 AS v/);
});
