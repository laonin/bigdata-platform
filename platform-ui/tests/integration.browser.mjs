// Offline browser verification. Fulfil every request locally, including the initial document.
import {createRequire} from 'node:module';
import assert from 'node:assert/strict';
import {fileURLToPath} from 'node:url';
import {mkdirSync} from 'node:fs';
const {chromium}=createRequire(import.meta.url)(process.env.BDP_PW||'playwright');
const dist=fileURLToPath(new URL('../dist/',import.meta.url));
const shots=fileURLToPath(new URL('../../target/stream-shots/',import.meta.url));
mkdirSync(shots,{recursive:true});
const url='http://127.0.0.1:49466/offline-tasks';
const dest=url+'?view=integration';
const asset=(id,type,code)=>({
  id,datasourceCode:code,datasourceName:code,datasourceType:type,environmentId:2,clusterId:id+1,
  clusterCode:'qa_'+type,tableName:code,eventFormat:'flat-json',version:1,status:'ACTIVE',physicalVerified:true,
  schemaMetadata:{fields:{user_id:'LONG',channel:'STRING',amount:'DECIMAL'}},candidateDimensions:['user_id','channel'],
  connectionConfig:{},storageBinding:{},
});
async function exercise(browser,locale,width){
  const page=await browser.newPage({viewport:{width,height:width===375?812:768},serviceWorkers:'block'});
  page.setDefaultTimeout(6500);
  const failures=[],writes=[];
  let mockRejections=0;
  const requestId='00000000-0000-4000-8000-000000006501';
  const get=key=>page.getByTestId('stream-'+key);
  const screen=async name=>page.screenshot({path:shots+locale+'-'+width+'-'+name+'.png',animations:'disabled'});
  page.on('pageerror',error=>failures.push(error.message));
  const input=asset(92,'KAFKA','ledger_events'),output=asset(5,'DORIS_SINK','daily_results');
  const assets=[asset(80,'KAFKA','orders'),input,asset(4,'HBASE_SINK','feature_values'),output,asset(85,'DORIS','offline_only')];
  const capabilities=['jobs:job:launch','features:feature:draft','scheduler:task:create','scheduler:task:edit'];
  const permissions=['menu:scheduler','tab:scheduler:task','scheduler:task:view','tab:scheduler:instance','scheduler:instance:view',
    'menu:jobs','tab:jobs:job','jobs:job:view','menu:features','tab:features:feature','features:feature:view',
    'menu:datasources','tab:datasources:datasource','datasources:datasource:view',...capabilities.flatMap(x=>[x,'button:'+x])];
  const actor={id:1,status:'ACTIVE',username:'synthetic',displayName:'Design QA',role:'DATA_DEVELOPER',permissions};
  const data={'/auth/me':actor,'/auth/csrf':{},'/environments':[{id:2,envCode:'sandbox',envName:'Sandbox',defaultEnv:true,status:'ACTIVE'}],
    '/datasources':assets,'/offline-tasks/runtime':{enabled:false}};
  await page.route('**/*',route=>{
    const req=route.request(),path=new URL(req.url()).pathname;
    if(req.method()==='POST' && locale==='en' && width===1366){
      if(path==='/api/v1/offline-tasks/preview')return route.fulfill({json:{success:true,data:{fires:[Date.UTC(2026,0,1,0,0),Date.UTC(2026,0,1,1,0)]}}});
      if(path==='/api/v1/offline-tasks/lineage')return route.fulfill({json:{success:true,data:{
        inputs:[{database:'sample',table:'qa_input'}],outputs:[{database:'sample',table:'qa_result'}],warnings:[]}}});
      if(path==='/api/v1/offline-tasks/6/publish'){
        mockRejections++;
        return route.fulfill({status:403,headers:{'X-Request-Id':requestId},json:{success:false,code:'WORKER_FORBIDDEN',message:'sensitive-driver-text'}});
      }
    }
    if(req.method()!=='GET'){writes.push(path);return route.abort()}
    if(path.startsWith('/api/v1/'))return route.fulfill({json:{success:true,data:data[path.slice(7)]??[]}});
    if(/^\/assets\/[\w.-]+$/.test(path))return route.fulfill({path:dist+path.slice(1)});
    if(['/offline-tasks','/jobs','/features','/login','/'].includes(path))return route.fulfill({path:dist+'index.html'});
    return route.abort();
  });
  await page.addInitScript(([l,w])=>{
    localStorage.setItem('bdp.console.locale',l);localStorage.setItem('bdp-theme',w===375?'dark':'light');
  },[locale,width]);
  try {
    await page.goto(url);
    await get('tab').waitFor();
    await page.locator('.bd-side button:has(svg.lucide-plus)').first().click();
    if(width===375)await page.locator('.bd-studio .bd-narrow button').nth(1).click();
    const editor=page.locator('.bd-studio .cm-content').first();
    await editor.click();
    await page.keyboard.type('SELECT 6655');
    await get('tab').press('Enter');
    await get('input').waitFor();
    assert.equal(page.url(),dest);
    assert.equal(await get('input').inputValue(),'');
    assert.ok(await get('prepare').isDisabled());
    assert.equal(await get('output').locator('option[value="85"]').count(),0);
    await get('input').selectOption('92');await get('output').selectOption('5');
    const mapping=get('design').locator('input[value="channel"]');
    await mapping.press('Space');
    await get('name').fill('QA Ledger');
    await get('save').click();await get('open').waitFor();
    await page.locator('[data-testid=offline-page] header button').first().click();
    await editor.waitFor();assert.match(await editor.innerText(),/SELECT 6655/);
    await page.goBack();
    await get('design').waitFor();assert.ok(await mapping.isChecked());
    page.on('dialog',d=>d.accept());
    await page.reload();await get('input').waitFor();
    assert.ok(await mapping.isChecked());
    assert.equal(await get('output').inputValue(),'5');
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
    await page.evaluate(()=>scrollTo(0,0));
    const tabs=await page.locator('[data-testid=offline-page] header button').evaluateAll(nodes=>nodes.map(node=>parseFloat(getComputedStyle(node).fontSize)));
    assert.equal(tabs.length,3);assert.ok(tabs.every(px=>px>=12));
    await screen('saved');
    if(width===375){
      await get('rule').scrollIntoViewIfNeeded();
      await page.evaluate(()=>scrollTo(0,document.documentElement.scrollHeight));
      await page.waitForTimeout(220);
      const box=await get('rule').boundingBox();assert.ok(box&&box.y+box.height<=748,JSON.stringify(box));
      await screen('handoff');
    }
    await get('input').selectOption('80');assert.ok(!await mapping.isChecked());
    await get('open').click();await page.getByRole('dialog').waitFor();
    await page.keyboard.press('Escape');await page.getByRole('dialog').waitFor({state:'hidden'});
    assert.equal(await get('input').inputValue(),'80');
    await get('open').click();await page.getByRole('dialog').getByRole('button').last().click();
    assert.ok(await mapping.isChecked());
    await get('prepare').click();
    await page.locator('#job-code').waitFor();
    const selected=await page.getByRole('dialog').locator('button[aria-pressed=true]').allTextContents();
    assert.equal(selected.length,2);assert.match(selected.join(' '),/ledger_events/);assert.match(selected.join(' '),/daily_results/);
    await page.goBack();await get('design').waitFor();
    await get('rule').click();
    const sink=page.getByTestId('studio-sink-datasource-select');
    await sink.waitFor();
    assert.equal(await sink.inputValue(),'5');
    assert.equal(await page.getByRole('button',{name:'channel',exact:true}).getAttribute('aria-pressed'),'true');
    await page.goBack();await get('design').waitFor();
    assert.ok(await get('rule').isDisabled());
    await get('monitor').click();
    await page.getByTestId('jobs-new-btn').waitFor();
    assert.equal(await page.getByRole('dialog').count(),0);
    await page.getByTestId('return-design').click();await get('design').waitFor();
    input.version++;
    await get('design').locator('.stream-head button').last().click();
    await page.waitForFunction(()=>document.querySelector('[data-testid=stream-input]')?.value==='');
    assert.ok(await get('prepare').isDisabled());
    await screen('stale');
    if(locale==='en' && width===1366){
      await page.locator('[data-testid=offline-page] header button').first().click();
      await page.keyboard.press('Control+k');
      await page.getByTestId('command-palette-input').fill('Streaming integration');
      await page.getByTestId('cmd-item-nav-integration').click();
      await get('design').waitFor();
      assert.equal(page.url(),dest);
      actor.permissions=permissions.filter(p=>!p.startsWith('button:')&&!p.endsWith(':launch'));
      await page.reload();await get('input').waitFor();
      assert.ok(await get('input').isDisabled());
      assert.equal(await get('prepare').count(),0);
      assert.equal(await get('rule').count(),0);
      assert.equal(await get('save').count(),0);
      actor.permissions=permissions.filter(p=>p!=='datasources:datasource:view');
      await page.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
      await get('tab').waitFor({state:'detached'});
      assert.equal(await get('design').count(),0);
      actor.permissions=[...permissions,'scheduler:task:publish','button:scheduler:task:publish','scheduler:lineage:view'];
      const script='INSERT INTO sample.qa_result SELECT * FROM sample.qa_input';
      data['/offline-tasks']=[{id:6,code:'qa65_publish',state:'DRAFT',revision:2,publishedNo:0,nextFire:null,
        draft:{name:'QA publication',folderId:0,owner:'synthetic',type:'DORIS_SQL',datasourceId:85,script,zone:'Asia/Taipei',cron:'0 0 * * * *',
        priority:5,timeoutSeconds:300,maxRetries:0,retrySeconds:60,exponential:false,maxParallel:1,idempotent:false,
        params:{},description:'',tags:'',edges:[],confirmed:true}}];
      data['/offline-tasks/sources']=[{id:85,type:'DORIS_SQL',database:'sample',name:'QA sandbox',availability:'MAPPED',physicalClusterId:'QA'}];
      data['/offline-tasks/instances']=['QUEUED','DISPATCHED','RUNNING','SUCCESS'].map((state,i)=>({
        id:41+i,taskId:6,versionNo:1,slot:'CRON',batchId:null,state,attemptNo:i?1:0,
        bizTime:Date.UTC(2026,0,1),createdAt:Date.UTC(2026,0,1),updatedAt:Date.UTC(2026,0,1,0,i),
        reason:i===3?'affectedRows=2':null,
      }));
      await page.goto(url);
      await page.getByRole('button',{name:/qa65_publish #6/}).first().click();
      const publish=page.getByRole('button',{name:'Publish',exact:true}).first();
      await publish.click();
      const modal=page.getByRole('dialog');
      await modal.getByText(/sample.qa_result/).waitFor();
      assert.match(await modal.innerText(),/sample.qa_input/);
      assert.match(await modal.innerText(),/device time[\s\S]* · GMT/);
      await screen('confirm');
      await page.keyboard.press('Escape');assert.equal(mockRejections,0);
      await publish.click();await page.getByTestId('confirm-dialog-confirm').click();
      const alert=page.getByTestId('offline-action-error');
      await alert.waitFor();
      assert.ok((await alert.innerText()).includes(requestId));
      assert.doesNotMatch(await page.locator('body').innerText(),/sensitive-driver/);
      await page.locator('[data-testid=offline-page] header button').last().click();
      await page.getByRole('button',{name:'Operations',exact:true}).first().click();
      await page.getByRole('button',{name:'Instances',exact:true}).first().click();
      const table=page.locator('.bd-runs');await table.waitFor();
      assert.match(await table.innerText(),/Run summary[\s\S]*Queued[\s\S]*Dispatched[\s\S]*Running[\s\S]*Affected rows 2/i);
      assert.ok((await alert.innerText()).includes(requestId));assert.equal(mockRejections,1);
      await screen('receipt');
      console.log('command palette, read-only, revocation, isolated POST denial and phase summaries OK');
    }
    assert.deepEqual(failures,[]);assert.deepEqual(writes,[]);
    console.log(locale,width,'route, SQL, mapping, save, restore, launch form, rule, monitor, stale OK');
  }catch(e){
    console.error(page.url(),failures,writes,(await page.locator('body').innerText()).slice(-460));
    await screen('error');throw e;
  }finally{await page.close()}
}
const browser=await chromium.launch({channel:'msedge',headless:true});
try{
  for(const locale of process.argv.length>2?process.argv.slice(2):['zh-TW','zh-CN','en','ja']){
    for(const width of [375,1366])await exercise(browser,locale,width);
  }
}finally{await browser.close()}
