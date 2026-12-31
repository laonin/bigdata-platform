import {after,test} from 'node:test';
import assert from 'node:assert/strict';
import {existsSync,readFileSync} from 'node:fs';
import {registerHooks} from 'node:module';
import ts from 'typescript';
import {createElement as h} from 'react';
import renderer from 'react-test-renderer';
const {create,act}=renderer;
const hooks=registerHooks({
  resolve(name,ctx,next) {
    if(name.startsWith('.')) for(const ext of ['.ts','.tsx']){
      const url=new URL(name+ext,ctx.parentURL);
      if(existsSync(url))return next(url.href,ctx);
    }
    return next(name,ctx);
  },
  load(url,ctx,next){
    const mock=source=>({format:'module',source,shortCircuit:true});
    if(url.endsWith('/WorkbenchDrawer.tsx'))return mock('export function WorkbenchDrawer({children}){return children}');
    if(url.endsWith('/I18nContext.tsx'))return mock("export const useI18n=()=>({locale:'en',t:x=>x})");
    if(url.endsWith('/api/client.ts'))return mock('export class ApiError extends Error{}; export const isAbortError=()=>false;export const request=(...args)=>globalThis.submit(...args)');
    if(!url.endsWith('.tsx'))return next(url,ctx);
    return mock(ts.transpileModule(readFileSync(new URL(url),'utf8'),{compilerOptions:{
      jsx:ts.JsxEmit.ReactJSX,module:ts.ModuleKind.ESNext,target:ts.ScriptTarget.ES2020,
    }}).outputText);
  },
});
after(()=>{hooks.deregister();delete globalThis.submit;});
const {EditorRun}=await import('../src/pages/offline/EditorRun.tsx');
const {executionTarget,requestKey,reviewWholeScript,reviewLines}=await import('../src/pages/offline/editorRunPolicy.ts');
const source={id:19,name:'synthetic',database:'lab',type:'MYSQL_SQL',physicalClusterId:'unique',availability:'MAPPED'};
const saved={id:8,code:'test',revision:9,draft:{type:source.type,datasourceId:19,script:'SELECT 1'}};
const sql='INSERT INTO lab.sales(id) VALUES (65)';
const task={...saved,draft:{...saved.draft,script:sql+'; SELECT 1'}};
function setup(t,changes={}){
  const calls=[],done=[];
  globalThis.submit=async(...args)=>{calls.push(args);return 29;};
  const props={task,saved,source,getSql:()=>sql,selected:true,busy:false,blocked:false,onSubmitted:id=>done.push(id),...changes};
  let tree;
  act(()=>{tree=create(h(EditorRun,props));});
  t.after(()=>act(()=>tree.unmount()));
  const buttons=()=>tree.root.findAllByType('button');
  const open=()=>act(()=>buttons()[0].props.onClick());
  const confirm=()=>buttons().at(-1).props;
  const check=()=>act(()=>tree.root.findByType('input').props.onChange({target:{checked:true}}));
  const update=extra=>act(()=>tree.update(h(EditorRun,{...props,...extra})));
  return {open,confirm,check,update,calls,done,buttons,find:props=>tree.root.findByProps(props)};
}

test('DML review freezes just the selection, suppresses double submit and leaves the saved draft alone',async t=>{
  const u=setup(t);
  u.open();
  assert.equal(u.confirm().disabled,true);
  u.check();assert.equal(u.confirm().disabled,false);
  const send=u.confirm().onClick;
  await act(async()=>{send();send();});
  assert.equal(u.calls.length,1);
  assert.equal(u.calls[0][0],'/api/v1/offline-tasks/8/editor-runs');
  const body=JSON.parse(u.calls[0][1].body);
  assert.equal(body.script,sql);
  assert.equal(body.confirmWrite,true);
  assert.equal(body.revision,9);
  assert.deepEqual(u.done,[29]);
  assert.equal(saved.draft.script,'SELECT 1');
});

test('no request after cancel, scope change, missing selection or blocked worker',t=>{
  const u=setup(t);
  u.open();u.check();act(()=>u.buttons()[1].props.onClick());
  assert.equal(u.calls.length,0);
  u.open();assert.equal(u.confirm().disabled,true);u.check();
  for(const update of [{source:{...source,physicalClusterId:'second'}},{blocked:true},{task:{...task,revision:10}}]){
    u.update(update);assert.equal(u.confirm().disabled,true);
  }
  u.update({getSql:()=>undefined});act(()=>u.buttons()[1].props.onClick());u.open();
  assert.equal(u.confirm().disabled,true);assert.equal(u.calls.length,0);
});

