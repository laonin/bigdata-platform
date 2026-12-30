// Based on platform-ui/tests/integration.browser.mjs. No HTTP server, no proxy, no route.continue().
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';
import {fileURLToPath} from 'node:url';
import {readFileSync,writeFileSync,readdirSync,mkdirSync} from 'node:fs';
import {createHash} from 'node:crypto';
const require=createRequire(import.meta.url);
const {chromium}=require(process.env.BDP_PW);
const out=fileURLToPath(new URL('./.local/replay/',import.meta.url));
mkdirSync(out,{recursive:true});
const dist=fileURLToPath(new URL('./.local/ui/dist/',import.meta.url));
const site='http://127.0.0.1:49471';
const pages={O:'/ops',D:'/datasources',J:'/jobs',I:'/offline-tasks?view=integration',E:'/explorer',A:'/admin',C:'/admin'};
const grants=['ops:components','jobs:job','datasources:datasource','scheduler:task','scheduler:instance',
  'explorer:kafka','explorer:doris','admin:cluster','admin:rbac','admin:environment'];
const actor={id:71,username:'qa71',displayName:'QA71',role:'OPERATOR',status:'ACTIVE',
  permissions:[...new Set(grants.flatMap(g=>['menu:'+g.split(':')[0],'tab:'+g,g+':view'])),
    'jobs:job:launch','button:jobs:job:launch']};
const envs=['qa_a','qa_b'].map((envCode,i)=>({envCode,envName:'QA '+envCode,id:i+2,status:'ACTIVE',defaultEnv:i===0}));
const codes=['menu:jobs','tab:jobs:job','jobs:job:view'];
const policy={revision:71,bindings:[],roles:[{code:'QA_READ',enabled:true,builtin:false,permissions:codes}],
  permissions:codes.map((code,i)=>({code,enabled:true,protectedResource:false,parentCode:codes[i-1]??null,kind:['MENU','TAB','API'][i]}))};
function fixtures(env) {
  const n=env==='qa_b'?100:0, environmentId=n?3:2;
  const cluster=(id,clusterType,clusterCode)=>({id:id+n,clusterCode,clusterName:'QA '+clusterCode,environmentId,
    environmentCode:env,clusterType,defaultCluster:true,status:'ACTIVE',physicalClusterId:env+'-'+clusterCode,
    healthStatus:'UP',version:'1.0',connectionConfig:{},secretConfig:{},secretKeys:[],configVersion:1});
  const clusters=[cluster(11,'KAFKA','stream71'),cluster(12,'DORIS','store71'),cluster(13,'FLINK','run71')];
  const asset=(id,datasourceType,code,c)=>({id:id+n,datasourceCode:code,datasourceName:code,datasourceType,
    environmentId,clusterId:clusters[c].id,clusterCode:clusters[c].clusterCode,tableName:code,eventFormat:'flat-json',
    version:1,status:'ACTIVE',physicalVerified:true,schemaMetadata:{fields:{user_id:'LONG',channel:'STRING'}},
    candidateDimensions:['user_id','channel'],connectionConfig:{},storageBinding:{}});
  const assets=[asset(71,'KAFKA','in_71',0),asset(72,'KAFKA','other_71',0),asset(73,'DORIS_SINK','out_71',1)];
  const jobs=[{id:n+9,jobCode:'qa_09',jobName:'QA nine',environmentId,flinkClusterId:n+13,flinkClusterCode:'run71',
    engineType:'FLINK',flinkJobId:'',status:'FAILED',attemptStatus:'FAILED',errorMessage:'QA_STOP',
    datasourceIds:[n+71],sinkIds:[n+73],parallelism:1,jobConfig:{}}];
  const components=clusters.map((c,i)=>({instanceCode:c.clusterCode,componentType:c.clusterType,displayName:c.clusterName,
    version:'1.0',status:['UNKNOWN','UP','DOWN'][i],endpointSummary:'QA',latencyMs:7,message:'QA',
    metrics:{},checkedAt:'2026-09-01T00:00:00Z'}));
  return {'/auth/me':n?{...actor,permissions:actor.permissions.filter(p=>!p.includes('admin:rbac'))}:actor,'/auth/csrf':{},'/environments':envs,'/ops/components':components,'/ops/providers':[],
    '/datasources':assets,'/jobs':jobs,'/clusters':clusters,'/cluster-plugins':[],'/rbac':policy,
    '/offline-tasks':[],'/offline-tasks/folders':[],'/offline-tasks/sources':[],'/offline-tasks/batches':[],
    '/offline-tasks/workers':[],'/offline-tasks/instances':[],'/explorer/doris/d71/databases':[],
    '/offline-tasks/runtime':{enabled:false},'/explorer/clusters':{kafka:[],hbase:[],doris:[
      {id:'d71',name:'Doris 71',feHost:'qa.invalid',queryPort:1,source:'QA'}]}};
}
const keys={O:'/ops/components',D:'/datasources',I:'/datasources',J:'/jobs',A:'/rbac',C:'/clusters',E:'/explorer/clusters'};
const browser=await chromium.launch({channel:'chrome',headless:true,args:['--disable-background-networking',
  '--disable-component-update','--disable-sync','--disable-gpu','--renderer-process-limit=1','--no-first-run',
  '--host-resolver-rules=MAP * ~NOTFOUND','--disable-breakpad']});
