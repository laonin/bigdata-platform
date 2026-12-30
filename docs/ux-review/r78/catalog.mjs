// Offline Chrome, no proxy or listening server. Only synthetic GET requests are fulfilled.
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {readFileSync, writeFileSync, readdirSync} from 'node:fs';
import {createHash} from 'node:crypto';
import {resolve} from 'node:path';
const {chromium} = createRequire(import.meta.url)(process.env.BDP_PW);
const origin = 'http://127.0.0.1:49478';
const envs = ['a78','b78'].map((envCode,i) => ({
  id:i+2, envCode, envName:envCode, status:'ACTIVE', defaultEnv:!i
}));
const grants = ['jobs:job','features:feature','datasources:datasource','admin:cluster']
  .flatMap(g => ['menu:'+g.split(':')[0], 'tab:'+g, g+':view']);
const actions = ['jobs:job:launch','features:feature:draft','datasources:datasource:edit','datasources:datasource:delete'];
function fixtures(env, repaired) {
  const a = env !== 'b78';
  const permissions = a ? [...grants, ...actions, ...actions.map(x=>'button:'+x)] : grants;
  const asset = (id, datasourceType, code) => ({
    id, environmentId:a?2:3, environmentCode:env, datasourceType, datasourceName:code, datasourceCode:code,
    clusterCode:'c'+id, clusterId:id+10, status:'ACTIVE', physicalVerified:true, version:1, tableName:code,
    candidateDimensions:['user_id'], schemaMetadata:{qualifiers:['amount']}, connectionConfig:{}, storageBinding:{}
  });
  const blocked = (id,type) => ({
    ...asset(id,type,'doris'+id), clusterCode:'warehouse78',
    ...repaired ? {} : {status:'PENDING_VERIFICATION', physicalVerified:false,
      catalogIssue:'DORIS_USERNAME_REQUIRED', tableName:null, candidateDimensions:[], schemaMetadata:{}}
  });
  return {
    '/auth/me':{id:78,username:'fixture78',displayName:'Test',role:'OPERATOR',status:'ACTIVE',permissions},
    '/auth/csrf':{}, '/environments':envs, '/features':[], '/jobs':[], '/cluster-plugins':[],
    '/clusters':[{id:66,environmentId:2,clusterType:'FLINK',clusterCode:'flink78',clusterName:'Flink',
      connectionConfig:{},physicalClusterId:'f78',status:'ACTIVE',healthStatus:'UP'}],
    '/datasources':a ? [blocked(2,'DORIS_SINK'),asset(1,'KAFKA','input78'),asset(3,'HBASE_SINK','output78'),
      blocked(4,'DORIS'),asset(5,'HBASE_LOOKUP','lookup78')] : [asset(77,'KAFKA','other78')]
  };
}
const entry = readdirSync('dist/assets').find(f=>/^index-.*\.js$/.test(f));
const report = {entry,sha256:createHash('sha256').update(readFileSync('dist/assets/'+entry)).digest('hex'),
  cases:[],errors:[]};
const browser = await chromium.launch({channel:'chrome',headless:true,args:[
  '--disable-background-networking','--disable-sync','--disable-component-update','--disable-gpu',
  '--renderer-process-limit=1','--host-resolver-rules=MAP * ~NOTFOUND','--no-first-run','--disable-breakpad']});
