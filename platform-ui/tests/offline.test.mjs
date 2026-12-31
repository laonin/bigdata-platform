import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import ts from 'typescript';
import { createElement as h } from 'react';
import renderer from 'react-test-renderer';

const {create,act} = renderer;
// 使用真實業務元件，僅把依賴 DOM 的外框 Portal 改為同樹渲染。
const hooks = registerHooks({
  resolve(specifier, context, next) {
    if (specifier.startsWith('.')) for (const suffix of ['.ts','.tsx']) {
      const file = new URL(specifier+suffix,context.parentURL);
      if (existsSync(file)) return next(file.href,context);
    }
    return next(specifier,context);
  },
  load(url,context,next) {
    if (url.endsWith('/WorkbenchDrawer.tsx')) return {
      format:'module',source:'export function WorkbenchDrawer({children}) {return children}',shortCircuit:true,
    };
    if (!url.endsWith('.tsx')) return next(url,context);
    const {outputText} = ts.transpileModule(readFileSync(new URL(url),'utf8'),{
      compilerOptions:{jsx:ts.JsxEmit.ReactJSX,module:ts.ModuleKind.ESNext,target:ts.ScriptTarget.ES2020},
    });
    return {format:'module',source:outputText,shortCircuit:true};
  },
});
after(() => hooks.deregister());
const { I18nProvider } = await import('../src/i18n/I18nContext.tsx');
const { PermissionContext } = await import('../src/security/PermissionGate.tsx');
const { offlineApi } = await import('../src/api/offline.ts');
const { newTask,putEdge,cyclePath } = await import('../src/pages/offline/model.ts');
const { topology, affectedTasks } = await import('../src/pages/offline/graph.ts');
const { BackfillWizard } = await import('../src/pages/offline/BackfillWizard.tsx');
const { TaskTree } = await import('../src/pages/offline/TaskTree.tsx');
const { Properties } = await import('../src/pages/offline/Properties.tsx');
const { LineageReview } = await import('../src/pages/offline/LineageReview.tsx');
const { RunLogs } = await import('../src/pages/offline/RunLogs.tsx');
const { RoleDrawer } = await import('../src/pages/access/RoleDrawer.tsx');
const { Readiness } = await import('../src/pages/offline/Readiness.tsx');

const task = (id,parents=[]) => {
  const item = newTask('owner');
  item.id=id;
  item.code='job_'+id;
  item.draft.name='Task '+id;
  item.draft.script='SELECT 1';
  item.publishedNo=1;
  item.publishedEdges=parents.map(upstreamId => ({upstreamId,cycleOffset:0,decision:'AUTO_CONFIRMED'}));
  return item;
};
const tasks = [task(1),task(2,[1]),task(3,[1]),task(4,[2,3]),task(5)];
const grants = ['scheduler:task:create','scheduler:instance:cascade','scheduler:lineage:manage','scheduler:task:schedule'];
async function render(t,Component,props,allowed=grants) {
  globalThis.window={...new EventTarget(),setTimeout,clearTimeout,
    localStorage:{getItem:()=>'en',setItem(){}},addEventListener(){},removeEventListener(){}};
  globalThis.document={documentElement:{}};
  let root;
  t.after(() => {
    act(() => root?.unmount());
    delete globalThis.document;
    delete globalThis.window;
  });
  const permissions=new Set(allowed.flatMap(code => [code,'button:'+code]));
  await act(async () => {
    root=create(h(I18nProvider,null,h(PermissionContext.Provider,{value:permissions},h(Component,props))));
  });
  return root;
}
const content = node => node.children.map(x => typeof x==='string' ? x : content(x)).join('');
const buttons = root => root.root.findAllByType('button');
const click = async (root,label) => {
  const button=buttons(root).find(b => content(b).includes(label));
  assert.ok(button,'missing '+label);
  assert.ok(!button.props.disabled,'disabled '+label);
  await act(async () => {await button.props.onClick();});
};

test('task tree retains the chosen parent for creation and loads the selected task',async t => {
  const open=t.mock.fn(), create=t.mock.fn();
  const root=await render(t,TaskTree,{storageKey:'unit',catalog:{tasks,sources:[],folders:[{id:18,parentId:0,name:'folder'}]},
    open,create,copy(){},remove(){},folder(){}});
  await click(root,'folder');
  await click(root,'New task');
  assert.equal(create.mock.calls[0].arguments[0],18);
  await click(root,'Task 2');
  assert.equal(open.mock.calls[0].arguments[0].id,2);
});

test('property type change invalidates stale source and analysis and hides shell',async t => {
  const update=t.mock.fn();
  const root=await render(t,Properties,{task:task(1),catalog:{tasks,sources:[],folders:[]},editable:true,update,code(){}});
  const engines=root.root.findAllByType('select').find(select => content(select).includes('DORIS_SQL'));
  assert.ok(!content(engines).includes('SHELL'));
  await act(async () => engines.props.onChange({target:{value:'PYTHON'}}));
  assert.deepEqual(update.mock.calls[0].arguments[0],{type:'PYTHON',confirmed:false,datasourceId:null});
});

test('draft creation, revision, version lookup, preview and publish use distinct endpoints',async t => {
  const calls=[];
  t.mock.method(globalThis,'fetch',async (url,init) => {
    calls.push([url,init.method,init.body && JSON.parse(init.body)]);
    return Response.json({success:true,data:task(1)});
  });
  const draft = newTask('owner');
  draft.code='job_1';draft.draft.name='Example';
  await offlineApi.save(draft);
  await offlineApi.save({...draft,id:9,revision:5});
  await offlineApi.versions(9);
  await offlineApi.preview(draft.draft,123);
  await offlineApi.action({...draft,id:9,revision:6},'publish');
  assert.equal(calls[0][1],'POST');
  assert.equal(calls[1][1],'PUT');
  assert.equal(calls[1][2].revision,5);
  assert.match(calls[2][0],/9\/versions$/);
  assert.equal(calls[3][2].bizTime,123);
  assert.deepEqual(calls[4],['/api/v1/offline-tasks/9/publish?revision=6','POST',undefined]);
});

test('lineage review requires explicit candidate choice and preserves historical pins', async t => {
  const apply=t.mock.fn();
  const historical={upstreamId:2,cycleOffset:-1,decision:'MANUAL_PINNED'};
  const suggested={upstreamId:2,cycleOffset:0,decision:'AUTO_SUGGESTED'};
  const analysis={inputs:[],outputs:[],internal:[],confidence:'LEXER_FALLBACK',warnings:['Review carefully'],
    unresolved:['missing'],multiple:{source:[2,3]},added:[suggested],removed:[],edges:[historical,suggested]};
  const root=await render(t,LineageReview,{tasks,analysis,current:tasks[0],sources:[],apply,close(){}});
  assert.ok(buttons(root).find(b=>content(b).includes('reviewed')).props.disabled);
  await click(root,'Pin');
  await click(root,'reviewed');
  assert.deepEqual(apply.mock.calls[0].arguments[0],putEdge([historical],{...suggested,decision:'MANUAL_PINNED'}));
});

test('cycle error preserves the closed directed path and rejects broken diagnostics', () => {
  assert.deepEqual(cyclePath({path:[1,3,2,1],names:['a','c','b','a']}),
    [{id:1,name:'a'},{id:3,name:'c'},{id:2,name:'b'},{id:1,name:'a'}]);
  assert.deepEqual(cyclePath({path:[1,2]}),[]);
  assert.deepEqual(cyclePath({path:['1','2','1']}),[]);
});

