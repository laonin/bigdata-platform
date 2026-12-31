import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { existsSync, readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import ts from 'typescript';
import { newJobCode, jobIdentityErrors, launchRequest, flinkForm, matchSourceJobs, missingApplicationFields } from '../src/utils/jobContracts.ts';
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
    flinkClusterId:3, parallelism:2, flinkRestUrl:'ignored', jobConfig:{autoUploadJar:true}},
    [{id:1,version:3},{id:2,version:7}]);
  assert.deepEqual(request, {createOnly:true,jobCode:'a', jobName:'Job', datasourceIds:[1], sinkIds:[2],
    expectedSourceVersions:{'1':3},expectedSinkVersions:{'2':7},
    flinkClusterId:3, parallelism:2, jobConfig:{pollIntervalMs:5000}});
});

test('create binds only the reviewed endpoint versions and refuses partial or ambiguous sets',()=>{
  const input={jobCode:'job',jobName:'QA',datasourceIds:[2,1],sinkIds:[3]};
  const a={id:1,version:5},b={id:2,version:6},c={id:3,version:4};
  const rows=[a,b,c,{id:4,version:2}];
  const request=launchRequest(input,rows);
  assert.deepEqual(request.expectedSourceVersions,{'1':5,'2':6});
  assert.deepEqual(request.expectedSinkVersions,{'3':4});
  for(const version of [undefined,null,0,-1,'1',1.5,2147483648]){
    assert.equal(launchRequest(input,[{...a,version},b,c]),undefined);
    assert.equal(launchRequest(input,[a,b,{...c,version}]),undefined);
  }
  for(const assets of [[a,b],[a,c],[...rows,{...b,version:8}],[...rows,c]])assert.equal(launchRequest(input,assets),undefined);
  for(const patch of [{datasourceIds:[]},{sinkIds:[]},{datasourceIds:[1,1]},{sinkIds:[3,3]},{sinkIds:[2]},
      {datasourceIds:[Number.MAX_SAFE_INTEGER+1]},{sinkIds:[0]}]){
    assert.equal(launchRequest({...input,...patch},rows),undefined);
  }
  input.datasourceIds.reverse();a.version=7;c.version=10;
  assert.deepEqual(request.datasourceIds,[2,1]);
  assert.deepEqual(request.expectedSourceVersions,{'1':5,'2':6});
  assert.deepEqual(request.expectedSinkVersions,{'3':4});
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
  const a = { id: 3, environmentId: 2, datasourceIds: [4, 7], status:'RUNNING' };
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
  const feature = { id: 42, version: 3, jobId: 7, cutoffTs: 1234, backfillStatus: 'FAILED' };
  const fetchMock = t.mock.method(globalThis, 'fetch', async () => Response.json({ success: true, data: feature }));
  const result = await bdpApi.rebackfillFeature(42, rebackfillRequest(feature, 7));
  assert.equal(classifyConfirmationResult(result).kind, 'backfill_failed');
  const [url, init] = fetchMock.mock.calls[0].arguments;
  assert.equal(url, '/api/v1/features/42/rebackfill');
  assert.equal(init.method, 'POST');
  assert.equal(init.headers.get('Content-Type'), 'application/json');
  assert.equal(init.headers.get('X-BDP-Environment'), 'ui-test');
  assert.deepEqual(JSON.parse(init.body), { expectedVersion: 3, cutoffTs: 1234 });
  await bdpApi.rebackfillFeature(42, rebackfillRequest({ ...feature, jobId: null }, 9, 5678));
  assert.deepEqual(JSON.parse(fetchMock.mock.calls[1].arguments[1].body), { expectedVersion: 3, cutoffTs: 5678, jobId: 9 });
  assert.ok(rebackfillRequest({ ...feature, cutoffTs: null }, 7).cutoffTs > 0);
  await bdpApi.rebackfillFeature(42, {expectedVersion: 4});
  assert.deepEqual(JSON.parse(fetchMock.mock.calls[2].arguments[1].body), {expectedVersion: 4});
});

test('reviewed writes fail locally on missing or invalid versions, including preview', async t => {
  const fetchMock = t.mock.method(globalThis, 'fetch', async () => {throw Error('unexpected write')});
  await assert.rejects(bdpApi.rebackfillFeature(42), {code:'FEATURE_VERSION_REQUIRED'});
  for (const version of [undefined, null, '1', 0, -1, 1.1, 2147483648]) {
    await assert.rejects(bdpApi.rebackfillFeature(42, {expectedVersion:version}), {code:'FEATURE_VERSION_REQUIRED'});
    await assert.rejects(bdpApi.reviseDraft('draft', {expectedRevision:version}), {code:'DRAFT_REVISION_REQUIRED'});
    for (const dryRunBackfill of [true,false])
      await assert.rejects(bdpApi.confirmDraft('draft', {expectedRevision:version,dryRunBackfill}), {code:'DRAFT_REVISION_REQUIRED'});
  }
  assert.equal(fetchMock.mock.calls.length, 0);
});

