import assert from 'node:assert/strict';

// UI-only protocol test. Does not contact an HBase server or run SQL.
export async function checkWorkspace(page, shot, before=false, base='http://127.0.0.1:56472') {
  assert.match(base,/^http:\/\/127\.0\.0\.1:\d+$/);
  assert.equal(new URL(page.url()).origin,base);
  const get=k=>page.getByTestId(k);
  const packed=String.raw`sku:\x00\x00\x00\x02`;
  const fixtureCursor='v1.c2t1OgAAAAI';
  let failBack=false;const seen=[];
  const respond=(route,data)=>route.fulfill({json:{success:true,data}});
  await page.route('**/api/v1/explorer/clusters*',route=>respond(route,{kafka:[],doris:[],hbase:[
    {id:'qb47',name:'QA HBase',zkQuorum:'127.0.0.1',zkPort:1,source:'QA'}
  ]}));
  const table={name:'lab:packed',enabled:true,columnFamilies:['info'],regionCount:1};
  await page.route('**/api/v1/explorer/hbase/**',async route=>{
    const url=new URL(route.request().url());
    if(url.pathname.endsWith('/namespaces'))return respond(route,[{name:'lab'}]);
    if(url.pathname.endsWith('/tables'))return respond(route,[table,{...table,name:'lab:other'}]);
    if(!url.pathname.endsWith('/rows'))return respond(route,table);
    const params=Object.fromEntries(url.searchParams);
    seen.push(params);
    const later=params.cursor===fixtureCursor;
    const end=params.cursor==='v1.bGFzdA';
    if(failBack&&later)return route.fulfill({status:503,json:{success:false,message:'unavailable'}});

    if(params.prefix==='slow')await new Promise(r=>setTimeout(r,850));
    const row=(rowkey,rowkeyBinary)=>({rowkey,rowkeyBinary,cells:{}});
    return respond(route,{table:table.name,columns:[],elapsedMs:3,
      rows:end?[row('final',false)]:later?[row(packed,true),row(packed,false)]:[row(params.prefix==='slow'?'late':String.raw`sku:\x00\x00\x00\x01`,true)],
      hasMore:!end,nextCursor:end?null:later?'v1.bGFzdA':fixtureCursor,nextStartRow:null
    }).catch(()=>{});
  });
  await page.goto(base+'/explorer',{waitUntil:'domcontentloaded'});
  await page.locator('main button').filter({hasText:'HBase 表瀏覽'}).first().click();
  const grid=get('hbase-rows-grid');
  await grid.waitFor({timeout:5000});
  await grid.locator('tbody tr').first().waitFor({timeout:5000});
  const line=await page.locator('.hb-filters input').evaluateAll(els=>els.map(e=>e.getBoundingClientRect().y));
  assert(Math.max(...line)-Math.min(...line)<2);
  await shot('r50-work-after');
  const next=get('hbase-next'),prev=get('hbase-prev');
  const checkContrast=()=>page.evaluate(()=>{
    function luminance(value) {
      const c=value.match(/[0-9]+/g).slice(0,3).map(n=>Number(n)/255).map(x=>x<=0.04045?x/12.92:((x+.055)/1.055)**2.4);
      return .2126*c[0]+.7152*c[1]+.0722*c[2];
    }
    return ['.hb-filters label','.hb-pager','th','td','[data-testid=hbase-search]'].map(s=>{
      const node=document.querySelector('.hb-workspace '+s);
      let p=node;
      while(getComputedStyle(p).backgroundColor==='rgba(0, 0, 0, 0)')p=p.parentElement;
      const fg=luminance(getComputedStyle(node).color),bg=luminance(getComputedStyle(p).backgroundColor);
      return Number(((Math.max(fg,bg)+.05)/(Math.min(fg,bg)+.05)).toFixed(2));
    });
  });
  const contrast=await checkContrast();console.log('contrast',contrast);assert(contrast.every(x=>x>=4.5));
  await page.setViewportSize({width:375,height:812});await page.waitForTimeout(220);
  await shot('r50-phone-after');
  const fetchBox=await get('hbase-search').boundingBox();console.log('fetch',fetchBox.y);
  assert(fetchBox.y+fetchBox.height<740);
  await get('hb-catalog').press('Enter');
  await get('hbase-table-lab:packed').press('Escape');
  assert(await get('hb-catalog').evaluate(e=>document.activeElement===e));
  await get('hbase-start').fill('sku:');
  await get('hbase-prefix').fill('sku:');
  await get('hbase-search').click();
  await next.press('Enter');
  await grid.locator('tbody tr').nth(1).waitFor();
  await shot('r50-page2');
  await page.evaluate(()=>Object.defineProperty(navigator,'clipboard',{value:{writeText:async v=>{window.copiedKey=v}}}));
  await grid.locator('tbody td').first().press('Enter');
  const dialog=page.getByRole('dialog');
  await dialog.waitFor({timeout:4000});await shot('r50-key');
  await dialog.locator('button').last().click();
  assert.equal(await page.evaluate(()=>window.copiedKey),packed);
  await page.keyboard.press('Escape');await page.waitForTimeout(280);
  await next.press('Enter');await grid.getByText('final').waitFor();
  failBack=true;
  await prev.click();await page.locator('.hb-data [role=alert]').waitFor();
  assert(await grid.getByText('final').isVisible());await shot('r50-failed');
  failBack=false;await prev.press('Enter');await grid.locator('tbody tr').nth(1).waitFor();
  assert.equal(seen.at(-1).cursor,fixtureCursor);
  await prev.press('Enter');await prev.waitFor({state:'detached'});
  assert.equal(seen.at(-1).startRow,'sku:');assert.equal(seen.at(-1).prefix,'sku:');
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  await page.evaluate(()=>localStorage.setItem('bdp-theme','light'));await page.reload({waitUntil:'domcontentloaded'});
  await get('explorer-tab-hbase').click();await grid.locator('tbody tr').first().waitFor();
  const light=await checkContrast();console.log('light contrast',light);assert(light.every(x=>x>=4.5));
  await shot('r50-light');console.log('workspace checks passed');
}