report.chrome = browser.version();
async function run(width, locale, path) {
  const ctx = await browser.newContext({offline:true, serviceWorkers:'block',locale, isMobile:width===375,
    viewport:{width,height:width===375?812:768}});
  const page = await ctx.newPage();
  page.setDefaultTimeout(12000);
  const result = {width,locale,path,reads:[],passed:false};
  report.cases.push(result);
  let repaired = false;
  page.on('pageerror', e=>report.errors.push(e.message));
  await ctx.route('**/*', async route=>{
    const req = route.request(), url = new URL(req.url()), p = url.pathname;
    const env = req.headers()['x-bdp-environment'] || 'a78';
    const data = fixtures(env,repaired), name = p.slice(7);
    if (url.origin===origin && req.method()==='GET') {
      if (p===path) return route.fulfill({path:resolve('dist/index.html')});
      if (/^\/assets\/[\w.-]+\.(css|js)$/.test(p)) return route.fulfill({path:resolve('dist'+p)});
      if (p.startsWith('/api/v1/') && Object.hasOwn(data,name)) {
        if (name==='/datasources') result.reads.push(env);
        if (name==='/clusters' && !url.search && !repaired && env==='a78') {
          return route.fulfill({status:400,json:{success:false,code:'PLUGIN_SCHEMA_VALIDATION_FAILED'}});
        }
        return route.fulfill({json:{success:true,data:data[name]}});
      }
    }
    report.errors.push(req.method()+' '+p);
    return route.abort();
  });
  await page.addInitScript(({width,locale})=>{
    localStorage.setItem('bdp.console.locale',locale);
    localStorage.setItem('bdp-theme',width===375?'dark':'light');
  },{width,locale});
  const tid=id=>page.getByTestId(id), loc=selector=>page.locator(selector);
  const warning=tid('catalog-issue-2');
  const check = async () => {
    await warning.waitFor();
    result.warning = await warning.innerText();
    assert.match(result.warning,/username/);
    assert.match(await loc('body').innerText(),/warehouse78/);
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0);
    if (path==='/features') await warning.evaluate(node=>node.scrollIntoView({block:'center'}));
    if (locale==='zh-TW') await page.screenshot({path:resolve('../'+path.slice(1)+'-'+width+'.png')});
  };
  try {
    await page.goto(origin+path,{waitUntil:'domcontentloaded'});
    if (path==='/datasources') {
      await check();
      await tid('catalog-issue-4').waitFor();
      await loc('#asset-name-2').click();
      const detail = tid('asset-row-2').locator('.asset-detail');
      assert.equal(await detail.locator('button').count(),1);
      assert.match(await detail.innerText(),/a78.*#2.*warehouse78/);
      repaired = true;
      await detail.locator('button').click();
      await warning.waitFor({state:'detached'});
      await tid('asset-row-2').locator('.asset-detail .asset-actions button').first().waitFor();
      await tid('header-env-switcher').selectOption('b78');
      await tid('asset-row-77').waitFor();
      assert.equal(await tid('asset-row-2').count(),0);
      assert.equal(await loc('.asset-actions button').count(),0);
      assert.deepEqual(result.reads,['a78','a78','b78']);
    } else if (path==='/jobs') {
      await tid('jobs-new-btn').click();
      await check();
      const dialog=page.getByRole('dialog');
      assert.equal(await dialog.getByRole('button').filter({hasText:'doris2'}).count(),0);
      for (const code of ['input78','output78']) {
        const button=dialog.getByRole('button').filter({hasText:code});
        await button.click();
        assert.equal(await button.getAttribute('aria-pressed'),'true');
      }
    } else {
      await tid('features-tab-studio').click();
      await check();
      const sink=tid('studio-sink-datasource-select');
      assert.equal(await loc('.rule-fields select').first().inputValue(),'1');
      assert.equal(await sink.inputValue(),'3');
      assert.deepEqual(await sink.locator('option').evaluateAll(items=>items.map(el=>el.value)),['3']);
      const lookup=loc('.rule-fields button').filter({hasText:'lookup78'});
      await lookup.click();
      assert.equal(await lookup.getAttribute('aria-pressed'),'true');
      const refresh = async value => {
        repaired=value;
        await page.keyboard.press('Control+k');
        await tid('command-palette-input').fill('sync');
        await tid('cmd-item-act-sync').click();
        await tid('command-palette-input').waitFor({state:'hidden'});
      };
      await refresh(true);
      await warning.waitFor({state:'detached'});
      assert.equal(await sink.inputValue(),'3');
      await sink.selectOption('2');
      assert.equal(await sink.inputValue(),'2');
      await refresh(false);
      await warning.waitFor();
      assert.equal(await sink.inputValue(),'');
      assert.equal(await sink.locator('option[value="2"]').count(),0);
      await sink.selectOption('3');
      assert.equal(await sink.inputValue(),'3');
      result.sinkSequence = ['3','3','2','','3'];
    }
    assert.deepEqual(report.errors,[]);
    result.passed=true;
    console.log(width,locale,path,'OK');
  } catch (e) {
    console.log(path,report.errors,(await loc('body').innerText()).slice(-550));
    throw e;
  } finally { await ctx.close(); }
}
try {
  for (const width of [1366,375]) for (const path of ['/datasources','/jobs','/features']) await run(width,'zh-TW',path);
  for (const locale of ['zh-CN','en','ja']) await run(375,locale,'/datasources');
} finally {
  await browser.close();
  writeFileSync('../catalog.json',JSON.stringify(report,null,2)+'\n');
}
