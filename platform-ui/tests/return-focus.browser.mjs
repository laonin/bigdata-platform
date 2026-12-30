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
    const [,locale,,tag,run,expected]=spec;
    await page.getByRole('button',{name:/qa62_identity #6209/}).first().click();
    const button=page.getByRole('button',{name:run,exact:true}).first();
    const editor=page.locator('.cm-content').first();
    await editor.waitFor();
    assert.equal(await editor.innerText(),script);
    assert.ok(await button.isEnabled());
    await button.focus();await button.press('Enter');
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