test('lost acknowledgement preserves request ID when retrying in the same review',async t=>{
  const u=setup(t,{getSql:()=>'SELECT 42'});
  const requests=[];
  globalThis.submit=async(_url,options)=>{
    requests.push(JSON.parse(options.body));
    if(requests.length===1)throw new Error('transport');
    return 42;
  };
  u.open();await act(async()=>{u.confirm().onClick();});
  await act(async()=>{u.confirm().onClick();});
  assert.equal(requests.length,2);assert.deepEqual(requests[0],requests[1]);
  assert.equal(requests[1].confirmWrite,false);assert.deepEqual(u.done,[42]);
});

test('reopening an uncertain write renews confirmation, reuses its ID only until success',async t=>{
  const pending=new Map();
  const u=setup(t,{uncertain:pending});
  const requests=[];
  globalThis.submit=async(_url,options)=>{
    requests.push(JSON.parse(options.body));
    if(requests.length===1)throw new Error('transport');
    return 42;
  };
  u.open();u.check();await act(async()=>{u.confirm().onClick();});
  assert.equal(pending.size,1);
  act(()=>u.buttons()[1].props.onClick());u.open();
  assert.equal(u.confirm().disabled,true);
  u.check();await act(async()=>{u.confirm().onClick();});
  assert.deepEqual(requests[0],requests[1]);assert.equal(pending.size,0);
  u.open();u.check();await act(async()=>{u.confirm().onClick();});
  assert.notEqual(requests[1].requestId,requests[2].requestId);
});

