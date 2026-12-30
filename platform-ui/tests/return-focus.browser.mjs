import assert from 'node:assert/strict';

const origin='http://127.0.0.1:56472';
const variants=[
  [1366,'zh-TW','dark','wide','試跑','受信任的資料來源','已更新作業清單'],
  [375,'zh-TW','dark','phone','試跑','受信任的資料來源','已更新作業清單'],
  [1366,'en','light','desktop','Test run','trusted data source','Job list updated'],
  [375,'ja','light','ja','試行','信頼済み','ジョブ一覧を更新しました'],
  [1366,'zh-CN','dark','cn','试跑','受信任的数据源','已更新作业列表'],
];

async function guard(page,respond){
  assert.equal(new URL(page.url()).origin,origin);
  page.setDefaultTimeout(8000);
  const unexpected=[];
  await page.route('**/api/v1/**',async route=>{
    const req=route.request(),url=new URL(req.url());
    if(url.origin!==origin)return route.abort();
    const path=url.pathname.slice('/api/v1'.length);
    if(await respond(req.method(),path,route))return;
    if(req.method()==='GET')return route.continue();
    unexpected.push(path);
    return route.abort();
  });
  return unexpected;
}

async function open(page,[width,locale,theme],path){
  await page.setViewportSize({width,height:width===375?812:768});
  await page.evaluate(([l,t])=>{
    localStorage.setItem('bdp.console.locale',l);
    localStorage.setItem('bdp-theme',t);
  },[locale,theme]);
  await page.goto(origin+path,{waitUntil:'domcontentloaded'});
}
async function focused(loc){
  await loc.page().waitForFunction(n=>document.activeElement===n,await loc.elementHandle(),{timeout:2500});
}
const fits=async page=>assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));

