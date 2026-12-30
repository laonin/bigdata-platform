import assert from 'node:assert/strict';

// A fresh signed-in isolated QA page. Only cluster inventory responses are
// simulated. Do not send SQL, or configure a cluster on any server.
export async function verifyInventoryChange(page, shot=async()=>{}) {
  assert.equal(new URL(page.url()).origin,'http://127.0.0.1:56472');
  const get=id=>page.getByTestId(id);
  const refresh=get('reload-clusters'),held=get('held-sql'),dialog=get('confirm-dialog-overlay');
  const original='qa-doris',other='qa37-alternate';
  const entry=id=>({id,name:id,feHost:'127.0.0.1',queryPort:1,source:'QA'});
  const list=(targets)=>({success:true,data:{
    kafka:[],hbase:[{id:'hb37',name:'QA HBase',zkQuorum:'127.0.0.1',zkPort:1,source:'QA'}],
    doris:targets.map(entry)
  }});
  let mode='both',sends=0,late=false;
  page.on('request',req=>{
    if(req.url().includes('/explorer/')&&req.method()!=='GET')sends++;
  });
  await page.route('**/api/v1/explorer/clusters*',async route=>{
    if(mode==='failed')return route.fulfill({status:503,json:{success:false,message:'QA unavailable'}});
    if(mode==='late'){
      late=true;
      await new Promise(resolve=>setTimeout(resolve,900));
      return route.fulfill({json:list([other])}).catch(()=>{});
    }
    if(mode==='empty')return route.fulfill({json:{success:true,data:{kafka:[],hbase:[],doris:[]}}});
    return route.fulfill({json:list(mode==='removed'?[other]:[original,other])});
  });
  await get('sidebar-nav-explorer').click();
  await get('explorer-tab-doris').click();
  const target=get('explorer-doris-cluster-select'),editor=get('doris-sql-editor');
  await editor.fill('SELECT 3702');
  await page.setViewportSize({width:375,height:812});
  mode='removed';
  await refresh.click();
  await held.waitFor();
  await refresh.locator('xpath=self::*[@aria-busy="false"]').waitFor();
  assert.equal(await held.inputValue(),'SELECT 3702');
  assert.equal(await target.inputValue(),original);
  assert.equal(await get('doris-sql-run-btn').count(),0);
  await shot('r37-missing');
  await target.selectOption(other);
  await dialog.waitFor();
  await page.keyboard.press('Escape');
  await dialog.waitFor({state:'detached'});
  assert.equal(await held.inputValue(),'SELECT 3702');
  assert.equal(await target.inputValue(),original);
  mode='failed';
  await refresh.click();
  await page.locator('.explorer-warning[role=alert]').waitFor();
  assert.equal(await held.inputValue(),'SELECT 3702');
  await shot('r37-failed');
  mode='late';
  await refresh.click();
  for(let i=0;!late&&i<50;i++)await new Promise(resolve=>setTimeout(resolve,20));
  assert(late);
  mode='both';
  await refresh.click();
  await editor.waitFor();
  await new Promise(resolve=>setTimeout(resolve,1150));
  assert.equal(await editor.inputValue(),'SELECT 3702');
  assert.equal(await target.inputValue(),original);
  await shot('r37-restored');
  mode='removed';
  await refresh.click();
  await held.waitFor();
  await target.selectOption(other);
  await get('confirm-dialog-confirm').click();
  await editor.waitFor();
  assert.notEqual(await editor.inputValue(),'SELECT 3702');
  assert.equal(await target.inputValue(),other);
  await get('explorer-tab-sql').click();
  await get('hbase-sql-editor').fill('SELECT 3703');
  mode='empty';await refresh.click();
  await held.waitFor();
  assert.equal(await held.inputValue(),'SELECT 3703');
  assert.equal(await get('hbase-sql-run-btn').count(),0);
  await shot('r37-hbase');
  mode='both';await refresh.click();
  await get('hbase-sql-editor').waitFor();
  assert.equal(await get('hbase-sql-editor').inputValue(),'SELECT 3703');
  assert.equal(sends,0);
}
