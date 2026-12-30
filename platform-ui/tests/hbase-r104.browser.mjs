import assert from 'node:assert/strict';
import {isolatedReview, before, latch} from './isolated-review-site.mjs';

const grants=['menu:explorer','tab:explorer:hbase','explorer:hbase:view'];
const table=(name,families)=>({name,namespace:name.split(':')[0],qualifier:name.split(':')[1],
  columnFamilies:families,enabled:true,regionCount:1,system:false});
const a=table('lab:events',['f','foo']), b=table('qa:notes',['log']);
const packed='a\\x00\\xFF', json='{"n":9007199254740993,"n":2}';
const cell=(value,bytes=value.length)=>({value,originalBytes:bytes,binary:false,truncated:false,timestamp:1700000000000});
const row=(rowkey,cells={},rowkeyBinary=false)=>({rowkey,rowkeyBinary,cells});
const page=(table,rows,nextCursor=null)=>({table,columns:[...new Set(rows.flatMap(r=>Object.keys(r.cells)))].sort(),
  rows,nextCursor,nextStartRow:null,hasMore:!!nextCursor,elapsedMs:7});
const cursor2='v1.ZDoy',cursor3='v1.'+Buffer.from(json).toString('base64url');
const prefixText=' sku: ',startText=prefixText+'\\x00 ';
function fixture(){
  const calls=[];
  let gate, fail=false, wrong=false;
  async function api({req,path,url,reply}){
    assert.equal(req.method(),'GET');
    if(path==='/explorer/clusters')return reply({kafka:[],doris:[],hbase:[
      {id:'hb',name:'QA',zkQuorum:'fixture.invalid',zkPort:1,source:'QA'}]});
    const base='/explorer/hbase/hb/';
    assert.ok(path.startsWith(base));
    const [,name,op]=decodeURIComponent(path.slice(base.length)).split('/');
    if(path.endsWith('/namespaces'))return reply([{name:'lab',system:false},{name:'qa',system:false}]);
    const params=Object.fromEntries(url.searchParams);
    if(path.endsWith('/tables'))return reply([a,b].filter(t=>!params.namespace||t.namespace===params.namespace));
    const tb=[a,b].find(t=>t.name===name);
    assert.ok(tb);
    if(!op)return reply({...tb,regions:[],columnFamilies:tb.columnFamilies.map(name=>({name,maxVersions:1,
      minVersions:0,timeToLive:3600,compression:'NONE',bloomFilter:'ROW',inMemory:false,blockCacheEnabled:true}))});
    assert.equal(op,'rows');
    calls.push({name,params});
    const wait=gate; gate=undefined;
    if(wait){wait.started.release();await wait.resume.wait;}
    try{
      if(fail){fail=false;return await reply(null,503);}
      if(wrong){wrong=false;return await reply(page(a.name,[row('wrong-table',{'f:a':cell('A_ONLY')})],cursor2));}
      if(name===b.name)return await reply(page(name,[row('note',{'log:item':cell('B_ONLY')})]));
      if(params.prefix==='damaged')return await reply(page(name,[row('damaged�',{'f:a':{
        ...cell('x'.repeat(65536)+'…(truncated)',70000),truncated:true}},true)]));
      if(params.prefix==='none')return await reply(page(name,[]));
      if(params.prefix==='bad')return await reply({...page(name,[row('bad1')]),hasMore:true,nextStartRow:'bad2'});
      if(params.prefix===prefixText){
        const cursor='v1.'+Buffer.from(prefixText+'z').toString('base64url');
        return await reply(params.cursor===cursor?page(name,[row(prefixText+'z')]):page(name,[row(startText)],cursor));
      }
      if(params.cursor===cursor3)return await reply(page(name,[row(json,{'f:a':cell('FINAL')})]));
      if(params.cursor===cursor2)return await reply(page(name,[row('d:2',{'foo:num':cell('PAGE_TWO')})],cursor3));
      return await reply(page(name,[
        row(packed,{'f:a':cell(''),'foo:num':cell('null')},true),
        row(packed,{'f:space':cell('  '),'foo:num':cell('123')}),
      ],cursor2));
    } catch(e){if(!wait)throw e;} finally{wait?.done.release();}
  }
  return {api,calls,fail:()=>{fail=true;},wrong:()=>{wrong=true;},pause:()=>{
    gate={started:latch(),resume:latch(),done:latch()};
    const g=gate;
    return {started:g.started.wait,release:async()=>{g.resume.release();await g.done.wait;}};
  }};
}