// The preflight button cannot reach a Worker. Only an intercepted synthetic task exists.
export async function identity(page,shot){
  const script='SELECT 62 AS retained_sql';
  const task={id:6209,code:'qa62_identity',revision:1,publishedNo:0,state:'DRAFT',nextFire:null,
    draft:{name:'StarRocks QA',folderId:0,owner:'qa',type:'STARROCKS_SQL',datasourceId:6208,script,
      cron:'0 0 0 * * ?',zone:'Asia/Taipei',priority:1,timeoutSeconds:60,maxRetries:0,retrySeconds:60,
      exponential:false,maxParallel:1,idempotent:false,params:{},description:'',tags:'',edges:[],confirmed:true}};
  const source={id:6208,name:'qa62',type:'STARROCKS_SQL',database:'qa62',physicalClusterId:'lab62',availability:'MAPPED'};
  const base='/offline-tasks';
  let calls=0;
  const writes=await guard(page,async(method,path,route)=>{
    if(method==='GET' && [base,base+'/folders',base+'/sources',base+'/6209/versions'].includes(path)){
      const data=path===base?[task]:path.endsWith('sources')?[source]:path.endsWith('folders')?[{id:0,name:'QA',parentId:-1}]:[];
      await route.fulfill({json:{success:true,data}});return true;
    }
    if(method==='POST' && path===base+'/6209/testrun'){
      calls++;
      await new Promise(done=>setTimeout(done,160));
      await route.fulfill({status:403,json:{success:false,code:'CLUSTER_IDENTITY_UNAVAILABLE',message:'driver-detail'}});return true;
    }
    return false;
  });
  for(const spec of variants){
    await open(page,spec,base);
    const [,locale,,tag,,expected]=spec;
    const run={'zh-TW':'執行已存全稿','zh-CN':'执行已存全稿',en:'Run saved script',ja:'保存済み全文を実行'}[locale];
    await page.getByRole('button',{name:/qa62_identity #6209/}).first().click();
    const button=page.getByRole('button',{name:run,exact:true}).first();
    const editor=page.locator('.cm-content').first();
    await editor.waitFor();
    assert.equal(await editor.innerText(),script);
    assert.ok(await button.isEnabled());
    await editor.press('Control+a');
    await button.focus();await button.press('Enter');
    const submit=page.getByTestId('confirm-dialog-confirm');
    await submit.waitFor();
    assert.ok(await submit.isDisabled());
    await page.getByTestId('confirm-dialog-overlay').getByRole('checkbox').check();
    await submit.click();
    const alert=page.getByTestId('offline-action-error');
    await alert.waitFor();
    await focused(button);
    assert.ok((await alert.innerText()).includes(expected));
    assert.ok(!(await page.locator('body').innerText()).includes('driver-detail'));
    assert.equal(await editor.innerText(),script);
    await fits(page);
    await page.waitForTimeout(220);
    await focused(button);
    await shot('r62-identity-'+tag);
    console.log(locale,'403 diagnostic localized, SQL and keyboard retained');
  }
  assert.equal(calls,variants.length);
  assert.deepEqual(writes,[]);
}

export async function flow(page,shot){
  let pause,reads=0;
  const writes=await guard(page,async(method,path,route)=>{
    if(method==='GET' && path==='/jobs' && pause){
      reads++;
      await pause;
      await route.continue();
      return true;
    }
    return false;
  });
  const get=id=>page.getByTestId(id);
  const update=get('binding-draft').locator('button');
  const prepare=get('prepare-feature-job'),name=page.locator('#job-name');
  const chosen=page.locator('.job-drawer [aria-pressed=true]');
  for(const spec of variants){
    await open(page,spec,'/features');
    const [,locale,,tag,,,updated]=spec;
    await get('features-tab-studio').click();
    await page.getByRole('button',{name:/^fx_multi /}).click();
    await get('fx-qualifier').press('End');
    await prepare.waitFor();
    for(const move of [false,true]){
      let release;
      pause=new Promise(done=>{release=done});
      const before=reads;
      await update.focus();await update.press('Enter');
      await get('binding-draft').locator('[aria-busy=true]').waitFor();
      await focused(update);
      await update.press('Enter');
      if(move)await get('fx-qualifier').focus();
      await page.waitForTimeout(120);
      release();
      await get('binding-draft').getByText(updated,{exact:true}).waitFor();
      pause=undefined;
      assert.equal(reads,before+1);
      await focused(move?get('fx-qualifier'):update);
      if(!move)await shot('r62-update-'+tag);
    }
    await prepare.press('Enter');
    await name.waitFor();
    assert.equal(await chosen.count(),2);
    await name.fill('QA_RETURN_R62');
    await page.goBack();
    await get('feature-jobs-link').waitFor();
    assert.equal(await get('fx-qualifier').inputValue(),'usd_rate');
    await page.goForward();
    await get('jobs-new-btn').press('Enter');
    assert.equal(await name.inputValue(),'QA_RETURN_R62');
    assert.equal(await chosen.count(),2);
    const labels=(await chosen.allInnerTexts()).join(' ');
    assert.match(labels,/#92/);assert.match(labels,/#5 /);
    await get('jobs-cancel').press('Enter');
    await get('confirm-dialog-confirm').waitFor();
    const controls=get('confirm-dialog-overlay').locator('button');
    const names=await controls.evaluateAll(xs=>xs.map(x=>x.ariaLabel||x.innerText));
    assert.equal(new Set(names).size,3);
    await focused(controls.nth(1));
    await fits(page);await shot('r62-dialog-'+tag);
    await page.keyboard.press('Escape');
    await get('confirm-dialog-confirm').waitFor({state:'hidden'});
    assert.equal(await name.inputValue(),'QA_RETURN_R62');
    await get('jobs-cancel').press('Enter');
    await focused(controls.nth(1));
    await page.keyboard.press('Tab');
    await focused(get('confirm-dialog-confirm'));
    await page.keyboard.press('Enter');
    await get('jobs-drawer-overlay').waitFor({state:'hidden'});
    await focused(get('jobs-new-btn'));
    const back=get('return-to-feature');
    await back.waitFor();await fits(page);
    await shot('r62-discard-'+tag);
    await get('jobs-new-btn').press('Enter');
    assert.notEqual(await name.inputValue(),'QA_RETURN_R62');
    assert.equal(await chosen.count(),0);
    await get('jobs-cancel').press('Enter');
    await back.press('Enter');
    await focused(prepare);
    assert.equal(await get('fx-qualifier').inputValue(),'usd_rate');
    await get('feature-jobs-link').click();
    await get('jobs-new-btn').waitFor();
    assert.equal(await back.count(),0);
    console.log(locale,'history, clear, focus OK',names.join('/'));
  }
  assert.deepEqual(writes,[]);
}

// Simulate an empty second environment entirely in this tab. No writes or configuration changes.
export async function scope(page){
  let deny=false,policy;
  const writes=await guard(page,async(method,path,route)=>{
    if(method!=='GET')return false;
    if(path==='/environments'){
      const response=await route.fetch(),json=await response.json();
      json.data.push({id:6262,envCode:'empty62',envName:'QA 62',status:'ACTIVE'});
      await route.fulfill({response,json});return true;
    }
    if(route.request().headers()['x-bdp-environment']==='empty62'){
      await route.fulfill({json:{success:true,data:path==='/auth/me'?policy:[]}});
      return true;
    }
    if(path==='/auth/me'){
      const response=await route.fetch(),json=await response.json();
      policy=json.data;
      if(deny)json.data.permissions=json.data.permissions.filter(p=>!p.endsWith('jobs:job:launch'));
      await route.fulfill({response,json});return true;
    }
    return false;
  });
  const get=id=>page.getByTestId(id),back=get('return-to-feature'),add=get('jobs-new-btn');
  const env=get('header-env-switcher'),name=page.locator('#job-name');
  for(const mode of ['permission','environment']){
    await open(page,variants[0],'/features');
    await get('features-tab-studio').click();
    await page.getByRole('button',{name:/^fx_multi /}).click();
    await get('fx-qualifier').press('End');
    await get('prepare-feature-job').click();
    await name.fill('R62_scoped');
    await page.goBack();await get('feature-jobs-link').waitFor();
    await page.goForward();await back.waitFor();
    if(mode==='permission'){
      deny=true;
      await page.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
      await add.waitFor({state:'hidden'});
      await back.waitFor({state:'hidden'});
      deny=false;
      await page.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
    }else{
      await env.selectOption('empty62');
      await back.waitFor({state:'hidden'});
      await add.waitFor();
      assert.equal(await env.inputValue(),'empty62');
      assert.ok(!(await page.locator('main').innerText()).includes('R62_scoped'));
      await env.selectOption('default');
    }
    await add.waitFor();
    await add.click();
    assert.equal(await back.count(),0);
    assert.notEqual(await name.inputValue(),'R62_scoped');
    assert.equal(await page.locator('.job-drawer [aria-pressed=true]').count(),0);
    await get('jobs-cancel').click();
    console.log(mode,'origin and job draft removed on scope change');
  }
  assert.deepEqual(writes,[]);
}
