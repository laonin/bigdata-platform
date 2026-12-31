// Run from this checkout with Node 24. Only Studio is rendered. All HTTP is simulated.
import {createRequire, registerHooks} from 'node:module';
import {existsSync, readFileSync} from 'node:fs';
import assert from 'node:assert/strict';
import {after, test} from 'node:test';
const ui=new URL('../',import.meta.url);
const require=createRequire(new URL('package.json',ui));
const {createElement:h}=require('react');
const {act,create}=require('react-test-renderer');
const ts=require('typescript');
const fixtures={
  'api/client':'export class ApiError extends Error{}',
  'api/offline':'export const offlineApi={action:(...p)=>globalThis.action(...p),runs:(...p)=>globalThis.runs(...p)}',
  'i18n/I18nContext':"export const useI18n=()=>({locale:'en',t:k=>k,formatDateTime:String})",
  'security/PermissionGate':"export const usePermission=()=>({act:()=>true,has:()=>true})",
};
const stubs=['ConfirmDialog','WorkbenchDrawer','SettingsDiff','ScriptDiff','ScriptEditor',
  'PublishReview','ScriptAssistant','EditorRun','Properties','TaskTree','RunLogs','HiveCheck','LineageReview'];
const hook=registerHooks({
  resolve(n,ctx,next){
    if(n.startsWith('.'))for(const ext of ['.ts','.tsx']){
      const file=new URL(n+ext,ctx.parentURL);
      if(existsSync(file))return next(file.href,ctx);
    }
    return next(n,ctx);
  },
  load(url,ctx,next){
    const mock=source=>({format:'module',source,shortCircuit:true});
    for(const [k,src] of Object.entries(fixtures))if(url.endsWith('/'+k+'.ts')||url.endsWith('/'+k+'.tsx'))return mock(src);
    if(!url.endsWith('.tsx'))return next(url,ctx);
    if(!url.endsWith('/Studio.tsx')&&!url.endsWith('/RunSummary.tsx')&&!url.endsWith('/SavedTrialReceipt.tsx')){
      return mock(stubs.map(name=>'export function '+name+'(){return null}').join('\n'));
    }
    return mock(ts.transpileModule(readFileSync(new URL(url),'utf8'),{compilerOptions:{
      jsx:ts.JsxEmit.ReactJSX,module:ts.ModuleKind.ESNext,target:ts.ScriptTarget.ES2020,
    }}).outputText);
  }
});
globalThis.window=new EventTarget();
globalThis.document=Object.assign(new EventTarget(),{querySelector:()=>null});
const {default:Studio}=await import(new URL('src/pages/offline/Studio.tsx',ui));
after(()=>{hook.deregister(); for(const k of ['window','document','action','runs'])delete globalThis[k]});
const source={id:19,type:'MYSQL_SQL',name:'Synthetic',database:'qa',availability:'MAPPED'};
const tasks=[1,2].map(id=>({id,code:'task'+id,revision:1,draft:{type:source.type,name:'Task'+id,owner:'qa',
    datasourceId:source.id,script:'SELECT '+id,tags:'',zone:'UTC',params:{},edges:[]}}));
