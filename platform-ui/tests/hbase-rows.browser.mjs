import assert from 'node:assert/strict';

// UI-only protocol test. Does not contact an HBase server or run SQL.
export async function checkRows(page, shot, before=false, base='http://127.0.0.1:56472') {
  assert.match(base,/^http:\/\/127\.0\.0\.1:\d+$/);
  assert.equal(new URL(page.url()).origin,base);
  const get=k=>page.getByTestId(k);
  const packed=String.raw`sku:\x00\x00\x00\x02`;
  const fixtureCursor='v1.c2t1OgAAAAI';
  const seen=[];
  const respond=(route,data)=>route.fulfill({json:{success:true,data}});
  await page.route('**/api/v1/explorer/clusters*',route=>respond(route,{kafka:[],doris:[],hbase:[
    {id:'qb47',name:'QA HBase',zkQuorum:'127.0.0.1',zkPort:1,source:'QA'}
  ]}));
  const table={name:'lab:packed',enabled:true,columnFamilies:['info'],regionCount:1};
  await page.route('**/api/v1/explorer/hbase/**',async route=>{
    const url=new URL(route.request().url());
    if(url.pathname.endsWith('/namespaces'))return respond(route,[{name:'lab'}]);
    if(url.pathname.endsWith('/tables'))return respond(route,[table,{...table,name:'lab:other'}]);
    const name=decodeURIComponent(url.pathname.split('/').at(url.pathname.endsWith('/rows')?-2:-1));
    if(!url.pathname.endsWith('/rows'))return respond(route,{...table,name});
    const params=Object.fromEntries(url.searchParams);
    seen.push(params);
    const later=params.cursor===fixtureCursor;
    if(later && params.prefix==='error')return route.fulfill({status:400,json:{success:false,code:'INVALID_ARGUMENT',message:'Invalid cursor'}});
    if(params.prefix==='slow')await new Promise(r=>setTimeout(r,850));
    const row=(rowkey,rowkeyBinary)=>({rowkey,rowkeyBinary,cells:{}});
    return respond(route,{table:name,columns:[],elapsedMs:3,
      rows:later?[row(packed,true),row(packed,false)]:[row(params.prefix==='slow'?'late':String.raw`sku:\x00\x00\x00\x01`,true)],
      hasMore:!later,nextCursor:later||params.prefix==='invalid'?null:fixtureCursor,nextStartRow:null
    }).catch(()=>{});
  });
  await page.goto(base+'/explorer',{waitUntil:'domcontentloaded'});
  await page.locator('main button').filter({hasText:'HBase 表瀏覽'}).first().click();
  const grid=get('hbase-rows-grid');
  await grid.waitFor({timeout:5000});
  await grid.locator('tbody tr').first().waitFor({timeout:5000});
  if(before){
    await shot('r47-cursor-before');
    console.log('R46 next page controls',await page.getByText('下一頁',{exact:true}).count());
    return;
  }
  const prefix=get('hbase-prefix'),start=get('hbase-start'),limit=get('hbase-limit');
  const next=get('hbase-next'),first=get('hbase-first');
  const shown=()=>next.waitFor({timeout:4000});
  await shown();
  await shot('r47-cursor-after');
  await start.fill(' sku:\\x00 ');
  assert.equal(await next.count(),0);
  await prefix.fill(' sku: ');
  await limit.fill('2');
  await prefix.press('Enter');
  await shown();
  assert.deepEqual(seen.at(-1),{prefix:' sku: ',startRow:' sku:\\x00 ',limit:'2'});
  await next.press('Enter');
  await grid.locator('tbody tr').nth(1).waitFor({timeout:4000});
  assert.deepEqual(seen.at(-1),{prefix:' sku: ',cursor:fixtureCursor,limit:'2'});
  assert.equal(await start.inputValue(),' sku:\\x00 ');
  assert.equal(await next.count(),0);
  const cells=grid.locator('tbody td');
  assert.equal(await cells.count(),2);
  assert.equal(await cells.nth(0).getAttribute('title'),await cells.nth(1).getAttribute('title'));
  assert.notEqual(await cells.nth(0).textContent(),await cells.nth(1).textContent());
  await shot('r47-binary');
  await first.click();
  await shown();
  assert.equal(seen.at(-1).startRow,' sku:\\x00 ');
  assert.equal(seen.at(-1).cursor,undefined);
  await limit.fill('3');
  assert.equal(await next.count(),0);
  await prefix.fill('slow');
  await Promise.all([page.waitForRequest(r=>r.url().includes('prefix=slow')),start.press('Enter')]);
  await prefix.fill('new');
  await start.press('Enter');
  await shown();
  await page.waitForTimeout(1050);
  assert(!(await grid.innerText()).includes('late'));
  await prefix.fill('error');
  await start.press('Enter');
  await shown();
  const requests=seen.length;
  await next.click();
  await page.getByText('續頁失敗',{exact:false}).waitFor({timeout:4000});
  assert.equal(seen.length,requests+1);
  assert.equal(await grid.locator('tbody tr').count(),1);
  await shot('r47-error');
  await prefix.fill('invalid');
  await get('hbase-search').click();
  await page.getByText('缺少續頁資訊',{exact:false}).waitFor({timeout:5000});
  assert.equal(await next.count(),0);
  await get('hbase-table-lab:other').click();
  await shown();
  assert.deepEqual(seen.at(-1),{limit:'3'});
  assert.equal(await prefix.inputValue(),'');
  assert.equal(await start.inputValue(),'');
  await page.setViewportSize({width:375,height:812});
  await next.scrollIntoViewIfNeeded();
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  await shot('r47-phone');
  console.log('Page and cursor resets, literal keys, old replies and 375 passed',seen.length);
}