test('source and revision must both match, current task must exist and use a mapped source',()=>{
  assert.ok(executionTarget(task,saved,source));
  for(const draft of [{...task,id:0},{...task,revision:10},{...task,draft:{...task.draft,datasourceId:42}}]){
    assert.equal(executionTarget(draft,saved,source),false);
  }
  for(const availability of ['UNMAPPED','CONFLICT','UNVERIFIED',undefined])assert.equal(executionTarget(task,saved,{...source,availability}),false);
  assert.match(requestKey(),/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
});

const {ApiError}=await import('../src/api/client.ts');
function reject(status,code){
  return Object.assign(new ApiError('synthetic'),{status,code});
}
test('display rename does not create a second write after transport or 5xx, changed script or physical destination must',async t=>{
  const pending=new Map(),u=setup(t,{uncertain:pending});
  const requests=[];
  globalThis.submit=async(_url,options)=>{
    if(_url.endsWith('/editor-preview'))return {script:sql,write:true,limited:false,otherDatabase:'lab',mysqlCast:false};
    requests.push(JSON.parse(options.body));
    if(requests.length===1)throw new Error('transport');
    throw reject(503,'SERVICE_UNAVAILABLE');
  };
  async function retry(){
    await act(async()=>u.buttons()[0].props.onClick());assert.equal(u.confirm().disabled,true);
    u.check();await act(async()=>{u.confirm().onClick();});
    act(()=>u.buttons()[1].props.onClick());
  }
  await retry();u.update({source:{...source,name:'renamed',cluster:'new label'}});await retry();
  await retry();assert.equal(pending.size,1);
  assert.equal(new Set(requests.map(r=>r.requestId)).size,1);
  u.update({getSql:()=>sql+' '});await retry();
  u.update({source:{...source,database:'second'}});await retry();
  u.update({source:{...source,physicalClusterId:'other'}});await retry();
  assert.equal(new Set(requests.map(r=>r.requestId)).size,4);
});
test('an explicit SQL rejection is not an unknown outcome, transport-like errors retain the key',async t=>{
  for(const [status,code,keep] of [[400,'INVALID_EDITOR_SQL',false],[400,'WRITE_FILTER_REQUIRED',false],
    [409,'STALE_REVISION',false],[408,'HTTP_TIMEOUT',true],[502,'INVALID_EDITOR_SQL',true],[400,'HTTP_ERROR',true]]){
    const pending=new Map(),u=setup(t,{uncertain:pending});
    globalThis.submit=async()=>{throw reject(status,code)};
    u.open();u.check();await act(async()=>{u.confirm().onClick()});
    assert.equal(pending.size,Number(keep),code);
    act(()=>u.buttons()[1].props.onClick());u.open();
    assert.equal(u.buttons()[0].parent.findAllByProps({role:'alert'}).length,Number(keep));
  }
});

test('dated write previews are frozen, invalidate acknowledgement and recheck unchanged live range',async t=>{
  const raw="DELETE FROM lab.sales WHERE d='${yyyy-MM-dd}'";
  let from=4;
  const plan={...saved,draft:{...saved.draft,zone:'Asia/Taipei'}};
  const u=setup(t,{saved:plan,getSql:()=>raw,business:'2026-12-25T16:30',
    getRange:()=>({from,to:from+raw.length,text:raw})});
  const writes=[];
  globalThis.submit=async(url,opt)=>{
    const b=JSON.parse(opt.body);
    if(url.endsWith('/editor-preview')){
      assert.equal(b.context.template,raw);
      const date=new Date(b.context.bizTime+28800000).toISOString().slice(0,10);
      return {script:raw.replace('${yyyy-MM-dd}',date),write:true,limited:false,mysqlCast:false};
    }
    writes.push(b);return 38;
  };
  const ack=()=>act(()=>u.find({type:'checkbox'}).props.onChange({target:{checked:true}}));
  await act(async()=>u.buttons()[0].props.onClick());
  assert.ok(u.confirm().disabled);ack();assert.ok(!u.confirm().disabled);
  act(()=>u.find({type:'datetime-local'}).props.onChange({target:{value:'2026-12-29T16:30'}}));
  assert.ok(u.confirm().disabled);
  await act(async()=>u.find({'data-testid':'expand-sql'}).props.onClick());
  assert.ok(u.confirm().disabled);ack();
  from=8;
  await act(async()=>u.confirm().onClick());
  assert.equal(writes.length,0);
  assert.ok(u.confirm().disabled);
  await act(async()=>u.buttons()[0].props.onClick());
  ack();
  await act(async()=>u.confirm().onClick());
  assert.equal(writes.length,1);
  assert.equal(writes[0].script,"DELETE FROM lab.sales WHERE d='2026-12-26'");
  assert.equal(writes[0].context.template,raw);
  assert.equal(writes[0].confirmWrite,true);
});

test('Doris SELECT never falls back to dispatch after denied permission or a lost response',async t=>{
  const target={...source,type:'DORIS_SQL',cluster:'qa'};
  const buf={...saved,draft:{...saved.draft,type:target.type,zone:'Asia/Taipei'}};
  const u=setup(t,{task:buf,saved:buf,source:target,getSql:()=>buf.draft.script,canQuery:false,onResult:()=>assert.fail()});
  const calls=[];
  globalThis.submit=async path=>{
    calls.push(path.split('/').at(-1));
    if(path.endsWith('/editor-preview'))return {script:buf.draft.script,limited:false,mysqlCast:false,write:false};
    throw new Error('no response');
  };
  u.open();
  assert.ok(u.find({'data-testid':'query-error'}));assert.deepEqual(calls,[]);
  u.update({canQuery:true});
  const click=u.buttons()[0].props.onClick;
  await act(async()=>{click();click()});
  assert.deepEqual(calls,['editor-query']);
  assert.ok(u.find({'data-testid':'query-error'}));
  assert.deepEqual(u.done,[]);
});

test('static MySQL cross-database and cast hints ask for server review before confirmation',async t=>{
  const raw='SELECT CAST(x AS BIGINT) FROM external.fixture';
  const u=setup(t,{getSql:()=>raw});
  const calls=[];
  globalThis.submit=async path=>{
    calls.push(path.split('/').at(-1));
    return {script:raw,limited:true,otherDatabase:'external',mysqlCast:true,write:false};
  };
  await act(async()=>u.buttons()[0].props.onClick());
  assert.ok(u.confirm().disabled);
  assert.deepEqual(calls,['editor-preview']);
});

test('Doris copy only resolves authorized exact mapped matches and never executes',async t=>{
  const raw='SELECT CAST(a AS BIGINT) FROM warehouse.daily';
  const one={...source,id:85,type:'DORIS_SQL',cluster:'west',database:'warehouse'};
  const two={...one,id:89,cluster:'east',physicalClusterId:'east'};
  const excluded=[{...one,id:5,type:'DORIS_SINK'},{...one,id:6,availability:'CONFLICT'},
    {...one,id:7,availability:'UNVERIFIED'},{...one,id:8,availability:'UNMAPPED'},
    {...one,id:9,database:'Warehouse'},{...one,id:10,physicalClusterId:''},{...one,id:11,cluster:undefined}];
  const copied=[],calls=[];
  const u=setup(t,{getSql:()=>raw,sources:[one,two,...excluded],copySource:s=>copied.push(s)});
  globalThis.submit=async url=>{
    calls.push(url);
    return {script:raw,targetDatabase:'warehouse',otherDatabase:'warehouse',limited:true,mysqlCast:true,write:false};
  };
  await act(async()=>u.buttons()[0].props.onClick());
  const control=()=>u.find({'data-testid':'doris-choice'});
  const clone=()=>u.find({'data-testid':'copy-doris'});
  assert.equal(control().findAllByType('option').length,3);
  assert.ok(clone().props.disabled);
  act(()=>control().props.onChange({target:{value:control().findAllByType('option')[2].props.value}}));
  assert.ok(!clone().props.disabled);
  // Removing the chosen east cluster cannot silently change the user's intent to west.
  u.update({sources:[one,...excluded]});
  assert.throws(clone);
  u.update({sources:excluded});
  assert.throws(clone);
  u.update({copySource:undefined});
  assert.throws(clone);
  u.update({sources:[one,...excluded]});
  await act(async()=>u.buttons()[0].props.onClick());
  act(()=>clone().props.onClick());
  assert.deepEqual(copied,[one]);
  assert.deepEqual(calls,Array(2).fill('/api/v1/offline-tasks/8/editor-preview'));
});

const {localDay,startOfDay}=await import('../src/pages/offline/selectionReview.ts');
test('task calendar uses the first valid local minute across date, DST and offset boundaries',()=>{
  for(const [day,zone,utc] of [
    ['2026-12-26','Asia/Taipei','2026-12-25T16:00'],
    ['2026-12-26','Asia/Kathmandu','2026-12-25T18:15'],
    ['2026-03-08','America/New_York','2026-03-08T05:00'],
    ['2026-03-09','America/New_York','2026-03-09T04:00'],
    ['2026-11-01','America/New_York','2026-11-01T04:00'],
    ['2026-11-02','America/New_York','2026-11-02T05:00'],
    ['2018-11-04','America/Sao_Paulo','2018-11-04T03:00'],
    ['2024-02-29','Pacific/Kiritimati','2024-02-28T10:00']
  ]){
    assert.equal(startOfDay(day,zone),utc);assert.equal(localDay(utc,zone),day);
    assert.notEqual(localDay(new Date(Date.parse(utc+'Z')-60000).toISOString().slice(0,16),zone),day);
  }
  assert.equal(startOfDay('2011-12-30','Pacific/Apia'),'');
  assert.equal(startOfDay('2026-02-29','UTC'),'');
  assert.equal(startOfDay('2026-04-11','Missing/Zone'),'');
  assert.equal(localDay('','Asia/Taipei'),'');
});
test('empty result adjustment checks the complete document and range before reopening, no automatic request',async t=>{
  const raw="SELECT '${yyyy-MM-dd}'";
  const buf={...saved,draft:{...saved.draft,type:'DORIS_SQL',zone:'Asia/Taipei',script:raw+';DELETE FROM t'}};
  const sourceDoris={...source,type:'DORIS_SQL',cluster:'west'};
  const adjustDate={current:null};
  let from=0;
  const u=setup(t,{adjustDate,getSql:()=>raw,getRange:()=>({from,to:from+raw.length,text:raw}),task:buf,saved:buf,
    canQuery:true,source:sourceDoris});
  const last={taskId:8,revision:9,physical:'unique',sourceId:19,database:'lab',zone:'Asia/Taipei',
    original:buf.draft.script,from:0,to:raw.length,business:Date.parse('2026-12-25T16:00Z')};
  for(const changed of [{taskId:7},{revision:8},{physical:'other'},{sourceId:5},{database:'other'},
    {zone:'UTC'},{original:raw},{from:1},{to:1}])assert.equal(adjustDate.current({...last,...changed}),false);
  from=4;assert.equal(adjustDate.current(last),false);
  from=0;
  act(()=>{assert.equal(adjustDate.current(last),true)});
  assert.equal(u.find({type:'date'}).props.value,'2026-12-26');
  assert.ok(u.confirm().disabled);
  act(()=>u.find({type:'date'}).props.onChange({target:{value:'2026-12-30'}}));
  assert.equal(u.find({type:'datetime-local'}).props.value,'2026-12-29T16:00');
  assert.ok(u.confirm().disabled);assert.deepEqual(u.calls,[]);
});

test('same-date input retains minutes, explicit day start invalidates prior write approval',async t=>{
  const raw="DELETE FROM lab.sales WHERE d='${yyyy-MM-dd}'";
  const u=setup(t,{saved:{...saved,draft:{...saved.draft,zone:'Asia/Taipei'}},business:'2026-12-26T05:40',getSql:()=>raw});
  const requests=[];
  globalThis.submit=async (url,options)=>{
    requests.push([url,JSON.parse(options.body).context.bizTime]);
    return {script:raw.replace('${yyyy-MM-dd}','2026-12-26'),write:true,limited:false,mysqlCast:false};
  };
  await act(async()=>u.buttons()[0].props.onClick());
  act(()=>u.find({type:'checkbox'}).props.onChange({target:{checked:true}}));
  act(()=>u.find({type:'date'}).props.onChange({target:{value:'2026-12-26'}}));
  assert.equal(u.find({type:'datetime-local'}).props.value,'2026-12-26T05:40');
  assert.ok(!u.confirm().disabled);
  act(()=>u.find({'data-testid':'day-start'}).props.onClick());
  assert.ok(u.confirm().disabled);
  assert.equal(requests.length,1);
  assert.equal(u.find({type:'datetime-local'}).props.value,'2026-12-25T16:00');
  await act(async()=>u.find({'data-testid':'expand-sql'}).props.onClick());
  assert.equal(requests[1][1],Date.parse('2026-12-25T16:00Z'));
  assert.ok(u.confirm().disabled);
  assert.equal(u.find({type:'checkbox'}).props.checked,false);
  assert.ok(requests.every(([url])=>url.endsWith('/editor-preview')));
});

test('Doris results require coherent preview counts, preserving exact cap vs server truncation',async t=>{
  const target={...source,type:'DORIS_SQL',cluster:'qa'};
  const buf={...saved,draft:{...saved.draft,type:target.type,zone:'Asia/Taipei'}};
  const results=[];
  for(const [size,truncated,valid,columns=['id']] of [[0,false,true,[]],[1,false,false,[]],[0,false,true],[199,false,true],[200,false,true],[200,true,true],[201,true,false],[0,true,false],[1,undefined,false]]){
    const u=setup(t,{task:buf,saved:buf,source:target,getSql:()=>buf.draft.script,canQuery:true,onResult:r=>results.push(r.response)});
    const response={columns,database:target.database,rows:Array.from({length:size},()=>({id:'1'})),rowCount:size,truncated};
    globalThis.submit=async path=>path.endsWith('/editor-preview')?{script:buf.draft.script,limited:false,mysqlCast:false,write:false}:response;
    const prior=results.length;
    await act(async()=>u.buttons()[0].props.onClick());
    assert.equal(results.length,prior+Number(valid));
    if(valid)assert.equal(results.at(-1),response);
    assert.deepEqual(u.done,[]);
  }
});

test('saved-script review covers DML, multiple statements, comments and uncertain syntax',()=>{
  assert.equal(reviewWholeScript(' select 1;  '),false);
  for(const text of ['UPDATE results SET a=11 WHERE id=2','SELECT 1; DELETE FROM results WHERE a=3',
    'INSERT INTO results VALUES(1)','-- note\nSELECT 1','SELECT x INTO OUTFILE x','WITH c AS (SELECT 1) SELECT * FROM c'])
    assert.equal(reviewWholeScript(text),true,text);
});

test('selection line hints use exclusive editor offsets even at the start of the next line',()=>{
  const script='first\nsecond\nthird';
  assert.equal(reviewLines(script,6,13),'L2');
  assert.equal(reviewLines(script,4,14),'L1–L3');
  assert.equal(reviewLines(script,0,0),'');
  assert.equal(reviewLines(script,0,99),'');
});

test('an unsaved statement sends only editor text with the saved settings revision',async t=>{
  const u=setup(t,{task:{...task,draft:{...task.draft,script:sql}},selected:false});
  u.open();
  const label=JSON.stringify(u.find({'data-testid':'editor-scope'}).findAllByType('p')[0].children);
  assert.match(label,/Unsaved SQL/);
  assert.match(label,/Saved settings/);
  assert.equal(u.confirm().disabled,true);
  u.check();
  await act(async()=>{await u.confirm().onClick()});
  assert.equal(u.calls.length,1);
  const body=JSON.parse(u.calls[0][1].body);
  assert.equal(body.script,sql);
  assert.equal(body.revision,9);
  assert.equal(body.datasourceId,19);
  assert.equal(saved.draft.script,'SELECT 1');
});

test('a leading SELECT cannot label mixed SQL as ready; a literal semicolon can pass review',async t=>{
  const mixed='SELECT 42; DELETE FROM qa_rollup WHERE id=19';
  const literal="SELECT 'a;b' AS example;";
  const u=setup(t,{getSql:()=>mixed,selected:false});
  const calls=[];
  globalThis.submit=async(path,opts)=>{
    const script=JSON.parse(opts.body).context.template;
    calls.push([path,script]);
    if(script===mixed)throw new Error('rejected');
    return {script,write:false,limited:false,mysqlCast:false};
  };
  await act(async()=>u.buttons()[0].props.onClick());
  assert.ok(u.confirm().disabled);
  act(()=>u.buttons()[1].props.onClick());
  u.update({getSql:()=>literal,selected:false});
  await act(async()=>u.buttons()[0].props.onClick());
  assert.equal(u.confirm().disabled,false);
  assert.deepEqual(calls,[mixed,literal].map(text=>['/api/v1/offline-tasks/8/editor-preview',text]));
});

test('scratch Doris reads are scoped to the live selection, without task, preview or dispatch',async t=>{
  const target={...source,type:'DORIS_SQL',cluster:'qa'};
  const buf={...saved,id:0,revision:0,draft:{...saved.draft,type:target.type,zone:'Asia/Taipei',script:'SELECT 5; SELECT 1+1'}};
  const results=[];
  const u=setup(t,{task:buf,saved:undefined,source:target,getSql:()=>'SELECT 1+1',canQuery:true,blocked:true,
    getRange:()=>({from:10,to:20,text:'SELECT 1+1'}),onResult:r=>results.push(r)});
  const calls=[];
  globalThis.submit=async (url,opt)=>{
    calls.push([url,JSON.parse(opt.body)]);
    return {columns:['result'],database:'lab',rows:[{result:'2'}],rowCount:1,truncated:false};
  };
  await act(async()=>u.buttons()[0].props.onClick());
  assert.deepEqual(calls,[['/api/v1/offline-tasks/editor-query',
    {datasourceId:19,physicalClusterId:'unique',database:'lab',script:'SELECT 1+1'}]]);
  assert.equal(results[0].from,10);assert.equal(results[0].to,20);
  assert.equal(results[0].response.rows[0].result,'2');
  for(const extra of [{source:undefined},{source:{...target,availability:'UNMAPPED'}},{getSql:()=>undefined},
      {getRange:()=>null},{canQuery:false},{selected:false,statement:()=>undefined}]){
    u.update(extra);await act(async()=>u.buttons()[0].props.onClick());
    assert.equal(calls.length,1);
  }
  assert.deepEqual(u.done,[]);
});

test('cursor statement boundaries respect quotes, delimiters and line breaks',async()=>{
  const {currentStatement}=await import('../src/pages/offline/currentStatement.ts');
  const doc="SELECT 'a;b';\nSELECT 1+1;\nSELECT 9";
  assert.equal(currentStatement(doc,8).text,"SELECT 'a;b';");
  assert.equal(currentStatement(doc,13).text,"SELECT 'a;b';");
  assert.equal(currentStatement(doc,20).text,'SELECT 1+1;');
  assert.equal(currentStatement(doc,doc.length).text,'SELECT 9');
  assert.equal(currentStatement('   ',1),undefined);
});
