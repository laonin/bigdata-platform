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

test('route requires menu, tab and matching API; narrow navigation retains focus', () => {
  const all = new Set([...codes,'scheduler:task:view']);
  assert.ok(mayOpen(all, 'scheduler'));
  assert.ok(!mayOpen(all, 'admin'));
  all.delete(codes[1]);
  assert.ok(!mayOpen(all,'scheduler'));
  assert.ok(canAct(all,codes[3]));
  all.delete(codes[2]);
  assert.ok(!canAct(all,codes[3]));
  const menus = 'abcdefg'.split('').map(id => ({id}));
  assert.equal(mobileItems(menus,'g').map(x => x.id).join(''),'abcdg');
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
  assert.deepEqual(calls,[
    ['/api/v1/rbac/roles/CLONE','PUT',{revision:7,permissions:codes,enabled:true}],
    ['/api/v1/rbac/users/8','PUT',{revision:8,bindings:[{roleCode:'CLONE',envScope:'1'}]}],
    ['/api/v1/rbac/users/8?scope=1','GET',undefined],['/api/v1/rbac/audit','GET',undefined],
  ]);
});