const log=(id,taskId=2)=>({id,taskId,slot:'T'+id,state:id===10?'FAILED':'SUCCESS',updatedAt:id*100,createdAt:id*100});
function render(t){
  let job,tree;
  const data={catalogReady:true,tasks,sources:[source],folders:[],cycle:[],runs:[log(11),log(10)],workers:[],enabled:true,
    report:e=>{throw e},execute:f=>job=f(),refresh:async()=>{}};
  const recovery={current:{scope:'qa',actor:'u',id:1,buffers:tasks.map(task=>({task,key:task.id,dirty:false})),selected:1}};
  const page=()=>h(Studio,{actor:'u',datasources:[],storageKey:'qa',scope:'qa',userId:1,recovery,data:{...data}});
  act(()=>{tree=create(page())});
  t.after(()=>act(()=>tree.unmount()));
  const click=label=>act(()=>{const button=tree.root.findAllByType('button').find(n=>n.children.includes(label));
    assert.ok(button && !button.props.disabled,label);button.props.onClick()});
  const byName=name=>tree.root.findAll(x=>x.type?.name===name);
  const history=()=>byName('RunLogs')[0]?.props.run.id;
  const select=id=>act(()=>tree.root.findByType('select').props.onChange({target:{value:String(id)}}));
  return {click,select,history,byName,refresh:rows=>act(()=>{data.runs=rows;tree.update(page())}),job:()=>job};
}
test('A late saved-script response must not change the selected history of task B',async t=>{
  const late=Promise.withResolvers();
  globalThis.action=()=>late.promise;
  const u=render(t);
  u.click('Run saved script');
  const dialog=u.byName('ConfirmDialog').find(x=>x.props.open);
  assert.ok(dialog);
  act(()=>dialog.props.onConfirm());
  u.click('Task2');
  u.select(10);
  assert.equal(u.history(),10);
  await act(async()=>{late.resolve(12);await u.job()});
  console.log('B history before and after A response:',10,u.history());
  assert.equal(u.history(),10);
});
test('a completed history fetch must remain visible across unrelated refresh ticks',async t=>{
  const reads=[];
  globalThis.runs=before=>{
    const wait=Promise.withResolvers();reads.push({before,...wait});return wait.promise;
  };
  const u=render(t);
  u.click('Task2');u.select(10);
  assert.equal(u.history(),10);
  u.refresh([log(11)]);
  assert.equal(reads[0].before,11);
  for(let i=0;i<3;i++){
    u.refresh([log(12+i)]);
    if(reads[i])await act(async()=>{reads[i].resolve([log(10)])});
  }
  console.log('history after three late responses:',u.history(),'requests',reads.length);
  assert.equal(u.history(),10);
});

test('repeat whole intent uses the previous key only until acknowledgement',async t=>{
  const received=[];
  globalThis.action=async(task,type,key)=>{
    assert.equal(task.id,1);assert.equal(type,'testrun');received.push(key);
    if(received.length===1)throw new Error('lost');
    return 17;
  };
  const u=render(t);
  globalThis.runs=async()=>[log(17,1)];
  async function launch(retry){
    u.click('Run saved script');
    const dialog=u.byName('ConfirmDialog').find(x=>x.props.open);
    assert.equal(dialog.props.description.props.children.some(x=>x?.props?.role==='alert'),retry);
    await act(async()=>{dialog.props.onConfirm();await u.job().catch(()=>{});});
  }
  await launch(false);await launch(true);await launch(false);
  assert.match(received[0],/^[a-f0-9-]{36}$/);
  assert.equal(received[0],received[1]);assert.notEqual(received[1],received[2]);
});

const {runTiming}=await import('../src/pages/offline/runTiming.ts');
test('legacy timestamps, active queues and reversed clocks never become invented execution durations',()=>{
  const base={createdAt:1000,updatedAt:8500,attemptNo:0,state:'QUEUED'};
  assert.equal(runTiming(base,'en'),'Not dispatched yet');
  assert.equal(runTiming({...base,state:'RUNNING',attemptNo:1},'en'),'');
  assert.equal(runTiming({...base,state:'SUCCESS',attemptNo:1},'en'),'Total 7.5 s');
  assert.equal(runTiming({...base,state:'FAILED',updatedAt:900,firstDispatchAt:800,attemptStartedAt:2100,attemptFinishedAt:2000},'en'),'');
  const completed={...base,state:'SUCCESS',attemptNo:2,firstDispatchAt:1100,attemptStartedAt:5500,attemptFinishedAt:8500};
  for(const locale of ['zh-TW','zh-CN','en','ja'])assert.match(runTiming(completed,locale),/100 ms.*3 s.*7.5 s/);
});

function recoveringStudio(t, overrides={}) {
  const pending={scope:'qa',actor:'u',id:1,buffers:tasks.map(task=>({task,key:task.id,dirty:true})),selected:2};
  const recovery={current:pending};
  const read=t.mock.fn();
  const data={catalogReady:false,loading:true,tasks:[],sources:[],folders:[],cycle:[],runs:[],workers:[],refresh:read};
  let tree;
  const update=patch=>act(()=>{
    Object.assign(data,patch);
    const page=h(Studio,{actor:'u',datasources:[],storageKey:'qa',scope:'qa',userId:1,recovery,data:{...data},...overrides});
    if(tree)tree.update(page);else tree=create(page);
  });
  update({});
  t.after(()=>act(()=>tree.unmount()));
  const nodes=id=>tree.root.findAllByProps({'data-testid':id});
  return {update,nodes,read,recovery,pending};
}

