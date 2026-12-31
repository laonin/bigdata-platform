// Verifies Gap #54-#55 monotonic request-epoch fencing in DorisSqlExplorer.tsx:
// Even when a slow HTTP 200 OK Promise actually resolves (NOT an AbortError!) AFTER switching
// database, environment, or account/unmount, the stale 200 OK payload is provably ignored and
// never mutates the result table, status banner, or query history.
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
    export const isAbortError = err => err?.name === 'AbortError';
    export const getActiveEnvironment = () => globalThis.__dorisTest.activeEnv;
    export const bdpApi = {
      dorisDatabases: (...p) => globalThis.__dorisTest.dorisDatabases(...p),
      dorisTables: (...p) => globalThis.__dorisTest.dorisTables(...p),
      dorisTableSchema: (...p) => globalThis.__dorisTest.dorisTableSchema(...p),
      dorisExecuteSql: (...p) => globalThis.__dorisTest.dorisExecuteSql(...p),
    };
  `,
  'i18n/I18nContext': "export const useI18n = () => ({ locale: 'en', t: (k, vars) => vars ? k + ':' + JSON.stringify(vars) : k });",
  'security/PermissionGate': "export const usePermission = () => ({ act: () => globalThis.__dorisTest.canQuery, has: () => true });",
  'pages/explorer/useQueryDraft': `
    import {useRef} from 'react';
    export function useQueryDraft() {
      return { authored: useRef(false), request: (_kind, fn) => fn(), dialog: null };
    }
  `,
  'components/explorer/ResultGrid': `
    import {createElement as h} from 'react';
    export function ResultGrid({columns, rows, testId}) {
      return h('div', {'data-testid': testId || 'doris-sql-grid', 'data-rows': JSON.stringify(rows), 'data-cols': JSON.stringify(columns)});
    }
  `,
  'components/explorer/DorisSqlCodeEditor': `
    import {createElement as h} from 'react';
    export function DorisSqlCodeEditor({value, onChange, testId}) {
      return h('textarea', {'data-testid': testId || 'doris-sql-editor', value, onChange: e => onChange(e.target.value)});
    }
  `,
};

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
    return mock(ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
      compilerOptions: {jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2020},
    }).outputText);
  },
});

globalThis.window = Object.assign(new EventTarget(), {
  localStorage: {getItem: () => null, setItem: () => {}},
});
globalThis.document = Object.assign(new EventTarget(), {
  querySelector: () => null,
  getElementById: () => null,
  activeElement: null,
});

const {DorisSqlExplorer} = await import(new URL('src/pages/explorer/DorisSqlExplorer.tsx', ui));

after(() => {
  hook.deregister();
  for (const k of ['window', 'document', '__dorisTest']) delete globalThis[k];
});

function setupHarness(t, initialProps = {}) {
  const pendingSql = [];
  globalThis.__dorisTest = {
    activeEnv: 'env_alpha',
    canQuery: true,
    dorisDatabases: async () => [{name: 'alpha_db', system: false}, {name: 'beta_db', system: false}],
    dorisTables: async (_cluster, db) => [{name: 'events', database: db, tableType: 'BASE TABLE'}],
    dorisTableSchema: async (_c, db, tbl) => ({database: db, table: tbl, columns: []}),
    dorisExecuteSql: (_cluster, sql, opts) => {
      // Deliberately ignores opts.signal so we can deliver a REAL delayed HTTP 200 OK Promise!
      const deferred = Promise.withResolvers();
      pendingSql.push({sql, database: opts.database, deferred});
      return deferred.promise;
    },
  };

  let props = {
    clusterId: 'doris-main',
    defaultDatabase: 'alpha_db',
    active: true,
    accountKey: 'alice',
    onNotify: () => {},
    ...initialProps,
  };
  let tree;
  act(() => { tree = create(h(DorisSqlExplorer, props)); });
  t.after(() => act(() => tree.unmount()));

  const rerender = next => act(() => {
    props = {...props, ...next};
    tree.update(h(DorisSqlExplorer, props));
  });
  const byTestId = id => tree.root.findAllByProps({'data-testid': id});
  const runSql = () => act(() => {
    const btn = byTestId('doris-sql-run-btn')[0];
    assert.ok(btn && !btn.props.disabled, 'Run button must be enabled');
    btn.props.onClick();
  });
  const switchDb = db => act(() => {
    byTestId('doris-database-select')[0].props.onChange({target: {value: db}});
  });
  const historyCount = () => {
    const text = byTestId('toggle-sql-history')[0].children.join('');
    const m = text.match(/\((\d+)\)/);
    return m ? Number(m[1]) : -1;
  };
  return {pendingSql, rerender, byTestId, runSql, switchDb, historyCount, unmount: () => act(() => tree.unmount())};
}

test('late 200 OK response arriving after database switch never overwrites result grid, banner, or history', async t => {
  const u = setupHarness(t);
  await act(async () => {}); // flush initial database/table discovery

  // Start slow query on alpha_db
  u.runSql();
  assert.equal(u.pendingSql.length, 1);
  assert.equal(u.pendingSql[0].database, 'alpha_db');
  assert.equal(u.byTestId('doris-pending-query').length, 1);

  // Switch database to beta_db while alpha_db query is still in flight
  u.switchDb('beta_db');
  assert.equal(u.byTestId('doris-pending-query').length, 0);
  assert.equal(u.byTestId('doris-sql-result').length, 0);

  // Deliver the delayed HTTP 200 OK payload for alpha_db (NOT an AbortError!)
  await act(async () => {
    u.pendingSql[0].deferred.resolve({
      statementType: 'SELECT',
      database: 'alpha_db',
      columns: ['tag'],
      rows: [{tag: 'stale-alpha-row'}],
      rowCount: 1,
      truncated: false,
      elapsedMs: 4200,
    });
  });

  // Prove zero stale overwrite across grid, status banner, and history!
  assert.equal(u.byTestId('doris-sql-result').length, 0, 'Late 200 OK must not render stale result grid');
  assert.equal(u.byTestId('doris-sql-grid').length, 0);
  assert.equal(u.historyCount(), 0, 'Late 200 OK must not pollute query history');

  // Now execute a fresh query on beta_db and confirm beta_db result renders cleanly
  u.runSql();
  assert.equal(u.pendingSql.length, 2);
  assert.equal(u.pendingSql[1].database, 'beta_db');
  await act(async () => {
    u.pendingSql[1].deferred.resolve({
      statementType: 'SELECT',
      database: 'beta_db',
      columns: ['tag'],
      rows: [{tag: 'fresh-beta-row'}],
      rowCount: 1,
      truncated: false,
      elapsedMs: 120,
    });
  });

  assert.equal(u.byTestId('doris-sql-result').length, 1);
  assert.match(u.byTestId('doris-sql-grid')[0].props['data-rows'], /fresh-beta-row/);
  assert.equal(u.historyCount(), 1);
});

test('late 200 OK response arriving after environment switch (same clusterId) is provably ignored', async t => {
  const u = setupHarness(t);
  await act(async () => {});

  u.runSql();
  assert.equal(u.pendingSql.length, 1);

  // Switch active environment while keeping the exact same clusterId ('doris-main')
  globalThis.__dorisTest.activeEnv = 'env_beta';
  u.rerender({clusterId: 'doris-main'});
  await act(async () => {});

  // Deliver late 200 OK from env_alpha
  await act(async () => {
    u.pendingSql[0].deferred.resolve({
      statementType: 'SELECT',
      database: 'alpha_db',
      columns: ['env_leak'],
      rows: [{env_leak: 'from-env-alpha'}],
      rowCount: 1,
      truncated: false,
      elapsedMs: 3100,
    });
  });

  assert.equal(u.byTestId('doris-sql-result').length, 0, 'Late 200 OK from previous environment must be discarded');
  assert.equal(u.historyCount(), 0, 'History must remain empty after environment switch');
});

test('late 200 OK response arriving after account switch is provably ignored', async t => {
  const u = setupHarness(t, {accountKey: 'alice'});
  await act(async () => {});

  u.runSql();
  assert.equal(u.pendingSql.length, 1);

  // Switch account from alice -> bob
  u.rerender({accountKey: 'bob'});
  await act(async () => {});

  // Deliver late 200 OK belonging to alice's query
  await act(async () => {
    u.pendingSql[0].deferred.resolve({
      statementType: 'SELECT',
      database: 'alpha_db',
      columns: ['secret'],
      rows: [{secret: 'alice-private-data'}],
      rowCount: 1,
      truncated: false,
      elapsedMs: 2500,
    });
  });

  assert.equal(u.byTestId('doris-sql-result').length, 0, 'Late 200 OK from previous account must never render for bob');
  assert.equal(u.historyCount(), 0, 'History must never leak across accounts');
});
