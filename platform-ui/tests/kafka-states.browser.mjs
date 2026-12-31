import assert from 'node:assert/strict';

// Synthetic browser API responses on the isolated fixture. Broker tests live in lab-kafka49.
export async function verifyKafka(page, shot) {
  const base = 'http://127.0.0.1:56472';
  assert.equal(new URL(page.url()).origin, base);
  const get = id => page.getByTestId('kafka-' + id);
  const visible = id => get(id).waitFor({timeout:5000});
  const respond = (route,data) => route.fulfill({json:{success:true,data}});
  const fail = route => route.fulfill({status:502,json:{success:false,message:'Unavailable'}});
  const servers = ['late','empty','fresh'].map(id=>({id,name:id,bootstrapServers:'127.0.0.1:1'}));
  const topic = name=>({name,messageCount:3,partitionCount:2,replicationFactor:1,partitions:[]});
  const headers = [{key:'region',value:'華東'},{key:'region',value:'華北'},{key:'empty',value:null}];
  const decoded = text=>({text,format:'TEXT'});
  let release, issued;
  const hold = new Promise(resolve=>{release=resolve});
  const started = new Promise(resolve=>{issued=resolve});
  await page.route('**/api/v1/explorer/clusters*',route=>respond(route,{kafka:servers,hbase:[],doris:[]}));
  await page.route('**/api/v1/explorer/kafka/**',async route=>{
    assert.equal(route.request().method(),'GET');
    const url = new URL(route.request().url());
    const id = url.pathname.split('/')[5];
    if(url.pathname.endsWith('/overview'))return respond(route,{brokers:[]});
    if(url.pathname.endsWith('/consumer-groups'))return fail(route);
    if(url.pathname.endsWith('/topics')){
      if(id==='late'){issued();await hold}
      return respond(route,id==='empty'?[]:[topic(id)]);
    }
    if(!url.pathname.endsWith('/messages'))return respond(route,topic(id));
    const keyword = url.searchParams.get('keyword');
    if(keyword==='bad')return fail(route);
    if(keyword==='slow')await new Promise(resolve=>setTimeout(resolve,850));
    const msg={topic:id,partition:0,offset:9,timestamp:1700000000000,key:decoded('K'),value:decoded(keyword||'demo')};
    return respond(route,{topic:id,partition:Number(url.searchParams.get('partition')),seek:url.searchParams.get('seek'),messages:[{...msg,headers:{region:'華北'},headerEntries:headers},
      {...msg,offset:8,headers:{legacy:'相容'}}],truncated:true,scannedCount:3,elapsedMs:8});
  });
  await page.goto(base+'/explorer',{waitUntil:'domcontentloaded'});
  await visible('loading');
  await started;
  const select=page.getByTestId('explorer-kafka-cluster-select');
  await select.selectOption('empty');
  await visible('create-topic-btn');
  assert.match(await get('sub-topics').innerText(),/\(0\)/);
  assert.equal(await get('fetch-messages-btn').count(),0);
  await shot('r51-empty');
  await select.selectOption('fresh');
  await visible('messages-list');
  release();
  await page.waitForTimeout(300);
  assert.equal(await get('topic-late').count(),0);
  await visible('topic-fresh');
  const list=get('messages-list');
  assert.match(await get('budget').innerText(),/5,000/);
  await list.locator('button').filter({hasText:'P0@9'}).click();
  const text=await list.innerText();
  assert.match(text,/華東[\s\S]*華北[\s\S]*null/);
  await list.evaluate(el=>el.scrollIntoView({block:'center'}));
  await shot('r51-headers');
  await list.locator('button').filter({hasText:'P0@8'}).click();
  assert.match(await list.innerText(),/相容/);
  const field=page.getByPlaceholder('user_id / event...');
  for(const q of ['slow','latest']){
    await field.fill(q);await field.press('Enter');await page.waitForTimeout(120);
  }
  await page.waitForTimeout(950);
  assert.match(await list.innerText(),/latest/);
  assert.doesNotMatch(await list.innerText(),/slow/);
  await field.fill('bad');await field.press('Enter');
  await page.getByRole('alert').filter({hasText:'讀取訊息失敗'}).waitFor({timeout:4000});
  assert.equal(await list.count(),0);
  await page.setViewportSize({width:375,height:812});
  const search=page.getByPlaceholder('搜尋 Topic...');
  await search.fill('absent');
  await page.getByRole('button',{name:'清除搜尋'}).click();
  assert(await search.evaluate(el=>document.activeElement===el));
  await get('sub-groups').click();await visible('failure');
  assert.equal(await get('create-topic-btn').count(),0);
  await shot('r51-groups');
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  console.log('Synthetic Kafka list, groups, errors, empty, cluster and keyword races, legacy + ordered headers pass');
}
