// Run against a fresh static build, or supply the integration harness's isolated visit function.
import assert from 'node:assert/strict';
import {pathToFileURL} from 'node:url';
import {before,isolatedReview,latch} from './isolated-review-site.mjs';

const permissions=['menu:jobs','tab:jobs:job','jobs:job:view'];
const longLine='A115 '+'0123456789abcdef'.repeat(160)+' エラー：訂單轉換失敗 · A_END';
const first=Array.from({length:47},(_,i)=>i===26?longLine:i===42?'ERROR A_SECOND':i===3?'':'trace '+(i+1)).join('\r\n');
const second=['B115','新しい実行','錯誤：欄位不存在 B_ONLY','done'].join('\n');
const single='單一行 '+ '日誌'.repeat(700)+' 错误 B_SINGLE';
const job=(activeAttemptId,errorMessage,attemptStatus='FAILED')=>({
  id:115,environmentId:1,jobCode:'qa115',jobName:'QA 115',engineType:'FLINK',flinkClusterId:13,
  flinkClusterCode:'QA',flinkJobId:'',datasourceIds:[],sinkIds:[],parallelism:1,jobConfig:{},
  updatedAt:'2026-01-01T00:00:00Z',status:'FAILED',activeAttemptId,attemptStatus,errorMessage,
});
function fixture(){
  let current=job(1151,first),pending,reads=0;
  const api=async({req,path,reply})=>{
    assert.equal(req.method(),'GET');
    if(path==='/clusters')return reply([{id:13,clusterType:'FLINK',clusterCode:'QA',clusterName:'QA',
      status:'ACTIVE',environmentId:1,healthStatus:'UP',deploymentMode:'SESSION_REST'}]);
    if(path==='/datasources'||path==='/cluster-plugins')return reply([]);
    assert.equal(path,'/jobs');
    const snapshot=current,hold=pending;
    reads++;
    pending=undefined;
    if(hold){hold.arrived.release();await hold.resume.wait;}
    try {await reply([snapshot]);} finally {hold?.sent.release();}
  };
  return {api,select:(...args)=>{current=job(...args);},reads:()=>reads,delay:()=>{
    const hold=pending={arrived:latch(),resume:latch(),sent:latch()};
    return {arrived:hold.arrived.wait,release:async()=>{hold.resume.release();await hold.sent.wait;}};
  }};
}

// A focused row can be thousands of pixels tall. Measure the actual keyword
// against the scrollport, not the outer row's visibility or highlight color.
async function hitGeometry(line,needle){
  return line.evaluate((el,needle)=>{
    const code=el.querySelector('code');
    const walker=document.createTreeWalker(code,NodeFilter.SHOW_TEXT);
    let node;
    while((node=walker.nextNode())){
      const offset=node.data.indexOf(needle);
      if(offset<0)continue;
      const range=new Range();
      range.setStart(node,offset);
      range.setEnd(node,offset+needle.length);
      const pane=el.closest('.excerpt-lines').getBoundingClientRect();
      const rects=[...range.getClientRects()];
      return {inView:rects.every(r=>r.y>=pane.top-1 && r.bottom<=pane.bottom+1 &&
        r.x>=pane.left-1 && r.right<=pane.right+1 && code.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2))),
        offset:Math.round(rects[0].top-pane.top),height:Math.round(pane.height)};
    }
    throw Error('Missing token '+needle);
  },needle);
}