// Hold a single paint while the second page arrives. The user revisits the same
// Next button before that paint. Deliver the key to the actual focus owner.
if(process.argv.includes('--focus-probe')) {
  await isolatedReview('r110','/explorer', async visit=>{
    for(const width of [1366,375]) for(const locale of ['zh-TW','ja']) {
      const f=fixture();
      await visit(width,grants,f.api,async({p,id,click,shot})=>{
        const next=id('hbase-next'), prev=id('hbase-prev');
        await next.waitFor();
        await next.focus();
        const wait=f.pause();
        await p.keyboard.press('Enter');
        await wait.started;
        await p.evaluate(()=>{
          const callbacks=[], raf=window.requestAnimationFrame;
          window.requestAnimationFrame=cb=>callbacks.push(cb);
          window.flushPaint=()=>{
            window.requestAnimationFrame=raf;
            for(const cb of callbacks)cb(performance.now());
          };
        });
        await wait.release();
        await prev.waitFor();
        assert.equal(f.calls.length,2);
        assert.equal(f.calls[1].params.cursor,cursor2);
        await prev.focus();
        await next.focus();
        assert.ok(await next.evaluate(el=>el===document.activeElement));
        await p.evaluate(()=>window.flushPaint());
        const retained=await next.evaluate(el=>el===document.activeElement);
        assert.equal(retained,!before);
        await p.keyboard.press('Enter');
        if(before) {
          assert.equal(f.calls.length,2);
          assert.ok(await p.locator('.hb-pager [role=status]').evaluate(el=>el===document.activeElement));
        } else {
          await next.waitFor({state:'detached'});
          assert.equal(f.calls.length,3);
          assert.equal(f.calls[2].params.cursor,cursor3);
          assert.equal(await id('hbase-rows-grid').locator('td').first().getAttribute('title'),json);
        }
        await shot('focus-'+locale,p.locator('.hb-pager'));
        console.log(width,locale,'Next retained',retained,'row GETs',f.calls.length);
      },locale);
    }
  });
} else await isolatedReview('r104','/explorer',async visit=>{
  for(const width of [1366,375])for(const locale of before?['zh-TW']:['zh-TW','zh-CN','ja','en']){
    const f=fixture();
    await visit(width,grants,f.api,async({p,id,shot,click,mobile})=>{
      const grid=id('hbase-rows-grid'),next=id('hbase-next'),prev=id('hbase-prev'),first=id('hbase-first'),
        prefix=id('hbase-prefix'),start=id('hbase-start'),limit=id('hbase-limit'),family=id('hbase-family'),
        dialog=p.getByRole('dialog'),alert=p.locator('.hb-data [role=alert]').first();
      const td=(i,j)=>grid.locator('tbody tr').nth(i).locator('td').nth(j);
      const frame=()=>p.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()))));
      const picture=async(name,focus)=>{if(locale==='zh-TW')await shot(name,focus);};
      const catalog=async()=>{if(mobile && !(await p.locator('#hb-tables').isVisible()))await click(id('hb-catalog'));};
      const choose=async name=>{await catalog();await click(id('hbase-table-'+name));};
      const close=async()=>{await p.keyboard.press('Escape');await dialog.waitFor({state:'hidden'});};
      await p.evaluate(()=>Object.defineProperty(navigator,'clipboard',{value:{writeText:async v=>{window.qaCopy=v;}}}));
      await next.waitFor();
      assert.equal(await id('hbase-open-sql-btn').count(),0);
      assert.equal(await td(0,0).getAttribute('title'),await td(1,0).getAttribute('title'));
      assert.notEqual(await td(0,0).textContent(),await td(1,0).textContent());
      if(before){
        assert.equal(await td(0,1).innerText(),'');
        assert.equal(await td(1,1).innerText(),'null');
        assert.equal(await td(0,3).innerText(),'null');
        assert.equal(await family.count(),0);
      }
      const fold=async i=>{if(mobile)await click(id('hbase-toggle-'+i));};
      if(!before){
        const [empty,missing,spaces]={
          'zh-TW':['空內容','未回傳','只有空白'],'zh-CN':['空内容','未返回','仅空白'],
          en:['Empty','Not returned','Whitespace only'],ja:['空の値','未返却','空白のみ'],
        }[locale];
        if(mobile){
          assert.ok(await td(0,1).isHidden());
          assert.ok((await id('hbase-toggle-0').boundingBox()).height>=44);
          await id('hbase-toggle-0').press('Enter');
          assert.ok(await td(0,1).isVisible());
          await id('hbase-toggle-0').press('Space');
          assert.ok(await td(0,1).isHidden());
        }
        await fold(1);
        assert.ok((await td(1,1).innerText()).includes(missing));
        assert.ok((await td(1,2).innerText()).includes(spaces+' · 2 B'));
        await fold(0);
        assert.ok((await td(0,1).innerText()).includes(empty+' · 0 B'));
        assert.match(await td(0,3).innerText(),/null$/);
        await click(td(0,1));
        assert.match(await dialog.innerText(),/0 B/);
        assert.ok((await dialog.innerText()).includes(await td(0,0).locator('b').innerText()));
        assert.ok(await dialog.locator('button').last().isDisabled());
        await close();
        if(mobile)assert.ok((await next.boundingBox()).height>=44);
      }
      await picture('cells',grid);
      if(!before && locale!=='zh-TW')await shot('cells-'+locale,grid);
      await td(0,0).press('Enter');
      await dialog.waitFor();
      await picture('binary');
      if(!before){
        const copy=()=>dialog.locator('button').last().click();
        await copy();
        assert.equal(await p.evaluate(()=>window.qaCopy),packed);
        await click(id('hbase-hex'));
        assert.equal(await dialog.locator('pre').textContent(),'61 00 FF');
        await copy();
        assert.equal(await p.evaluate(()=>window.qaCopy),'61 00 FF');
        await picture('hex');
        await id('hbase-display').press('Enter');
        assert.equal(await dialog.locator('pre').textContent(),packed);
        await close();
        assert.ok(await td(0,0).evaluate(e=>document.activeElement===e));
        await click(td(1,0));
        assert.equal(await id('hbase-hex').count(),0);
        assert.equal(await dialog.locator('pre').textContent(),packed);
      }
      await close();
      if(!before){
        await family.selectOption('f');
        assert.equal(await td(0,3).count(),0);
        assert.equal(await grid.locator('tbody tr').count(),2);
        await fold(0);
        await picture('family',grid);
        assert.equal(f.calls.length,1);
      }
      const wait=f.pause();
      await click(next);
      await wait.started;
      // Open the old key while the next page is still in flight.
      await td(0,0).press('Space');
      await dialog.waitFor();
      await wait.release();
      await prev.waitFor();
      assert.equal(await td(0,0).getAttribute('title'),'d:2');
      assert.equal(await dialog.count(),before?1:0);
      await picture('arrival',grid);
      if(before)await close();
      else {
        await id('hbase-empty-family').waitFor();
        assert.equal(await family.inputValue(),'f');
        assert.equal(await grid.locator('tbody td').count(),1);
        await picture('no-family',grid);
        await family.selectOption('');
        assert.equal(f.calls.length,2);
        await fold(0);
        assert.match(await td(0,1).innerText(),/PAGE_TWO/);
        assert.deepEqual(f.calls.at(-1).params,{cursor:cursor2,limit:'50'});
      }
      await next.press('Enter');
      await grid.locator('td').first().getByText(json,{exact:true}).waitFor();
      assert.deepEqual(f.calls.at(-1).params,{cursor:cursor3,limit:'50'});
      await td(0,0).press('Enter');
      await dialog.locator('button').last().click();
      assert.equal(await p.evaluate(()=>window.qaCopy),before?'{\n  "n": 2\n}':json);
      await picture('json');
      await close();
      f.fail();
      await click(prev);
      await alert.waitFor();
      assert.equal(await td(0,0).getAttribute('title'),json);
      assert.deepEqual(f.calls.at(-1).params,{cursor:cursor2,limit:'50'});
      await picture('failed-back',grid);
      const toast=p.locator('.toast-enter button').first();
      if(await toast.isVisible())await click(toast);
      await click(prev);
      await next.waitFor();
      assert.deepEqual(f.calls.at(-1).params,{cursor:cursor2,limit:'50'});
      await prev.press('Enter');
      await prev.waitFor({state:'detached'});
      assert.deepEqual(f.calls.at(-1).params,{limit:'50'});
      if(!before){
        const search=id('hbase-search');
        await start.fill(startText);
        assert.equal(await next.count(),0);
        await prefix.fill(prefixText);
        await limit.fill('2');
        await start.press('Enter');
        await next.waitFor();
        assert.deepEqual(f.calls.at(-1).params,{prefix:prefixText,startRow:startText,limit:'2'});
        await click(next);
        await prev.waitFor();
        assert.deepEqual(f.calls.at(-1).params,{prefix:prefixText,cursor:'v1.'+Buffer.from(prefixText+'z').toString('base64url'),limit:'2'});
        await click(first);
        await next.waitFor();
        assert.deepEqual(f.calls.at(-1).params,{prefix:prefixText,startRow:startText,limit:'2'});
        await start.fill('');
        await prefix.fill('none');
        await click(search);
        await p.locator('.hb-pager [role=status]').filter({hasText:'7 ms'}).waitFor();
        assert.equal(await grid.locator('td').count(),0);
        assert.equal(await prev.count()+await next.count(),0);
        await picture('empty',grid);
        await prefix.fill('bad');
        await click(search);
        await alert.waitFor();
        assert.equal(await next.count(),0);
        await prefix.fill('damaged');
        await click(search);
        await td(0,0).press('Enter');
        await dialog.waitFor();
        assert.equal(await id('hbase-hex').count(),0);
        await close();
        await fold(0);
        await click(td(0,1));
        await dialog.waitFor();
        assert.match(await dialog.innerText(),/70,000 B/);
        assert.ok((await dialog.locator('pre').textContent()).endsWith('…(truncated)'));
        await close();
        await prefix.fill('');
        await click(search);
        await next.waitFor();
        await family.selectOption('foo');
        if(mobile){
          await id('hb-catalog').press('Enter');
          await id('hbase-table-lab:events').press('Escape');
          assert.ok(await id('hb-catalog').evaluate(e=>e===document.activeElement));
        }
        await catalog();
        await p.locator('#hb-tables input').fill('notes');
        assert.equal(await id('hbase-table-lab:events').count(),0);
        assert.equal(await td(0,0).getAttribute('title'),packed);
      }
      f.wrong();
      await choose(b.name);
      if(before){
        await grid.getByText('wrong-table').waitFor();
        await picture('mismatch',grid);
      } else {
        await alert.waitFor();
        assert.doesNotMatch(await grid.innerText(),/wrong-table|A_ONLY/);
        assert.equal(await next.count(),0);
        await picture('mismatch',grid);
        assert.equal(await family.inputValue(),'');
        await click(id('hbase-search'));
        await td(0,0).waitFor();
        assert.equal(await td(0,0).getAttribute('title'),'note');
        await catalog();
        await p.locator('#hb-tables input').fill('');
        await p.locator('#hb-tables select').selectOption('lab');
        await next.waitFor();
        assert.equal(await td(0,0).getAttribute('title'),packed);
        await catalog();
        await p.locator('#hb-tables select').selectOption('');
        await id('hbase-table-qa:notes').waitFor();
        await next.waitFor();
        const late=f.pause();
        await click(next);
        await late.started;
        await choose(b.name);
        await grid.getByText('note',{exact:true}).waitFor();
        await late.release();
        await frame();
        assert.equal(await td(0,0).getAttribute('title'),'note');
        assert.equal(await prev.count()+await next.count(),0);
        assert.equal(await prefix.inputValue()+await start.inputValue(),'');
        assert.deepEqual(f.calls.at(-1),{name:b.name,params:{limit:'2'}});
        await fold(0);
        await picture('table-b',grid);
      }
      console.log(width,locale,before?'empty/missing, stale modal, JSON rewrite, wrong table reproduced':'pass',f.calls.length,'row GETs');
    },locale);
  }
});
