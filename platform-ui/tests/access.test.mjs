import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import ts from 'typescript';
import { createElement } from 'react';
import renderer from 'react-test-renderer';
import { bdpApi, switchEnvironmentContext } from '../src/api/client.ts';
import { mayOpen, canAct, mobileItems } from '../src/security/policy.ts';
import { descendants, toggleGrant, diff, preview } from '../src/pages/access/model.ts';

const hooks = registerHooks({
  resolve(specifier, context, next) {
    if (specifier.startsWith('.')) for (const suffix of ['.ts','.tsx']) {
      const file = new URL(specifier + suffix, context.parentURL);
      if (existsSync(file)) return next(file.href, context);
    }
    return next(specifier,context);
  },
  load(url, context, next) {
    if (!url.endsWith('.tsx')) return next(url,context);
    const {outputText} = ts.transpileModule(readFileSync(new URL(url),'utf8'), {
      compilerOptions: {jsx:ts.JsxEmit.ReactJSX,module:ts.ModuleKind.ESNext,target:ts.ScriptTarget.ES2020},
    });
    return {format:'module',source:outputText,shortCircuit:true};
  },
});
after(() => hooks.deregister());
const { PermissionGate, PermissionContext, useScopedPermissions } = await import('../src/security/PermissionGate.tsx');
const { accessApi } = await import('../src/api/access.ts');
const { create, act } = renderer;

const codes = ['menu:scheduler', 'tab:scheduler:task', 'button:scheduler:task:publish', 'scheduler:task:publish'];
const tree = codes.map((code,i) => ({code,enabled:true,kind:['MENU','TAB','BUTTON','API'][i],parentCode:codes[i-1] ?? null}));

test('UI branches never implicitly grant APIs, explicit grant adds parents and revoke clears subtree', () => {
  assert.deepEqual(descendants(tree, codes[1]).map(x => x.code), codes.slice(1));
  assert.deepEqual(toggleGrant(tree, [], codes[0], true), codes.slice(0,3).sort());
  assert.deepEqual(toggleGrant(tree, [], null, true), codes.slice(0,3).sort());
  assert.deepEqual(toggleGrant(tree, [], codes[3], true), [...codes].sort());
  assert.deepEqual(toggleGrant(tree, codes, codes[1], false), codes.slice(0,1));
  assert.deepEqual(diff(codes, codes.slice(0,2)),{added:[], removed:codes.slice(2)});
});

test('multi-environment preview combines enabled grants and excludes local governance', () => {
  const roles = [
    {code:'read',enabled:true,permissions:['read']}, {code:'write',enabled:true,permissions:['write','admin:rbac:manage']},
    {code:'admin',enabled:false,permissions:['admin:rbac:manage']},
  ];
  const policy = {roles,permissions:['read','write','admin:rbac:manage'].map(code => ({code,enabled:true}))};
  const bindings = [{roleCode:'read',envScope:'ALL'},{roleCode:'write',envScope:'1'},{roleCode:'admin',envScope:'ALL'}];
  assert.deepEqual(preview(policy,bindings,'1'),['read','write']);
  assert.deepEqual(preview(policy,bindings,'2'),['read']);
  policy.permissions[0].enabled = false;
  assert.deepEqual(preview(policy,bindings,'2'),[]);
});

test('route requires menu, tab and matching API; mobile destinations have a fixed non-overlapping order', () => {
  const all = new Set([...codes,'scheduler:task:view']);
  assert.ok(mayOpen(all, 'scheduler'));
  assert.ok(!mayOpen(all, 'admin'));
  all.delete(codes[1]);
  assert.ok(!mayOpen(all,'scheduler'));
  assert.ok(canAct(all,codes[3]));
  all.delete(codes[2]);
  assert.ok(!canAct(all,codes[3]));
  const menus = 'abcdefg'.split('').map(id => ({id}));
  const {primary,more}=mobileItems(menus);
  assert.equal(primary.map(x=>x.id).join(''),'abcd');
  assert.equal(more.map(x=>x.id).join(''),'efg');
  for(let mask=0;mask<128;mask++){
    const filtered=menus.filter((_,i)=>mask&(1<<i));
    const nav=mobileItems(filtered);
    assert.deepEqual([...nav.primary,...nav.more],filtered);
    assert.equal(nav.primary.length,Math.min(4,filtered.length));
  }
});

test('PermissionGate requires both button and API', () => {
  const render = value => createElement(PermissionContext.Provider,{value:new Set(value)},
    createElement(PermissionGate,{perm:codes[3]},'publish'));
  const gate = create(render(codes));
  assert.equal(gate.toJSON(),'publish');
  gate.update(render(codes.slice(0,3)));
  assert.equal(gate.toJSON(),null);
  gate.update(render(codes.slice(3)));
  assert.equal(gate.toJSON(),null);
  gate.unmount();
});

test('environment rotation aborts /me and sends current environment on subsequent reads', async t => {
  switchEnvironmentContext('dev');
  const calls = [];
  t.mock.method(globalThis,'fetch',async (url,init) => {
    calls.push([url,init.headers.get('X-BDP-Environment')]);
    if (calls.length === 1) switchEnvironmentContext('stage');
    return Response.json({success:true,data:{permissions:['read']}});
  });
  await assert.rejects(bdpApi.getMe(), {name:'AbortError'});
  await bdpApi.getMe();
  assert.deepEqual(calls,[['/api/v1/auth/me','dev'],['/api/v1/auth/me','stage']]);
});