export async function checkJobLogs(visit){
  for(const width of [375,1366,320])for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja']){
    const f=fixture();
    await visit(width,permissions,f.api,async({p,id,click,shot,mobile})=>{
      const ref=p.locator('#job-ref-115'),log=id('job-diagnostic'),identity=id('job-identity'),
        pane=log.locator('.excerpt-lines'),jump=id('job-error-jump'),refresh=p.locator('.jobs-tools button[aria-label]').first(),
        back=id('job-back'),find=p.locator('.job-find input'),mark=log.locator('mark[data-line]');
      const frame=()=>p.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()))));
      const picture=async(name,focus)=>{if(locale==='zh-TW')await shot(name,focus);};
      const choose=async (attempt,message,status)=>{
        f.select(attempt,message,status);
        await click(refresh);
        await identity.filter({hasText:'#'+attempt}).waitFor();
        await frame();
      };
      const noOverflow=async()=>assert.ok(await log.evaluate(el=>
        [document.documentElement,el,el.querySelector('.excerpt-lines')].every(e=>e.scrollWidth<=e.clientWidth+1)));
      const controls=async()=>{
        const blocked=await log.evaluate(el=>[...el.querySelectorAll('button')].filter(b=>{
          const box=b.getBoundingClientRect();
          return box.x<0 || box.right>innerWidth || [box.top+3,box.top+box.height/2,box.bottom-3]
            .some(y=>!b.contains(document.elementFromPoint(box.x+box.width/2,y)));
        }).map(b=>b.dataset.testid));
        assert.deepEqual(blocked,[]);
      };
      const checkHit=async(n,token,hiddenBefore=false)=>{
        const line=log.locator('[data-line="'+n+'"]:focus');
        await line.waitFor();
        await frame();
        const geometry=await hitGeometry(line,token);
        if(locale==='zh-TW')console.log(width,n,token,geometry);
        assert.equal(geometry.inView,!(before&&hiddenBefore));
        await noOverflow();
        await controls();
        if(!before){
          const number=line.locator('span').first();
          const r=await number.boundingBox(),view=await pane.boundingBox();
          assert.ok(r.y>=view.y-1 && r.y+r.height<=view.y+view.height+1,'Line number must travel with its wrapped row');
          assert.equal(await number.innerText(),String(n));
          assert.match(await line.locator('[data-job-hit]').textContent(),new RegExp(token));
        }
      };
      await ref.waitFor();
      await find.fill('#115');
      await click(ref);
      await jump.waitFor();
      assert.equal(await id('jobs-new-btn').count(),0);
      await click(id('job-log-next'));
      await log.locator('[data-line="21"]').waitFor();
      await click(id('job-log-prev'));
      await log.locator('[data-line="1"]').waitFor();
      await click(jump);
      await checkHit(27,'エラー',true);
      assert.equal(await mark.locator('code').textContent(),longLine);
      await picture('long');
      if(!before && locale!=='zh-TW')await shot('long-'+locale);
      await jump.press('Enter');
      await checkHit(43,'ERROR');
      await click(jump);
      await checkHit(27,'エラー',true);
      await choose(1152,second);
      assert.equal(await mark.count(),0);
      assert.equal(await pane.evaluate(e=>e.scrollTop),0);
      assert.doesNotMatch(await log.innerText(),/A_END|A_SECOND|21–40/);
      await click(jump);
      await checkHit(3,'錯誤');
      await picture('attempt');
      await click(back);
      await p.locator('#job-ref-115:focus').waitFor();
      assert.equal(await log.count(),0);
      assert.equal(await find.inputValue(),'#115');
      await picture('return');
      await ref.press('Enter');
      await jump.waitFor();
      assert.equal(await mark.count(),0);
      await choose(1153,single);
      await click(jump);
      await checkHit(1,'错误',true);
      await picture('single');
      // The job endpoint may repeat the very same excerpt under another attempt.
      await choose(1154,single);
      assert.equal(await mark.count(),0);
      assert.equal(await pane.evaluate(el=>el.scrollTop),0);
      assert.equal(await log.locator('[data-job-hit]').count(),0);
      assert.equal(await log.locator('[data-job-scope]').count(),before?0:1);
      await picture('same');
      await click(jump);
      await checkHit(1,'错误',true);
      const delayed=f.delay();
      await click(refresh);
      await delayed.arrived;
      await log.waitFor({state:'detached'});
      await choose(1155,second);
      await click(jump);
      await checkHit(3,'錯誤');
      await delayed.release();
      await frame();
      assert.match(await identity.innerText(),/#1155/);
      assert.doesNotMatch(await log.innerText(),/B_SINGLE|A_END/);
      assert.equal(await mark.getAttribute('data-line'),'3');
      await p.keyboard.press('Escape');
      await p.locator('#job-ref-115:focus').waitFor();
      await ref.press('Enter');
      await jump.waitFor();
      assert.equal(await mark.count(),0);
      await choose(1156,first,'RUNNING');
      assert.equal(await pane.count(),0);
      assert.doesNotMatch(await log.innerText(),/A_END|B_ONLY/);
      await choose(1157,'plain trace');
      assert.ok(await jump.isDisabled());
      assert.equal(await mark.count(),0);
      if(locale==='zh-TW'){
        // R86's short matches separated by page boundaries, plus a wrapped class name.
        const prior=Array.from({length:65},(_,i)=>i===29?'ERROR checkpoint timeout':i===55?'Caused by: IOException':
          i===1?'trace '+'a'.repeat(320):'step '+(i+1)).join('\n');
        await choose(1159,prior);
        for(const [n,word] of [[30,'ERROR'],[56,'Caused by'],[30,'ERROR']]){
          await click(jump);
          await checkHit(n,word);
        }
        const longClass='qa.'+'Nested'.repeat(430)+'Exception: 終端';
        await choose(1160,longClass);
        await click(jump);
        await checkHit(1,'Exception',true);
        assert.equal(await mark.locator('code').textContent(),longClass);
        await picture('exception');
      }
      await choose(1158,'');
      assert.equal(await pane.count(),0);
      await click(back);
      await p.locator('#job-ref-115:focus').waitFor();
      assert.equal(await find.inputValue(),'#115');
      console.log(width,locale,'job GETs',f.reads());
    },locale,undefined,{theme:width===375?'dark':'light'});
  }
}
if(process.argv[1] && import.meta.url===pathToFileURL(process.argv[1]).href){
  await isolatedReview('r115','/jobs',checkJobLogs);
}