test('DAG uses published edges and depth-limited paths without sibling leakage', () => {
  const data=structuredClone(tasks);
  data[3].draft.edges=[{upstreamId:5,cycleOffset:0,decision:'MANUAL_PINNED'}];
  data[1].publishedEdges.push({upstreamId:2,cycleOffset:-1,decision:'MANUAL_PINNED'});
  const result = topology(data,2,1);
  assert.deepEqual([...result.visible],[2,1,4]);
  assert.equal(result.links.length,3);
  assert.deepEqual([...topology(data,4,1).visible],[4,2,3]);
  assert.ok(!topology(data,4,0).path.has(5));
  assert.equal(topology(data,0,0).visible.size,5);
});

test('V6 replay rejection explains how to preview a new date-scoped backfill without resubmitting',async t=>{
  const {ApiError}=await import('../src/api/client.ts');
  const submit=t.mock.method(offlineApi,'submit',async()=>({}));
  const estimate=t.mock.method(offlineApi,'estimate',async()=>{
    throw new ApiError('synthetic driver text','UPSTREAM_PLAN_UNVERIFIED',undefined,409);
  });
  const run={id:3,versionNo:1,bizTime:1709288100000,state:'SKIPPED',reason:'UPSTREAM_PLAN_UNVERIFIED'};
  const root=await render(t,BackfillWizard,{target:{taskId:1,run},tasks,done(){},close(){}},[]);
  for(let i=0;i<3;i++)await click(root,'Next');
  assert.equal(estimate.mock.callCount(),1);
  assert.equal(estimate.mock.calls[0].arguments[0].rerunId,3);
  assert.equal(submit.mock.callCount(),0);
  const text=content(root.root.findByProps({role:'alert'}));
  assert.doesNotMatch(text,/synthetic driver text/);
  assert.match(text,/upstream version/i);
  assert.match(text,/new backfill/i);
  assert.match(text,/business date/i);
});

test('historical plan advice requires the exact API rejection and a deliberate new date range',async ()=>{
  const {ApiError}=await import('../src/api/client.ts');
  const {overlapMessage}=await import('../src/pages/offline/batchReview.ts');
  const reject=(status,code='UPSTREAM_PLAN_UNVERIFIED')=>new ApiError('private content',code,{},status);
  for(const [locale,date] of [['zh-TW','業務日期'],['zh-CN','业务日期'],['en','business date'],['ja','業務日']]){
    const advice=overlapMessage(reject(409),locale);
    assert.ok(advice.includes(date));
    assert.ok(!advice.includes('private content'));
    assert.equal(overlapMessage(reject(403),locale),undefined);
    assert.equal(overlapMessage(reject(409,'UNKNOWN'),locale),undefined);
    assert.equal(overlapMessage(new Error('UPSTREAM_PLAN_UNVERIFIED'),locale),undefined);
  }
});

test('five-step backfill wizard invalidates old preview and submits only confirmed fingerprint',async t => {
  const done=t.mock.fn(),submit=t.mock.method(offlineApi,'submit',async () => ({}));
  let version=0;
  t.mock.method(offlineApi,'downstream',async () => [1,2,3,4]);
  t.mock.method(offlineApi,'estimate',async () => ({taskIds:[1,2,3,4],count:12,fingerprint:'plan_'+(++version)}));
  const root=await render(t,BackfillWizard,{target:{taskId:1,cascade:true},tasks,done,close(){}});
  for(let i=0;i<3;i++) await click(root,'Next');
  assert.equal(submit.mock.callCount(),0);
  await click(root,'Back');
  await act(async () => root.root.findByProps({type:'number'}).props.onChange({target:{value:'3'}}));
  await click(root,'Next');
  await click(root,'Next');
  assert.equal(submit.mock.callCount(),0);
  const submitButton=()=>root.root.findAllByType('button').find(b=>b.children.includes('Confirm & submit'));
  assert.equal(submitButton().props.disabled,true);
  await act(async()=>submitButton().props.onClick());
  assert.equal(submit.mock.callCount(),0);
  const acknowledge=()=>act(async()=>root.root.findByProps({type:'checkbox'}).props.onChange({target:{checked:true}}));
  await acknowledge();
  await click(root,'Back');
  await click(root,'Next');
  assert.equal(submitButton().props.disabled,true);
  await acknowledge();
  await click(root,'Confirm & submit');
  assert.equal(submit.mock.calls[0].arguments[0].fingerprint,'plan_2');
  assert.equal(submit.mock.calls[0].arguments[0].parallel,3);
  assert.equal(done.mock.callCount(),1);
});

test('log view requests the selected attempt and displays terminal result',async t => {
  const logs=t.mock.method(offlineApi,'logs',async () => [{seq:1,message:'rows=24'}]);
  const root=await render(t,RunLogs,{run:{id:9,attemptNo:3,state:'SUCCESS',versionNo:5}});
  assert.match(content(root.root),/rows=24/);
  await act(async () => root.root.findByType('select').props.onChange({target:{value:'1'}}));
  assert.deepEqual(logs.mock.calls.at(-1).arguments,[9,0,1]);
});

test('role tree parent selection excludes API while explicit actions warn and include ancestors',async t => {
  const codes=['menu:scheduler','tab:scheduler:task','button:scheduler:task:publish','scheduler:task:publish'];
  const permissions=codes.map((code,i) => ({code,enabled:true,kind:['MENU','TAB','BUTTON','API'][i],parentCode:codes[i-1]??null}));
  const save=t.mock.fn();
  const root=await render(t, RoleDrawer, {policy:{permissions,roles:[]},initial:{code:'TEAM',permissions:[],enabled:true},
    editable:true,busy:false,error:'',save,close(){}});
  await click(root,'Select all UI');
  await click(root,'Save');
  assert.ok(!save.mock.calls[0].arguments[0].permissions.includes(codes[3]));
  await click(root,'Expand');
  const api=root.root.findAllByProps({type:'checkbox'}).at(-1);
  await act(async () => api.props.onChange({target:{checked:true}}));
  assert.match(content(root.root),/Sensitive access/);
  await click(root,'Save');
  assert.deepEqual(save.mock.calls[1].arguments[0].permissions,[...codes].sort());
});

test('base-table readiness requires confirmation and binds signal to version', async t => {
  const signal=t.mock.method(offlineApi,'signal',async () => {});
  t.mock.method(offlineApi,'readiness',async () => [{fqn:'input',fqnHash:'key',enabled:false,readyThrough:null}]);
  const root=await render(t,Readiness,{id:12,version:2});
  await act(async () => root.root.findByProps({type:'checkbox'}).props.onChange({target:{checked:true}}));
  await click(root,'Save');
  assert.equal(signal.mock.callCount(),0);
  await click(root,'Confirm');
  assert.deepEqual(signal.mock.calls[0].arguments,[12,2,{fqn:'input',fqnHash:'key',enabled:true,readyThrough:null}]);
});

test('assignment editor displays ALL + dev and read-only prod, queries active grants and renders actual audit rows',async t => {
  const { AccessPanel }=await import('../src/pages/access/AccessPanel.tsx');
  const { accessApi }=await import('../src/api/access.ts');
  const { bdpApi }=await import('../src/api/client.ts');
  const environments=[{id:10,envCode:'dev'},{id:20,envCode:'prod'}];
  const snapshot={
    revision:5,permissions:[{code:'read',enabled:true},{code:'write',enabled:true}],
    roles:[{code:'VIEWER',enabled:true,permissions:['read']},{code:'EDITOR',enabled:true,permissions:['write']}],
    bindings:[{userId:8,envScope:'ALL',roleCode:'VIEWER'},{userId:8,envScope:'10',roleCode:'EDITOR'}],
  };
  t.mock.method(accessApi,'get',async()=>snapshot);
  t.mock.method(bdpApi,'listUsers',async()=>[{id:8,status:'ACTIVE',displayName:'Example',username:'test_user'}]);
  const effective=t.mock.method(accessApi,'effective',async (_user,env)=>env==='10'?['read','write']:['read']);
  t.mock.method(accessApi,'audit',async()=>[{actor:'test_user',action:'ROLE_EDIT',detail:'EDITOR',
    outcome:'SUCCESS',createdAt:'2025-01-01T00:00:00Z'}]);
  const root=await render(t,AccessPanel,{environments},['admin:rbac:manage','admin:user:view','admin:audit:view']);
  await click(root,'Assignments');
  assert.equal(root.root.findByProps({'aria-label':'dev EDITOR'}).props.checked,true);
  assert.equal(root.root.findByProps({'aria-label':'prod EDITOR'}).props.checked,false);
  assert.match(content(root.root),/dev · 2 → 2/);
  assert.match(content(root.root),/prod · 1 → 1/);
  await act(async()=>root.root.findByProps({value:'ALL'}).props.onChange({target:{value:'10'}}));
  assert.deepEqual(effective.mock.calls.at(-1).arguments,[8,'10']);
  await act(async()=>root.root.findByProps({'aria-label':'prod EDITOR'}).props.onChange());
  assert.match(content(root.root),/prod · 1 → 2/);
  assert.match(content(root.root),/20\/EDITOR/);
  await click(root,'Change history');
  assert.match(content(root.root),/test_userROLE_EDITSUCCESSEDITOR/);
});

