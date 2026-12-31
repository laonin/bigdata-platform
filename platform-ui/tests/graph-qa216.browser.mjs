import assert from 'node:assert/strict';
import {selectionSite} from './selection-site.mjs';

const site=await selectionSite('qa216-graph',{touch:true});
const {setup,before,queryTask,task,dest,screenshot,writes,errors,browser,stop,port,server}=site;
const alpha={...task,code:'alpha',state:'ACTIVE',publishedNo:2,draft:{...task.draft,name:'Alpha',script:'SELECT 1',
  edges:[{upstreamId:9,cycleOffset:0,decision:'MANUAL_EXCLUDED'}]}};
const beta={...queryTask,code:'beta',draft:{...queryTask.draft,name:'Beta',script:'SELECT 2',
  edges:[{upstreamId:8,cycleOffset:0,decision:'MANUAL_PINNED'}]}};
async function run(locale,width,access='manage'){
  const ctx=await setup(locale,width),p=await ctx.newPage(),calls=[];
  try{
    const permissions=access==='manage'?[...site.permissions,'scheduler:lineage:manage','button:scheduler:lineage:manage']:
      site.permissions.filter(x=>access!=='hidden'||!x.includes('lineage'));
    await p.route('**/api/v1/**',r=>{
      const req=r.request(),path=new URL(req.url()).pathname;
      const send=data=>r.fulfill({json:{success:true,data}});
      if(path.endsWith('/auth/me'))return send({...site.actor,permissions});
      if(path.endsWith('/offline-tasks')&&req.method()==='GET')return send([alpha,beta]);
      if(path.endsWith('/lineage'))return send({inputs:[],outputs:[],internal:[],confidence:'AST',warnings:[],edges:beta.draft.edges,added:[],removed:[],multiple:{},unresolved:[]});
      if(path.endsWith('/preview'))return send({fires:[]});
      if(path.endsWith('/9/publish')&&req.method()==='POST'){
        calls.push('publish');
        return r.fulfill({status:409,json:{success:false,code:'DAG_CYCLE_DETECTED',message:'private message',
          details:{path:[8,9,8],names:['alpha','beta','alpha']}}});
      }
      return r.fallback();
    });
    await p.goto(dest);
    await p.getByRole('button',{name:/beta #9/}).first().click();
    const editor=p.locator('.bd-studio .bd-editor .cm-content');
    await editor.waitFor();
    const publish=p.locator('.bd-actions button:has(.lucide-upload-cloud),.bd-actions button:has(.lucide-cloud-upload)');
    if(width===375)await publish.tap();else await publish.press('Enter');
    const confirm=p.getByTestId('confirm-dialog-confirm');
    await confirm.waitFor();
    const [res]=await Promise.all([p.waitForResponse(r=>r.url().includes('/9/publish')),confirm.click()]);
    assert.equal(res.status(),409);
    const notice=p.getByTestId('offline-action-error');
    await notice.waitFor();
    assert.doesNotMatch(await notice.innerText(),/private message/);
    const lines=notice.locator('[data-cycle-edge]');
    if(before){
      assert.match(await notice.innerText(),/alpha/);
      assert.equal(await lines.count(),0);
    }else{
      assert.equal(await notice.locator('[data-cycle-recovery]').getAttribute('data-cycle-recovery'),access==='manage'?'review':'contact');
      if(access==='hidden')assert.doesNotMatch(await notice.innerText(),/alpha|beta/);
      else{
        assert.equal(await lines.count(),2);
        assert.match(await lines.nth(0).innerText(),/alpha.*beta/s);
        assert.equal(await lines.nth(0).getAttribute('data-cycle-edge'),'published');
        assert.match(await lines.nth(1).innerText(),/beta.*alpha/s);
        assert.equal(await lines.nth(1).getAttribute('data-cycle-edge'),'proposed');
      }
    }
    assert.ok(await notice.evaluate(el=>el.scrollWidth<=el.clientWidth+1));
    if(locale==='zh-TW'&&access==='manage')await screenshot(p,(before?'before':'after')+'-'+width);
    assert.equal(await editor.innerText(),'SELECT 2');
    assert.deepEqual(calls,['publish']);
    console.log(locale,width,access,res.status());
  }catch(e){console.log((await p.locator('body').innerText()).slice(-500));throw e}finally{await ctx.close()}
}
try{
  for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await run(locale,width);
  if(!before){await run('en',375,'hidden');await run('zh-CN',1366,'view')}
  assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors})}
