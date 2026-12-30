// Validate evidence integrity separately from product expectations.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const base=new URL(process.argv.includes('--replay')?'./.local/replay/':'./evidence/',import.meta.url);
const data=JSON.parse(readFileSync(new URL('report.json',base),'utf8'));
assert.equal(data.base,'57c2319');
assert.ok(data.complete);
assert.equal(data.runs.length,14);
let points=0,shots=0,requests=0,failures=0;
for(const width of [1366,375]){
  for(const id of 'ODJIEAC'){
    const r=data.runs.find(x=>x.key===id+'-'+width);
    assert.ok(r?.complete,id);
    assert.deepEqual(r.errors,[]);
    assert.ok(r.events.every(e=>e.method==='GET'&&[200,503].includes(e.status)));
    const idx=r.events.findIndex(e=>e.status===503);
    assert.ok(idx>=0);
    const bad=r.events[idx];
    assert.equal(bad.name,{O:'/ops/components',D:'/datasources',J:'/jobs',I:'/datasources',
      E:'/explorer/clusters',A:'/rbac',C:'/clusters'}[id]);
    assert.ok(r.events.slice(idx+1).some(e=>e.env===bad.env&&e.name===bad.name&&e.status===200));
    const seq=r.steps.map(s=>s.label).join(' ');
    assert.equal(seq,{
      O:'loading 503 unknown newer late',D:'503 empty no-match a b',J:'loading 503 empty recovered inspect cancel',
      I:'saved restored 503 handoff',E:'503 empty recovered missing again',A:'503 read-only matrix restricted',
      C:'503 detail back'
    }[id]);
    if(id==='O'){
      const early=r.events.find(e=>e.fixture==='older'),late=r.events.find(e=>e.fixture==='newer');
      assert.equal(early.env,late.env);
      assert.ok(early.ms<=late.ms&&early.reply>late.reply);
      assert.ok(early.sample.checkedAt<late.sample.checkedAt);
      assert.equal(early.sample.status,'UP');
      assert.equal(late.sample.status,'DOWN');
      const newer=r.steps.find(s=>s.label==='newer'),last=r.steps.at(-1);
      assert.match(newer.row,/離線[\s\S]*08:02:00/);
      if(r.findings.includes('O-stale')){
        assert.match(last.row,/正常[\s\S]*08:01:00/);
        assert.match(newer.summary,/已確認異常\s+1/);
        assert.match(last.summary,/已確認異常\s+0/);
      }
    }
    for(const s of r.steps){
      assert.equal(s.overflow,0);
      points++;
      if(!s.shot)continue;
      assert.equal(s.shot,r.key+'-'+s.label+'.png');
      const png=readFileSync(new URL(s.shot,base));
      assert.equal(png.readUInt32BE(0),0x89504e47);
      assert.equal(png.readUInt32BE(16),width);
      assert.equal(png.readUInt32BE(20),width===375?812:768);
      shots++;
    }
    requests+=r.events.length;
    failures+=r.events.filter(e=>e.status===503).length;
  }
}
assert.equal(shots,42);
assert.equal(failures,14);
assert.equal(points,64);
console.log({points,shots,requests,failures,findings:data.defects});
