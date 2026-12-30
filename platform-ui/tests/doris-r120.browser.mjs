import assert from 'node:assert/strict';
import {isolatedReview, before, latch} from './isolated-review-site.mjs';

assert.ok(before || process.argv[2]==='after', 'Use after for platform-ui/dist or --before for target/r120/before');
const labels={
  'zh-TW':['結果來源','上次結果','已送出','上限'],
  'zh-CN':['结果来源','上次结果','已提交','上限'],
  en:['Result source','Previous result','Submitted','Limit'],
  ja:['結果の取得元','前回の結果','送信済み','上限'],
};
const grants=['menu:explorer','tab:explorer:doris','explorer:doris:view','explorer:doris:sql','button:explorer:doris:sql'];
const sources=['east','west'].map(id=>({id,name:id,feHost:'fixture.invalid',queryPort:1,source:'QA',defaultDatabase:'ledger'}));
const sqlA="SELECT '"+'a'.repeat(174)+"' AS suffix_a";
const sqlB=sqlA.replace('suffix_a','suffix_b');
const sqlC='SELECT 120 AS retry_c';

async function scenario(visit,width,locale) {
  const calls=[];
  let gate;
  async function api({req,path,reply}) {
    if(req.method()==='GET'){
      if(path==='/explorer/clusters')return reply({kafka:[],hbase:[],doris:sources});
      if(/^\/explorer\/doris\/(east|west)\/databases$/.test(path))
        return reply(['ledger','books'].map(name=>({name,system:false})));
      if(path.endsWith('/tables'))return reply([]);
    }
    assert.match(path,/^\/explorer\/doris\/(east|west)\/sql$/);
    assert.equal(req.method(),'POST');
    const hold=gate;
    gate=undefined;
    assert.ok(hold,'Unexpected SQL');
    const body=req.postDataJSON();
    calls.push({env:req.headers()['x-bdp-environment'],source:path.split('/')[3],...body});
    await hold.wait;
    try {
      await reply({database:body.database,statementType:'SELECT',elapsedMs:12,columns:['marker'],
        rows:[{marker:hold.marker}],rowCount:1,truncated:false},hold.status);
    } finally {hold.done.release();}
  }
  await visit(width,grants,api,async({p,id,click,shot,mobile})=>{
    const editor=id('doris-sql-editor'),run=id('doris-sql-run-btn'),db=id('doris-database-select'),
      source=id('explorer-doris-cluster-select'),limit=id('doris-sql-limit-select'),
      result=id('doris-sql-result'),error=id('doris-sql-error'),banner=id('doris-executed-sql-banner'),
      history=id('toggle-sql-history'),confirm=id('confirm-dialog-confirm');
    const settle=()=>p.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()))));
    async function submit(sql,marker,{status=200,keyboard=false,database='ledger',cluster='east',cap=100}={}){
      const hold=gate={...latch(),done:latch(),marker,status};
      const sent=p.waitForRequest(r=>r.method()==='POST' && r.url().endsWith('/sql'));
      if(keyboard)await editor.press('Control+Enter');else await click(run);
      await sent;
      assert.deepEqual(calls.at(-1),{env:'lab',source:cluster,database,limit:cap,sql});
      return async()=>{
        hold.release();
        await hold.done.wait;
        await settle();
      };
    }
    const shotTW=async(name,loc)=>{if(locale==='zh-TW')await shot(name,loc);};
    async function restore(index,cancel=false) {
      if(await history.getAttribute('aria-expanded')==='false')await click(history);
      await click(id('doris-query-history-'+index));
      if(cancel)await click(id('confirm-dialog-cancel'));
      else await click(confirm);
    }
    await db.locator('option[value=books]').waitFor({state:'attached'});
    await editor.fill(sqlA);
    const first=await submit(sqlA,'ROW_A',{cap:200});
    await editor.fill(sqlB);
    await limit.selectOption('100');
    await first();
    await result.getByText('ROW_A',{exact:true}).first().waitFor();
    assert.equal(await editor.inputValue(),sqlB);
    assert.ok((await banner.textContent()).includes(sqlA));
    const clipped=await banner.evaluate(el=>el.scrollWidth>el.clientWidth);
    const [current,previous,submitted,cap]=labels[locale];
    async function snapshot(loc,label,sql,n){
      const text=await loc.innerText();
      assert.ok(text.includes('lab / east / ledger') && text.includes(cap+' '+n));
      if(label)assert.ok(text.includes(label));
      const code=loc.locator('code').last();
      assert.equal(await code.textContent(),sql);
      assert.ok(await code.evaluate(el=>el.scrollWidth<=el.clientWidth && el.scrollHeight<=el.clientHeight));
      assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    }
    if(!before)await snapshot(banner,current,sqlA,200);
    await shotTW('result',banner);
    assert.equal(clipped,before);
    const fail=await submit(sqlB,'',{status:503});
    assert.ok((await banner.textContent()).includes(sqlA));
    await editor.fill(sqlC);
    if(!before) {
      await snapshot(banner,previous,sqlA,200);
      await snapshot(id('doris-pending-query'),null,sqlB,100);
      await shotTW('pending',id('doris-pending-query'));
    }
    await fail();
    await error.waitFor();
    assert.equal(await result.count(),0);
    assert.match(await error.innerText(),/QA_ERROR/);
    assert.equal((await error.textContent()).includes(sqlB),!before);
    if(!before)await snapshot(error,submitted,sqlB,100);
    await shotTW('failure',error);
    await restore(0,true);
    assert.equal(await editor.inputValue(),sqlC);
    assert.ok(await error.isVisible());
    await restore(0);
    assert.equal(await editor.inputValue(),sqlA);
    assert.equal(await error.count(),before?1:0);
    assert.equal(calls.length,2);
    await editor.fill(sqlC);
    const failureC=await submit(sqlC,'',{status:503});
    await failureC();
    await error.waitFor();
    if(!before)await snapshot(error,submitted,sqlC,100);
    const retry=await submit(sqlC,'ROW_C',{keyboard:true});
    assert.deepEqual(calls.at(-1),calls.at(-2));
    await retry();
    await result.getByText('ROW_C',{exact:true}).first().waitFor();
    assert.equal(await error.count(),0);
    await editor.fill(sqlB);
    const late=await submit(sqlB,'LATE_B');
    await restore(1);
    assert.equal(await editor.inputValue(),sqlA);
    await late();
    if(before)await result.getByText('LATE_B',{exact:true}).first().waitFor();
    assert.equal(await result.count(),before?1:0);
    assert.match(await history.innerText(),before?/\(3\)/:/\(2\)/);
    await shotTW('restore',before?banner:id('doris-interrupted'));
    const lateResult=!!await result.count();
    await editor.fill(sqlB);
    const completeB=await submit(sqlB,'ROW_B');
    await completeB();
    await result.getByText('ROW_B',{exact:true}).first().waitFor();
    await click(history);
    const newest=id('doris-query-history-0'), oldest=id('doris-query-history-2');
    await oldest.waitFor();
    if(!before)assert.match(await newest.innerText(),/…/);
    assert.ok((await newest.innerText()).includes('suffix_b'));
    assert.ok((await oldest.innerText()).includes('suffix_a'));
    await shotTW('history',id('doris-query-history-1'));
    for(const item of [newest,oldest]){
      const hidden=await item.locator('div').first().evaluate(el=>el.scrollHeight>el.clientHeight);
      assert.equal(hidden,before);
    }
    await restore(2);
    assert.equal(await editor.inputValue(),sqlA);
    if(before){
      console.log('Reproduced',width,locale,{clipped,requests:calls.length,lateResult});
      return;
    }

    assert.equal(await limit.inputValue(),'100');
    const pending=id('doris-pending-query');
    assert.equal(await pending.count(),0);
    assert.equal(await run.isEnabled(),true);
    const catalog=p.locator('.catalog-toggle');
    async function changeDb(database) {
      if(mobile)await click(catalog);
      await db.selectOption(database);
      if(mobile)await click(catalog);
    }
    const accept=p.locator('.query-switch[role=alert] button');
    const staleDb=await submit(sqlA,'OLD_LEDGER');
    await changeDb('books');
    await editor.press('Control+Enter');
    assert.equal(calls.length,7);
    assert.ok(await run.isDisabled());
    assert.match(await p.locator('.query-switch[role=alert]').innerText(),/ledger.*books/);
    await click(accept);
    assert.equal(calls.length,7);
    const book=await submit(sqlA,'BOOK_ROW',{database:'books'});
    await book();
    await result.getByText('BOOK_ROW',{exact:true}).first().waitFor();
    await staleDb();
    assert.match(await result.innerText(),/BOOK_ROW/);
    assert.match(await banner.innerText(),/lab \/ east \/ books/);
    assert.doesNotMatch(await result.innerText(),/OLD_LEDGER/);
    assert.match(await history.innerText(),/\(4\)/);
    await restore(2);
    assert.equal(await db.inputValue(),'ledger');
    assert.equal(await editor.inputValue(),sqlC);
    assert.equal(await result.count(),0);
    assert.equal(calls.length,8);
    assert.ok(await run.isEnabled());

    const staleSource=await submit(sqlC,'OLD_EAST');
    await source.selectOption('west');
    await id('confirm-dialog-cancel').press('Escape');
    assert.equal(await source.inputValue(),'east');
    assert.equal(await editor.inputValue(),sqlC);
    assert.ok(await pending.isVisible());
    await source.selectOption('west');
    await click(confirm);
    await db.locator('option[value=books]').waitFor({state:'attached'});
    assert.equal(await source.inputValue(),'west');
    assert.equal(await db.inputValue(),'ledger');
    assert.notEqual(await editor.inputValue(),sqlC);
    assert.equal(await result.count(),0);
    assert.match(await history.innerText(),/\(0\)/);
    assert.equal(calls.length,9);
    await editor.fill(sqlC+';\nSELECT 222 AS second;');
    await editor.press('Control+Home');
    const west=await submit(sqlC,'WEST_ROW',{cluster:'west',cap:200,keyboard:true});
    await west();
    await result.getByText('WEST_ROW',{exact:true}).first().waitFor();
    await staleSource();
    assert.match(await banner.innerText(),/lab \/ west \/ ledger/);
    assert.equal(await banner.locator('code').last().textContent(),sqlC);
    assert.doesNotMatch(await result.innerText(),/OLD_EAST|second/);
    assert.match(await history.innerText(),/\(1\)/);
    await restore(0);
    assert.equal(await editor.inputValue(),sqlC);
    assert.equal(await result.count(),0);
    assert.equal(calls.length,10);
    assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    console.log('PASS',width,locale,calls.length,'synthetic SQL');
  },locale);
}

await isolatedReview('r120','/explorer',async visit=>{
  for(const width of [1366,375])for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])
    await scenario(visit,width,locale);
});