test('a rejected retry propagates the server error instead of reporting completion', async t => {
  t.mock.method(globalThis, 'fetch', async () => Response.json({
    success: false, code: 'JOB_ACTIVE_ATTEMPT_EXISTS', message: 'Stop the job before rebuilding its baseline',
  }, { status: 409 }));
  await assert.rejects(bdpApi.rebackfillFeature(42, { expectedVersion: 3, cutoffTs: 1234 }), {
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
  const { PermissionContext } = await import('../src/security/PermissionGate.tsx');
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
          createElement(I18nProvider, null, createElement(PermissionContext.Provider, {
            value: new Set(['explorer:doris:sql', 'button:explorer:doris:sql']),
          }, createElement(DorisSqlExplorer, { clusterId, onNotify() {} }))),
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
  await act(async () => findProps(els['doris-database-select']).onChange({ target: { value: 'aaa' } }));
  els = collectByTestId(container);
  assert.equal(Boolean(els['doris-sql-grid']),false);
  assert.equal(Boolean(els['doris-executed-sql-banner']),false);
});

test('AiModelConfigModal supports 3-model Ollama discovery, OpenAI host-change secret guard, and runtime hot-switch', async (t) => {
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
    }
    get firstChild() { return this.children[0] ?? null; }
    get options() { return this.children.filter(c => c.tagName === 'OPTION'); }
    set textContent(v) { this._text = String(v ?? ''); this.children.length = 0; }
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
    setAttribute(k, v) { this.attributes[k] = String(v); }
    removeAttribute(k) { delete this.attributes[k]; }
    addEventListener(ev, fn) { (this.listeners[ev] ??= []).push(fn); }
    removeEventListener(ev, fn) { this.listeners[ev] = (this.listeners[ev] ?? []).filter(f => f !== fn); }
    querySelector() { return null; }
    querySelectorAll(selector) {
      const children=this.children.flatMap(child=>[child,...child.querySelectorAll(selector)]);
      if (selector==='[role="dialog"][aria-modal="true"]') {
        return children.filter(child=>child.attributes.role==='dialog' && child.attributes['aria-modal']==='true');
      }
      return children.filter(child=>['BUTTON','TEXTAREA','INPUT','SELECT'].includes(child.tagName) && !child.disabled);
    }
    getClientRects() { return this.hidden || this.style.display==='none' ? [] : [{ width: 10, height: 10 }]; }
    contains(node) {
      for (let current=node; current; current=current.parentNode) if (current===this) return true;
      return false;
    }
    focus() {}
  }

  const doc = {
    nodeType: 9,
    documentElement: null,
    body: null,
    activeElement: null,
    createElement: tag => new MiniNode(tag),
    createElementNS: (_ns, tag) => new MiniNode(tag),
    createTextNode: txt => { const n = new MiniNode('#text'); n._text = String(txt); return n; },
    contains: node => doc.documentElement.contains(node),
    querySelectorAll: selector => doc.documentElement.querySelectorAll(selector),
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
    requestAnimationFrame: cb => { cb(); return 1; },
    cancelAnimationFrame() {},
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

  const origGetCfg = bdpApi.getAiConfig;
  const origListModels = bdpApi.listAiModels;
  const origUpdateCfg = bdpApi.updateAiConfig;

  let currentConfig = {
    environmentId: 1,
    environmentCode: 'default',
    configSource: 'SERVER_DEFAULT',
    optVersion: 0,
    provider: 'ollama',
    availableProviders: ['disabled', 'ollama', 'openai-compatible'],
    ollama: {
      baseUrl: 'http://127.0.0.1:11434',
      model: 'qwen3.5:9b',
      timeoutSeconds: 60,
      numCtx: 8192,
      temperature: 0,
      think: false,
      allowedHosts: ['127.0.0.1', 'localhost'],
    },
    openai: {
      baseUrl: 'https://api.openai.com/v1',
      model: 'gpt-4.1-mini',
      hasApiKey: true,
      apiKeyMasked: '******',
      timeoutSeconds: 60,
      temperature: 0,
      maxTokens: 2048,
      structuredOutputMode: 'json_schema',
      allowInsecureHttp: false,
      allowedHosts: ['127.0.0.1', 'localhost', 'api.openai.com', 'api.deepseek.com'],
    },
  };

  const discoveredThreeModels = [
    { name: 'qwen3.5:9b', providerId: 'ollama', parameterSize: '9B', quantizationLevel: 'Q4_K_M', sizeBytes: 6500000000, active: true },
    { name: 'qwen3.5:4b', providerId: 'ollama', parameterSize: '4B', quantizationLevel: 'Q4_K_M', sizeBytes: 2700000000, active: false },
    { name: 'gemma4:12b', providerId: 'ollama', parameterSize: '12B', quantizationLevel: 'Q4_K_M', sizeBytes: 7800000000, active: false },
  ];

  let lastUpdatePayload = null;
  bdpApi.getAiConfig = async () => structuredClone(currentConfig);
  bdpApi.listAiModels = async () => structuredClone(discoveredThreeModels);
  bdpApi.updateAiConfig = async (body) => {
    lastUpdatePayload = body;
    currentConfig = {
      ...currentConfig,
      configSource: 'RUNTIME_OVERRIDE',
      optVersion: currentConfig.optVersion + 1,
      provider: body.provider,
      ollama: { ...currentConfig.ollama, ...(body.ollama || {}) },
    };
    return structuredClone(currentConfig);
  };

  const container = doc.createElement('div');
  doc.body.appendChild(container);
  let root;

  t.after(async () => {
    if (root) await act(async () => root.unmount());
    bdpApi.getAiConfig = origGetCfg;
    bdpApi.listAiModels = origListModels;
    bdpApi.updateAiConfig = origUpdateCfg;
    hooks.deregister();
    globalThis.window = prevGlobals.window;
    globalThis.document = prevGlobals.document;
    globalThis.HTMLIFrameElement = prevGlobals.HTMLIFrameElement;
    globalThis.IS_REACT_ACT_ENVIRONMENT = prevGlobals.IS_REACT_ACT_ENVIRONMENT;
  });

  const { createElement, act } = await import('react');
  const { createRoot } = await import('react-dom/client');
  const { I18nProvider } = await import('../src/i18n/I18nContext.tsx');
  const { AiModelConfigModal } = await import('../src/components/AiModelConfigModal.tsx');

  const findProps = node => {
    const key = Object.keys(node).find(k => k.startsWith('__reactProps$'));
    return key ? node[key] : {};
  };
  const collectByTestId = (node, out = {}) => {
    if (node.attributes?.['data-testid']) out[node.attributes['data-testid']] = node;
    for (const ch of node.children ?? []) collectByTestId(ch, out);
    return out;
  };

  let savedCount = 0;
  let closedCount = 0;
  root = createRoot(container);

  await act(async () => {
    root.render(
      createElement(
        I18nProvider,
        null,
        createElement(AiModelConfigModal, {
          open: true,
          onClose: () => { closedCount++; },
          onSaved: () => { savedCount++; },
          onNotify: () => {},
        }),
      ),
    );
  });

  // Portal renders into doc.body
  let els = collectByTestId(doc.body);
  assert.equal(Boolean(els['ai-model-config-modal']), true);
  assert.equal(Boolean(els['ai-model-chip-qwen3.5:9b']), true);
  assert.equal(Boolean(els['ai-model-chip-qwen3.5:4b']), true);
  assert.equal(Boolean(els['ai-model-chip-gemma4:12b']), true);

  // Switch provider to openai-compatible and change host while keeping stored ****** key -> save/test disabled!
  await act(async () => findProps(els['ai-provider-card-openai-compatible']).onClick());
  els = collectByTestId(doc.body);
  await act(async () => findProps(els['ai-openai-baseurl-input']).onChange({ target: { value: 'https://api.deepseek.com/v1' } }));
  els = collectByTestId(doc.body);
  assert.equal(Boolean(findProps(els['ai-config-save-btn']).disabled), true);

  // Switch back to ollama -> inactive OpenAI edit is reconciled, Save is genuinely ENABLED, select via dropdown AND chip, and save!
  await act(async () => findProps(els['ai-provider-card-ollama']).onClick());
  els = collectByTestId(doc.body);
  assert.equal(Boolean(findProps(els['ai-config-save-btn']).disabled), false, 'Inactive OpenAI host edit must not disable Ollama save');
  assert.equal(Boolean(els['ai-ollama-model-select']), true, 'Modal must render usable model dropdown selector');
  await act(async () => findProps(els['ai-ollama-model-select']).onChange({ target: { value: 'qwen3.5:4b' } }));
  els = collectByTestId(doc.body);
  assert.equal(findProps(els['ai-ollama-model-input']).value, 'qwen3.5:4b');
  await act(async () => findProps(els['ai-model-chip-gemma4:12b']).onClick());
  els = collectByTestId(doc.body);
  assert.equal(findProps(els['ai-ollama-model-input']).value, 'gemma4:12b');
  assert.equal(Boolean(findProps(els['ai-config-save-btn']).disabled), false);

  await act(async () => findProps(els['ai-config-save-btn']).onClick());
  assert.equal(lastUpdatePayload.provider, 'ollama');
  assert.equal(lastUpdatePayload.ollama.model, 'gemma4:12b');
  assert.equal(lastUpdatePayload.openai, undefined, 'Inactive OpenAI profile must not be submitted during Ollama save');
  assert.equal(lastUpdatePayload.environmentId, 1);
  assert.equal(lastUpdatePayload.environmentCode, 'default');
  assert.equal(lastUpdatePayload.optVersion, 0);
  assert.equal(savedCount, 1);
  assert.equal(closedCount, 1);
});

test('AiModelConfigModal & FeatureStudioPage guard failed config GET, close/reopen races, quick-switch provider drift, and out-of-order status responses', async (t) => {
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
    }
    get firstChild() { return this.children[0] ?? null; }
    get options() { return this.children.filter(c => c.tagName === 'OPTION'); }
    set textContent(v) { this._text = String(v ?? ''); this.children.length = 0; }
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
    setAttribute(k, v) { this.attributes[k] = String(v); }
    removeAttribute(k) { delete this.attributes[k]; }
    addEventListener(ev, fn) { (this.listeners[ev] ??= []).push(fn); }
    removeEventListener(ev, fn) { this.listeners[ev] = (this.listeners[ev] ?? []).filter(f => f !== fn); }
    querySelector() { return null; }
    querySelectorAll(selector) {
      const children=this.children.flatMap(child=>[child,...child.querySelectorAll(selector)]);
      if (selector==='[role="dialog"][aria-modal="true"]') {
        return children.filter(child=>child.attributes.role==='dialog' && child.attributes['aria-modal']==='true');
      }
      return children.filter(child=>['BUTTON','TEXTAREA','INPUT','SELECT'].includes(child.tagName) && !child.disabled);
    }
    getClientRects() { return this.hidden || this.style.display==='none' ? [] : [{ width: 10, height: 10 }]; }
    contains(node) {
      for (let current=node; current; current=current.parentNode) if (current===this) return true;
      return false;
    }
    focus() {}
    scrollIntoView() {}
  }

  const doc = {
    nodeType: 9,
    documentElement: null,
    body: null,
    activeElement: null,
    createElement: tag => new MiniNode(tag),
    createElementNS: (_ns, tag) => new MiniNode(tag),
    createTextNode: txt => { const n = new MiniNode('#text'); n._text = String(txt); return n; },
    contains: node => doc.documentElement.contains(node),
    querySelectorAll: selector => doc.documentElement.querySelectorAll(selector),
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
    requestAnimationFrame: cb => { cb(); return 1; },
    cancelAnimationFrame() {},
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

  const makeDeferred = () => {
    let resolve, reject;
    const promise = new Promise((res, rej) => { resolve = res; reject = rej; });
    return { promise, resolve, reject };
  };

  const origApis = {
    getAiConfig: bdpApi.getAiConfig,
    listAiModels: bdpApi.listAiModels,
    testAiConfig: bdpApi.testAiConfig,
    updateAiConfig: bdpApi.updateAiConfig,
    resetAiConfig: bdpApi.resetAiConfig,
    getAiStatus: bdpApi.getAiStatus,
    listAiSessions: bdpApi.listAiSessions,
  };

  const baseCfg = {
    environmentId: 1,
    environmentCode: 'default',
    configSource: 'RUNTIME_OVERRIDE',
    optVersion: 3,
    provider: 'ollama',
    availableProviders: ['disabled', 'ollama', 'openai-compatible'],
    ollama: {
      baseUrl: 'http://127.0.0.1:11434',
      model: 'qwen3.5:9b',
      timeoutSeconds: 60,
      numCtx: 8192,
      temperature: 0,
      think: false,
      allowedHosts: ['127.0.0.1', 'localhost'],
    },
    openai: {
      baseUrl: 'https://api.openai.com/v1',
      model: 'gpt-4.1-mini',
      hasApiKey: false,
      apiKeyMasked: '',
      timeoutSeconds: 60,
      temperature: 0,
      maxTokens: 2048,
      structuredOutputMode: 'json_schema',
      allowInsecureHttp: false,
      allowedHosts: ['127.0.0.1', 'api.openai.com'],
    },
  };

  const modelsCatalog = [
    { name: 'qwen3.5:9b', providerId: 'ollama', parameterSize: '9B', quantizationLevel: 'Q4_K_M', active: true },
    { name: 'gemma4:12b', providerId: 'ollama', parameterSize: '12B', quantizationLevel: 'Q4_K_M', active: false },
  ];

  const modalContainer = doc.createElement('div');
  const studioContainer = doc.createElement('div');
  doc.body.appendChild(modalContainer);
  doc.body.appendChild(studioContainer);
  let modalRoot;
  let studioRoot;

  t.after(async () => {
    if (modalRoot) await act(async () => modalRoot.unmount());
    if (studioRoot) await act(async () => studioRoot.unmount());
    Object.assign(bdpApi, origApis);
    hooks.deregister();
    globalThis.window = prevGlobals.window;
    globalThis.document = prevGlobals.document;
    globalThis.HTMLIFrameElement = prevGlobals.HTMLIFrameElement;
    globalThis.IS_REACT_ACT_ENVIRONMENT = prevGlobals.IS_REACT_ACT_ENVIRONMENT;
  });

  const { createElement, StrictMode, act } = await import('react');
  const { createRoot } = await import('react-dom/client');
  const { I18nProvider } = await import('../src/i18n/I18nContext.tsx');
  const { AiModelConfigModal } = await import('../src/components/AiModelConfigModal.tsx');
  const { PermissionContext } = await import('../src/security/PermissionGate.tsx');
  const { FeatureStudioPage } = await import('../src/pages/FeatureStudioPage.tsx');

  const findProps = node => {
    const key = Object.keys(node).find(k => k.startsWith('__reactProps$'));
    return key ? node[key] : {};
  };
  const collectByTestId = (node, out = {}) => {
    if (node.attributes?.['data-testid']) out[node.attributes['data-testid']] = node;
    for (const ch of node.children ?? []) collectByTestId(ch, out);
    return out;
  };

  modalRoot = createRoot(modalContainer);
  let closeCalls = 0;
  let onSavedImpl = async () => {};
  const renderModal = async (open) => {
    await act(async () => {
      modalRoot.render(
        createElement(
          StrictMode,
          null,
          createElement(
            I18nProvider,
            null,
            createElement(AiModelConfigModal, {
              open,
              onClose: () => { closeCalls++; },
              onSaved: () => onSavedImpl(),
              onNotify: () => {},
            }),
          ),
        ),
      );
    });
  };

  // Scenario 1 (P1-03): Failed getAiConfig leaves Save, Test, and Reset disabled so unversioned overwrite is impossible
  let updateCalls = 0;
  bdpApi.getAiConfig = async () => { throw new Error('Backend 503'); };
  bdpApi.listAiModels = async () => structuredClone(modelsCatalog);
  bdpApi.updateAiConfig = async () => { updateCalls++; return structuredClone(baseCfg); };
  await renderModal(true);
  let els = collectByTestId(doc.body);
  assert.equal(Boolean(findProps(els['ai-config-save-btn']).disabled), true);
  assert.equal(Boolean(findProps(els['ai-config-test-btn']).disabled), true);
  assert.equal(Boolean(findProps(els['ai-config-reset-btn']).disabled), true);
  await act(async () => findProps(els['ai-config-save-btn']).onClick());
  assert.equal(updateCalls, 0);
  await renderModal(false);

  // Scenario 2 (P2-06): Test pending -> close -> reopen -> old test settles -> reopened Save & Test stay enabled
  bdpApi.getAiConfig = async () => structuredClone(baseCfg);
  const deferredTest = makeDeferred();
  bdpApi.testAiConfig = () => deferredTest.promise;
  await renderModal(true);
  els = collectByTestId(doc.body);
  assert.equal(Boolean(findProps(els['ai-config-test-btn']).disabled), false);
  await act(async () => { findProps(els['ai-config-test-btn']).onClick(); });
  els = collectByTestId(doc.body);
  assert.equal(Boolean(findProps(els['ai-config-save-btn']).disabled), true);

  await renderModal(false);
  await renderModal(true);
  await act(async () => deferredTest.resolve({
    enabled: true, reachable: true, modelAvailable: true, localOnly: true,
    providerId: 'ollama', availableProviders: ['ollama'], modelName: 'qwen3.5:9b',
    installedModels: modelsCatalog, skillId: 's', skillVersion: '1', skillChecksum: 'c', maxTurnsPerSession: 12, message: 'ok',
  }));
  els = collectByTestId(doc.body);
  assert.equal(Boolean(findProps(els['ai-config-save-btn']).disabled), false);
  assert.equal(Boolean(findProps(els['ai-config-test-btn']).disabled), false);

  // Scenario 3 (P2-06): Save succeeds -> onSaved refresh pending -> close -> reopen -> old onSaved resolves -> reopened modal NOT closed
  const deferredOnSaved = makeDeferred();
  onSavedImpl = () => deferredOnSaved.promise;
  bdpApi.updateAiConfig = async () => ({ ...structuredClone(baseCfg), optVersion: 4 });
  closeCalls = 0;
  await act(async () => { findProps(els['ai-config-save-btn']).onClick(); });
  // While onSaved is still pending, user closes and reopens the modal
  await renderModal(false);
  await renderModal(true);
  assert.equal(closeCalls, 0);
  await act(async () => deferredOnSaved.resolve());
  assert.equal(closeCalls, 0, 'Stale save completion must not close the newly reopened modal');
  await renderModal(false);

  // Scenario 3b (R2-P2-06): Reset commits -> modal closed while optional listAiModels is still pending -> parent onSaved STILL executes!
  let resetParentRefreshCount = 0;
  let capturedResetArgs = null;
  onSavedImpl = async () => { resetParentRefreshCount++; };
  const deferredResetCatalog = makeDeferred();
  bdpApi.resetAiConfig = async (...args) => {
    capturedResetArgs = args;
    return { ...structuredClone(baseCfg), configSource: 'SERVER_DEFAULT', optVersion: 5 };
  };
  bdpApi.listAiModels = (() => {
    let callIdx = 0;
    return async () => {
      callIdx++;
      // 1st call is modal open discovery; 2nd call is post-reset catalog discovery
      if (callIdx === 1) return structuredClone(modelsCatalog);
      return deferredResetCatalog.promise;
    };
  })();
  await renderModal(true);
  els = collectByTestId(doc.body);
  assert.equal(Boolean(findProps(els['ai-config-reset-btn']).disabled), false);
  let resetClickPromise;
  await act(async () => {
    resetClickPromise = findProps(els['ai-config-reset-btn']).onClick();
    await Promise.resolve();
    await Promise.resolve();
  });
  // Close modal BEFORE deferredResetCatalog settles
  await renderModal(false);
  assert.equal(resetParentRefreshCount, 1, 'Parent status must refresh immediately upon confirmed reset commit');
  assert.equal(capturedResetArgs[0], 3);
  assert.equal(capturedResetArgs[1], 1);
  assert.equal(capturedResetArgs[2], 'default');
  await act(async () => {
    deferredResetCatalog.resolve(structuredClone(modelsCatalog));
    await resetClickPromise;
  });

  // Scenario 3c (R3-P2-06 & R3-P2-07): 65-model OpenAI catalog renders all 65 options without truncation,
  // and testing OpenAI preserves Ollama's discovered catalog when switching back to Ollama!
  const largeOpenAiModels = Array.from({ length: 65 }, (_, i) => ({
    name: `openai-model-${i + 1}`,
    providerId: 'openai-compatible',
    active: i === 64,
  }));
  bdpApi.getAiConfig = async () => ({
    ...structuredClone(baseCfg),
    provider: 'openai-compatible',
    openai: { ...structuredClone(baseCfg.openai), model: 'openai-model-65' },
  });
  bdpApi.listAiModels = async () => [...structuredClone(modelsCatalog), ...structuredClone(largeOpenAiModels)];
  bdpApi.testAiConfig = async () => ({
    enabled: true, reachable: true, modelAvailable: true, localOnly: false,
    providerId: 'openai-compatible', availableProviders: ['ollama', 'openai-compatible'],
    modelName: 'openai-model-65', installedModels: structuredClone(largeOpenAiModels),
    skillId: 's', skillVersion: '1', skillChecksum: 'c', maxTurnsPerSession: 12, message: 'ok',
  });
  await renderModal(true);
  els = collectByTestId(doc.body);
  // 65 models + 1 '__custom__' option = 66 options, and selected value is model #65!
  assert.equal(els['ai-openai-model-select'].options.length, 66);
  assert.equal(findProps(els['ai-openai-model-select']).value, 'openai-model-65');
  await act(async () => { await findProps(els['ai-config-test-btn']).onClick(); });
  // Switch back to Ollama -> Ollama's catalog MUST still be intact!
  await act(async () => { findProps(els['ai-provider-card-ollama']).onClick(); });
  els = collectByTestId(doc.body);
  assert.equal(Boolean(els['ai-ollama-model-select']), true, 'Testing OpenAI must not erase Ollama catalog');
  assert.equal(Boolean(els['ai-model-chip-qwen3.5:9b']), true);

  // R6-P2-02: Editing Ollama endpoint URL immediately hides previous endpoint's catalog, and Rescan probes the NEW candidate URL!
  let lastTestedCandidateUrl = null;
  bdpApi.testAiConfig = async (payload) => {
    lastTestedCandidateUrl = payload.ollama?.baseUrl;
    return {
      enabled: true, reachable: true, modelAvailable: false, localOnly: true,
      providerId: 'ollama', availableProviders: ['ollama', 'openai-compatible'],
      modelName: payload.ollama?.model || '',
      installedModels: [{ name: 'new-endpoint-model:7b', providerId: 'ollama', active: false }],
      skillId: 's', skillVersion: '1', skillChecksum: 'c', maxTurnsPerSession: 12, message: 'ok',
    };
  };
  await act(async () => {
    findProps(els['ai-ollama-baseurl-input']).onChange({ target: { value: 'http://127.0.0.1:22434' } });
  });
  els = collectByTestId(doc.body);
  assert.equal(Boolean(els['ai-ollama-model-select']), false, 'Editing endpoint URL must hide previous endpoint catalog until rescanned');
  assert.equal(Boolean(els['ai-model-chip-qwen3.5:9b']), false);

  await act(async () => { await findProps(els['ai-rescan-models-btn']).onClick(); });
  els = collectByTestId(doc.body);
  assert.equal(lastTestedCandidateUrl, 'http://127.0.0.1:22434', 'Rescan Models must probe the newly edited endpoint URL');
  assert.equal(Boolean(els['ai-model-chip-new-endpoint-model:7b']), true);
  assert.equal(Boolean(els['ai-model-chip-qwen3.5:9b']), false);
  await renderModal(false);

  // Scenario 4 & 5 (P2-04, R2-P1-02 & P2-05): FeatureStudioPage quick-switch provider/revision drift & out-of-order status responses
  const statusQueue = [];
  bdpApi.getAiStatus = () => {
    const d = makeDeferred();
    statusQueue.push(d);
    return d.promise;
  };
  bdpApi.listAiSessions = async () => [];
  const notifications = [];
  studioRoot = createRoot(studioContainer);
  await act(async () => {
    studioRoot.render(
      createElement(
        I18nProvider,
        null,
        createElement(PermissionContext.Provider, {
          value: new Set(['tab:features:ai', 'features:ai:view', 'features:ai:dialogue', 'button:features:ai:dialogue',
            'admin:ai:configure', 'button:admin:ai:configure']),
        }, createElement(FeatureStudioPage, {
          datasources: [],
          jobs: [],
          features: [],
          userRole: 'ADMIN',
          initialized: true,
          loadError: null,
          onRefreshFeatures: () => {},
          onNotify: (type, msg) => notifications.push({ type, msg }),
        })),
      ),
    );
  });

  // ADMIN without the paired draft grant may inspect templates only.
  els = collectByTestId(studioContainer);
  await act(async () => findProps(els['feature-start']).onClick());
  els = collectByTestId(studioContainer);
  assert.ok(els['template-library']);
  assert.equal(els['studio-generate-btn'],undefined);
  // Open AI sub-tab -> triggers statusQueue[0]
  await act(async () => findProps(els['features-tab-ai']).onClick());
  assert.equal(statusQueue.length, 1);
  els = collectByTestId(studioContainer);
  assert.ok(els['ai-examples']);
  assert.equal(els['ai-input'],undefined);
  assert.equal(els['ai-new-chat-btn'],undefined);
  const makeStatus = (providerId, modelName, enabled = true, optVersion = 8, environmentId = 1, environmentCode = 'default') => ({
    environmentId,
    environmentCode,
    optVersion,
    enabled,
    reachable: enabled,
    modelAvailable: enabled,
    localOnly: true,
    providerId,
    availableProviders: ['disabled', 'ollama', 'openai-compatible'],
    modelName,
    installedModels: enabled ? modelsCatalog : [],
    skillId: 'bdp',
    skillVersion: '1.0',
    skillChecksum: 'abc',
    maxTurnsPerSession: 12,
    message: 'ok',
  });
  await act(async () => statusQueue[0].resolve(makeStatus('ollama', 'qwen3.5:9b', true, 8)));

  els = collectByTestId(studioContainer);
  assert.ok(els['ai-input']);
  assert.ok(els['ai-new-chat-btn']);
  assert.equal(els['ai-examples'],undefined);

  // P2-04: Displayed catalog is Ollama (v8), but backend config concurrently switched to 'disabled' (v9) -> quick-switch aborts
  let quickSwitchUpdateCount = 0;
  let lastQuickSwitchBody = null;
  bdpApi.getAiConfig = async () => ({ ...structuredClone(baseCfg), provider: 'disabled', optVersion: 9 });
  bdpApi.updateAiConfig = async (body) => { quickSwitchUpdateCount++; lastQuickSwitchBody = body; return structuredClone(baseCfg); };
  els = collectByTestId(studioContainer);
  let quickSwitchPromise;
  await act(async () => {
    quickSwitchPromise = findProps(els['ai-quick-model-select']).onChange({ target: { value: 'ollama::gemma4:12b' } });
    await Promise.resolve();
  });
  assert.equal(quickSwitchUpdateCount, 0, 'Quick switch must not apply Ollama model onto disabled provider');
  await act(async () => {
    statusQueue.at(-1).resolve(makeStatus('ollama', 'qwen3.5:9b', true, 8));
    await quickSwitchPromise;
  });
  assert.equal(notifications.some(n => n.type === 'error'), true);

  // R2-P1-02: Same-provider revision drift (displayed status is Ollama v8, but Admin B updated Ollama to v9) -> quick-switch MUST reject & refresh!
  notifications.length = 0;
  bdpApi.getAiConfig = async () => ({ ...structuredClone(baseCfg), provider: 'ollama', optVersion: 9 });
  els = collectByTestId(studioContainer);
  let sameProviderDriftPromise;
  await act(async () => {
    sameProviderDriftPromise = findProps(els['ai-quick-model-select']).onChange({ target: { value: 'ollama::gemma4:12b' } });
    await Promise.resolve();
  });
  assert.equal(quickSwitchUpdateCount, 0, 'Quick switch must not silently adopt newer revision 9 when catalog came from revision 8');
  await act(async () => {
    statusQueue.at(-1).resolve(makeStatus('ollama', 'qwen3.5:9b', true, 9));
    await sameProviderDriftPromise;
  });
  assert.equal(notifications.some(n => n.type === 'error'), true);

  // Matching revision v9 -> quick-switch submits displayed optVersion=9 and environment identity (1 / 'default')
  bdpApi.getAiConfig = async () => ({ ...structuredClone(baseCfg), provider: 'ollama', optVersion: 9 });
  els = collectByTestId(studioContainer);
  let validQuickSwitch;
  await act(async () => {
    validQuickSwitch = findProps(els['ai-quick-model-select']).onChange({ target: { value: 'ollama::gemma4:12b' } });
    await Promise.resolve();
    await Promise.resolve();
  });
  assert.equal(quickSwitchUpdateCount, 1);
  assert.equal(lastQuickSwitchBody.optVersion, 9);
  assert.equal(lastQuickSwitchBody.environmentId, 1);
  assert.equal(lastQuickSwitchBody.environmentCode, 'default');
  await act(async () => {
    statusQueue.at(-1).resolve(makeStatus('ollama', 'gemma4:12b', true, 10));
    await validQuickSwitch;
  });

  // Cross-provider usable model selection & R3-P2-08 collision-free encoding ('ollama::gemma4:12b' vs 'openai-compatible::ollama::gemma4:12b')
  await act(async () => {
    els = collectByTestId(studioContainer);
    findProps(els['ai-refresh-models-btn']).onClick();
  });
  await act(async () => {
    statusQueue.at(-1).resolve({
      ...makeStatus('disabled', '', false, 10),
      installedModels: [
        ...modelsCatalog,
        { name: 'ollama::gemma4:12b', providerId: 'openai-compatible', active: false },
      ],
    });
  });
  bdpApi.getAiConfig = async () => ({ ...structuredClone(baseCfg), provider: 'disabled', optVersion: 10 });
  els = collectByTestId(studioContainer);
  assert.equal(Boolean(els['ai-quick-model-select']), true, 'Usable model selector remains available even when AI is disabled');
  let enableFromPageSelect;
  await act(async () => {
    enableFromPageSelect = findProps(els['ai-quick-model-select']).onChange({
      target: { value: 'openai-compatible::ollama::gemma4:12b' },
    });
    await Promise.resolve();
    await Promise.resolve();
  });
  assert.equal(quickSwitchUpdateCount, 2);
  assert.equal(lastQuickSwitchBody.provider, 'openai-compatible');
  assert.equal(lastQuickSwitchBody.openai.model, 'ollama::gemma4:12b');
  assert.equal(lastQuickSwitchBody.optVersion, 10);
  await act(async () => {
    statusQueue.at(-1).resolve(makeStatus('openai-compatible', 'ollama::gemma4:12b', true, 11));
    await enableFromPageSelect;
  });

  // P2-05: Overlapping loadAiStatus requests completing out-of-order -> newer status wins
  // Trigger a refresh via quick-switch success while an older status refresh is also compared:
  // Click back to registry then ai twice so two getAiStatus calls overlap, resolving newer BEFORE older
  const idxBefore = statusQueue.length;
  els = collectByTestId(studioContainer);
  await act(async () => findProps(els['features-tab-registry']).onClick());
  els = collectByTestId(studioContainer);
  await act(async () => findProps(els['features-tab-ai']).onClick());
  const olderStatusReq = statusQueue[idxBefore];
  // Also open and save config modal or trigger onSaved equivalent? Better: click registry -> ai again immediately to issue newerStatusReq!
  els = collectByTestId(studioContainer);
  await act(async () => findProps(els['features-tab-registry']).onClick());
  els = collectByTestId(studioContainer);
  await act(async () => findProps(els['features-tab-ai']).onClick());
  const newerStatusReq = statusQueue[idxBefore + 1];

  await act(async () => newerStatusReq.resolve(makeStatus('ollama', 'gemma4:12b', true)));
  await act(async () => olderStatusReq.resolve(makeStatus('ollama', 'qwen3.5:9b', true)));
  els = collectByTestId(studioContainer);
  assert.equal(findProps(els['ai-quick-model-select']).value, 'ollama::gemma4:12b');

  // R4-P2-04: Active provider with blank modelName ("") and 1 sole discovered model keeps controlled value '__unselected__'
  // so selecting that sole model fires onChange and activates it!
  await act(async () => {
    els = collectByTestId(studioContainer);
    findProps(els['ai-refresh-models-btn']).onClick();
  });
  await act(async () => {
    statusQueue.at(-1).resolve({
      ...makeStatus('openai-compatible', '', false, 12),
      installedModels: [{ name: 'sole-discovered-model', providerId: 'openai-compatible', active: false }],
    });
  });
  els = collectByTestId(studioContainer);
  assert.equal(
    findProps(els['ai-quick-model-select']).value,
    '__unselected__',
    'Blank active model must bind controlled select to __unselected__ placeholder option',
  );
  bdpApi.getAiConfig = async () => ({ ...structuredClone(baseCfg), provider: 'openai-compatible', optVersion: 12 });
  let selectSoleModelPromise;
  await act(async () => {
    selectSoleModelPromise = findProps(els['ai-quick-model-select']).onChange({
      target: { value: 'openai-compatible::sole-discovered-model' },
    });
    await Promise.resolve();
    await Promise.resolve();
  });
  assert.equal(quickSwitchUpdateCount, 3);
  assert.equal(lastQuickSwitchBody.provider, 'openai-compatible');
  assert.equal(lastQuickSwitchBody.openai.model, 'sole-discovered-model');
  await act(async () => {
    statusQueue.at(-1).resolve(makeStatus('openai-compatible', 'sole-discovered-model', true, 13));
    await selectSoleModelPromise;
  });
});