const assets=readdirSync(dist+'assets').filter(x=>/^index-.*\.(js|css)$/.test(x));
const results={base:'57c2319',time:new Date().toISOString(),mode:'offline synthetic',node:process.version,
  playwright:require(process.env.BDP_PW+'/package.json').version,chrome:browser.version(),
  sha256:Object.fromEntries(assets.map(x=>[x,createHash('sha256').update(readFileSync(dist+'assets/'+x)).digest('hex')])),runs:[]};
async function run(id,width) {
  const mobile=width===375, height=mobile?812:768;
  const ctx=await browser.newContext({viewport:{width,height},isMobile:mobile,hasTouch:mobile,
    offline:true,locale:'zh-TW',timezoneId:'Asia/Taipei',serviceWorkers:'block'});
  const page=await ctx.newPage();
  page.setDefaultTimeout(20000);
  const key=id+'-'+width, events=[],steps=[],errors=[],findings=[];
  const result={key,width,height,mobile,events,steps,errors,findings};
  results.runs.push(result);
  const start=Date.now(),ms=()=>Date.now()-start;
  page.on('pageerror',e=>errors.push(e.message));
  let mode=id==='I'?'ok':'fail',release;
  let unblock;
  const delayed=new Promise(resolve=>{unblock=resolve});
  const gate=new Promise(resolve=>{release=resolve});
  if(['O','J'].includes(id))mode='held';
  await ctx.route('**/*',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname;
    const deny=()=>{errors.push('blocked '+req.method()+' '+path);return route.abort()};
    if(url.origin!==site||req.method()!=='GET')return deny();
    if(/^\/assets\/[\w.-]+$/.test(path))return route.fulfill({path:dist+path.slice(1)});
    if(path===pages[id].split('?')[0])return route.fulfill({path:dist+'index.html'});
    if(!path.startsWith('/api/v1/'))return deny();
    const name=path.slice(7),env=req.headers()['x-bdp-environment']||'-';
    const data=fixtures(env);
    const event={ms:ms(),method:req.method(),name,env};
    events.push(event);
    if(!Object.hasOwn(data,name))return deny();
    const how=name===keys[id]?mode:'ok';
    if(how==='held')await gate;
    if(how==='removed')data[name].doris[0]={...data[name].doris[0],id:'d72',name:'Doris 72'};
    if(how==='older'||how==='newer'){
      const sample=data[name][0];
      sample.checkedAt=how==='older'?'2026-09-01T00:01:00Z':'2026-09-01T00:02:00Z';
      sample.status=how==='older'?'UP':'DOWN';
      event.sample={status:sample.status,checkedAt:sample.checkedAt};
      if(how==='older')await delayed;
      data[name][2].status='UP';
    }
    const fail=how==='fail'||how==='held';
    const body=how==='empty'?(id==='E'?{kafka:[],hbase:[],doris:[]}:[]):data[name];
    event.status=fail?503:200;
    event.reply=ms();
    event.fixture=how;
    await route.fulfill({status:event.status,json:fail?{success:false,code:'QA71',message:'QA71 unavailable'}:
      {success:true,data:body}}).catch(e=>{if(!page.isClosed())errors.push(e.message)});
  });
  await page.addInitScript(dark=>{
    localStorage.setItem('bdp.console.locale','zh-TW');
    localStorage.setItem('bdp-theme',dark?'dark':'light');
  },mobile);
  const get=x=>page.getByTestId(x),loc=x=>page.locator(x);
  const body=()=>loc('body').innerText();
  const mark=async(label,detail={},photo=false)=>{
    const overflow=await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth);
    steps.push({ms:ms(),label,overflow,...detail});
    if(overflow>0)findings.push(id+'-overflow-'+label);
    if(photo){
      steps.at(-1).shot=key+'-'+label+'.png';
      await page.screenshot({path:out+steps.at(-1).shot,animations:'disabled'});
    }
  };
  const missing=async x=>assert.equal(await get(x).count(),0,x);
  const alert=loc('main [role=alert]').filter({has:loc('button')}).first();
  try{
    await page.goto(site+pages[id],{waitUntil:'domcontentloaded'});

    if(id==='J'||id==='D'){
      const job=id==='J', counter=job?loc('.job-find [role=status]'):get('asset-count');
      const empty=page.getByText(job?'目前沒有已納管的計算作業':'查無符合條件的數據源資產',{exact:true});
      if(job){
        await loc('main .animate-pulse').first().waitFor();
        await mark('loading',{counter:await counter.innerText()},true);
        if((await counter.innerText())==='0 / 0')findings.push('J-loading-zero');
        release();
      }
      await alert.waitFor();
      const failure={alert:await alert.innerText(),counter:await counter.innerText(),empty:await empty.isVisible(),
        card:await loc('main .surface-card').last().innerText(),add:await get(job?'jobs-new-btn':'ds-add-btn').isVisible()};
      await mark('503',failure,true);
      if(failure.empty)findings.push(id+'-false-empty');
      if(!job)await missing('ds-add-btn');
      mode='empty';
      await alert.locator('button').click();
      await alert.waitFor({state:'hidden'});
      await empty.waitFor();
      await mark('empty',{counter:await counter.innerText(),card:await loc('main .surface-card').last().innerText()},true);
      if(!job&&/新增數據源/.test(await body()))findings.push('D-no-create');
      mode='ok';
      if(job){
        await loc('.jobs-tools button[aria-label]').first().click();
        await get('job-card-9').waitFor();
        await mark('recovered',{row:await get('job-card-9').innerText()});
        await loc('#job-ref-9').click();
        await loc('.job-inspect').waitFor();
        assert.match(await loc('.job-inspect').innerText(),/QA_STOP/);
        await mark('inspect',{detail:await loc('.job-inspect').innerText()},true);
        await loc('#job-ref-9').press('Escape');
        await loc('.job-inspect').waitFor({state:'hidden'});
        await get('jobs-new-btn').click();
        await get('jobs-cancel').waitFor();
        await get('jobs-cancel').click();
        await get('jobs-cancel').waitFor({state:'hidden'});
        await mark('cancel',{count:await counter.innerText()},true);
      }else{
        await get('header-refresh-btn').click();
        await get('asset-row-71').waitFor();
        const search=loc('main input[placeholder][type=text]').first();
        await search.fill('no-such-71');
        await get('asset-row-71').waitFor({state:'hidden'});
        await mark('no-match',{counter:await counter.innerText()});
        await loc('main .surface-card button').click();
        await loc('#asset-name-71').click();
        assert.equal(await loc('#asset-name-71').getAttribute('aria-expanded'),'true');
        await mark('a',{counter:await counter.innerText(),row:await get('asset-row-71').innerText()});
        await get('header-env-switcher').selectOption('qa_b');
        await get('asset-row-171').waitFor();
        await missing('asset-row-71');
        assert.equal(await loc('#asset-name-171').getAttribute('aria-expanded'),'false');
        assert.ok(events.some(e=>e.env==='qa_b'&&e.name==='/datasources'));
        await mark('b',{row:await get('asset-row-171').innerText()},true);
      }
    }
    if(id==='O'){
      const total=get('ops-stat-components-value'),summary=loc('.ops-summary');
      await total.waitFor();
      assert.equal(await total.innerText(),'—');
      await mark('loading',{summary:await summary.innerText()});
      release();
      await alert.waitFor();
      const toast=loc('.toast-enter').first();
      const message=await toast.innerText();
      await mark('503',{alert:await alert.innerText(),summary:await summary.innerText(),toast:message},true);
      if(message.includes('探測失敗'))findings.push('O-probe-message');
      await toast.locator('button').click();
      if(await total.innerText()==='0')findings.push('O-false-zero');
      mode='ok';
      await alert.locator('button').click();
      const instance=loc('#instance-stream71');
      await instance.waitFor();
      assert.equal(await total.innerText(),'3');
      await loc('.ops-summary [data-group=unknown]').press('Enter');
      await instance.press('Enter');
      await loc('.ops-context').waitFor();
      assert.equal(await loc('.ops-instances article').count(),1);
      await missing('ops-hero-refresh');
      await mark('unknown',{detail:await loc('.ops-context').innerText()},true);
      await loc('.ops-summary [data-group=all]').click();
      await loc('main input[type=checkbox]').first().uncheck();
      const sync=async()=>{
        await page.keyboard.press('Control+k');
        await get('command-palette-input').fill('sync');
        await get('cmd-item-act-sync').click();
        await get('command-palette-input').waitFor({state:'hidden'});
      };
      mode='older';
      const pending=page.waitForRequest(r=>r.url().endsWith(keys.O));
      await sync();
      await pending;
      mode='newer';
      await sync();
      const row=loc('#instance-stream71');
      await row.locator('[data-group=incident]').waitFor();
      await mark('newer',{row:await row.innerText(),summary:await summary.innerText()},true);
      const done=page.waitForResponse(r=>r.url().endsWith(keys.O));
      unblock();
      await (await done).finished();
      // Observe the settled DOM after the intercepted, delayed response completes.
      await page.waitForTimeout(500);
      await mark('late',{row:await row.innerText(),summary:await summary.innerText()},true);
      if(!await row.locator('[data-group=incident]').isVisible())findings.push('O-stale');
    }
    if(id==='I'){
      const stream=x=>get('stream-'+x),input=stream('input'),output=stream('output');
      await input.waitFor();
      assert.ok(await stream('prepare').isDisabled());
      assert.ok(await stream('save').isDisabled());
      await input.selectOption('71');
      await output.selectOption('73');
      const mapping=stream('design').locator('input[value=channel]');
      await mapping.check();
      await stream('name').fill('pair71');
      await stream('save').click();
      await stream('open').waitFor();
      await mark('saved',{state:await loc('#stream-status').innerText()});
      await input.selectOption('72');
      const impact = loc('#confirm-dialog-description');
      await impact.waitFor();
      assert.match(await impact.innerText(), /channel/);
      await get('confirm-dialog-cancel').click();
      await impact.waitFor({state:'hidden'});
      assert.equal(await input.inputValue(),'71');
      assert.ok(await mapping.isChecked());
      await input.selectOption('72');
      await impact.waitFor();
      assert.match(await impact.innerText(), /channel/);
      await get('confirm-dialog-confirm').click();
      await impact.waitFor({state:'hidden'});
      assert.equal(await input.inputValue(),'72');
      assert.ok(!await mapping.isChecked());
      await stream('open').click();
      const dialog=page.getByRole('dialog');
      await dialog.waitFor();
      await page.keyboard.press('Escape');
      await dialog.waitFor({state:'hidden'});
      assert.equal(await input.inputValue(),'72');
      await stream('open').click();
      await dialog.getByRole('button').last().click();
      await dialog.waitFor({state:'hidden'});
      assert.ok(await mapping.isChecked());
      assert.equal(await input.inputValue(),'71');
      assert.equal(await output.inputValue(),'73');
      await mark('restored',{input:await input.inputValue(),output:await output.inputValue(),channel:await mapping.isChecked()},true);
      const refresh=loc('.stream-main .stream-head button');
      mode='fail';
      await refresh.click();
      const error=loc('.stream-main [role=alert]');
      await error.waitFor();
      assert.ok(await stream('prepare').isDisabled());
      assert.ok(await stream('save').isDisabled());
      await mark('503',{alert:await error.innerText(),prepare:false},true);
      mode='ok';
      await refresh.click();
      await input.waitFor();
      assert.ok(await mapping.isChecked());
      assert.equal(await input.inputValue(),'71');
      assert.equal(await output.inputValue(),'73');
      await stream('prepare').click();
      await get('jobs-cancel').waitFor();
      const selected=await dialog.locator('button[aria-pressed=true]').allTextContents();
      assert.equal(selected.length,2);
      assert.match(selected.join(','),/in_71/);
      assert.match(selected.join(','),/out_71/);
      await mark('handoff',{selected},true);
    }
    if(id==='E'){
      const warning=loc('.explorer-warning');
      await warning.waitFor();
      await missing('explorer-setup');
      await mark('503',{warning:await warning.innerText()});
      mode='empty';
      await warning.locator('button').click();
      await get('explorer-setup').waitFor();
      await get('explorer-tab-doris').click();
      await missing('open-registry');
      await missing('explorer-tab-hbase');
      await mark('empty',{text:await get('explorer-setup').innerText()},true);
      mode='ok';
      await get('reload-clusters').click();
      const target=get('explorer-doris-cluster-select');
      await target.locator('option[value=d71]').waitFor({state:'attached'});
      assert.equal(await target.inputValue(),'d71');
      await missing('explorer-setup');
      await mark('recovered',{target:await target.inputValue()});
      mode='removed';
      await get('reload-clusters').click();
      await warning.waitFor();
      assert.equal(await target.inputValue(),'d71');
      assert.equal(await target.locator('option[value=d71]').evaluate(option=>option.disabled),true);
      assert.equal(await target.locator('option[value=d72]').count(),1);
      assert.equal(events.filter(e=>e.name.includes('/d72/')).length,0);
      await mark('missing',{target:await target.inputValue(),warning:await warning.innerText()},true);
      mode='ok';
      await warning.locator('button').click();
      await target.locator('option[value=d71]:enabled').waitFor({state:'attached'});
      assert.equal(await target.inputValue(),'d71');
      await mark('again',{target:await target.inputValue()});
    }
    if(id==='A'){
      await get('admin-tab-rbac').click();
      const error=loc('.access-view [role=alert]');
      await error.waitFor();
      await mark('503',{error:await error.innerText()});
      mode='ok';
      await loc('.access-nav button.ml-auto').click();
      const role=loc('.access-view tbody tr').filter({hasText:'QA_READ'});
      await role.locator('button').click();
      const dialog=page.getByRole('dialog');
      await dialog.waitFor();
      const checks=dialog.locator('input[type=checkbox]');
      assert.ok(await checks.count()>=2);
      assert.equal(await dialog.locator('input[type=checkbox]:enabled').count(),0);
      assert.equal(await dialog.locator('button.primary').count(),0);
      await mark('read-only',{disabled:await checks.count(),tree:await dialog.innerText()},true);
      await page.keyboard.press('Escape');
      await dialog.waitFor({state:'hidden'});
      await loc('.access-nav button[aria-pressed]').nth(1).click();
      const search=loc('.matrix-filter input');
      await search.fill('jobs:job:view');
      assert.equal(await loc('.matrix-filter [role=status]').innerText(),'1');
      const item=loc(mobile?'.matrix-inspect .grant-row':'.bd-matrix tbody tr');
      await item.waitFor();
      assert.match(await item.innerText(),/jobs:job:view/);
      await mark('matrix',{text:(await loc('.access-view').innerText()).slice(0,340)},true);
      await get('clear-matrix').click();
      assert.equal(await loc('.matrix-filter [role=status]').innerText(),'3');
      await get('header-env-switcher').selectOption('qa_b');
      await get('admin-cluster-card-run71').waitFor();
      await missing('admin-tab-rbac');
      assert.equal(await loc('.access-view').count(),0);
      assert.ok(events.some(e=>e.name==='/auth/me'&&e.env==='qa_b'));
      assert.ok(!events.some(e=>e.name==='/rbac'&&e.env==='qa_b'));
      await mark('restricted',{environment:await get('header-env-switcher').inputValue(),rbac:false});
    }
    if(id==='C'){
      await get('admin-tab-clusters').click();
      const error=get('admin-clusters-panel').getByRole('alert');
      await error.waitFor();
      await mark('503',{error:await error.innerText(),tab:await get('admin-tab-clusters').innerText()},true);
      if((await get('admin-tab-clusters').innerText()).trim().endsWith('0'))findings.push('C-false-zero');
      mode='ok';
      await error.locator('button').click();
      const card=get('admin-cluster-card-run71');
      await card.click();
      const detail=get('registry-detail');
      await detail.waitFor();
      await missing('admin-cluster-verify-run71');
      await missing('admin-cluster-create-btn');
      assert.match(await detail.innerText(),/QA nine/);
      await detail.locator('summary').click();
      assert.match(await detail.innerText(),/qa_09/);
      await mark('detail',{text:await detail.innerText()},true);
      await loc('#registry-back').press('Escape');
      await card.waitFor();
      await page.waitForFunction(()=>document.activeElement?.id==='registry-row-13');
      await mark('back',{focus:await page.evaluate(()=>document.activeElement.id)});
    }
    assert.deepEqual(errors,[]);
    result.complete=true;
  }catch(e){
    result.complete=false;
    result.failure=e.message.slice(0,420);
    console.log(key,e.message.slice(0,420),(await body().catch(()=>'' )).slice(-500),errors);
    process.exitCode=1;
  }finally{
    release();unblock();
    await ctx.close();
    if(errors.length){result.complete=false;process.exitCode=1}
    console.log(key, result.complete,findings);
  }
}
try{
  for(const width of [1366,375])for(const id of 'JDOIEAC')await run(id,width);
}finally{
  await browser.close();
  results.complete=results.runs.length===14&&results.runs.every(r=>r.complete);
  results.defects=[...new Set(results.runs.flatMap(r=>r.findings))];
  if(!results.complete)process.exitCode=1;
  else if(results.defects.length)process.exitCode=2;
  writeFileSync(out+'report.json',JSON.stringify(results,null,2)+'\n');
}