test('closing a catalog error cannot empty pending drafts, activity errors cannot replace them',t=>{
  const {update,nodes,read,recovery,pending}=recoveringStudio(t);
  assert.equal(nodes('draft-recovery-pending').length,1);
  update({loading:false,readFailed:true});
  assert.equal(nodes('draft-recovery-retry').length,0);
  update({readFailed:false});
  assert.equal(recovery.current,pending);
  act(()=>{nodes('draft-recovery-retry')[0].props.onClick()});
  assert.equal(read.mock.callCount(),1);
  update({loading:true,tasks,sourceError:true});
  assert.equal(recovery.current,pending);
  // The run list may still be unavailable when tasks and sources have both arrived.
  update({catalogReady:true,sources:[source],sourceError:false,readFailed:true});
  assert.equal(nodes('draft-recovery-pending').length,0);
  assert.deepEqual(recovery.current,pending);
  update({loading:false,readFailed:false,tasks:tasks.map(task=>({...task,revision:2}))});
  assert.deepEqual(recovery.current,pending);
});

test('only visible matching tasks survive recovery, later catalog updates cannot revive a rejected buffer',t=>{
  const {update,nodes,recovery}=recoveringStudio(t);
  update({catalogReady:true,tasks:[tasks[0],{...tasks[1],code:'other'}],sources:[source],loading:false});
  assert.equal(nodes('draft-recovery-result')[0].findByType('span').children[0],'ux.restoredSome');
  assert.equal(recovery.current.selected,1);
  update({tasks});
  assert.deepEqual(recovery.current.buffers.map(b=>b.key),[1]);
});

for(const [key,value] of [['scope','other'],['actor','other'],['userId',2]]){
  test('mismatched '+key+' must not offer recovery or retain buffers',t=>{
    const {update,nodes,recovery}=recoveringStudio(t,{[key]:value});
    assert.equal(nodes('draft-recovery-pending').length,0);
    update({catalogReady:true,tasks,sources:[source],loading:false});
    assert.equal(nodes('draft-recovery-result').length,0);
    assert.equal(recovery.current,undefined);
  });
}

test('saved receipt requires the exact trial revision and cannot return after a grant scope change',async t=>{
  const item={...tasks[0],draft:{...tasks[0].draft,script:"SELECT '${tag}'",params:{tag:'Alpha'},cron:'0 0 * * * ?'}};
  const trial={...log(17,1),versionNo:0,bizTime:1000,slot:'T'+'c'.repeat(40)+':1'};
  const data={catalogReady:true,tasks:[item],sources:[source],folders:[],cycle:[],runs:[trial],
    workers:[],enabled:true,execute:f=>job=f(),refresh:async()=>{}};
  const recovery={current:{scope:'qa',actor:'u',id:1,buffers:[{task:item,key:1,dirty:false}],selected:1}};
  let job,tree;
  const page=scope=>h(Studio,{actor:'u',scope,userId:1,recovery,storageKey:'qa',datasources:[],data:{...data}});
  act(()=>{tree=create(page('qa'))});
  t.after(()=>act(()=>tree.unmount()));
  const receipt=()=>tree.root.findAllByType('details').filter(x=>x.props.className?.split(' ').includes('bd-receipt')).length;
  globalThis.action=async()=>trial.id;
  act(()=>tree.root.findAllByType('button').find(n=>n.children.includes('Run saved script')).props.onClick());
  await act(async()=>{
    tree.root.find(x=>x.type?.name==='ConfirmDialog' && x.props.open).props.onConfirm();
    await job;
  });
  assert.equal(receipt(),1);
  data.runs=[{...trial,slot:'T'+'c'.repeat(40)+':2'}];
  act(()=>tree.update(page('qa')));
  assert.equal(receipt(),0);
  data.runs=[trial];
  act(()=>tree.update(page('qa')));
  assert.equal(receipt(),1);
  act(()=>tree.update(page('limited')));
  assert.equal(receipt(),0);
  act(()=>tree.update(page('qa')));
  assert.equal(receipt(),0);
});