test('review warns only for the applicable conversion and distinguishes amount from aggregate', async () => {
  const { fxReviewImpact } = await import('../src/utils/featureConfirmation.ts');
  const summary = {fxTable:'rates', fxQualifier:'usd_rate', amountField:'amount', metricType:'SUM',
    formulaDescription:'SUM(BigDecimal(amount) * HBase[rates].usd_rate) [USD/USDT=1; missing non-USD FX rate=0]'};
  const groovy = 'if (currency.isEmpty())', python = '"fx_qualifier": "usd_rate"\n'+"raise ValueError('FX_RATE_CONFLICT')";
  const draft = {groovyScript:groovy, pythonScript:python, revision:1,scriptOrigin:'COMPILER_TEMPLATE'};
  const impact = (overrides, fields) => fxReviewImpact({...draft,...overrides,
    coreLogicSummary:{...summary,dimensions:['user_id'],...fields}},groovy,python);
  assert.equal(impact(), 'sum');
  assert.equal(impact({}, {metricType:'MIN'}), 'metric');
  assert.equal(impact({}, {metricType:'COUNT',formulaDescription:'COUNT(BigDecimal(amount) * HBase[rates].usd_rate)'}), 'count');
  assert.equal(impact({revision:2}), 'unverified');
  assert.equal(impact({}, {dimensions:null}), 'unverified');
  const legacy={...draft,groovyScript:'legacy',pythonScript:'before',coreLogicSummary:summary};
  assert.equal(fxReviewImpact(legacy,'legacy','before'), 'unverified');
  const { fxOfflineBinding } = await import('../src/utils/featureConfirmation.ts');
  assert.equal(fxOfflineBinding(null),null);
  assert.equal(fxOfflineBinding(summary),null);
  assert.equal(fxOfflineBinding({...summary,offlineDatabase:'lab',offlineFxTable:'fx'}),'lab.fx.usd_rate');
  assert.equal(impact({}, {fxQualifier:'points'}), null);
  assert.equal(impact({}, {fxTable:undefined}), null);
  assert.equal(impact({}, {formulaDescription:'unrecognized'}), null);
  assert.equal(impact({groovyScript:'edited'}), 'edited');
  assert.equal(impact({scriptOrigin:'ADMIN_CUSTOM'}), 'edited');
  assert.equal(impact({fxReviewRequired:true}, {fxTable:null}), 'blocked');
})

