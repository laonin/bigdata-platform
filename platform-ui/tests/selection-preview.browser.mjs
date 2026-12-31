// Serve only the isolated build and read-only synthetic fixtures. Never forward API traffic.
import {createServer} from 'node:http';
import {createRequire} from 'node:module';
import {fileURLToPath} from 'node:url';
import {readFileSync,mkdirSync} from 'node:fs';
import assert from 'node:assert/strict';
const {chromium}=createRequire(import.meta.url)(process.env.BDP_PW||'playwright');
const dist=fileURLToPath(new URL('../dist/',import.meta.url));
const shots=fileURLToPath(new URL('../../target/r70-shots/',import.meta.url));
mkdirSync(shots,{recursive:true});
const before=process.argv.includes('--before');
const statement="SELECT user_id,UPPER(TRIM(currency)),MAX(amount) FROM bdp_demo.fin_ledger WHERE event_time >= CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000-259200000 AND event_time < CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000 GROUP BY user_id,UPPER(TRIM(currency))";
const script='DELETE FROM qa.events WHERE id=9;\n'+statement+'\n; SELECT 2';
const source={id:640064,name:'QA synthetic',type:'MYSQL_SQL',availability:'MAPPED',database:'lab64',physicalClusterId:'qa'};
const task={id:8,code:'qa_counts',revision:9,publishedNo:0,state:'DRAFT',draft:{name:'每日事件彙總',type:source.type,folderId:0,
  datasourceId:source.id,owner:'synthetic',script,cron:'0 0 * * * ?',zone:'Asia/Taipei',priority:1,params:{},edges:[],tags:'',description:'',
  timeoutSeconds:60,retrySeconds:60,maxRetries:0,maxParallel:1,idempotent:false,confirmed:true}};
const doris={id:85,name:'QA Doris',database:'bdp_demo',cluster:'qa-doris',physicalClusterId:'qa-be',type:'DORIS_SQL',availability:'MAPPED'};
const queryTask={...task,id:9,code:'qa_doris',draft:{...task.draft,name:'Doris',type:doris.type,datasourceId:doris.id}};
const capabilities=['scheduler:task:testrun','scheduler:task:create','scheduler:task:edit','explorer:doris:sql','scheduler:task:publish',
  'features:ai:dialogue','scheduler:lineage:view','scheduler:instance:log'];
const permissions=['menu:scheduler','menu:explorer','tab:explorer:doris','explorer:doris:view','datasources:datasource:view','tab:scheduler:task','scheduler:task:view','tab:scheduler:instance','scheduler:instance:view',
  ...capabilities.flatMap(x=>[x,'button:'+x])];
const actor={id:1,status:'ACTIVE',username:'synthetic',displayName:'Studio QA',role:'DATA_DEVELOPER',permissions};
const data={'/auth/me':actor,'/auth/csrf':{},'/environments':[{id:2,envCode:'sandbox',envName:'Sandbox',defaultEnv:true,status:'ACTIVE'}],
  '/offline-tasks':[task,queryTask],'/offline-tasks/sources':[source,doris],'/offline-tasks/runtime':{enabled:true}};
const writes=[],errors=[];
const server=createServer((req,res)=>{
  const path=new URL(req.url,'http://127.0.0.1').pathname;
  res.setHeader('Cache-Control','no-store');
  if(req.method!=='GET'){writes.push(path);res.writeHead(405);return res.end()}
  if(path.startsWith('/api/v1/')){
    res.setHeader('Content-Type','application/json');
    return res.end(JSON.stringify({success:true,data:data[path.slice(7)]??[]}));
  }
  if(/^\/assets\/[\w.-]+\.(js|css)$/.test(path)){
    res.setHeader('Content-Type',path.endsWith('.css')?'text/css':'text/javascript');
    return res.end(readFileSync(dist+path.slice(1)));
  }
  if(!['/','/offline-tasks','/jobs','/features','/datasources','/login'].includes(path)){res.writeHead(404);return res.end()}
  res.setHeader('Content-Type','text/html; charset=utf-8');return res.end(readFileSync(dist+'index.html'));
});
const serve=port=>new Promise(resolve=>server.listen(port,'127.0.0.1',resolve));
const stop=()=>new Promise(resolve=>{server.close(resolve);server.closeAllConnections()});
await serve(0);
const port=server.address().port;
const origin='http://127.0.0.1:'+port;
const dest=origin+'/offline-tasks';
await stop();await serve(port);
const browser=await chromium.launch({channel:'msedge',headless:true});

