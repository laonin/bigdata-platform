import assert from 'node:assert/strict';

// Works on an open, idle cluster editor or its review/discard dialog. Never submits.
export async function measureActions(page, review = false) {
  const root = page.getByTestId(review ? 'confirm-dialog-overlay' : 'admin-cluster-modal');
  const primary = root.getByTestId(review ? 'confirm-dialog-confirm' : 'cluster-modal-save-btn');
  const controls = primary.locator(review ? '..' : 'xpath=ancestor::div[contains(@class,"cluster-actions")]').locator('button');
  const expected = review ? ['cancel','confirm'] : ['test','cancel','review'];
  if (!review && !await root.getByTestId('cluster-modal-test-btn').count()) expected.shift();
  assert.equal(await controls.count(),expected.length);
  await primary.evaluate(el=>el.scrollIntoView({block:'end',behavior:'instant'}));
  const boxes = await controls.evaluateAll(buttons=>buttons.map(button=>{
    const b=button.getBoundingClientRect();
    const id=button.dataset.testid;
    const key=id==='cluster-modal-test-btn'?'test':id==='cluster-modal-save-btn'?'review':
      id==='confirm-dialog-confirm'?'confirm':'cancel';
    return {key,x:Math.round(b.x),y:Math.round(b.y),w:Math.round(b.width),h:Math.round(b.height),
      clipped:button.scrollWidth>button.clientWidth || button.scrollHeight>button.clientHeight ||
        b.left<0 || b.right>innerWidth || [...button.children].some(el=>el.scrollWidth>el.clientWidth && el.clientWidth>0)};
  }));
  const tabs=[];
  await controls.first().focus();
  for(let i=0;i<boxes.length;i++){
    if(i)await page.keyboard.press('Tab');
    const item=controls.nth(i);
    const focused=await item.evaluate(button=>document.activeElement===button);
    const reachable=await item.evaluate(button=>{
      const b=button.getBoundingClientRect();
      return [b.left+6,b.right-6].every(x=>[b.top+6,b.bottom-6].every(y=>
        button.contains(document.elementFromPoint(x,y))));
    });
    tabs.push({focused,reachable});
  }
  return {expected,boxes,tabs,width:page.viewportSize().width};
}

export function assertActionLayout({expected,boxes,tabs,width}) {
  assert.deepEqual(boxes.map(b=>b.key),expected,'DOM order');
  for(let i=0;i<boxes.length;i++){
    const b=boxes[i];
    for(const a of boxes.slice(0,i)){
      const nextRow=a.y+a.h<=b.y;
      const sameRow=Math.abs(a.y+a.h/2-b.y-b.h/2)<=1 && a.x+a.w<=b.x;
      assert.ok(nextRow || sameRow, `${a.key} is staggered or reversed relative to ${b.key}`);
    }
  }
  if(width<640){
    const [cancel,primary]=boxes.slice(-2);
    assert.equal(cancel.y,primary.y,'cancel and primary must share the row');
    assert.ok(primary.w>cancel.w,'primary action must be wider');
    if(expected[0]==='test'){
      const test=boxes[0];
      assert.equal(test.x,cancel.x);
      assert.ok(Math.abs(test.x+test.w-primary.x-primary.w)<=1,'test must span both columns');
    }
  }
  for(const [i,b] of boxes.entries()){
    assert.ok(!b.clipped && b.w>=44 && b.h>=44, b.key+' clipped or too small');
    assert.ok(tabs[i].focused && tabs[i].reachable,b.key+' Tab focus or hit area obscured');
  }
}
