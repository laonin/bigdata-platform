// R142, adapted from R137 c14dae8: synthetic page state only. Static transport follows r107/lab.mjs.
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {once} from 'node:events';
import {createHash} from 'node:crypto';
import {readFileSync,writeFileSync,mkdirSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import {createRequire} from 'node:module';

const {chromium}=createRequire(import.meta.url)(process.env.BDP_PW || 'playwright');
const dist=new URL('../../../platform-ui/dist/',import.meta.url);
const phase=process.argv[2];
assert(['before','after','extra'].includes(phase));
const after=phase!=='before';
const out=new URL('./evidence/'+phase+'/',import.meta.url);
const entry=readFileSync(new URL('index.html',dist),'utf8').match(/src="\/(assets\/index-[\w-]+\.js)"/)[1];
const sha256=createHash('sha256').update(readFileSync(new URL(entry,dist))).digest('hex');
assert(readFileSync(new URL('index.html',dist),'utf8').includes(entry));
mkdirSync(out,{recursive:true});
const file=p=>p==='/admin'?'index.html':/^\/assets\/[\w.-]+\.(js|css)$/.test(p)?p.slice(1):null;
const server=createServer((req,res)=>{
  const path=file(req.url);
  if(req.method!=='GET'||!path)return res.writeHead(404).end();
  res.setHeader('Content-Type',({js:'text/javascript',css:'text/css',html:'text/html'})[path.split('.').at(-1)]);
  res.end(readFileSync(new URL(path,dist)));
});
const host='127.0.0.1';
server.listen({host,port:0,exclusive:true});
await once(server,'listening');
const port=server.address().port, origin='http://'+host+':'+port;
const report={phase,entry,sha256,port,node:process.version,cases:[],errors:[]};
const ok=data=>({json:{success:true,data}});
const base=['ops:components','jobs:job','datasources:datasource','admin:cluster','admin:environment']
  .flatMap(g=>['menu:'+g.split(':')[0],'tab:'+g,g+':view']);
const actions=['admin:cluster:manage','admin:environment:manage','admin:cluster:test'].flatMap(p=>[p,'button:'+p]);
function fixture(env,state){
  const permissions=state.reduced||env!=='a'?base:[...base,...actions];
  const environmentId=state.envs.find(e=>e.envCode===env).id;
  const cluster={id:10+environmentId,clusterType:'KAFKA',clusterCode:'qa-'+env,clusterName:'QA Kafka '+env,
    environmentId,environmentCode:env,healthStatus:'UP',status:'ACTIVE',configVersion:3,optVersion:7,
    defaultCluster:false,secretKeys:[],secretConfig:{},connectionConfig:{bootstrapServers:env+'.invalid:9092'}};
  return {
    '/auth/me':{id:137,username:'qa137',displayName:'QA',role:'OPERATOR',status:'ACTIVE',permissions},
    '/auth/csrf':{},'/environments':state.envs,'/clusters':[cluster],['/clusters/'+cluster.id]:cluster,
    '/cluster-plugins':[{typeCode:'KAFKA',displayName:'Kafka',category:'STREAM',experimental:false,
      supportedDeploymentModes:[],capabilities:[],connectionSchema:{type:'object',required:['bootstrapServers'],
      properties:{bootstrapServers:{type:'string',title:'Bootstrap servers'}}},secretSchema:{properties:{}}}],
    '/jobs':[],'/datasources':[],'/ops/providers':[],'/ops/components':[]
  };
}
const labels={
  'zh-TW':['編輯','關閉','連通性測試失敗','切換至此環境','重新整理','環境清單尚未同步','關閉視窗不會取消','上一筆變更'],
  'zh-CN':['编辑','关闭','连通性测试失败','切换至此环境','刷新','环境列表尚未同步','关闭窗口不会取消','上一项更改'],
  en:['Edit','Close','Connectivity test failed','Switch Here','Refresh','The environment list is out of date','Closing this window','A previous change'],
  ja:['編集','閉じる','接続テストに失敗しました','この環境へ切替','再読み込み','環境一覧の更新が必要','画面を閉じても','前の変更']
};
async function test(name,width,locale='zh-TW'){
  const outcome={
    'zh-TW':['環境 b 已儲存。','無法確認環境 b 已儲存'],
    'zh-CN':['环境 b 已保存。','无法确认环境 b 已保存'],
    en:['Environment b was saved.','Could not confirm the save for environment b.'],
    ja:['環境 b を保存しました。','環境 b の保存を確認できません。']
  }[locale];
  const [editLabel,closeLabel,failed,switchLabel,refresh,pending,background,other]=labels[locale];
  const mobile=width===375;
  const ctx=await browser.newContext({offline:true,serviceWorkers:'block',locale,
    timezoneId:'Asia/Taipei',viewport:{width,height:mobile?812:768},isMobile:mobile,hasTouch:mobile});
  const page=await ctx.newPage();
  page.setDefaultTimeout(12000);
  const run={name,width,locale,events:[],writes:[],shots:[]};
  report.cases.push(run);
  const state={envs:['a','b','c'].map((envCode,i)=>({id:i+2,envCode,envName:'QA '+envCode,
    status:'ACTIVE',defaultEnv:!i,optVersion:7}))};
  const gate=Promise.withResolvers(),list=Promise.withResolvers();
  const race=name.startsWith('list-');
  page.on('pageerror',err=>report.errors.push(err.message));
  await ctx.route('**/*',async route=>{
    const req=route.request(),u=new URL(req.url()),method=req.method();
    const scope=req.headers()['x-bdp-environment'],env=scope||'a', path=u.pathname.slice(7);
    if(u.origin===origin && method==='GET' && file(u.pathname)){
      const res=await fetch(origin+u.pathname,{redirect:'error'});
      return route.fulfill({contentType:res.headers.get('content-type'),body:Buffer.from(await res.arrayBuffer())});
    }
    if(u.origin===origin && u.pathname.startsWith('/api/v1/')){
      const data=fixture(env,state);
      if(method==='GET' && Object.hasOwn(data,path)){
        if(race && path==='/environments' && state.hold){
          state.hold=false;
          run.events.push('GET list held');
          await list.promise;
          if(name==='list-failed'){
            run.events.push('GET list 503');
            return route.fulfill({status:503,json:{success:false,message:'QA list unavailable'}});
          }
          run.events.push('GET list 200 '+state.envs[1].status);
        }
        run.events.push((scope||'global')+' GET '+path+(path==='/auth/me'?' '+(data[path].permissions===base?'view':'manage'):''));
        return route.fulfill(ok(data[path]));
      }
      if(name.startsWith('probe-') && scope==='a' && method==='POST' && path==='/clusters/12/test-connection'){
        run.writes.push({scope,method,path,query:u.search});
        run.events.push('probe held');
        await gate.promise;
        run.events.push('probe mock released');
        if(name==='probe-error')return route.fulfill({status:503,json:{success:false,message:'QA probe unavailable'}});
        return route.fulfill(ok({reachable:true,fencedCollision:false,healthStatus:'UP',clusterStatus:'ACTIVE',
          clusterType:'KAFKA',message:'QA probe A',latencyMs:5}));
      }
      if(!scope && method==='PUT' && path==='/environments/3'){
        const body=req.postDataJSON();
        run.writes.push({scope:scope||'global',method,path,body});
        run.events.push('PUT b held');
        await gate.promise;
        if(name==='late-conflict'){
          run.events.push('PUT b 409');
          return route.fulfill({status:409,json:{success:false,message:'QA version conflict'}});
        }
        Object.assign(state.envs[1],body,{optVersion:8});
        state.hold=race;
        run.events.push('PUT b 200');
        return route.fulfill(ok(state.envs[1]));
      }
    }
    report.errors.push([method,u.pathname]);
    return route.abort();
  });
  const tid=id=>page.getByTestId(id), click=l=>mobile?l.tap():l.click();
  const paint=()=>page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()))));
  const shot=async label=>{
    if(after)assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0);
    const filename=(locale==='zh-TW'?'':locale+'-')+width+'-'+name+'-'+label+'.png';
    await page.screenshot({path:fileURLToPath(new URL(filename,out)),animations:'disabled'});
    run.shots.push(filename);
  };
  await page.addInitScript(lang=>localStorage.setItem('bdp.console.locale',lang),locale);
  try{
    await page.goto(origin+'/admin');
    const reduce=async reduced=>{
      state.reduced=reduced;
      const policy=page.waitForResponse(r=>r.url().endsWith('/auth/me'));
      await page.evaluate(()=>window.dispatchEvent(new Event('bdp-policy-changed')));
      await policy;
    };
    const card=tid('admin-cluster-card-qa-a'),headerSwitch=tid('header-env-switcher');
    await card.waitFor();
    if(name.startsWith('review-')){
      await click(card);
      await click(tid('registry-detail').getByRole('button',{name:editLabel,exact:true}));
      const conn=tid('cluster-conn-bootstrapServers'),confirm=tid('confirm-dialog-overlay');
      const draft='review.invalid:9092';
      await conn.fill(draft);
      await click(tid('cluster-modal-save-btn'));
      await confirm.waitFor();
      assert.match(await confirm.innerText(),/a · KAFKA · qa-a/);
      await shot('pending');
      await reduce(name==='review-reduced');
      if(state.reduced){
        await confirm.waitFor({state:'hidden'});
        await card.waitFor();
        assert.equal(await tid('admin-cluster-create-btn').count(),0);
        assert.equal(await tid('admin-cluster-modal').count(),0);
        await click(card);
        await tid('registry-detail').waitFor();
        assert.equal(await tid('admin-cluster-verify-qa-a').count(),0);
        assert.equal(await tid('registry-detail').getByRole('button',{name:editLabel,exact:true}).count(),0);
        run.review='removed, read only';
      }else{
        await click(tid('confirm-dialog-cancel'));
        await confirm.waitFor({state:'hidden'});
        assert.equal(await conn.inputValue(),draft);
        run.review='cancel retained draft';
      }
      await shot('after');
      assert.equal(run.writes.length,0);
      run.result='CONTROL';
      console.log(width,name,run.review);
      return;
    }
    if(name.startsWith('probe-')){
      await click(card);
      const post=page.waitForRequest(r=>r.method()==='POST');
      await click(tid('admin-cluster-verify-qa-a'));
      const req=await post;
      assert.equal(new URL(req.url()).search,'?activate=true&healthOnly=true');
      const reduced=name==='probe-reduced',stale=name==='probe-switch'||reduced;
      const failure=page.getByText(failed).first(),done=page.getByText(/QA probe A/).first();
      if(stale){
        if(reduced){
          await reduce(true);
          await card.waitFor();
        }else{
          await headerSwitch.selectOption('c');
          await tid('admin-cluster-card-qa-c').waitFor();
        }
        run.events.push('read only visible');
        assert.equal(await tid('admin-cluster-create-btn').count(),0);
        if(!after)await failure.waitFor();
        run.failureBefore=await failure.isVisible();
        assert.equal(run.failureBefore,!after);
        await shot('before-release');
      }
      gate.resolve();
      if(name==='probe-same')await done.waitFor();
      if(name==='probe-error')await failure.waitFor();
      await paint();
      run.probeSuccess=await done.isVisible();
      run.failure=await failure.isVisible();
      run.text=(await page.locator('body').innerText()).slice(-380);
      await shot('after');
      assert.equal(run.writes.length,1);
      assert.equal(run.probeSuccess,name==='probe-same');
      assert.equal(await headerSwitch.inputValue(),name==='probe-switch'?'c':'a');
      assert.equal(run.failure,name==='probe-error'||(!after&&stale));
      if(stale&&!after)assert.match(run.text,/signal is aborted/);
      if(after)assert.doesNotMatch(run.text,/signal is aborted/);
      if(name==='probe-error')assert.match(run.text,/a \/ qa-a/);
      run.result=stale?(after?'FIXED':'REPRODUCED'):'CONTROL';
      console.log(width,name,run.result);
      return;
    }
    await click(tid('admin-tab-environments'));
    const dialog=page.getByRole('dialog'), input=dialog.getByPlaceholder('Staging Environment');
    const edit=async (code,value)=>{
      await click(tid('admin-env-card-'+code).getByRole('button',{name:editLabel,exact:true}));
      await input.waitFor();
      assert.equal(await dialog.getByPlaceholder('staging',{exact:true}).inputValue(),code);
      if(value)await input.fill(value);
    };
    const saved='QA b saved',draft='QA c pending';
    const updated=tid('admin-env-card-b').getByText(saved,{exact:true});
    await edit('b',saved);
    const crossing=name==='put-switch'||name==='put-reduced';
    if(race||crossing)await dialog.locator('select').selectOption('DISABLED');
    const request=page.waitForRequest(r=>r.method()==='PUT');
    await click(dialog.locator('[type=submit]'));
    await request;
    if(race){
      const late=name!=='list-serial', reduced=name==='list-reduced';
      const header=tid('header-env-switcher'), b=tid('admin-env-card-b');
      const read=page.waitForRequest(r=>r.url().endsWith('/environments'));
      gate.resolve();
      const held=await read;
      await dialog.waitFor({state:'hidden'});
      const released=page.waitForResponse(r=>r.request()===held);
      const release=async()=>{
        list.resolve();
        await released;
        if(!after)await page.getByText(saved+' (b)',{exact:true}).waitFor();
        await paint();
      };
      if(after){
        assert.equal(await header.locator('option[value=b]').count(),0);
        assert.equal(await b.count(),0);
        await tid('env-refresh-pending').filter({hasText:pending}).waitFor();
        await shot('pending');
        if(name==='list-failed'){
          await release();
          await page.getByText('QA list unavailable').waitFor();
          assert.equal(await header.locator('option[value=b]').count(),0);
          assert.equal(await b.count(),0);
          await shot('failed');
          await click(tid('admin-environments-panel').getByRole('button',{name:refresh,exact:true}));
          await b.getByText('DISABLED',{exact:true}).waitFor();
          assert.equal(await tid('env-refresh-pending').count(),0);
          assert.equal(run.writes.length,1);
          await shot('retried');
          run.result='CONTROL';
          console.log(width,name,run.result);
          return;
        }
      }
      if(!late){
        await release();
        await b.getByText('DISABLED',{exact:true}).waitFor();
      }
      if(reduced){
        await reduce(true);
        await tid('admin-environments-panel').waitFor({state:'hidden'});
        await card.waitFor();
        assert.equal(await tid('admin-cluster-create-btn').count(),0);
      }else{
        await header.selectOption('c');
        await tid('admin-cluster-card-qa-c').waitFor();
      }
      await click(tid('admin-tab-environments'));
      await b.waitFor();
      assert.equal(await header.inputValue(),reduced?'a':'c');
      if(late){
        if(after){
          await b.getByText('DISABLED',{exact:true}).waitFor();
          run.events.push('current list ready before old reply');
        }
        await release();
      }
      const stale=late&&!after;
      run.card=await b.innerText();
      run.selectable=await header.locator('option[value=b]').count();
      await shot('after');
      assert.equal(run.writes.length,1);
      assert.deepEqual(run.writes[0].body,{envCode:'b',envName:saved,defaultEnv:false,status:'DISABLED',optVersion:7});
      assert.equal(await b.getByRole('button',{name:switchLabel}).count(),Number(stale));
      assert.equal(state.envs[1].status,'DISABLED');
      assert.equal(run.selectable,Number(stale));
      assert(run.card.includes(stale?'ACTIVE':'DISABLED'));
      if(stale){
        run.events.push('environment panel refresh');
        await click(tid('admin-environments-panel').getByRole('button',{name:refresh,exact:true}));
        await b.getByText('DISABLED',{exact:true}).waitFor();
        run.afterRefresh=await b.innerText();
        assert.equal(await header.locator('option[value=b]').count(),0);
        await shot('refresh');
      }
      run.events.push('reload');
      await page.reload();
      await tid('admin-cluster-card-qa-'+(reduced?'a':'c')).waitFor();
      await click(tid('admin-tab-environments'));
      await b.getByText('DISABLED',{exact:true}).waitFor();
      run.reloaded=await b.innerText();
      assert.equal(await header.locator('option[value=b]').count(),0);
      await shot('reload');
      run.result=late?(after?'FIXED':'REPRODUCED'):'CONTROL';
      console.log(width,name,run.result);
      return;
    }
    if(name==='serial'){
      gate.resolve();
      await updated.waitFor();
    }else{
      if(after){
        await dialog.getByText(background).waitFor();
        assert(await input.isDisabled());
        await shot('background');
      }
      await click(dialog.getByRole('button',{name:after?closeLabel:'取消',exact:true}));
      await dialog.waitFor({state:'hidden'});
    }
    if(crossing){
      const reduced=name==='put-reduced';
      if(reduced){
        await reduce(true);
        await card.waitFor();
      }else{
        await headerSwitch.selectOption('c');
        await tid('admin-cluster-card-qa-c').waitFor();
      }
      assert.equal(await tid('admin-cluster-create-btn').count(),0);
      await click(tid('admin-tab-environments'));
      await tid('admin-env-card-b').waitFor();
      run.events.push('scope changed before PUT response');
      gate.resolve();
      await tid('admin-env-card-b').getByText('DISABLED',{exact:true}).waitFor();
      assert.equal(await page.getByText(saved+' (b)',{exact:true}).count(),0);
      assert.equal(await headerSwitch.locator('option[value=b]').count(),0);
      assert.equal(await headerSwitch.inputValue(),reduced?'a':'c');
      assert.deepEqual(run.writes.map(w=>[w.path,w.body.status]),[['/environments/3','DISABLED']]);
      run.card=await tid('admin-env-card-b').innerText();
      await shot('after');
      run.result='CONTROL';
      console.log(width,name,run.result);
      return;
    }
    await edit('c',draft);
    assert.equal(await input.inputValue(),draft);
    if(after&&name==='late'){
      await dialog.getByText(other).waitFor();
      assert(await dialog.locator('[type=submit]').isDisabled());
    }
    run.events.push('c draft entered');
    await shot('draft');
    gate.resolve();
    if(name==='late-conflict'){
      await page.getByText('QA version conflict').waitFor();
    }else await updated.waitFor();
    if(after && name!=='serial'){
      const notice=dialog.getByTestId('env-save-notice');
      await notice.waitFor();
      run.notice=await notice.innerText();
      assert(run.notice.includes(outcome[Number(name==='late-conflict')]));
      run.noticeInView=await notice.evaluate(el=>{
        const r=el.getBoundingClientRect();
        return r.top>=0 && r.bottom<=innerHeight && r.left>=0 && r.right<=innerWidth &&
          el.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2));
      });
      assert(run.noticeInView);
    }
    run.dialogAfter=await dialog.isVisible();
    if(!run.dialogAfter){
      await shot('closed');
      await edit('c');
    }
    run.cValue=await input.inputValue();
    await shot(run.dialogAfter?'retained':'reopened');
    assert.deepEqual(run.writes.map(w=>[w.path,w.body.envName,w.body.optVersion]),[['/environments/3',saved,7]]);
    assert.equal(run.dialogAfter,after||name==='serial');
    assert(await dialog.locator('[type=submit]').isEnabled());
    assert.equal(run.cValue,after||name==='serial'?draft:'QA c');
    run.result=['serial','late-conflict'].includes(name)?'CONTROL':after?'FIXED':'REPRODUCED';
    console.log(width,name,run.result,run.dialogAfter,run.cValue);
  }catch(err){
    console.log((await page.locator('body').innerText()).slice(-700),run,report.errors);
    throw err;
  }finally{gate.resolve();list.resolve();await ctx.close()}
}
let browser;
try{
  assert(![18080,18123].includes(port));
  browser=await chromium.launch({channel:'chrome',headless:true,args:['--disable-background-networking',
    '--disable-component-update','--disable-sync','--disable-gpu','--no-first-run','--disable-breakpad',
    '--host-resolver-rules=MAP * ~NOTFOUND']});
  report.chrome=browser.version();
  if(phase==='extra'){
    for(const width of [1366,375])for(const name of ['put-switch','put-reduced','late-conflict'])await test(name,width);
    for(const lang of ['en','ja','zh-CN'])await test('late-conflict',375,lang);
    assert.equal(report.cases.length,9);
  }else{
    for(const width of [1366,375])for(const name of ['list-reduced','list-late','list-serial','late','serial',
      'review-reduced','review-same','probe-switch','probe-same'])await test(name,width);
    if(after){
      for(const width of [1366,375])for(const name of ['probe-reduced','probe-error','list-failed'])await test(name,width);
      for(const lang of ['en','ja','zh-CN'])for(const name of ['late','list-late','probe-switch','probe-error'])await test(name,375,lang);
    }
    assert.equal(report.cases.length,after?36:18);
  }
  assert.deepEqual(report.errors,[]);
}finally{
  await browser?.close();
  await new Promise(resolve=>server.close(resolve));
  report.stopped=!server.listening;
  writeFileSync(new URL('results.json',out),JSON.stringify(report,null,2)+'\n');
}
