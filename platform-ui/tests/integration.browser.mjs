// Offline browser verification. Fulfil every request locally, including the initial document.
import {createRequire} from 'node:module';
import assert from 'node:assert/strict';
import {fileURLToPath} from 'node:url';
import {mkdirSync} from 'node:fs';
import {randomInt} from 'node:crypto';
const {chromium}=createRequire(import.meta.url)(process.env.BDP_PW||'playwright');
const dist=fileURLToPath(new URL('../dist/',import.meta.url));
const shots=fileURLToPath(new URL('../../target/stream-shots/',import.meta.url));
mkdirSync(shots,{recursive:true});
// Synthetic origin only. No server or open socket, including for static files.
const origin='http://127.0.0.1:'+randomInt(49152,65536);
const url=origin+'/offline-tasks';
console.log('Intercepted origin',origin);
const dest=url+'?view=integration';
const asset=(id,type,code)=>({
  id,datasourceCode:code,datasourceName:code,datasourceType:type,environmentId:2,clusterId:id+1,
  clusterCode:'qa_'+type,tableName:code,eventFormat:'flat-json',version:1,status:'ACTIVE',physicalVerified:true,
  schemaMetadata:{fields:{user_id:'LONG',channel:'STRING',amount:'DECIMAL'}},candidateDimensions:['user_id','channel'],
  connectionConfig:{},storageBinding:{},
});
const labels={
  'zh-TW':{integration:'實時集成',publish:'發佈',local:'預計觸發時間（裝置時區）',ops:'調度運維',instances:'週期實例',
    header:'執行摘要',queued:'排隊中',sent:'已派發，等待回報',running:'執行中',affected:'紀錄值 · 異動 2 列',unknown:'查詢與產出列數未知'},
  'zh-CN':{integration:'实时集成',publish:'发布',local:'预计触发时间（设备时区）',ops:'调度运维',instances:'周期实例',
    header:'执行摘要',queued:'排队中',sent:'已派发，等待回报',running:'运行中',affected:'记录值 · 变更 2 行',unknown:'查询与产出行数未知'},
  en:{integration:'Streaming integration',publish:'Publish',local:'Scheduled triggers in device time',ops:'Operations',instances:'Instances',
    header:'Run summary',queued:'Queued',sent:'Dispatched, awaiting report',running:'Running',affected:'Recorded · Affected rows 2',unknown:'Query and output counts unknown'},
  ja:{integration:'リアルタイム連携',publish:'公開',local:'実行予定（端末の時刻）',ops:'運用管理',instances:'実行履歴',
    header:'実行概要',queued:'キュー',sent:'割り当て済み、報告待ち',running:'実行中',affected:'記録値 · 更新 2 行',unknown:'検索件数・出力件数は不明'}
};
async function exercise(browser,locale,width){
  const copy=labels[locale];
  assert.ok(copy,locale);
  const page=await browser.newPage({viewport:{width,height:width===375?812:768},hasTouch:width===375,serviceWorkers:'block'});
  page.setDefaultTimeout(6500);
  const failures=[],writes=[];
  let mockRejections=0,testingPublish=false;
  const requestId='00000000-0000-4000-8000-000000006501';
  const get=key=>page.getByTestId('stream-'+key);
  const screen=async name=>page.screenshot({path:shots+locale+'-'+width+'-'+name+'.png',animations:'disabled'});
  page.on('pageerror',error=>failures.push(error.message));
  const input=asset(92,'KAFKA','ledger_events'),output=asset(5,'DORIS_SINK','daily_results');
  const alternative=asset(80,'KAFKA','orders');
  const assets=[alternative,input,asset(4,'HBASE_SINK','feature_values'),output,asset(85,'DORIS','offline_only')];
  const capabilities=['jobs:job:launch','features:feature:draft','scheduler:task:create','scheduler:task:edit'];
  const permissions=['menu:scheduler','tab:scheduler:task','scheduler:task:view','tab:scheduler:instance','scheduler:instance:view',
    'menu:jobs','tab:jobs:job','jobs:job:view','menu:features','tab:features:feature','features:feature:view',
    'menu:datasources','tab:datasources:datasource','datasources:datasource:view',...capabilities.flatMap(x=>[x,'button:'+x])];
  const actor={id:1,status:'ACTIVE',username:'synthetic',displayName:'Design QA',role:'DATA_DEVELOPER',permissions};
  const data={'/auth/me':actor,'/auth/csrf':{},'/environments':[{id:2,envCode:'sandbox',envName:'Sandbox',defaultEnv:true,status:'ACTIVE'}],
    '/datasources':assets,'/offline-tasks/runtime':{enabled:false}};
  await page.route('**/*',route=>{
    const req=route.request(),path=new URL(req.url()).pathname;
    if(new URL(req.url()).origin!==origin){failures.push('Unexpected request origin');return route.abort()}
    if(req.method()==='POST' && testingPublish){
      if(path==='/api/v1/offline-tasks/preview')return route.fulfill({json:{success:true,data:{fires:[Date.UTC(2026,0,1,0,0),Date.UTC(2026,0,1,1,0)]}}});
      if(path==='/api/v1/offline-tasks/lineage')return route.fulfill({json:{success:true,data:{
        inputs:[{database:'sample',table:'qa_input'}],outputs:[{database:'sample',table:'qa_result'}],warnings:[]}}});
      if(path==='/api/v1/offline-tasks/6/publish'){
        if(new URL(req.url()).searchParams.get('revision')!=='2')failures.push('Wrong publish revision');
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
    const dialog=page.getByRole('dialog');
    const confirm=page.getByTestId('confirm-dialog-confirm');
    const cancel=page.getByTestId('confirm-dialog-cancel');
    const press=button=>width===375?button.tap():button.click();
    const chosen=()=>get('design').locator('.stream-row input:checked').evaluateAll(nodes=>nodes.map(n=>n.value));
    const checkDesign=async (name,source,fields)=>{
      assert.equal(await get('name').inputValue(),name);
      assert.equal(await get('input').inputValue(),source);
      assert.equal(await get('output').inputValue(),'5');
      assert.deepEqual(await chosen(),fields);
    };
    // R96 retains the old selection until the user explicitly accepts losing mappings.
    await checkDesign('QA Ledger','92',['channel']);
    await get('name').fill('Ledger WIP');
    const switchSource=async()=>{
      await get('input').selectOption('80');
      await dialog.waitFor();
      assert.match(await dialog.locator('#confirm-dialog-description').innerText(),/#92 v1 → #80 v1[\s\S]*channel/);
      await checkDesign('Ledger WIP','92',['channel']);
    };
    await switchSource();
    await screen('switch');
    await press(cancel);
    await dialog.waitFor({state:'hidden'});
    await checkDesign('Ledger WIP','92',['channel']);
    assert.ok(await get('save').isEnabled());
    await screen('kept');
    await switchSource();
    await press(confirm);
    await dialog.waitFor({state:'hidden'});
    await checkDesign('Ledger WIP','80',[]);
    assert.ok(!await mapping.isChecked());
    for(const action of ['save','prepare','rule'])assert.ok(await get(action).isDisabled(),action);
    await screen('cleared');
    const other=get('design').locator('input[value="user_id"]');
    await press(other);
    await checkDesign('Ledger WIP','80',['user_id']);
    for(const action of ['save','prepare','rule'])assert.ok(await get(action).isEnabled(),action);
    await screen('remapped');
    // R119: same source/version, different type. A refresh cannot silently approve it.
    const refreshAssets=async()=>{
      await press(get('design').locator('.stream-main .stream-head button'));
      await page.waitForFunction(()=>!document.querySelector('.stream-main .stream-head button').disabled);
      await get('input').waitFor();
    };
    alternative.schemaMetadata.fields.user_id='STRING';
    await refreshAssets();
    await get('repair-user_id').waitFor();
    assert.match(await get('repair').innerText(),/user_id · LONG → STRING/);
    await checkDesign('Ledger WIP','80',['user_id']);
    for(const action of ['save','prepare','rule'])assert.ok(await get(action).isDisabled(),action);
    await get('repair').scrollIntoViewIfNeeded();
    await screen('type-change');
    alternative.schemaMetadata.fields.user_id='LONG';
    await refreshAssets();
    await get('repair').waitFor({state:'detached'});
    await checkDesign('Ledger WIP','80',['user_id']);
    for(const action of ['save','prepare','rule'])assert.ok(await get(action).isEnabled(),action);
    await get('open').click();await page.getByRole('dialog').waitFor();
    await page.keyboard.press('Escape');await page.getByRole('dialog').waitFor({state:'hidden'});
    assert.equal(await get('input').inputValue(),'80');
    await checkDesign('Ledger WIP','80',['user_id']);
    await get('open').click();await press(confirm);
    await dialog.waitFor({state:'hidden'});
    await checkDesign('QA Ledger','92',['channel']);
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
    await refreshAssets();
    await page.waitForFunction(()=>document.querySelector('[data-testid=stream-input]')?.value==='');
    assert.ok(await get('prepare').isDisabled());
    assert.match(await get('design').locator('.stream-pair .stream-problem').innerText(),/#92 .*v1 → v2/);
    assert.equal(await get('output').inputValue(),'5');
    await screen('stale');
    {
      await page.locator('[data-testid=offline-page] header button').first().click();
      await page.keyboard.press('Control+k');
      await page.getByTestId('command-palette-input').fill(copy.integration);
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
      testingPublish=true;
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
      const publish=page.getByRole('button',{name:copy.publish,exact:true}).first();
      await publish.click();
      const modal=dialog;
      await modal.getByText(/sample\.qa_result/).waitFor();
      assert.match(await modal.innerText(),/#6 · r2 · qa65_publish/);
      assert.match(await modal.innerText(),/sample\.qa_input/);
      const triggers=modal.locator('[aria-live=polite]').filter({hasText:copy.local});
      await triggers.locator('span').filter({hasText:' · GMT'}).nth(1).waitFor();
      assert.ok((await triggers.innerText()).includes(copy.local+' · '));
      assert.equal((await triggers.innerText()).match(/ · GMT/g)?.length,2);
      await screen('confirm');
      await page.keyboard.press('Escape');await modal.waitFor({state:'hidden'});
      assert.equal(mockRejections,0);
      await publish.click();await modal.getByText(/sample\.qa_result/).waitFor();
      assert.equal(mockRejections,0);
      await press(confirm);
      const alert=page.getByTestId('offline-action-error');
      const checkDenial=async()=>{
        await alert.getByText(requestId,{exact:true}).waitFor();
        assert.match(await alert.innerText(),/#6 r2 .*403/);
        assert.ok((await alert.innerText()).includes(requestId));
        assert.doesNotMatch(await page.locator('body').innerText(),/sensitive-driver/);
        assert.equal(mockRejections,1);
      };
      await checkDenial();
      const refresh=page.locator('[data-testid=offline-page] > header button').last();
      const catalog=page.waitForResponse(r=>r.url()===origin+'/api/v1/offline-tasks' && r.request().method()==='GET');
      await press(refresh);
      assert.equal((await catalog).status(),200);
      await page.waitForFunction(()=>!document.querySelector('[data-testid=offline-page] > header button:last-child').disabled);
      await checkDenial();
      await screen('refreshed');
      await page.getByRole('button',{name:copy.ops,exact:true}).first().click();
      await page.getByRole('button',{name:copy.instances,exact:true}).first().click();
      const table=page.locator('.bd-runs');await table.waitFor();
      // The instance pager orders by descending ID. Verify the summary on its own run.
      const heading=table.locator('thead th').last();
      assert.equal(await heading.textContent(),copy.header);
      if(width===1366)assert.ok(await heading.isVisible());
      const rows=table.locator('tbody tr');
      await rows.nth(3).waitFor();
      assert.deepEqual(await rows.locator('td:first-child button').allTextContents(),['#44','#43','#42','#41']);
      for(const [id,state,summary] of [[44,'SUCCESS',copy.affected],[43,'RUNNING',copy.running],
        [42,'DISPATCHED',copy.sent],[41,'QUEUED',copy.queued]]){
        const row=rows.filter({has:page.getByRole('button',{name:'#'+id,exact:true})});
        assert.equal(await row.locator('td').nth(2).innerText(),state);
        const brief=row.locator('td').last();
        assert.ok(await brief.isVisible());
        if(id===44){
          assert.equal(await brief.locator('strong').innerText(),summary);
          assert.equal(await brief.locator('span').innerText(),copy.unknown);
        }else assert.equal(await brief.innerText(),summary);
      }
      // R99 scopes the rejection to the original editor, including after a refresh.
      assert.equal(await alert.count(),0);
      assert.ok(!(await page.locator('body').innerText()).includes(requestId));
      assert.equal(mockRejections,1);
      await screen('instances');
      await press(page.locator('[data-testid=offline-page] > header button').first());
      await checkDenial();
      await screen('receipt');
      console.log(locale,width,'palette, read-only, revocation, cancel=0, publish r2=1 (403), refresh, scoped receipt and summaries OK');
    }
    assert.deepEqual(failures,[]);assert.deepEqual(writes,[]);
    console.log(locale,width,'PASS route, SQL, save, cancel, switch, remap, type drift, restore, launch form, rule, monitor, stale, unexpected writes=0');
  }catch(e){
    console.error(page.url(),failures,writes,(await page.locator('body').innerText()).slice(-460));
    await screen('error');throw e;
  }finally{await page.close()}
}
const browser=await chromium.launch({channel:'msedge',headless:true,
  args:['--disable-background-networking','--disable-component-update','--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1']});
try{
  console.log('Edge',browser.version());
  for(const locale of process.argv.length>2?process.argv.slice(2):['zh-TW','zh-CN','en','ja']){
    for(const width of [375,1366])await exercise(browser,locale,width);
  }
}finally{await browser.close()}