test('permission hook ignores late replies and applies revocation without re-login', async t => {
  const target = new EventTarget();
  globalThis.window = Object.assign(target,{setInterval,clearInterval});
  globalThis.document = {hidden:false};
  const pending = [];
  const invalidated = t.mock.fn();
  t.mock.method(bdpApi,'getMe',() => new Promise(resolve => pending.push(resolve)));
  const Probe = ({scope}) => [...useScopedPermissions(scope,invalidated).grants].join(',') || 'pending';
  let root;
  t.after(() => {
    act(() => root?.unmount());
    delete globalThis.window;
    delete globalThis.document;
  });
  act(() => { root = create(createElement(Probe,{scope:'dev'})); });
  act(() => root.update(createElement(Probe,{scope:'prod'})));
  assert.equal(root.toJSON(),'pending');
  await act(async () => pending[1]({permissions:['write']}));
  await act(async () => pending[0]({permissions:['admin']}));
  assert.equal(root.toJSON(),'write');
  target.dispatchEvent(new Event('bdp-policy-changed'));
  await act(async () => pending[2]({permissions:['read']}));
  assert.equal(root.toJSON(),'read');
  assert.equal(invalidated.mock.callCount(),1);
});

test('role copy, revision and assignment contracts are explicit; audit is read-only', async t => {
  const calls = [];
  t.mock.method(globalThis,'fetch',async (url,init) => {
    calls.push([url,init.method ?? 'GET', init.body && JSON.parse(init.body)]);
    return Response.json({success:true,data:[]});
  });
  await accessApi.saveRole({code:'CLONE',enabled:true,permissions:codes,builtin:false},7);
  await accessApi.assign(8,[{roleCode:'CLONE',envScope:'1',userId:8}],8);
  await accessApi.effective(8,'1');
  await accessApi.audit();
  await accessApi.togglePermission(codes[3],false,9);
  assert.deepEqual(calls,[
    ['/api/v1/rbac/roles/CLONE','PUT',{revision:7,permissions:codes,enabled:true}],
    ['/api/v1/rbac/users/8','PUT',{revision:8,bindings:[{roleCode:'CLONE',envScope:'1'}]}],
    ['/api/v1/rbac/users/8?scope=1','GET',undefined],['/api/v1/rbac/audit','GET',undefined],
    ['/api/v1/rbac/permissions/scheduler%3Atask%3Apublish','PUT',{revision:9,enabled:false}],
  ]);
});

test('App rejects a deep link before rendering, then keeps only the authorized menu in mobile navigation',async t => {
  const dom = { documentElement: {classList:{remove(){},add(){}},style:{}},querySelector(){return null;},
    addEventListener(){}, removeEventListener(){}, visibilityState:'visible', hidden:false };
  const envs = [{id:1,envCode:'dev',envName:'Development',status:'ACTIVE',defaultEnv:true},
    {id:2,envCode:'prod',envName:'Production',status:'ACTIVE'}];
  const dev = ['menu:scheduler','tab:scheduler:task','scheduler:task:view'];
  const prod = ['menu:jobs','tab:jobs:job','jobs:job:view'];
  const user = {id:44,displayName:'Team',username:'team',role:'ADMIN',authEnabled:true};
  const fakeWindow = Object.assign(new EventTarget(),{setInterval,clearInterval,setTimeout,clearTimeout,
    location:{pathname:'/admin',hostname:'localhost'},history:{pushState(){},replaceState(){}},
    localStorage:{getItem:()=>null,setItem(){},removeItem(){}}});
  globalThis.window=fakeWindow;
  globalThis.document=dom;
  switchEnvironmentContext('dev');
  t.mock.method(bdpApi,'session',async()=>user);
  t.mock.method(bdpApi,'listEnvironments',async()=>envs);
  t.mock.method(bdpApi,'listJobs',async()=>[]);
  let env='dev';
  t.mock.method(bdpApi,'getMe',async()=>({...user,permissions:env==='dev'?dev:prod}));
  const { default: App }=await import('../src/App.tsx');
  const { I18nProvider }=await import('../src/i18n/I18nContext.tsx');
  const { ThemeProvider }=await import('../src/theme/ThemeContext.tsx');
  let root;
  t.after(() => {
    act(() => root?.unmount());
    delete globalThis.window;
    delete globalThis.document;
  });
  await act(async()=>{
    root=create(createElement(I18nProvider,null,createElement(ThemeProvider,null,createElement(App))));
  });
  const ids = key => root.root.findAllByProps({'data-testid':key});
  assert.equal(ids('admin-page').length,0);
  assert.ok(root.root.findAllByType('h1').some(x=>x.children.join('').includes('403')));
  assert.equal(ids('mobile-nav-scheduler').length,1);
  assert.equal(ids('mobile-nav-jobs').length,0);
  const control=root.root.findAllByType('select').find(el => el.props.value==='dev');
  assert.ok(control);
  env='prod';
  await act(async()=>control.props.onChange({target:{value:env}}));
  assert.equal(ids('mobile-nav-scheduler').length,0);
  assert.equal(ids('mobile-nav-jobs').length,1);
});


test('logout and identity change clear return routes while manual links and same-actor renewals remain explicit',async()=>{
  const {loginDestination}=await import('../src/security/policy.ts');
  assert.equal(loginDestination('',undefined,2),undefined);
  assert.equal(loginDestination('/login',undefined,2),undefined);
  assert.equal(loginDestination('/admin',1,2),undefined);
  assert.equal(loginDestination('/admin',undefined,2),'/admin');
  assert.equal(loginDestination('/offline-tasks',2,2),'/offline-tasks');
});