test('worker and run overview separates trials and backfills from daily metrics',async t => {
  const { Overview }=await import('../src/pages/offline/Overview.tsx');
  const sample={versionNo:1,taskId:1,batchId:null,state:'SUCCESS',createdAt:Date.now(),updatedAt:Date.now()+2000};
  const root=await render(t,Overview,{workers:[{workerId:'worker-test',heartbeat:Date.now(),capacity:3}],
    runs:[{...sample,id:1},{...sample,id:2,state:'FAILED',reason:'SOURCE_NOT_VERIFIED'},
      {...sample,id:3,versionNo:0},{...sample,id:4,batchId:9}]});
  assert.match(content(root.root),/Success rate50%/);
  assert.match(content(root.root),/SOURCE_NOT_VERIFIED/);
  assert.match(content(root.root),/worker-test/);
  assert.match(content(root.root),/s ago/);
});

test('four locales translate the scheduler, governance and operational controls',async () => {
  const files=['zhTW','zhCN','ja','en'];
  const dictionaries=await Promise.all(files.map(async lang=>(await import('../src/i18n/locales/'+lang+'.ts'))[lang]));
  for(const key of Object.keys(dictionaries[0]).filter(k=>/^(perm\.|off\.|nav\.scheduler)/.test(k))) {
    assert.ok(dictionaries.every(d=>typeof d[key]==='string' && d[key].trim()),'missing '+key);
    assert.ok(new Set(dictionaries.map(d=>d[key])).size>1,'untranslated '+key);
  }
});


test('impact traverses downstream only, crosses cycles and ignores excluded edges', () => {
  const delayed=task(6,[4]);
  delayed.publishedEdges[0].cycleOffset=-1;
  const excluded=task(7,[6]);
  excluded.publishedEdges[0].decision='MANUAL_EXCLUDED';
  assert.deepEqual(affectedTasks([...tasks,delayed,excluded],2),[4,6]);
  assert.deepEqual(affectedTasks([task(1,[2]),task(2,[1])],1),[2]);
});

test('large graph focus retains only the target and one upstream level', () => {
  const list=Array.from({length:500},(_,i)=>task(i+1,i?[Math.floor((i-1)/2)+1]:[]));
  const graph=topology(list,500,1);
  assert.deepEqual([...graph.visible],[500,250]);
  assert.equal(graph.links.length,1);
});


test('lineage coordinates follow UTF-8 framing and reject malformed or extra segments',async()=>{
  const {tableAddress}=await import('../src/pages/offline/model.ts');
  const parts=['1','a:b','資料庫','イベント🚀'];
  const frame=parts.map(x=>Buffer.byteLength(x)+':'+x).join('');
  assert.deepEqual(tableAddress(frame),{env:'1',cluster:'a:b',database:'資料庫',table:'イベント🚀'});
  for (const invalid of [frame+'garbage','1:a1:b1:c1:語','4:cut','1:x1:y1:z0:','external']) assert.equal(tableAddress(invalid),undefined);
});

test('version review catches scheduling-only changes without exposing parameter values',async()=>{
  const {configChanges}=await import('../src/pages/offline/model.ts');
  const before=task(9).draft;
  const after={...before,timeoutSeconds:before.timeoutSeconds+5,params:{foo:'bar'}};
  assert.deepEqual(configChanges(before,after),[{key:'timeoutSeconds',label:'off.timeout',before:before.timeoutSeconds,after:after.timeoutSeconds}]);
});

test('SQL identity uses trusted outputs only, preserves edits and separates duplicate targets', async()=>{
  const {targetNames}=await import('../src/pages/offline/model.ts');
  const item=newTask('qa'),out={database:'bdp_demo',table:'dws_orders_daily'};
  const analysis={confidence:'AST',inputs:[out],outputs:[out]};
  for(const confidence of ['HINT','UNKNOWN','LEXER_FALLBACK']) assert.deepEqual(targetNames(item,{...analysis,confidence},[]),[]);
  assert.deepEqual(targetNames(item,{...analysis,outputs:[]},[]),[]);
  assert.equal(targetNames(item,analysis,[])[0].code,'bdp_demo.dws_orders_daily');
  assert.equal(targetNames(item,analysis,['BDP_DEMO.DWS_ORDERS_DAILY'])[0].code,'bdp_demo.dws_orders_daily_2');
  item.draft.name='手填';
  const options=targetNames(item,{...analysis,outputs:[out,{database:'業務',table:'金額'},{database:'d',table:'x'.repeat(150)}]},[]);
  assert.equal(options.length,3);
  assert.ok(options.every(x=>/^[A-Za-z0-9_.-]{1,64}$/.test(x.code)&&x.name==='手填'));
  assert.deepEqual(targetNames({...item,id:2},analysis,[]),[]);
});

test('capacity and history never invent slots or duplicate repeated samples',async()=>{
  const {capacity,collect,sample}=await import('../src/pages/measurements.ts');
  const report={status:'UP',metrics:{slotsTotal:96,slotsAvailable:30},latencyMs:0,checkedAt:'2026-01-01T00:00:00Z'};
  assert.equal(capacity([]),null);
  assert.equal(capacity([{...report,status:'DOWN'}]),null);
  assert.deepEqual(capacity([report]),{used:66,total:96});
  assert.deepEqual(capacity([{...report,metrics:{totalSlots:80}}]),{used:null,total:80});
  const a=sample([report]),history=collect([],a);
  assert.equal(a.ms,0);
  assert.equal(sample([]),null);
  assert.equal(collect(history,a).length,1);
  assert.equal(collect(history,{time:a.time+5,ms:10}).length,2);
});

test('conflicting draft copy has fresh identity and never changes the original',async()=>{
  const {copyLocal}=await import('../src/pages/offline/model.ts');
  const task={...newTask('old'),id:3,code:'x'.repeat(64),revision:9,publishedNo:4};
  Object.assign(task.draft,{script:'SELECT 30',datasourceId:85,confirmed:true});
  const copy=copyLocal(task,'editor',['X'.repeat(50)+'_COPY']);
  assert.deepEqual([copy.id,copy.revision,copy.publishedNo],[0,0,0]);
  assert.deepEqual([copy.draft.owner,copy.draft.script,copy.draft.datasourceId,copy.draft.confirmed],['editor','SELECT 30',85,false]);
  assert.equal(copy.code,'x'.repeat(50)+'_copy_2');
  assert.equal(task.draft.confirmed,true);
});

test('copy name stays recognizable at the front of a narrow tab and respects UTF-16 limits',async()=>{
  const {copyLocal}=await import('../src/pages/offline/model.ts');
  const original=newTask('owner');
  original.draft.name='表'+'🔎'.repeat(63);
  const first=copyLocal(original,'qa',[],[],'副本');
  const second=copyLocal(original,'qa',[first.code],[first.draft.name],'副本');
  assert.match(second.draft.name,/^副本 2 /);
  assert.ok(second.draft.name.length<=128 && second.draft.name.isWellFormed());
  assert.notEqual(first.code,second.code);
});