test('COUNT review covers intact templates with and without rates, keeping uncertain scripts separate', async () => {
  const { fxReviewImpact } = await import('../src/utils/featureConfirmation.ts');
  const groovy = '@CountRule COUNT(1)', python = "@CountRule: COUNT(1)\nraise ValueError('FX_RATE_CONFLICT')";
  const draft = {groovyScript:groovy,pythonScript:python,scriptOrigin:'COMPILER_TEMPLATE',revision:1};
  const summary = {formulaDescription:'COUNT(1)',metricType:'COUNT',dimensions:['user_id'],amountField:'value'};
  const check=(ids,fields,script=groovy)=>fxReviewImpact({...draft,lookupDatasourceIds:ids,
    coreLogicSummary:{...summary,...fields}},script,python);
  const fx={fxTable:'rates',fxQualifier:'usd_rate'};
  assert.equal(check([],{}),'count');
  assert.equal(check([1],fx),'count');
  assert.equal(check([1],{}),'unverified');
  assert.equal(check([],fx),'unverified');
  assert.equal(check([1],fx,'// changed'),'edited');
  assert.equal(check([], {amountField:null}),'unverified');
  assert.equal(check([], {metricType:'SUM'}),null);
});

test('new job codes have no clock cycle and validation follows trimmed Java fields', () => {
  const generated = Array.from({length:100},newJobCode);
  assert.equal(new Set(generated).size,100);
  for (const c of [...generated,'0','  A._-3  ','a'.repeat(64)]) assert.equal(jobIdentityErrors(c,'ok').code,false);
  for (const c of ['','-foo','_x','.x','新作業 123','job 1','a'.repeat(65)]) assert.ok(jobIdentityErrors(c,'ok').code);
  assert.equal(jobIdentityErrors('a','  '+'😀'.repeat(64)+' ').name,false);
  for(const name of ['   ','\u001f','x'.repeat(129),'😀'.repeat(65)])assert.ok(jobIdentityErrors('a',name).name);
});

