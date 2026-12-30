// Run from the isolated build directory created by run.ps1. No backend or proxy.
import assert from 'node:assert/strict';
import { createServer, get } from 'node:http';
import { once } from 'node:events';
import { readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { pathToFileURL } from 'node:url';
import { resolve } from 'node:path';

const { chromium } = createRequire(import.meta.url)(process.env.BDP_PW);
const report = { boots: [], cases: [], errors: [] };
const qa = JSON.parse(readFileSync('.local/replay/report.json'));
assert.equal(qa.complete, true);
assert.deepEqual(qa.defects, []);
for (const width of [1366, 375]) {
  const steps = qa.runs.find(r => r.key === 'O-' + width).steps;
  const latest = steps.find(s => s.label === 'newer');
  const late = steps.find(s => s.label === 'late');
  assert.match(latest.row, /08:02:00/);
  assert.match(latest.summary, /已確認異常\s+1/);
  assert.equal(late.row, latest.row);
  assert.equal(late.summary, latest.summary);
}
const dictionaries = {};
for (const [locale, name] of Object.entries({'zh-TW':'zhTW','zh-CN':'zhCN',en:'en',ja:'ja'})) {
  const file = pathToFileURL(resolve('.local/ui/src/i18n/locales/' + name + '.ts'));
  const dict = (await import(file))[name];
  dictionaries[locale] = dict;
  assert.deepEqual(Object.keys(dict).sort(), Object.keys(dictionaries['zh-TW']).sort());
  assert.notEqual(dict['ops.loadErrorTitle'], dict['ops.toastProbeFailed']);
}

const pages = ['/ops', '/jobs', '/datasources', '/admin'];
const staticFile = path => pages.includes(path) ? 'index.html' :
  /^\/assets\/[\w.-]+\.(css|js)$/.test(path) ? path.slice(1) : undefined;
const mime = {html:'text/html', js:'text/javascript', css:'text/css'};
const environments = ['a', 'b'].map((code, i) => ({
  id: i+2, envCode: code, envName: 'QA ' + code, status: 'ACTIVE', defaultEnv: !i
}));
const grants = ['ops:components','jobs:job','datasources:datasource','admin:cluster','admin:environment']
  .flatMap(g => ['menu:' + g.split(':')[0], 'tab:' + g, g + ':view']);
const actions = ['ops:components:probe','jobs:job:launch','datasources:datasource:create'];
function fixture(env) {
  // B retains the API grant but loses the button grant.
  const permissions = [...grants, ...actions, ...(env === 'a' ? actions.map(a => 'button:' + a) : [])];
  return {
    '/auth/me': {id:74, username:'qa74', displayName:'QA74', role:'OPERATOR', status:'ACTIVE', permissions},
    '/auth/csrf': {}, '/environments': environments, '/cluster-plugins': [],
    '/clusters': [], '/jobs': [], '/datasources': [], '/ops/providers': [],
    '/ops/components': [{instanceCode:env, displayName:'test-' + env, componentType:'KAFKA',
      checkedAt:'2026-09-01T00:02:00Z', status:'DOWN', message:'sample', metrics:{}, latencyMs:5}]
  };
}
const ops = '/ops/components';
const fail = 503;
const old = [{...fixture('a')[ops][0], status:'UP', checkedAt:'2026-09-01T00:01:00Z'}];

async function boot(width) {
  const log = {width, files:0, stopped:false};
  report.boots.push(log);
  const server = createServer((req, res) => {
    const file = staticFile(req.url);
    if (!file || req.method !== 'GET') return res.writeHead(404).end();
    log.files++;
    res.setHeader('Content-Type', mime[file.split('.').at(-1)]);
    res.end(readFileSync('.local/ui/dist/' + file));
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  log.port = server.address().port;
  let browser;
  try {
    assert.notEqual(log.port, 18080);
    const origin = 'http://127.0.0.1:' + log.port;
    browser = await chromium.launch({channel:'chrome', headless:true, args:[
      '--disable-background-networking','--disable-component-update','--disable-sync',
      '--disable-gpu','--renderer-process-limit=1','--no-first-run','--disable-breakpad',
      '--host-resolver-rules=MAP * ~NOTFOUND'
    ]});
    // Chrome stays offline. Only this local static server can supply the allowlisted UI assets.
    async function loadStatic(path) {
      return new Promise((resolveBody, reject) => {
        get(origin + path, {agent:false}, res => {
          const chunks = [];
          res.on('data', chunk => chunks.push(chunk));
          res.on('end', () => resolveBody({body:Buffer.concat(chunks), contentType:res.headers['content-type']}));
          res.on('error', reject);
        }).on('error', reject);
      });
    }
    async function scenario(path, locale, test) {
      const ctx = await browser.newContext({offline:true, serviceWorkers:'block', locale,
        timezoneId:'Asia/Taipei', viewport:{width,height:width===375?812:768},
        isMobile:width===375, hasTouch:width===375});
      const page = await ctx.newPage();
      page.setDefaultTimeout(15000);
      const run = {width, path, locale, test:test.name, requests:0, failures:0, passed:false};
      report.cases.push(run);
      const responses = new Map();
      const gates = [];
      function hold(name, value) {
        const gate = Promise.withResolvers();
        gates.push(gate);
        responses.set(name, gate.promise);
        return () => gate.resolve(value);
      }
      page.on('pageerror', e => report.errors.push(e.message));
      await ctx.route('**/*', async route => {
        const req = route.request();
        const url = new URL(req.url());
        const env = req.headers()['x-bdp-environment'] || 'a';
        const name = url.pathname.slice(7);
        const data = fixture(env);
        if (url.origin === origin && req.method() === 'GET') {
          if (staticFile(url.pathname)) return route.fulfill(await loadStatic(url.pathname));
          if (url.pathname.startsWith('/api/v1/') && Object.hasOwn(data, name)) {
            run.requests++;
            const result = await (responses.get(name) ?? data[name]);
            if (result === fail) run.failures++;
            return route.fulfill(result === fail ?
              {status:503,json:{success:false, message:'QA74 unavailable'}} :
              {json:{success:true,data:result}});
          }
        }
        report.errors.push('blocked ' + req.method() + ' ' + url.pathname);
        return route.abort();
      });
      await page.addInitScript(({locale, width}) => {
        localStorage.setItem('bdp.console.locale', locale);
        localStorage.setItem('bdp-theme', width === 375 ? 'dark' : 'light');
      }, {locale,width});
      const tid = id => page.getByTestId(id);
      const loc = selector => page.locator(selector);
      const open = () => page.goto(origin + path, {waitUntil:'domcontentloaded'});
      const switchEnv = () => tid('header-env-switcher').selectOption('b');
      const alert = loc('main [role=alert]').filter({has:loc('button')}).first();
      try {
        await test({page, path, loc, tid, open, switchEnv, alert, hold, responses, run, dict:dictionaries[locale]});
        assert.deepEqual(report.errors, []);
        assert.equal(await page.evaluate(() => document.documentElement.scrollWidth - innerWidth), 0);
        run.passed = true;
        console.log(width, test.name, locale, path, 'OK');
      } catch (err) {
        console.error(width, test.name, locale, path, (await loc('main').innerText().catch(() => '')).slice(0,500));
        throw err;
      } finally {
        gates.forEach(g => g.resolve([]));
        await ctx.close();
      }
    }
    await scenario('/ops', 'zh-TW', race);
    await scenario('/admin', 'zh-TW', registry);
    await scenario('/ops', 'zh-TW', dependencies);
    await scenario('/ops', 'zh-TW', associations);
    for (const locale of Object.keys(dictionaries)) {
      for (const path of ['/jobs','/datasources','/ops']) await scenario(path, locale, states);
    }
  } finally {
    await browser?.close();
    await new Promise(resolveClose => server.close(resolveClose));
    log.stopped = !server.listening;
  }
}

async function race({page, loc, tid, open, switchEnv, alert, hold, responses, run}) {
  responses.set(ops, old);
  await open();
  const row = loc('#instance-a');
  await row.locator('[data-group=ok]').waitFor();
  await loc('main input[type=checkbox]').first().uncheck();
  const sync = async () => {
    await page.keyboard.press('Control+k');
    await tid('command-palette-input').fill('sync');
    const started = page.waitForRequest(r => r.url().endsWith(ops));
    await tid('cmd-item-act-sync').click();
    await started;
    await tid('command-palette-input').waitFor({state:'hidden'});
  };
  const finish = async release => {
    const received = page.waitForResponse(r => r.url().endsWith(ops));
    release();
    await (await received).finished();
    await page.waitForTimeout(250);
  };
  const probe = tid('ops-hero-refresh');
  const snapshot = async () => ({
    row:await row.innerText(), read:await loc('.ops-tools [role=status]').innerText(),
    counts:await loc('.ops-summary button strong').allTextContents()
  });
  const lateError = hold(ops, fail);
  await sync();
  responses.delete(ops);
  await sync();
  await row.locator('[data-group=incident]').waitFor();
  run.newer = await snapshot();
  assert.match(run.newer.row, /08:02:00/);
  assert.deepEqual(run.newer.counts, ['1','1','0','0']);
  await finish(lateError);
  assert.equal(await loc('.toast-enter, main [role=alert]').count(), 0);
  assert.deepEqual(await snapshot(), run.newer);

  const first = hold(ops, old);
  await sync();
  const second = hold(ops, fail);
  await sync();
  await page.waitForTimeout(1050); // Read timestamp has one-second precision.
  await finish(first);
  assert.ok(await probe.isDisabled(), 'older finally must not end the newer loading state');
  assert.deepEqual(await snapshot(), run.newer);
  await finish(second);
  await alert.waitFor();
  assert.ok(await probe.isEnabled());
  assert.deepEqual((await snapshot()).counts, Array(4).fill('—'));
  assert.equal((await snapshot()).read, run.newer.read);
  responses.delete(ops);
  await alert.locator('button').click();
  await alert.waitFor({state:'hidden'});
  assert.deepEqual((await snapshot()).counts, run.newer.counts);

  const lateSuccess = hold(ops, old);
  await sync();
  responses.set(ops, fail);
  await sync();
  await alert.waitFor();
  const failed = await snapshot();
  await finish(lateSuccess);
  assert.ok(await alert.isVisible());
  assert.deepEqual(await snapshot(), failed);
  responses.delete(ops);
  await alert.locator('button').click();
  await alert.waitFor({state:'hidden'});
  const beforeSwitch = hold(ops, old);
  await sync();
  responses.delete(ops);
  await switchEnv();
  await loc('#instance-b [data-group=incident]').waitFor();
  beforeSwitch();
  await page.waitForTimeout(300);
  assert.equal(await row.count(), 0);
  assert.equal(await probe.count(), 0);
  assert.ok(await loc('#instance-b [data-group=incident]').isVisible());
}

async function registry({tid, loc, open, hold, responses, alert}) {
  const release = hold('/clusters', fail);
  await open();
  const tab = tid('admin-tab-clusters').locator('small');
  assert.equal(await tab.innerText(), '—');
  release();
  await alert.waitFor();
  assert.equal(await tab.innerText(), '—');
  assert.equal(await loc('.reg-empty').count(), 0);
  responses.delete('/clusters');
  await alert.locator('button').click();
  await loc('.reg-empty').waitFor();
  assert.equal(await tab.innerText(), '0');
}

async function dependencies({loc, tid, open, responses, dict}) {
  responses.set('/jobs', fail);
  responses.set('/datasources', fail);
  await open();
  await loc('#instance-a').waitFor();
  const views = loc('.ops-switch button');
  await views.nth(2).click();
  assert.equal(await tid('inspection-scope').innerText(), '—');
  assert.ok((await loc('.ops-table').innerText()).includes(dict['common.loadFailed']));
  await views.nth(1).click();
  const flow = await tid('live-pipeline-topology').innerText();
  assert.ok(flow.includes(dict['common.loadFailed']));
  assert.ok(flow.includes(dict['ops.statDatasources'] + ' —'));
}

async function associations({page, loc, tid, open, responses, dict}) {
  const job = {id:15, jobName:'test-15', jobCode:'qa15', flinkClusterId:11, flinkClusterCode:'a',
    status:'FAILED', datasourceIds:[], sinkIds:[]};
  responses.set(ops, [{...old[0], componentType:'FLINK'}]);
  responses.set('/clusters', fail);
  responses.set('/jobs', [job]);
  await open();
  await loc('#instance-a').waitFor();
  await loc('main input[type=checkbox]').first().uncheck();
  const views = loc('.ops-switch button');
  await views.nth(2).click();
  await loc('#job-15').waitFor();
  await views.first().click();
  await loc('.ops-filters').getByText(dict['ux.incompleteLink'], {exact:true}).waitFor();
  assert.equal(await loc('.ops-linked').count(), 0);
  responses.set('/clusters', [{id:11, clusterCode:'a', clusterType:'FLINK'}]);
  await page.keyboard.press('Control+k');
  await tid('command-palette-input').fill('sync');
  await tid('cmd-item-act-sync').click();
  await loc('.ops-linked').waitFor();
  assert.match(await loc('.ops-linked').innerText(), /關聯 1/);
  assert.equal(await loc('.ops-filters').getByText(dict['ux.incompleteLink'], {exact:true}).count(), 0);
  await loc('#instance-a').click();
  await loc('.ops-context button').filter({hasText:'test-15'}).click();
  await tid('inspection-scope').filter({hasText:/1 \/ 1/}).waitFor({state:'visible',timeout:5000});
  assert.match(await tid('inspection-scope').innerText(), /1 \/ 1/);
  responses.set('/clusters', fail);
  await page.keyboard.press('Control+k');
  await tid('command-palette-input').fill('sync');
  await tid('cmd-item-act-sync').click();
  await tid('inspection-scope').filter({hasText:'—'}).waitFor();
  assert.equal(await loc('#job-15').count(), 0);
}

async function states({page, path, loc, tid, open, switchEnv, alert, hold, responses, dict}) {
  const overview = path === '/ops', jobs = path === '/jobs';
  const name = overview ? ops : path;
  const release = hold(name, fail);
  const counter = overview ? loc('.ops-filters [role=status]') :
    jobs ? loc('.job-find [role=status]') : tid('asset-count');
  const title = dict[overview ? 'ops.emptyComponents' : jobs ? 'jobs.emptyTitle' : 'ds.emptyTitle'];
  const tip = dict[jobs ? 'jobs.emptyHint' : 'ds.emptyHint'];
  const button = tid(jobs ? 'jobs-new-btn' : 'ds-add-btn');
  const unknown = async loading => {
    assert.equal(await counter.innerText(), !overview && !jobs && loading ? dict['common.loading'] : '—');
    assert.equal(await page.getByText(title, {exact:true}).count(), 0);
    if (overview) assert.deepEqual(await loc('.ops-summary button strong').allTextContents(), Array(4).fill('—'));
    if (!overview) assert.equal(await page.getByText(tip, {exact:true}).count(), 0);
    if (!overview && !jobs) {
      const types = await loc('.asset-types button span').allTextContents();
      assert.ok(types.length > 1 && types.every(value => value === '—'));
      assert.equal(await page.getByText(dict['ds.emptyReadOnly'], {exact:true}).count(), 0);
    }
  };
  await open();
  await counter.waitFor();
  await unknown(true);
  release();
  await alert.waitFor();
  await unknown(false);
  if (overview) {
    const message = await loc('.toast-enter').first().innerText();
    assert.ok(message.includes(dict['ops.loadErrorTitle']));
    assert.ok(!message.includes(dict['ops.toastProbeFailed']));
  }
  responses.set(name, []);
  await alert.locator('button').click();
  await alert.waitFor({state:'hidden'});
  await page.getByText(title, {exact:true}).waitFor();
  assert.match(await counter.innerText(), /0\s*\/\s*0/);
  if (overview) {
    assert.deepEqual(await loc('.ops-summary button strong').allTextContents(), Array(4).fill('0'));
    return;
  }
  assert.ok(await button.isVisible());
  assert.ok(await page.getByText(tip, {exact:true}).isVisible());
  responses.set(name, fail);
  await (jobs ? loc('.jobs-tools button[aria-label]').first() : tid('header-refresh-btn')).click();
  await alert.waitFor();
  await unknown(false);
  responses.set(name, []);
  await alert.locator('button').click();
  await page.getByText(tip, {exact:true}).waitFor();
  await switchEnv();
  await button.waitFor({state:'detached'});
  await page.getByText(title, {exact:true}).waitFor();
  assert.equal(await button.count(), 0);
  assert.equal(await page.getByText(tip, {exact:true}).count(), 0);
  if (!jobs) assert.ok(await page.getByText(dict['ds.emptyReadOnly'], {exact:true}).isVisible());
}

try {
  await boot(1366);
  await boot(375);
  assert.ok(report.boots.every(b => b.stopped && b.files > 0));
  assert.deepEqual(report.errors, []);
  assert.equal(report.cases.filter(c => c.passed).length, 32);
} finally {
  writeFileSync('state.json', JSON.stringify(report, null, 2) + '\n');
}