test('Doris quick start rejects cross-scope, sink, cluster, database and mapping drift',async()=>{
  const {developmentSource,sameSource}=await import('../src/pages/offline/model.ts');
  const ds={id:85,datasourceCode:'sales',datasourceType:'DORIS',environmentCode:'dev',clusterCode:'c',status:'ACTIVE',physicalVerified:true,connectionConfig:{database:'b'}};
  const s={id:85,name:'sales',cluster:'c',type:'DORIS_SQL',database:'b',physicalClusterId:'p',availability:'UNMAPPED'};
  const valid=d=>developmentSource(d,'dev',undefined,[s]);
  assert.equal(valid(ds),s);
  for(const change of [{id:89},{environmentCode:'qa'},{datasourceType:'DORIS_SINK'},{physicalVerified:false},{clusterCode:'else'}])assert.equal(valid({...ds,...change}),undefined);
  for(const change of [{database:'b2'},{physicalClusterId:'q'},{type:'MYSQL_SQL'},{availability:'CONFLICT'}])assert.equal(sameSource(s,{...s,...change}),false);
});


test('large task directory pages without losing exact matches beyond the visible slice',async t=>{
  const rows=Array.from({length:501},(_,i)=>{const row=task(i+1);row.draft.folderId=0;return row;});
  const open=t.mock.fn();
  const root=await render(t,TaskTree,{storageKey:'bulk',catalog:{tasks:rows,sources:[],folders:[]},open,create(){},copy(){},remove(){},folder(){}});
  assert.ok(!buttons(root).some(b=>content(b).includes('Task 501')));
  await click(root,'Load more tasks');
  await click(root,'Task 71');
  const field=root.root.findByProps({type:'search'});
  await act(async()=>field.props.onChange({target:{value:'#501'}}));
  await click(root,'Task 501');
  assert.deepEqual(open.mock.calls.map(c=>c.arguments[0].id),[71,501]);
  await act(async()=>root.root.findByProps({type:'checkbox'}).props.onChange({target:{checked:true}}));
  assert.ok(!buttons(root).some(b=>content(b).includes('Task 501')));
  await act(async()=>field.props.onChange({target:{value:'JOB_501'}}));
  await click(root,'Task 501');
  assert.equal(open.mock.calls.at(-1).arguments[0].code,'job_501');
});


test('component health counts partition confirmed issues, unknown and healthy',async()=>{
  const {healthGroup}=await import('../src/pages/measurements.ts');
  assert.deepEqual(['UP','DOWN','UNKNOWN','DEGRADED','UNREGISTERED'].map(healthGroup),
    ['ok','incident','unknown','incident','unknown']);
});


test('probe diagnostics expose only allow-listed reasons',async()=>{
  const {probeSignals}=await import('../src/pages/measurements.ts');
  assert.deepEqual(probeSignals('Failed JDBC probe-1234 / username=test / Connection refused'),['JDBC','Connection refused']);
  assert.deepEqual(probeSignals(undefined),[]);
});


test('chunk failures are distinct from ordinary rendering errors',async()=>{
  const {moduleFailure}=await import('../src/components/ModuleBoundary.tsx');
  assert.equal(moduleFailure(new TypeError('Failed to fetch dynamically imported module: /assets/View.js')),'asset');
  assert.equal(moduleFailure(new Error('Unable to preload CSS for /assets/View.css')),'asset');
  assert.equal(moduleFailure(new Error('error in component')),'render');
});