async function screenshot(p,key){await p.bringToFront();await p.screenshot({path:shots+key+'.png',animations:'disabled',timeout:15000})}
async function setup(locale,width){
  const ctx=await browser.newContext({viewport:{width,height:width===375?812:width===390?844:768},serviceWorkers:'block'});
  await ctx.route('**/*',route=>new URL(route.request().url()).origin===origin?route.continue():route.abort());
  ctx.setDefaultTimeout(9000);
  ctx.on('page',p=>p.on('pageerror',error=>errors.push(error.message)));
  await ctx.addInitScript(([locale,width])=>{
    if (location.protocol !== 'http:' && location.protocol !== 'https:') return;
    if(!localStorage.getItem('bdp.console.locale'))localStorage.setItem('bdp.console.locale',locale);
    localStorage.setItem('bdp-theme',width===375?'dark':'light');
  },[locale,width]);
  return ctx;
}
async function exercise(locale,width){
  const ctx=await setup(locale,width);
  const p=await ctx.newPage(), test=id=>p.getByTestId(id);
  const prefix=(before?'before':'after')+'-'+locale+'-'+width+'-';
  const sent=[], previews=[],queries=[];
  const dates=['2026-12-26','2026-12-30'];
  const review=test('editor-review'),confirm=review.locator('button').last(),run=test('editor-run');
  await p.route('**/api/v1/offline-tasks/**',async route=>{
    const req=route.request(),path=new URL(req.url()).pathname;
    if(path.endsWith('/8/editor-runs')&&req.method()==='POST'){
      sent.push(req.postDataJSON());
      return route.fulfill({status:400,json:{success:false,code:'INVALID_EDITOR_SQL'}});
    }
    if(req.method()==='POST'&&path.endsWith('/editor-preview')){
      const input=req.postDataJSON();previews.push(input);
      assert.equal(input.context.template,statement);
      const date=new Date(input.context.bizTime+28800000).toISOString().slice(0,10);
      const limited=input.engine==='MYSQL_SQL';
      return route.fulfill({json:{success:true,data:{script:statement.replaceAll('${yyyy-MM-dd}',date),
        write:false,otherDatabase:limited?'bdp_demo':null,limited,mysqlCast:limited}}});
    }
    if(req.method()==='POST'&&path.endsWith('/9/editor-query')){
      const input=req.postDataJSON();queries.push(input);
      assert.equal(input.script,statement.replaceAll('${yyyy-MM-dd}',dates[queries.length-1]));
      assert.equal(input.datasourceId,85);assert.equal(input.context.physicalClusterId,'qa-be');
      const rows=queries.length===1?[{user_id:'Qa-A',currency:'JPY',max:'48.1250'},{user_id:'Qa-B',currency:'USD',max:null}]:[];
      return route.fulfill({json:{success:true,data:{database:'bdp_demo',statementType:'SELECT',
        columns:['user_id','currency','max'],rows,rowCount:rows.length,truncated:false,elapsedMs:12}}});
    }
    await route.fallback();
  });
  try{
    await p.goto(dest);
    await p.getByRole('button',{name:/qa_counts #8/}).first().click();
    const editor=p.locator('.bd-editor .cm-content');
    await run.waitFor();await editor.focus();
    for(const key of ['Control+Home','ArrowDown','Home','Shift+End'])await p.keyboard.press(key);
    await run.click();
    if(before){
      assert.equal(await review.locator('pre').textContent(),statement);
      await confirm.click();
      await review.getByRole('alert').waitFor();
      assert.equal(sent[0].script,statement);assert.ok(await confirm.isEnabled());
      await confirm.scrollIntoViewIfNeeded();
      await screenshot(p,prefix+'error');
      console.log(width,await review.getByRole('alert').innerText());
    }else{
      await test('expanded-sql').waitFor();
      assert.equal(await review.getByRole('alert').count(),2);
      assert.ok(await confirm.isDisabled());
      assert.match(await review.innerText(),/MySQL.*BIGINT/);
      await test('copy-source').scrollIntoViewIfNeeded();
      await screenshot(p,prefix+'target');
      await test('copy-source').click();
      assert.equal(await p.locator('.bd-source').inputValue(),'');
      assert.equal(await p.locator('.bd-strip [aria-current]').count(),1);
      const tasks=p.locator('.bd-narrow button').first();
      if(width===375)await tasks.click();
      await p.getByRole('button',{name:/qa_doris #9/}).first().click();
      await editor.focus();
      for(const key of ['Control+Home','ArrowDown','Home','Shift+End'])await p.keyboard.press(key);
      for(const [index,date] of dates.entries()){
        await run.click();
        await test('expanded-sql').waitFor();
        await test('editor-business').fill((index?'2026-12-29':'2026-12-25')+'T16:30');
        assert.ok(await confirm.isDisabled());
        await test('expand-sql').click();
        await test('expanded-sql').waitFor();
        assert.equal(await test('expanded-sql').textContent(),statement.replaceAll('${yyyy-MM-dd}',date));
        assert.equal(queries.length,index);
        if(!index)await screenshot(p,prefix+'preview');
        await confirm.click();
        const result=test('query-result');
        await result.waitFor();await p.waitForTimeout(190);
        assert.equal(await result.locator('tbody tr').count(),index?0:2);
        if(!index){
          assert.match(await result.innerText(),/48\.1250/);
          assert.match(await result.innerText(),/NULL/);
        }else assert.doesNotMatch(await result.innerText(),/Qa-A/);
        assert.equal(queries.length,index+1);
        assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
        await screenshot(p,prefix+(index?'empty':'rows'));
        await test('return-query').click();
        await p.waitForFunction(()=>document.activeElement?.classList.contains('cm-content'));
      }
      assert.equal(await editor.innerText(),script);
      await run.click();await test('expanded-sql').waitFor();
      await p.keyboard.press('Escape');await review.waitFor({state:'hidden'});
      assert.equal(queries.length,2);
      assert.deepEqual(sent,[]);
      await p.locator('.bd-strip button[title]').filter({hasText:'每日事件彙總'}).first().click();
      assert.equal(await editor.innerText(),script);
      assert.equal(await test('query-result').count(),0);
      console.log(locale,width,previews.length,queries.length,sent.length);
    }
  }catch(e){console.log((await p.locator('body').innerText()).slice(-460));await screenshot(p,'inspect');throw e}finally{await ctx.close()}
}
try{
 for(const locale of before?['zh-TW']:['zh-TW','zh-CN','en','ja'])for(const width of [375,1366])await exercise(locale,width);
 assert.deepEqual(writes,[]);assert.deepEqual(errors,[]);
}finally{await browser.close();await stop();console.log({port,closed:!server.listening,writes,errors});}
