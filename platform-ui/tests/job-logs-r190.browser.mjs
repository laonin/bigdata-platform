import assert from 'node:assert/strict';
import {before, isolatedReview, latch} from './isolated-review-site.mjs';

const permissions=['menu:jobs','tab:jobs:job','jobs:job:view'];
const base=Array.from({length:43},(_,i)=>i===26?'檔案処理失敗 エラー '+ '0123456789abcdef'.repeat(48):'trace '+(i+1)).join('\n');
const more=base+'\nERROR NEXT_PART';
const tail=more+Array.from({length:35},(_,i)=>'\ncheckpoint '+(i+45)).join('');
const fixture=(activeAttemptId,errorMessage,attemptStatus='FAILED')=>({
  id:79,environmentId:1,jobCode:'qa79',jobName:'Daily ledger',engineType:'FLINK',flinkClusterId:13,
  flinkClusterCode:'QA',flinkJobId:'',datasourceIds:[],sinkIds:[],parallelism:1,jobConfig:{},
  updatedAt:'2026-01-01T00:00:00Z',status:'FAILED',activeAttemptId,attemptStatus,errorMessage,
});

await isolatedReview('r190','/jobs',async visit=>{
  for(const width of [1366,375]) for(const locale of ['zh-TW','zh-CN','en','ja']){
    let current=fixture(7901,base),delay,reads=0;
    const api=async({req,path,reply})=>{
      assert.equal(req.method(),'GET');
      if(path==='/clusters')return reply([{id:13,clusterType:'FLINK',clusterCode:'QA',clusterName:'QA',
        status:'ACTIVE',environmentId:1,healthStatus:'UP',deploymentMode:'SESSION_REST'}]);
      if(path==='/datasources'||path==='/cluster-plugins')return reply([]);
      assert.equal(path,'/jobs');
      reads++;
      const response=current;
      if(delay)await delay.wait;
      await reply([response]);
    };
    await visit(width,permissions,api,async({p,id,click,center,shot,mobile})=>{
      const ref=p.locator('#job-ref-79'),log=id('job-diagnostic'),excerpt=log.locator('.job-excerpt'),
        pane=log.locator('.excerpt-lines'),jump=id('job-error-jump'),follow=id('job-log-follow'),
        refresh=p.locator('.jobs-tools button[aria-label]').first(),mark=log.locator('mark[data-line]');
      const frames=()=>p.evaluate(()=>new Promise(done=>requestAnimationFrame(()=>requestAnimationFrame(()=>done()))));
      const hit=async n=>{
        if(mobile)await click(jump);else await jump.press('Enter');
        await mark.locator('code').waitFor();
        await log.locator('mark[data-line="'+n+'"]:focus').waitFor();
        await frames();
      };
      const reload=async (attempt,msg,state)=>{
        current=fixture(attempt,msg,state);
        delay=latch();
        try{
          if(mobile)await click(refresh);else await refresh.press('Enter');
          await id('job-list-reading').waitFor();
          assert.equal(await log.count(),0);
        }finally{delay.release();delay=undefined;}
        await log.waitFor();
        await frames();
      };
      const position=()=>pane.evaluate(e=>({top:e.scrollTop,bottom:e.scrollHeight-e.clientHeight-e.scrollTop,
        start:e.firstElementChild.dataset.line,end:e.lastElementChild.dataset.line,mark:e.querySelector('mark')?.dataset.line}));
      const picture=async name=>{
        await center(log);
        await frames();
        assert.ok(await log.evaluate(el=>el.scrollWidth<=el.clientWidth+1));
        await shot(locale+'-'+name);
      };
      const marked=async ()=>{
        const pos=await position();
        assert.equal(pos.mark,'27');
        assert.ok(pos.top>0);
        return pos;
      };
      await click(ref);
      await hit(27);
      const initial=await marked();
      if(locale==='zh-TW')await picture('located');
      await reload(7901,more);
      const next=await position();
      await picture('refresh');
      console.log(width,locale,initial,next);
      assert.match(await id('job-identity').innerText(),/#7901/);
      if(before){
        assert.equal(next.start,'1');
        assert.equal(next.mark,undefined);
        assert.equal(next.top,0);
        return;
      }
      assert.deepEqual(next,initial);
      assert.equal(await excerpt.locator('[data-job-scope]').count(),1);
      await hit(44);
      assert.match(await mark.textContent(),/NEXT_PART/);
      await hit(27);
      await pane.evaluate(e=>e.addEventListener('scrollend',()=>e.dataset.settled='yes',{once:true}));
      await pane.press('PageDown');
      await log.locator('.excerpt-lines[data-settled=yes]').waitFor();
      const manual=await marked();
      assert.ok(manual.top>initial.top);
      await reload(7901,tail);
      assert.deepEqual(await position(),manual);
      await click(follow);
      assert.equal(await follow.getAttribute('aria-pressed'),'true');
      await frames();
      assert.ok(Math.abs((await position()).bottom)<2);
      await pane.press('Home');
      await log.locator('[data-testid=job-log-follow][aria-pressed=false]').waitFor();
      await p.waitForFunction(()=>document.querySelector('.excerpt-lines').scrollTop===0);
      await follow.press('Enter');
      assert.equal(await follow.getAttribute('aria-pressed'),'true');
      await reload(7901,tail+'\nline 80\nline 81');
      const latest=await position();
      assert.equal(latest.start,'81');
      assert.ok(Math.abs(latest.bottom)<2);
      assert.equal(latest.mark,undefined);
      assert.equal(await follow.getAttribute('aria-pressed'),'true');
      await click(id('job-log-prev'));
      assert.equal(await follow.getAttribute('aria-pressed'),'false');
      await reload(7901,tail+'\nline 80\nline 81\nline 82');
      assert.equal((await position()).start,'61');
      await hit(27);
      await reload(7901,base.replace('trace 1','replaced'));
      assert.equal((await position()).top,0);
      assert.equal(await mark.count(),0);
      await hit(27);
      await reload(7902,base.replace('trace 1','replaced'));
      assert.equal((await position()).top,0);
      assert.equal(await mark.count(),0);
      assert.equal(await follow.getAttribute('aria-pressed'),'false');
      await hit(27);
      await reload(7902,base,'RUNNING');
      assert.equal(await pane.count(),0);
      await reload(7902,base.replace('trace 1','replaced'));
      assert.equal((await position()).start,'1');
      await hit(27);
      await p.keyboard.press('Escape');
      await p.locator('#job-ref-79:focus').waitFor();
      await ref.press('Enter');
      assert.equal((await position()).start,'1');
      await reload(null,base);
      assert.equal(await follow.count(),0);
      await hit(27);
      await reload(null,more);
      assert.equal((await position()).start,'1');
      assert.equal(await mark.count(),0);
      console.log(width,locale,'job GETs',reads,'manual',manual.top,'tail',latest.end);
    },locale,undefined,{theme:width===375?'dark':'light'});
  }
},{ephemeral:true});

// The same detail is live in the overview. A visibility change invokes
// the normal poll callback, without waiting for real time or issuing probes.
if(!before)await isolatedReview('r190','/ops',async visit=>{
  for(const width of [375,1366]){
    let current=fixture(7901,base);
    const api=async({path,req,reply})=>{
      assert.equal(req.method(),'GET');
      if(['/ops/components','/ops/providers','/cluster-plugins'].includes(path))return reply([]);
      assert.equal(path,'/jobs');
      await reply([current]);
    };
    await visit(width,[...permissions,'menu:ops','tab:ops:components','ops:components:view'],api,
      async({p,id,click,shot})=>{
        const log=id('job-diagnostic'),pane=log.locator('.excerpt-lines'),follow=id('job-log-follow');
        const poll=async(attempt,msg)=>{
          current=fixture(attempt,msg);
          await p.evaluate(()=>document.dispatchEvent(new Event('visibilitychange')));
          await log.locator('.excerpt-status p').filter({hasText:new RegExp('/ '+msg.split('\n').length+'$')}).waitFor();
        };
        await click(id('ops-total'));
        await click(p.locator('#job-79'));
        await click(id('job-error-jump'));
        await log.locator('mark[data-line="27"]:focus').waitFor();
        const top=await pane.evaluate(e=>e.scrollTop);
        assert.ok(top>0);
        await poll(7901,more);
        assert.equal(await pane.evaluate(e=>e.scrollTop),top);
        assert.equal(await log.locator('mark:focus').count(),1);
        await click(follow);
        await poll(7901,tail);
        assert.equal(await pane.locator('[data-line="79"]').count(),1);
        assert.ok(await pane.evaluate(e=>Math.abs(e.scrollHeight-e.clientHeight-e.scrollTop)<2));
        assert.equal(await follow.getAttribute('aria-pressed'),'true');
        await shot('overview-tail',log);
        await poll(7902,tail+'\nline 80');
        assert.match(await id('job-identity').innerText(),/#7902/);
        assert.equal(await follow.getAttribute('aria-pressed'),'false');
        assert.equal(await pane.evaluate(e=>e.scrollTop),0);
        assert.equal(await pane.locator('[data-line="1"]').count(),1);
        console.log(width,'overview poll held #27, followed #79, reset #7902');
      });
  }
},{ephemeral:true});