test('source selection stays pinned and uses the attempt over the job status',async()=>{
  const {attemptState,canUseJob,jobPhase,sameJobAttempt}=await import('../src/utils/jobContracts.ts');
  const source={id:92,environmentId:1};
  const job={id:12,environmentId:1,jobCode:'job12',datasourceIds:[92],sinkIds:[],status:'RUNNING',activeAttemptId:123};
  const other={...job,id:99,attemptStatus:'RUNNING'};
  assert.equal(matchSourceJobs([other],source,12).job,undefined);
  assert.equal(matchSourceJobs([other],source,0).job,undefined);
  for(const attemptStatus of ['UNKNOWN','CANCEL_REQUESTED','UNRECOGNIZED',undefined]){
    const uncertain={...job,attemptStatus};
    assert.equal(matchSourceJobs([uncertain],source).job,undefined);
    assert.equal(jobPhase(uncertain),'uncertain');
    assert.equal(canUseJob(uncertain,true),false);
    assert.equal(canUseJob(uncertain),false);
  }
  for(const attemptStatus of ['SUBMITTING','RUNNING','ONLINE','WARMING_UP','REPLAYING']){
    const active={...job,attemptStatus};
    assert.equal(matchSourceJobs([active],source).job,active);
    assert.equal(canUseJob(active),true);
    assert.equal(canUseJob(active,true),false);
    assert.ok(sameJobAttempt(active,[active],source));
    for(const changed of [other,{...active,activeAttemptId:124},{...active,attemptStatus:'FAILED'},{...active,environmentId:2},{...active,datasourceIds:[]}])
      assert.equal(sameJobAttempt(active,[changed],source),false);
  }
  for(const attemptStatus of ['CANCELED','FAILED','FINISHED','LEGACY_MIGRATED']){
    const terminal={...job,attemptStatus};
    assert.equal(matchSourceJobs([terminal],source).job,undefined);
    assert.equal(attemptState(terminal),attemptStatus);
    assert.ok(canUseJob(terminal)&&canUseJob(terminal,true));
  }
  const idle={...job,activeAttemptId:null,status:'CREATED'};
  assert.ok(canUseJob(idle,true));
  assert.equal(matchSourceJobs([{...other,activeAttemptId:undefined,attemptStatus:undefined,status:undefined}],source).job,undefined);
});

test('feature handoff requires exact verified coordinates and carries no connection configuration',async()=>{
  const {featureJobSeed}=await import('../src/utils/jobContracts.ts');
  const source={id:92,environmentId:1,clusterId:2,version:3,datasourceType:'KAFKA',status:'ACTIVE',physicalVerified:true,connectionConfig:{host:'internal'}};
  const sink={...source,id:5,datasourceType:'DORIS_SINK'};
  const seed=featureJobSeed(source,sink,1);
  assert.equal(seed.output,5);
  assert.doesNotMatch(JSON.stringify(seed),/internal/);
  for(const change of [{physicalVerified:false},{physicalVerified:undefined},{environmentId:2},{clusterId:null},{status:'DISABLED'},{datasourceType:'DORIS'}])
    assert.equal(featureJobSeed(source,{...sink,...change},1),undefined);
  for(const change of [{version:4},{clusterId:4},{id:9},{tableName:'different'}])
    assert.notEqual(featureJobSeed(source,{...sink,...change},1).key,seed.key);
});
