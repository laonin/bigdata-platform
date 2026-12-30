// Node 24. Reuse the checkout's own component test setup and replace transport with a synthetic one.
import {readFileSync} from 'node:fs';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';

const cwd=fileURLToPath(new URL('../../../platform-ui/tests/',import.meta.url));
const base=readFileSync(new URL('../../../platform-ui/tests/editor-run.test.mjs',import.meta.url),'utf8');
const start=base.indexOf("test('DML review");
assert.ok(start>0);
const extra=String.raw`
const {ApiError}=await import('../src/api/client.ts');
for(const kind of ['same','renamed','rejected','changedSql','padded']){
test('review-'+kind,async t=>{
  const uncertain=new Map(), seen=[];
  const u=setup(t,{uncertain});
  globalThis.submit=async(_url,opt)=>{
    seen.push(JSON.parse(opt.body));
    if(seen.length===1){
      if(kind==='rejected')throw Object.assign(new ApiError('Invalid SQL'),{status:400,code:'INVALID_EDITOR_SQL'});
      throw new Error('lost response');
    }
    return 61;
  };
  u.open();u.check();await act(async()=>{u.confirm().onClick()});
  const pending=uncertain.size;
  act(()=>u.buttons()[1].props.onClick());
  if(kind==='renamed')u.update({source:{...source,name:'Renamed label'}});
  if(kind==='changedSql')u.update({getSql:()=>sql.replace('65','70')});
  if(kind==='padded')u.update({getSql:()=>sql+'\n'});
  u.open();u.check();await act(async()=>{u.confirm().onClick()});
  const [a,b]=seen;
  console.log('RESULT',kind,JSON.stringify({sameScript:a.script===b.script,sameRequest:a.requestId===b.requestId,sameTarget:a.datasourceId===b.datasourceId,pending,retained:uncertain.size}));
  if(kind==='rejected')assert.equal(pending,0);
  if(kind==='same'||kind==='renamed')assert.equal(a.requestId,b.requestId);
  if(kind==='changedSql')assert.notEqual(a.requestId,b.requestId);
})
}
`;
const out=spawnSync(process.execPath,['--input-type=module'],{cwd,encoding:'utf8',input:base.slice(0,start)+extra});
process.stdout.write(out.stdout);
process.stderr.write(out.stderr);
process.exitCode=out.status??1;
