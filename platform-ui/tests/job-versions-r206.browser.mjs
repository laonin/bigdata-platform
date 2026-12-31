// R206. Built dist, local fixture API only. Never create a Flink workload.
import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';
const site=await selectionSite('r206',{touch:true});
const {data,before,permissions,dest}=site;
const origin=new URL(dest).origin;
permissions.push('admin:cluster:view','menu:jobs','tab:jobs:job','jobs:job:view','jobs:job:launch','button:jobs:job:launch',
  'menu:datasources','tab:datasources:datasource');
data['/clusters']=['FLINK','KAFKA','HBASE'].map((clusterType,i)=>({
  id:i+13,clusterCode:'QA'+i,clusterType,environmentId:2,status:'ACTIVE',clusterName:clusterType,
  healthStatus:'UP',deploymentMode:i===0?'SESSION_REST':undefined
}));
function asset(id,type,version){
  return {id,datasourceCode:'qa'+id,datasourceName:'Asset '+id,datasourceType:type,environmentId:2,
    clusterId:type==='KAFKA'?14:15,tableName:'test'+id,eventFormat:'flat-json',status:'ACTIVE',version,
    physicalVerified:true,schemaMetadata:{fields:{user_id:'LONG',region:'STRING'}},
    candidateDimensions:['region','user_id'],connectionConfig:{topic:'test'+id},storageBinding:{}};
}
async function exercise(locale,width,design=true,preflight=false,fastFocus=false){
  const ctx=await site.setup(locale,width),p=await ctx.newPage(),mobile=width===375;
  const id=name=>p.getByTestId(name),hit=el=>mobile?el.tap():el.press('Enter');
  const shot=name=>site.screenshot(p,[before?'before':'after',locale,width,name].join('-'));
  const apply=id('jobs-submit-launch'),flink=id('jobs-flink-cluster-select');
  const src=asset(71,'KAFKA',1),sink=asset(72,'HBASE_SINK',1);
  const assets=[src,sink,asset(73,'KAFKA',4),asset(74,'HBASE_SINK',9)];
  const form=p.locator('.job-form'),posts=[];
  let reads=0,failCatalog=false;
  await p.route(origin+'/api/v1/datasources*',route=>{
    if(route.request().method()!=='GET')return route.fallback();
    reads++;
    return failCatalog?route.fulfill({status:503,json:{success:false,code:'UNAVAILABLE',message:'QA_INTERNAL'}}):
      route.fulfill({json:{success:true,data:assets}});
  });
  await p.route(origin+'/api/v1/jobs',route=>{
    if(route.request().method()!=='POST')return route.fallback();
    const req=route.request().postDataJSON();
    posts.push(req);
    if(posts.length===1){
      if(design){
        src.version=2;src.schemaMetadata.fields.region='LONG';
      }else sink.version=2;
      return route.fulfill({status:design?409:400,json:{success:false,
        code:design?'JOB_BINDING_CHANGED':'JOB_BINDING_REQUIRED',message:'QA_INTERNAL'}});
    }
    return route.fulfill({json:{success:true,data:{id:91,environmentId:2,jobCode:req.jobCode,status:'SUBMITTING'}}});
  });
  const choose=async(...ids)=>{
    for(const n of ids)await hit(form.locator('button[aria-pressed]').filter({hasText:'#'+n+' ·'}));
  };
  const dimensions=async()=>{
    for(const key of ['region','user_id'])await p.locator('.stream-row input[value='+key+']').check();
  };
  const waitForDrawer=async()=>p.locator('#job-cluster:focus').waitFor();
  // Move focus at the first DOM commit that enables the next action. A delayed
  // drawer callback must not move it again before the user's Enter key arrives.
  const watchReload=failed=>p.evaluate(failed=>{
    window.focusSequence=new Promise(resolve=>{
      const trace=[];
      const observe=e=>trace.push(e.target.dataset.area||e.target.dataset.testid||e.target.textContent.slice(0,3));
      document.addEventListener('focusin',observe);
      const observer=new MutationObserver(()=>{
        const retry=document.querySelector('[data-testid=job-recheck-bindings]');
        if(failed?!document.querySelector('[data-testid=binding-refresh-failed]'):!!retry)return;
        const action=failed?retry:document.querySelector('[data-area=sources] button[aria-pressed=false]');
        if(!action?.matches(':enabled'))return;
        observer.disconnect();
        action.focus();
        requestAnimationFrame(()=>requestAnimationFrame(()=>{
          document.removeEventListener('focusin',observe);
          resolve({trace,retained:document.activeElement===action});
        }));
      });
      observer.observe(document.querySelector('.job-form'),{childList:true,attributes:true,subtree:true});
    });
  },failed);
  const checkReload=async step=>{
    const result=await (await p.waitForFunction(()=>window.focusSequence)).jsonValue();
    console.log(locale,step,result);
    assert.ok(result.retained,step+' lost keyboard focus: '+result.trace.join(' -> '));
  };
  const prepare=async()=>{
    await hit(id('stream-prepare'));await waitForDrawer();
    await flink.selectOption('13');
  };
  try{
    await p.goto(design?dest+'?view=integration':origin+'/jobs');
    if(design){
      await id('stream-input').selectOption('71');
      await id('stream-output').selectOption('72');
      await dimensions();
      await id('stream-name').fill('Alpha');
      await hit(id('stream-save'));
      await p.locator('#stream-status').filter({hasText:'r1'}).waitFor();
      await id('stream-name').fill('Alpha r2');
      await hit(id('stream-save'));
      await p.locator('#stream-status').filter({hasText:'r2'}).waitFor();
      await prepare();
      assert.match(await id('design-snapshot').innerText(),/#71 v1.*#72 v1/);
      await shot('review');
    }else{
      await hit(id('jobs-new-btn'));await waitForDrawer();await flink.selectOption('13');
      await choose(73,71,72,74);
    }
    const code=await p.locator('#job-code').inputValue();
    if(preflight){
      src.version=2;
      if(fastFocus)await p.evaluate(()=>{
        // Move to the next action as soon as the refusal is announced, before the next paint.
        window.focusSequence=new Promise(resolve=>{
          const trace=[];
          function observe(e){
            const target=e.target;
            if(target.matches('[data-area=rejected]')){
              trace.push('rejected');
              if(trace.length===1)queueMicrotask(()=>{
                const action=document.querySelector('[data-testid=job-recheck-bindings]');
                action.focus();
                requestAnimationFrame(()=>requestAnimationFrame(()=>{
                  document.removeEventListener('focusin',observe);
                  resolve({trace,retained:document.activeElement===action});
                }));
              });
            }
            if(target.matches('[data-testid=job-recheck-bindings]'))trace.push('recheck');
          }
          document.addEventListener('focusin',observe);
        });
      });
    }
    const starting=reads;
    await hit(apply);
    const error=form.locator('[data-area=rejected]');
    await error.waitFor();
    if(preflight){
      assert.equal(posts.length,0);assert.ok(reads>starting);
      assert.ok(await apply.isDisabled());
      if(!fastFocus)await hit(id('job-recheck-bindings'));
      else{
        const result=await (await p.waitForFunction(()=>window.focusSequence)).jsonValue();
        console.log('preflight focus',result);
        assert.deepEqual(result,{trace:['rejected','recheck'],retained:true});
        await p.keyboard.press('Enter');
      }
      await id('stream-input').waitFor();
      assert.equal(await id('stream-input').inputValue(),'');
      assert.ok(await id('stream-prepare').isDisabled());
      console.log(locale,width,'changed before final catalog read; blocked before POST');
      return;
    }
    assert.equal(posts.length,1);
    assert.ok(!JSON.stringify(posts).includes('QA_INTERNAL'));
    assert.ok(reads>=starting+(design?1:0));
    if(before){
      assert.equal(posts[0].expectedSourceVersions,undefined);
      assert.equal(posts[0].expectedSinkVersions,undefined);
      await shot('stale');
      await p.locator('#job-name').fill('Renamed');
      assert.ok(await apply.isEnabled());
      console.log(locale,width,'baseline missing both versions, rename unlocked');return;
    }
    assert.deepEqual(posts[0].expectedSourceVersions,design?{'71':1}:{'71':1,'73':4});
    assert.deepEqual(posts[0].expectedSinkVersions,design?{'72':1}:{'72':1,'74':9});
    assert.deepEqual(posts[0].datasourceIds,design?[71]:[73,71]);
    assert.deepEqual(posts[0].sinkIds,design?[72]:[72,74]);
    assert.doesNotMatch(JSON.stringify(posts),/region|test71|connectionConfig|schemaMetadata/);
    await form.locator('[data-area=rejected]:focus').waitFor();
    assert.doesNotMatch(await error.innerText(),/JOB_BINDING_|QA_INTERNAL/);
    assert.match(await error.innerText(),{en:/version/i,ja:/版/,'zh-TW':/版本/,'zh-CN':/版本/}[locale]);
    assert.ok(await error.evaluate(e=>e.getBoundingClientRect().bottom<=innerHeight+1 && e.scrollWidth<=e.clientWidth+1));
    await shot(design?'stale':'direct');
    await p.locator('#job-name').fill('Renamed');
    await flink.selectOption('13');
    assert.ok(await apply.isDisabled());
    assert.equal(await p.locator('#job-code').inputValue(),code);
    if(design && locale==='zh-TW'){
      await p.goBack();await id('stream-design').waitFor();
      await p.goForward();await hit(id('jobs-new-btn'));await error.waitFor();
      assert.ok(await apply.isDisabled());
      assert.equal(await p.locator('#job-name').inputValue(),'Renamed');
    }
    const again=id('job-recheck-bindings');
    const fastDirect=fastFocus&&!design;
    if(locale==='zh-TW'){
      failCatalog=true;
      if(fastDirect)await watchReload(true);
      await hit(again);await id('binding-refresh-failed').waitFor();
      assert.ok(await apply.isDisabled());assert.equal(posts.length,1);
      if(fastDirect)await checkReload('retry');
      failCatalog=false;
    }
    if(fastDirect)await watchReload(false);
    if(fastDirect && locale==='zh-TW')await p.keyboard.press('Enter');
    else await hit(again);
    if(design){
      await id('stream-input').waitFor();
      assert.equal(await id('stream-input').inputValue(),'');
      assert.equal(await id('stream-output').inputValue(),'72');
      assert.ok(await id('stream-prepare').isDisabled());
      assert.match(await p.locator('.stream-pair').innerText(),/v1 → v2/);
      await id('stream-input').selectOption('71');
      await p.locator('[data-testid=confirm-dialog-cancel]:focus').waitFor();
      await hit(id('confirm-dialog-confirm'));
      await p.getByRole('dialog').waitFor({state:'hidden'});
      assert.ok(await id('stream-prepare').isDisabled());
      assert.match(await p.locator('.stream-row').first().innerText(),/LONG/);
      await dimensions();await prepare();
      assert.match(await id('design-snapshot').innerText(),/#71 v2.*#72 v1/);
    }else{
      await again.waitFor({state:'hidden'});
      assert.equal(await form.locator('button[aria-pressed=true]').count(),0);
      assert.ok(await apply.isDisabled());
      if(fastDirect){
        await checkReload('source');
        await p.keyboard.press('Enter');
        assert.equal(await form.locator('button[aria-pressed=true]').count(),1);
        await flink.selectOption('13');await choose(72);
      }else{
        await flink.selectOption('13');await choose(71,72);
      }
    }
    assert.equal(await p.locator('#job-code').inputValue(),code);
    assert.equal(await p.locator('#job-name').inputValue(),'Renamed');
    assert.equal(posts.length,1);
    await shot(design?'reviewed':'reselected');
    await hit(apply);await id('jobs-inspect').waitFor();
    assert.equal(posts.length,2);
    assert.deepEqual(posts[1].expectedSourceVersions,{'71':design?2:1});
    assert.deepEqual(posts[1].expectedSinkVersions,{'72':design?1:2});
    assert.ok(posts.every(v=>v.createOnly===true && v.jobCode===code));
    console.log(locale,width,design?'design':'direct',reads,posts.length);
  }catch(e){
    await shot('failure');
    console.log(await p.evaluate(()=>document.activeElement?.id || document.activeElement?.tagName),(await p.locator('body').innerText()).slice(-500),reads,posts);
    throw e;
  }finally{await ctx.close()}
}
try{
  console.log('loopback',site.port);
  if(!before && !process.argv.includes('--focus-only')){
    const failures=[];
    for(const locale of ['zh-TW','ja']){
      try{await exercise(locale,1366,false,false,true)}
      catch(error){failures.push(error)}
    }
    if(failures.length)throw new AggregateError(failures,'Direct creation lost keyboard focus');
  }
  if(!before)await exercise('zh-TW',1366,true,true,true);
  if(!process.argv.includes('--focus-only')&&!process.argv.includes('--direct-focus-only'))for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366]){
    await exercise(locale,width);
    if(!before)await exercise(locale,width,false);
    if(!before && locale==='zh-TW')await exercise(locale,width,true,true);
  }
  assert.deepEqual(site.errors,[]);assert.deepEqual(site.writes,[]);
}finally{await site.browser.close();await site.stop();assert.ok(!site.server.listening)}