test('SQL consoles keep history in component memory only; table shortcuts preserve drafts',()=>{
  for(const page of ['HBaseSqlConsole','DorisSqlExplorer']){
    const code=readFileSync(new URL('../src/pages/explorer/'+page+'.tsx',import.meta.url),'utf8');
    assert.doesNotMatch(code,/localStorage\.[a-zA-Z]+\([^)]*[Hh]istory|bdp-.*sql-history|loadHistory\(/);
    assert.match(code,/useState<HistoryEntry\[\]>\(\[\]\)/);
    if(page==='DorisSqlExplorer'){
      const shortcuts=code.slice(code.indexOf('const handlePreviewTable'),code.indexOf('const toggleAutocomplete'));
      assert.equal(shortcuts.match(/runDirectSql\(q, dbName, true\)/g)?.length,3);
      assert.doesNotMatch(shortcuts,/replaceEditorSql|setSql\(/);
    }
  }
});


test('a terminated subscription must not be chosen automatically',async()=>{
  const {matchSourceJobs}=await import('../src/utils/jobContracts.ts');
  const row={id:12,environmentId:1,datasourceIds:[42],status:'FAILED'};
  assert.equal(matchSourceJobs([row],{id:42,environmentId:1}).job,undefined);
  assert.equal(matchSourceJobs([{...row,status:'RUNNING'}],{id:42,environmentId:1}).job.id,12);
});


test('SQL draft guard scopes replacements to a mounted console and waits for explicit acceptance', async t => {
  const {useQueryDraft}=await import('../src/pages/explorer/useQueryDraft.ts');
  const switchRef={current:null};
  let editor;
  const root=await render(t,()=>{ editor=useQueryDraft(switchRef); return null; },{});
  let current='untouched';
  act(()=>switchRef.current(()=>{current='clean switch';}));
  assert.equal(current,'clean switch');
  editor.authored.current=true;
  for (const origin of ['example','history','table','switch']) {
    current='SELECT 19191';
    const replace=()=>{ current=origin; };
    const request=()=>origin==='switch'?switchRef.current(replace):editor.request(origin,replace);
    act(request);
    assert.match(editor.dialog.props.description,new RegExp(origin,'i'));
    assert.equal(current,'SELECT 19191');
    act(editor.dialog.props.onCancel);
    assert.equal(current,'SELECT 19191');
    assert.equal(editor.dialog,undefined);
    act(request);
    act(editor.dialog.props.onConfirm);
    assert.equal(current,origin);
    assert.equal(editor.dialog,undefined);
  }
  act(()=>root.unmount());
  assert.equal(switchRef.current,null);
});


test('local font preferences reject arbitrary styles and keep language and monospace fallbacks',async()=>{
  const {automatic,readFonts,stacks}=await import('../src/theme/typography.ts');
  for (const invalid of ['broken', 'null', '{"ui":"constructor","code":"url(x)"}','{"ui":["tc"]}']) {
    assert.deepEqual(readFonts(invalid),automatic);
  }
  const prefs=readFonts('{"ui":"jheng","code":"courier"}');
  for(const [locale,face] of [['zh-TW','TC'],['zh-CN','SC'],['ja','JP'],['en','TC']]){
    assert.match(stacks(automatic,locale).ui,new RegExp('Noto Sans '+face));
    const {ui,code}=stacks(prefs,locale);
    assert.match(ui,/^"Microsoft JhengHei".*sans-serif$/);
    assert.match(code,/^"Courier New".*monospace$/);
    assert.doesNotMatch(ui+code,/https?:|url\(/);
    assert.doesNotMatch(code,/Noto Sans|JhengHei|YaHei|Yu Gothic/);
    assert.match(code,/ui-monospace.*DejaVu Sans Mono/);
  }
});


test('graph prioritizes linked tasks but locates isolated codes and drops stale matches',async()=>{
  const {graphSelection,graphName}=await import('../src/pages/offline/graph.ts');
  const rows=[task(1),task(2,[1]),task(3,[1]),task(4,[2,3]),task(5,[4]),task(500)];
  const find=(term,mode='linked',focus=0)=>graphSelection(rows,t=>t.state,term,mode,'',focus,0);
  assert.equal(find('').visible.length,5);
  assert.equal(find('','isolated').matches[0].id,500);
  assert.deepEqual(find('job_500','linked',500).visible.map(x=>x.id),[500]);
  assert.equal(find('missing','linked',500).visible.length,0);
  assert.deepEqual(find('job_4','linked',4).visible.map(t=>t.id),[1,2,3,4,5]);
  assert.match(graphName('qa_daily_orders_east_region_0500'),/….*0500$/);
});


test('trial affected rows never imply a result set and explorer hint requires permission',async t=>{
  t.mock.method(offlineApi,'logs',async()=>[]);
  const props={run:{id:8,versionNo:0,state:'SUCCESS',attemptNo:1,reason:'affectedRows=0'}};
  const view=await render(t,RunLogs,props,[]);
  assert.match(content(view.root),/Trial draft snapshot/);
  assert.match(content(view.root),/Affected rows 0/);
  assert.match(content(view.root),/No result set/);
  assert.doesNotMatch(content(view.root),/Data Explorer|v0/);
  assert.ok(!view.root.findByType('details').props.open);
  const grant=['menu:explorer','tab:explorer:doris','explorer:doris:view','explorer:doris:sql'];
  for(const engine of [undefined,'MYSQL_SQL','HIVE_SQL','STARROCKS_SQL']){
    const generic=await render(t,RunLogs,{...props,engine},grant);
    assert.match(content(generic.root),/authorized query tool/);
    assert.doesNotMatch(content(generic.root),/Data Explorer/);
  }
  const restricted=await render(t,RunLogs,{...props,engine:'DORIS_SQL'},grant.slice(0,3));
  assert.doesNotMatch(content(restricted.root),/Data Explorer/);
  const allowed=await render(t,RunLogs,{...props,engine:'DORIS_SQL'},grant);
  assert.match(content(allowed.root),/Data Explorer/);
});


test('retained workspace closes its portal when hidden and never replays a confirmation',async t=>{
  const {WorkspaceVisible,useVisibleOverlay}=await import('../src/hooks/useVisibleOverlay.ts');
  const cancel=t.mock.fn();
  function Probe(){return h('span',null,useVisibleOverlay(true,cancel)?'open':'hidden');}
  const tree=active=>h(WorkspaceVisible.Provider,{value:active},h(Probe));
  const focus=t.mock.fn();
  globalThis.document={body:{},querySelector:()=>({focus})};
  document.activeElement=document.body;
  let root;
  t.after(()=>{act(()=>root.unmount());delete globalThis.document;});
  await act(async()=>{root=create(tree(true))});
  assert.equal(content(root.root),'open');
  await act(async()=>root.update(tree(false)));
  assert.equal(content(root.root),'hidden');
  assert.equal(cancel.mock.callCount(),1);
  assert.equal(focus.mock.callCount(),1);
});


test('job instants preserve API offsets and mark clock skew without correcting history',async()=>{
  const {jobTime}=await import('../src/components/JobTime.tsx');
  const now=Date.parse('2026-12-30T03:38:27Z');
  assert.deepEqual(jobTime('2026-12-30T11:38:27+08:00',now),{iso:'2026-12-30T03:38:27.000Z',future:false});
  assert.deepEqual(jobTime('2026-12-30T11:38:27Z',now),{iso:'2026-12-30T11:38:27.000Z',future:true});
  assert.equal(jobTime('2026-12-30T03:39:27Z',now).future,false);
  for(const input of [undefined,'','2026-12-30T11:38:27','badZ'])assert.equal(jobTime(input,now),null);
});


test('only the explicit Python availability rule recommends environment recovery',async()=>{
  const {pythonCheckUnavailable}=await import('../src/utils/featureConfirmation.ts');
  assert.equal(pythonCheckUnavailable({violations:[null,{ruleCode:'PYTHON_AST_UNAVAILABLE'}]}),true);
  for(const details of [null,'PYTHON_AST_UNAVAILABLE',{}, {violations:'error'}, {violations:[{ruleCode:'PYTHON_SYNTAX_ERROR',message:'PYTHON_AST_UNAVAILABLE'}]}])
    assert.equal(pythonCheckUnavailable(details),false);
});


test('registry keeps reference visibility, environment and readiness independent',async()=>{
  const {registryEntries,clusterCondition}=await import('../src/pages/ClusterRegistry.tsx');
  const base={id:41,environmentId:1,clusterType:'DORIS',status:'ACTIVE',physicalClusterId:'p',healthStatus:'DOWN'};
  assert.equal(clusterCondition(base),'regCheck');
  assert.equal(clusterCondition({...base,physicalClusterId:null,healthStatus:'UP'}),'regConfig');
  assert.equal(clusterCondition({...base,healthStatus:'UNKNOWN'}),'regUnknown');
  const [limited]=registryEntries([base],[{clusterId:41,id:85,datasourceCode:'ledger'},{clusterId:41,environmentId:2,id:99,datasourceCode:'excluded'}]);
  assert.equal(limited.complete,false);
  assert.equal(limited.count,1);
  assert.match(limited.search,/ledger/);
  for(const needle of ['#41','#85','LEDG','dor']) assert.equal(limited.matches(needle),true);
  for(const needle of ['#4','#8','#99','#1']) assert.equal(limited.matches(needle),false);
  const [job]=registryEntries([{...base,id:101}],[],[{id:1,flinkClusterId:101}]);
  assert.ok(job.matches('#1')&&job.matches('#101')&&!job.matches('#10'));
  assert.doesNotMatch(limited.search,/excluded/);
  assert.equal(limited.bound,undefined);
  const [ready]=registryEntries([base],[],[]);
  assert.equal(ready.count,0);
  assert.equal(ready.complete,true);
});

test('manual draft replacement protects edits in either script',async()=>{
  const {hasScriptEdits}=await import('../src/utils/featureConfirmation.ts');
  const draft={groovyScript:'a',pythonScript:'b'};
  assert.equal(hasScriptEdits(null,'',''),false);
  assert.equal(hasScriptEdits(draft,'a','b'),false);
  for (const [g,p] of [['a',''],['a ','b'],['','b'],['a','c']]) assert.equal(hasScriptEdits(draft,g,p),true);
});

test('graph ID lookup is exact and direct neighbors retain direction across cycles',async()=>{
  const {graphSelection,directLinks}=await import('../src/pages/offline/graph.ts');
  const rows=[task(2),task(3,[2]),task(20),task(203),task(503)];
  assert.deepEqual(graphSelection(rows,t=>t.state,'#2','all','',0,0).matches.map(t=>t.id),[2]);
  assert.deepEqual(directLinks(rows,503),{upstream:[],downstream:[]});
  assert.equal(directLinks(rows,2).downstream[0].task.id,3);
  rows[1].publishedEdges[0].cycleOffset=-1;
  assert.equal(directLinks(rows,3).upstream[0].offset,-1);
});


test('run logs explain unavailable cluster identity without upgrading access',async t=>{
  t.mock.method(offlineApi,'logs',async()=>[]);
  const view=await render(t,RunLogs,{run:{id:5,attemptNo:1,state:'FAILED',reason:'CLUSTER_IDENTITY_UNAVAILABLE'}},[]);
  assert.match(content(view.root),/Cluster identity unavailable/);
  assert.match(content(view.root),/CLUSTER_IDENTITY_UNAVAILABLE/);
});


test('inspection and job list use exact IDs and only search available assets',async()=>{
  const {matchesJob}=await import('../src/utils/jobSearch.ts');
  const job={id:101,jobCode:'x',jobName:'Daily',sinkIds:[85]};
  assert.equal(matchesJob(job,'#1'),false);
  assert.equal(matchesJob(job,' #101 '),true);
  assert.equal(matchesJob(job,'daily'),true);
  assert.equal(matchesJob(job,'ledger'),false);
  assert.equal(matchesJob(job,'ledger',new Map([[85,{datasourceCode:'QA_Ledger'}]])),true);
});

test('code repair is case-insensitive, bounded and leaves the SQL target unchanged',async()=>{
  const {availableCode,targetNames}=await import('../src/pages/offline/model.ts');
  const full='x'.repeat(64);
  assert.equal(availableCode(full,new Set([full,full.slice(0,62)+'_2'])),full.slice(0,62)+'_3');
  const output={database:'warehouse',table:'Daily'};
  const draft={id:0,code:'',draft:{name:'manual',type:'DORIS_SQL'}};
  const [item]=targetNames(draft,{confidence:'AST',outputs:[output]},['warehouse.daily']);
  assert.deepEqual(item,{label:'warehouse.Daily',collision:true,code:'warehouse.Daily_2',name:'manual'});
});


test('incident and jobs views use the same state semantics',async()=>{
  const {jobStateKey}=await import('../src/utils/jobSearch.ts');
  assert.equal(jobStateKey('FAILED'),'jobs.statusFailed');
  assert.equal(jobStateKey('UNKNOWN'),'jobs.statusUnknown');
  assert.equal(jobStateKey('CANCELED'),jobStateKey('CANCELLED'));
  assert.notEqual(jobStateKey('CANCEL_REQUESTED'),jobStateKey('CANCELED'));
});

test('triage uses the effective job state and never reflects arbitrary error text',async()=>{
  const {jobGuidance}=await import('../src/utils/jobSearch.ts');
  for(const status of ['FINISHED','RUNNING','CANCELED'])assert.equal(jobGuidance(status,'connection refused'),null);
  assert.equal(jobGuidance('UNKNOWN','schema mismatch'),'ux.jobUncertain');
  for(const [message,key] of [['missing column event_id','jobSchema'],['Schema mismatch','jobSchema'],
    ['CHECKPOINT 17 timed out','jobCheckpoint'],['connectException','jobConnection'],
    [null,'jobMissingCause'],['   ','jobMissingCause'],['unrecognized raw error','jobSeeDetails']]){
    assert.equal(jobGuidance('FAILED',message),'ux.'+key);
  }
});

test('role inspection separates direct grants, joint availability and global state',async()=>{
  const {inspectGrants}=await import('../src/pages/access/model.ts');
  const api={code:'scheduler:task:publish',enabled:true,kind:'API'};
  const btn={...api,code:'button:'+api.code,kind:'BUTTON'};
  const role={enabled:true,permissions:[btn.code,api.code]};
  assert.equal(inspectGrants([btn,api],[api],role)[0].both,true);
  assert.equal(inspectGrants([btn,api],[btn,api],role).length,1);
  for(const permissions of [[btn.code],[api.code],[]]){
    assert.equal(inspectGrants([btn,api],[api],{...role,permissions})[0].both,false);
  }
  const disabled={...btn,enabled:false};
  const [row]=inspectGrants([disabled,api],[disabled,api],role);
  assert.equal(row.both,false);
  assert.equal(row.rows[0].assigned,true);
  assert.equal(inspectGrants([btn,api],[btn],{...role,enabled:false})[0].both,false);
  assert.equal(inspectGrants([api],[api],role)[0].both,undefined);
});

test('rerun review warns about earlier writes and unconfirmed stop without fetching logs',async t=>{
  const submit=t.mock.method(offlineApi,'submit',async()=>({}));
  const logs=t.mock.method(offlineApi,'logs',async()=>[]);
  t.mock.method(offlineApi,'estimate',async()=>({taskIds:[1],count:1,fingerprint:'one'}));
  const run={id:32,versionNo:2,bizTime:1000,state:'TIMEOUT',reason:'SQL_PARTIAL_EXECUTION:SQL_CANCEL_UNCONFIRMED'};
  const root=await render(t,BackfillWizard,{target:{taskId:1,run},tasks,done(){},close(){}},[]);
  for(let i=0;i<4;i++)await click(root,'Next');
  assert.match(JSON.stringify(root.toJSON()),/duplicate data/);
  assert.match(JSON.stringify(root.toJSON()),/remote stop unconfirmed/i);
  assert.match(JSON.stringify(root.toJSON()),/zero rows/i);
  assert.equal(logs.mock.callCount(),0);
  assert.equal(submit.mock.callCount(),0);
});

test('Hive operation cancellation never asserts resource release or rollback',async t=>{
  const {ReplayRisk}=await import('../src/pages/offline/ReplayRisk.tsx');
  const {RunSummary}=await import('../src/pages/offline/RunSummary.tsx');
  const run={id:194,versionNo:1,state:'KILLED',attemptNo:1,hiveInterrupted:true,reason:'KILLED'};
  t.mock.method(offlineApi,'logs',async()=>[
    {seq:1,message:'QUERY_CANCELLED'},{seq:2,message:'SQL_CANCEL_CONFIRMED'}
  ]);
  const log=await render(t,RunLogs,{run},[]);
  const summary=content(log.root);
  assert.match(summary,/HiveServer2 confirms cancellation/);
  assert.match(summary,/Earlier writes may have committed/);
  assert.match(summary,/SQL_CANCEL_CONFIRMED/);
  assert.doesNotMatch(summary,/The engine reported an interrupted query/);
  for(const r of [run,{...run,state:'TIMEOUT',reason:'TIMEOUT'}]){
    const list=await render(t,RunSummary,{run:r,compact:true});
    assert.match(content(list.root),/Hive computation may still be running/);
    const normal=await render(t,RunSummary,{run:{...r,hiveInterrupted:false},compact:true});
    assert.doesNotMatch(content(normal.root),/Hive/);
  }
  const batch=await render(t,ReplayRisk,{batch:{hiveInterruptions:1,partial:1,unconfirmed:1}},[]);
  assert.match(content(batch.root),/new run may overlap/);
  assert.match(content(batch.root),/zero rows/i);
  assert.match(content(batch.root),/remote stop unconfirmed/i);
});

test('batch risk combines both causes without loading instances or logs',async t=>{
  const {ReplayRisk}=await import('../src/pages/offline/ReplayRisk.tsx');
  const root=await render(t,ReplayRisk,{batch:{partial:6,unconfirmed:2}},[]);
  assert.match(JSON.stringify(root.toJSON()),/zero rows/i);
  assert.match(JSON.stringify(root.toJSON()),/remote stop unconfirmed/i);
});

test('job bindings only navigate to exact authorized input and sink IDs with a stable focus target',async t=>{
  const {JobBindings}=await import('../src/pages/JobBindings.tsx');
  const source={id:92,datasourceName:'Ledger',datasourceType:'KAFKA',datasourceCode:'k92',clusterId:7};
  const sink={id:5,datasourceName:'Ledger',datasourceType:'DORIS_SINK',datasourceCode:'s5',clusterId:8};
  const props={job:{id:1,datasourceIds:[92,5],sinkIds:[5,11]},sources:new Map([[92,source],[5,sink]]),
    clusters:[{id:7,healthStatus:'DOWN'},{id:8,healthStatus:'UNKNOWN'}]};
  const readonly=await render(t,JobBindings,props,[]);
  assert.equal(readonly.root.findAllByType('button').length,0);
  const open=t.mock.fn();
  const view=await render(t,JobBindings,{...props,open});
  const buttons=view.root.findAllByType('button');
  assert.equal(buttons.length,2);
  for(const button of buttons)await act(async()=>button.props.onClick());
  assert.deepEqual(open.mock.calls.map(c=>c.arguments),[[source,'binding-1-input-92'],[sink,'binding-1-output-5']]);
  const stale=await render(t,JobBindings,{...props,sources:new Map([[92,sink]]),open});
  assert.equal(stale.root.findAllByType('button').length,0);
});

test('cluster probes stay separate from asset registration in both job and inventory views',async()=>{
  const {assetProbeKey,registrationKey}=await import('../src/utils/assetStatus.ts');
  assert.deepEqual(['UP','DOWN','DEGRADED','UNKNOWN','ACTIVE',undefined].map(assetProbeKey),
    ['ops.statusUp','ops.statusDown','ops.statusDegraded','ops.statusUnknown','ops.statusUnknown','ops.statusUnknown']);
  assert.deepEqual(['ACTIVE','DISABLED','FENCED_COLLISION','PENDING_VERIFICATION','UP'].map(registrationKey),
    ['ops.spiActive','badge.disabled','ux.assetFenced','ux.assetPending','ops.statusUnknown']);
});


test('manual feature lookup follows engine hints after editing in all locales', async()=>{
  const {lookupMissing}=await import('../src/utils/featureLookups.ts');
  for(const lang of ['zhTW','zhCN','en','ja']){
    const dict=(await import('../src/i18n/locales/'+lang+'.ts'))[lang];
    for(const key of ['feat.presetUsdPrompt','feat.presetStdPrompt']){
      assert.equal(lookupMissing(dict[key]+' · QA44',[],[]),true);
    }
    assert.equal(lookupMissing(dict['feat.presetDodPrompt'],[],[]),false);
  }
  for(const word of ['Usd','美金','美元','匯率','汇率','幣價','币价','HBase','FX'])assert.ok(lookupMissing(word,[],[]));
  assert.equal(lookupMissing('count events by currency and channel',[],[]),false);
});

test('manual feature accepts a single active verified lookup with registered qualifiers',async()=>{
  const {lookupMissing}=await import('../src/utils/featureLookups.ts');
  const entry={id:9,datasourceType:'HBASE_LOOKUP',physicalVerified:true,status:'ACTIVE',schemaMetadata:{qualifiers:['usd_rate']}};
  for(const changed of [{status:'PENDING_VERIFICATION'},{physicalVerified:false},{datasourceType:'HBASE_SINK'},{schemaMetadata:{qualifiers:['-']}}]){
    assert.ok(lookupMissing('USD',[9],[{...entry,...changed}]));
  }
  assert.ok(lookupMissing('USD',[8],[entry]));
  assert.ok(lookupMissing('USD',[8,9],[entry,{...entry,id:8}]));
  assert.equal(lookupMissing('USD',[9],[entry]),false);
  assert.equal(lookupMissing('USD',[9],[{...entry,schemaMetadata:{},connectionConfig:{qualifiers:'rate, usd'}}]),false);
});


test('FX column selection is explicit, case sensitive and scoped to the lookup revision',async()=>{
  const {lookupFields,selectRate,selectedRate}=await import('../src/utils/featureLookups.ts');
  const lookup={id:521,version:1,datasourceType:'HBASE_LOOKUP',physicalVerified:true,status:'ACTIVE',
    schemaMetadata:{qualifiers:['points','usd_rate','usd_rate',' amount ','-',null]},connectionConfig:{qualifiers:'wrong'}};
  assert.deepEqual(lookupFields(lookup),['points','usd_rate']);
  assert.equal(selectRate(lookup),undefined);
  assert.equal(selectRate(lookup,'USD_RATE'),undefined);
  const rate=selectRate(lookup,'usd_rate');
  assert.equal(selectedRate(lookup,rate),'usd_rate');
  for(const change of [{id:523},{version:2},{status:'DISABLED'},{schemaMetadata:{qualifiers:['points']}}]){
    assert.equal(selectedRate({...lookup,...change},rate),undefined);
  }
  const single={...lookup,schemaMetadata:{},connectionConfig:{qualifiers:'usd_rate, usd_rate'}};
  assert.equal(selectRate(single).qualifier,'usd_rate');
  assert.equal(selectedRate(single,undefined),undefined);
  assert.equal(selectRate({...single,schemaMetadata:{qualifiers:[]}}),undefined);
});

test('heartbeat age is a browser hint, with strict millisecond cutoffs',async () => {
  const {heartbeatStatus}=await import('../src/pages/offline/model.ts');
  const now=Date.parse('2026-12-30T00:00:00Z');
  for (const [delta,expected] of [[-60001,'stale'],[-60000,'recent'],[0,'recent'],[5000,'recent'],[5001,'ahead']])
    assert.equal(heartbeatStatus(now+delta,now),expected);
  for (const value of [null,0,-1,NaN,Infinity,Number.MAX_SAFE_INTEGER]) assert.equal(heartbeatStatus(value,now),'missing');
});

test('worker reports survive local dispatch being disabled or unreadable',async t => {
  const {WorkerList}=await import('../src/pages/offline/WorkerList.tsx');
  const workers=[{workerId:'old-node',heartbeat:Date.now()-61000,capacity:0},
    {workerId:'clock-node',heartbeat:Date.now()+120000,capacity:3},{workerId:'unknown',heartbeat:null,capacity:null}];
  const panel=await render(t,WorkerList,{workers,enabled:false});
  const label=content(panel.root);
  for (const text of ['Local scheduling disabled','old-node','Over 60 s old','Clock ahead','Time unavailable','0 tasks','3 tasks'])
    assert.ok(label.includes(text),text);
  assert.doesNotMatch(label,/null tasks|NaN|Invalid Date/);
  const error=await render(t,WorkerList,{workers,runtimeState:'error'});
  assert.match(content(error.root),/scheduling status unavailable.*clock-node/);
});

test('unknown and empty heartbeats do not suggest a count or render stale rows',async t => {
  const {WorkerList}=await import('../src/pages/offline/WorkerList.tsx');
  for (const [workerState,expected] of [['loading','Loading platform'],['error','Could not load'],['ready','No worker heartbeats']]) {
    const workers=workerState==='ready'?[]:[{workerId:'previous',heartbeat:Date.now(),capacity:9}];
    const panel=await render(t,WorkerList,{workers,enabled:true,workerState});
    assert.ok(content(panel.root).includes(expected));
    assert.doesNotMatch(content(panel.root),/previous|Latest platform records/);
    assert.equal(panel.root.findAllByType('li').length,0);
    assert.equal(panel.root.findAllByType('table').length,0);
  }
});

test('logs never poll the moving latest alias, even if the parent lags behind',async t=>{
  const logs=t.mock.method(offlineApi,'logs',async(_id,after,n)=>{
    if(after>0)return n===1 ? [] : [{seq:2,message:'mixed'}];
    return [{seq:1,message:'first'}];
  });
  const tree=await render(t,RunLogs,{run:{id:64,state:'RUNNING',attemptNo:1}});
  assert.deepEqual(logs.mock.calls[0].arguments,[64,0,1]);
  await act(async()=>{await new Promise(resolve=>setTimeout(resolve,310))});
  assert.deepEqual(logs.mock.calls[1].arguments,[64,1,1]);
  assert.equal(content(tree.root.findByType('pre')),'first');
});

test('unassigned runs wait for a positive attempt and late pages cannot cross boundaries',async t=>{
  const late=Promise.withResolvers();
  const logs=t.mock.method(offlineApi,'logs',async(id,after,n)=>
    id===9&&n===1?late.promise:[{seq:1,message:'event '+id+'/'+n}]);
  const props=(id,n)=>({run:{id,state:n?'RUNNING':'QUEUED',attemptNo:n}});
  const root=await render(t,RunLogs,props(9,0));
  const update=(id,n)=>act(async()=>root.update(h(I18nProvider,null,h(PermissionContext.Provider,
    {value:new Set(grants)},h(RunLogs,props(id,n))))));
  assert.equal(logs.mock.callCount(),0);
  await update(9,1);
  await update(9,2);
  await act(async()=>late.resolve([{seq:1,message:'from stale attempt'}]));
  assert.equal(content(root.root.findByType('pre')),'event 9/2');
  await act(async()=>root.root.findByType('select').props.onChange({target:{value:'1'}}));
  assert.equal(content(root.root.findByType('pre')),'from stale attempt');
  await update(10,3);
  assert.equal(content(root.root.findByType('pre')),'event 10/3');
  assert.deepEqual(logs.mock.calls.map(c=>c.arguments),[[9,0,1],[9,0,2],[9,0,1],[10,0,3]]);
});

test('An absent same-cycle trigger is actionable without a worker log or automatic release',async t=>{
  const {RunSummary}=await import('../src/pages/offline/RunSummary.tsx');
  const {RunRecovery}=await import('../src/pages/offline/RunRecovery.tsx');
  const {slotWait,waitingOffSchedule}=await import('../src/pages/offline/slotWait.ts');
  const run={id:8,versionNo:2,state:'WAITING_DEPENDENCY',reason:'UPSTREAM_SLOT_MISMATCH',attemptNo:0};
  const row=await render(t,RunSummary,{run,compact:true},[]);
  assert.match(content(row.root),/Waiting for an unscheduled upstream run/);
  const data={workers:[],workerState:'ready'};
  const guide=await render(t,RunRecovery,{run,data},[]);
  assert.match(content(guide.root),/Republishing does not create past runs/);
  assert.doesNotMatch(content(guide.root),/UPSTREAM_SLOT_MISMATCH/);
  assert.equal(buttons(guide).length,0);
  const normal=await render(t,RunRecovery,{run:{...run,reason:null},data},[]);
  assert.doesNotMatch(content(normal.root),/Republishing/);
  assert.equal(waitingOffSchedule({...run,state:'SUCCESS'}),false);
  for(const lang of ['zh-TW','zh-CN','en','ja']){
    assert.ok(slotWait[lang].title && slotWait[lang].peers);
    assert.match(slotWait[lang].check,/Cron/);
  }
});

test('Execution summaries distinguish affected rows and worker phases',async t=>{
  const {RunSummary}=await import('../src/pages/offline/RunSummary.tsx');
  for (const [state,reason,expected] of [['SUCCESS','affectedRows=2','Affected rows 2'],['QUEUED',null,'Queued'],['DISPATCHED',null,'Dispatched'],['RUNNING',null,'Running'],['FAILED','SQL_EXECUTION_FAILED','SQL_EXECUTION_FAILED'],['SKIPPED','UPSTREAM_PLAN_UNVERIFIED','preview the backfill again']]){
    const root=await render(t,RunSummary,{run:{state,reason}});
    assert.ok(content(root.root).includes(expected),content(root.root));
  }
});

test('Publication preview binds both tables, labels device time, never runs or bypasses lineage access',async t=>{
  const {PublishReview}=await import('../src/pages/offline/PublishReview.tsx');
  const item=task(3);item.draft.datasourceId=85;item.draft.zone='UTC';
  const props={task:item,sources:[{id:85,type:item.draft.type,name:'QA',database:'db'}]};
  const inspect=t.mock.method(offlineApi,'lineage',async()=>({inputs:[{table:'from_log'}],outputs:[{table:'to_daily'}],warnings:[]}));
  t.mock.method(offlineApi,'preview',async()=>({fires:[Date.UTC(2026,10,1,5,30)],script:'DO_NOT_DISPLAY'}));
  const action=t.mock.method(offlineApi,'action',async()=>{});
  const hidden=await render(t,PublishReview,{...props,lineage:false});
  assert.equal(inspect.mock.callCount(),0);
  assert.doesNotMatch(content(hidden.root),/from_log|DO_NOT_DISPLAY/);
  const open=await render(t,PublishReview,{...props,lineage:true});
  assert.match(content(open.root),/#85 QA.*from_log.*to_daily.*device time.*2026.* · GMT/);
  assert.equal(action.mock.callCount(),0);
});

test('Only rejected publish POSTs have a sanitized task-specific receipt, no automatic replay',async t=>{
  const {PublishDenied}=await import('../src/api/offline.ts');
  globalThis.document={cookie:''};
  globalThis.window=new EventTarget();
  t.after(()=>{delete globalThis.document;delete globalThis.window});
  const id='00000000-0000-4000-8000-000000000123';
  let calls=0;
  t.mock.method(globalThis,'fetch',async()=>++calls===1?new Response(JSON.stringify({code:'WORKER_FORBIDDEN',message:'private-driver',details:{sql:'private-sql'}}),{status:403,headers:{'X-Request-Id':id}}):new Response('private-page',{status:403,headers:{'X-Request-Id':'private-name'}}));
  const item=task(6);
  await assert.rejects(offlineApi.action(item,'publish'),err=>{
    assert.ok(err instanceof PublishDenied);
    assert.equal(err.code,'WORKER_FORBIDDEN');
    assert.equal(err.taskId,6);
    assert.equal(err.requestId,id);
    assert.doesNotMatch(JSON.stringify(err)+err.message,/private/);
    return true;
  });
  assert.equal(calls,1);
  await assert.rejects(offlineApi.action(item,'publish'),err=>err instanceof PublishDenied && err.code==='FORBIDDEN' && !err.requestId && !err.message.includes('private'));
  await assert.rejects(offlineApi.tasks(),err=>!(err instanceof PublishDenied));
  assert.equal(calls,3);
});

test('scheduled success separates the recorded counter from result-set cardinality',async t=>{
  const {RunSummary,recordedAffected}=await import('../src/pages/offline/RunSummary.tsx');
  const run={id:105,versionNo:3,state:'SUCCESS',attemptNo:2};
  for(const raw of [null,undefined,'affectedRows=','affectedRows=-1','affectedRows=1.0',
    'affectedRows=9223372036854775808','rowCount=0','synthetic raw message']){
    const invalid={...run,reason:raw};
    assert.equal(recordedAffected(invalid),undefined);
    const ui=await render(t,RunSummary,{run:invalid,compact:true});
    assert.equal(content(ui.root),'Row counts unavailable');
  }
  for(const value of ['0','12','9223372036854775807']){
    const item={...run,reason:'affectedRows='+value};
    assert.equal(recordedAffected(item),value);
    const ui=await render(t,RunSummary,{run:item});
    assert.ok(content(ui.root).includes('Affected rows '+value));
    assert.match(content(ui.root),/Query row count unknown/);
    assert.equal(content(ui.root).includes('default to zero'),value==='0');
    assert.equal(recordedAffected({...item,state:'FAILED'}),undefined);
  }
});

test('saved trial previews use just the submitted revision and referenced ordinary parameters',async()=>{
  const {savedInputs,trialRevision}=await import('../src/pages/offline/SavedTrialReceipt.tsx');
  const slot='T'+'a'.repeat(40)+':3';
  assert.equal(trialRevision({slot,versionNo:0}),'3');
  for(const input of [{slot,versionNo:1},{slot:'E'+slot.slice(1),versionNo:0},
      {slot:slot+'x',versionNo:0},{slot:'T-old',versionNo:0}])assert.equal(trialRevision(input),undefined);
  const draft={script:"SELECT '${yyyy-MM-dd}', '${hour}', '${tag}'",params:{tag:'Alpha',extra:'not_used'},
    zone:'Asia/Taipei',cron:'0 0 * * * ?',description:'not_used'};
  const frozen=savedInputs(draft);
  draft.params.tag='Gamma';draft.zone='UTC';
  assert.equal(frozen.zone,'Asia/Taipei');
  assert.equal(frozen.params.tag,'Alpha');
  assert.doesNotMatch(JSON.stringify(frozen),/Gamma|not_used/);
  assert.equal(savedInputs({...draft,zone:''}),undefined);
  for(const invalid of [{params:{}},{params:{tag:'*****'}},
      {script:"SELECT '${token}'",params:{token:'QA_BLOCKED'}},
      {script:"SELECT '${api_key}'",params:{api_key:'QA_BLOCKED'}}]){
    assert.equal(savedInputs({...draft,...invalid}),undefined);
  }
});
