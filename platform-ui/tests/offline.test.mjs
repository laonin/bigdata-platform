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
const { topology } = await import('../src/pages/offline/graph.ts');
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
  const root=await render(t,TaskTree,{storageKey:'unit',catalog:{tasks,folders:[{id:18,parentId:0,name:'folder'}]},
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
  const root=await render(t,LineageReview,{tasks,analysis,apply,close(){}});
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
