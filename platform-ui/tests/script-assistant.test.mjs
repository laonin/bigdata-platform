import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import ts from 'typescript';
import { createElement as h } from 'react';
import renderer from 'react-test-renderer';

const { act, create } = renderer;
const hooks = registerHooks({
  resolve(specifier, context, next) {
    if (specifier.startsWith('.')) for (const suffix of ['.ts', '.tsx']) {
      const file = new URL(specifier + suffix, context.parentURL);
      if (existsSync(file)) return next(file.href, context);
    }
    return next(specifier, context);
  },
  load(url, context, next) {
    if (url.endsWith('/scriptAssistant.css')) return { format: 'module', source: '', shortCircuit: true };
    // Render the real drawer and keyboard handling in the test tree without a browser portal.
    if (url.endsWith('/react-dom/index.js')) return {
      format: 'module', source: 'export function createPortal(child) { return child }', shortCircuit: true,
    };
    if (!url.endsWith('.tsx')) return next(url, context);
    const { outputText } = ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
      compilerOptions: { jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2020 },
    });
    return { format: 'module', source: outputText, shortCircuit: true };
  },
});
after(() => hooks.deregister());
const { ScriptAssistant } = await import('../src/pages/offline/ScriptAssistant.tsx');
const { I18nProvider } = await import('../src/i18n/I18nContext.tsx');
const { newTask } = await import('../src/pages/offline/model.ts');
await import('@codemirror/merge');

const sql = 'select original from demo';
const sample = (script = 'select 42') => ({ script, summary: 'Sample summary', model: 'fixture-model' });
const text = node => typeof node === 'string' ? node : node.children.map(text).join('');

function setup(t, { locale = 'en', type = 'DORIS_SQL', script = sql, id = 17, datasourceId = 9, disabled = false } = {}) {
  const calls = [];
  t.mock.method(globalThis, 'fetch', (url, init) => {
    const { promise, resolve } = Promise.withResolvers();
    calls.push({ url, init, body: JSON.parse(init.body), resolve });
    return promise;
  });
  const writeText = t.mock.fn(async () => {});
  const focused = [];
  const frames = new Set();
  const window = Object.assign(new EventTarget(), {
    localStorage: { getItem: () => locale },
    requestAnimationFrame(fn) { frames.add(fn); return fn; },
    cancelAnimationFrame(fn) { frames.delete(fn); },
  });
  const dialogs = [];
  const document = {
    body: { style: {} }, documentElement: {}, activeElement: null,
    querySelectorAll: selector => selector==='[role="dialog"][aria-modal="true"]' ? dialogs : [],
  };
  function element(name, visible=true) {
    return {
      getClientRects: () => visible ? [{ width: 20, height: 20 }] : [],
      focus() { document.activeElement=this; focused.push(name); },
      contains(node) { return node===this; },
    };
  }
  function createNodeMock(node) {
    const el=element(node.type);
    if(node.props.role==='dialog' && node.props['aria-modal']==='true'){
      // Mimic a narrow drawer: hidden expand control followed by the visible close control.
      const controls=[element('hidden-expand',false),element('drawer')];
      el.querySelectorAll=()=>controls;
      el.contains=child=>child===el || controls.includes(child) || child?.dialog===el;
      dialogs.push(el);
    }else{
      // The renderer attaches child refs before the portal container ref.
      const index=dialogs.length;
      Object.defineProperty(el,'dialog',{get:()=>dialogs[index]});
    }
    return el;
  }
  const globals = { window, document, navigator: { clipboard: { writeText } } };
  const previous = Object.getOwnPropertyDescriptors(globalThis);
  for (const [key, value] of Object.entries(globals)) Object.defineProperty(globalThis, key, { configurable: true, value });
  const task = newTask('fixture');
  Object.assign(task, { id, revision: 4 });
  Object.assign(task.draft, { type, script, datasourceId, params: { fixture: 'never include' } });
  const source = { id: 9, type, database: 'demo_db', name: 'fixture', physicalClusterId: 'synthetic' };
  const onApply = t.mock.fn();
  let props = { task, source, onApply, disabled };
  let root;
  t.after(() => {
    act(() => root?.unmount());
    for (const key of Object.keys(globals)) {
      if (previous[key]) Object.defineProperty(globalThis, key, previous[key]);
      else delete globalThis[key];
    }
  });

  function update(patch = {}) {
    props = { ...props, ...patch };
    const element = h(I18nProvider, null, h(ScriptAssistant, props));
    act(() => {
      if (root) root.update(element);
      else root = create(element, {
        createNodeMock,
      });
    });
    for (const frame of frames) frame();
    frames.clear();
  }
  update();
  const all = tag => root.root.findAllByType(tag);
  const button = label => {
    const result = all('button').find(b => text(b) === label);
    assert.ok(result, 'Missing button ' + label);
    return result;
  };
  const click = label => {
    const b = button(label);
    assert.ok(!b.props.disabled, label + ' is disabled');
    act(() => { void b.props.onClick(); });
  };
  const reviewAndSend = label => {
    const count = calls.length;
    click(label);
    assert.equal(calls.length, count, 'opening review never sends');
    const confirm = all('button').find(b => b.props['data-testid'] === 'assistant-send');
    if (!confirm) {
      assert.ok(root.root.findAllByProps({ role: 'alert' }).length, 'only stale targets can skip review');
      return;
    }
    assert.ok(!confirm.props.disabled);
    act(() => { void confirm.props.onClick(); });
  };
  const input = () => root.root.findByType('textarea');
  const typePrompt = value => act(() => input().props.onChange({ target: { value } }));
  const checkbox = () => root.root.findByType('input');
  const attach = checked => act(() => checkbox().props.onChange({ target: { checked } }));
  async function reply(data, status = 200, call = calls.at(-1)) {
    const body = status === 200 ? { success: true, data } : { success: false, message: 'raw synthetic error' };
    await act(async () => call.resolve(Response.json(body, { status })));
  }
  const escape = () => act(() => window.dispatchEvent(Object.assign(new Event('keydown'), { key: 'Escape' })));
  return { root, calls, focused, all, button, click, reviewAndSend, input, typePrompt, checkbox, attach, reply, escape,
    update, task, source, onApply, writeText, content: () => text(root.root) };
}

for (const [locale, type, title, generate] of [
  ['zh-TW', 'DORIS_SQL', 'SQL 助手', '核對需求'],
  ['zh-CN', 'STARROCKS_SQL', 'SQL 助手', '核对需求'],
  ['en', 'MYSQL_SQL', 'SQL assistant', 'Review request'],
  ['ja', 'HIVE_SQL', 'SQL アシスタント', '依頼を確認'],
]) test(locale + ' opens a labelled SQL dialog for ' + type + ' without sending anything', t => {
  const ui = setup(t, { locale, type });
  assert.equal(ui.button(title).props['aria-haspopup'], 'dialog');
  ui.click(title);
  const dialog = ui.root.root.findByProps({ role: 'dialog' });
  assert.equal(dialog.props['aria-label'], title);
  assert.equal(dialog.props['aria-modal'], 'true');
  assert.ok(ui.content().includes(type.replace('_SQL', ' SQL')));
  assert.match(ui.content(), /demo_db/);
  assert.match(ui.content(), /Ollama/);
  assert.equal(ui.input().props.id, ui.all('label').find(label => label.props.htmlFor).props.htmlFor);
  assert.equal(ui.checkbox().props.checked, false);
  assert.equal(ui.button(generate).props.disabled, true);
  ui.escape();
  assert.equal(ui.all('textarea').length, 0);
  assert.equal(ui.calls.length, 0);
});

test('focus moves between prompt, cancel and result heading without submitting on open', async t => {
  const ui = setup(t);
  ui.click('SQL assistant');
  ui.update();
  assert.deepEqual(ui.focused, ['drawer', 'textarea']);
  assert.equal(ui.calls.length, 0);
  ui.typePrompt('focus');
  ui.reviewAndSend('Review request');
  assert.equal(ui.focused.at(-1), 'button');
  ui.click('Cancel');
  assert.equal(ui.focused.at(-1), 'textarea');
  ui.reviewAndSend('Review request');
  await ui.reply(sample());
  assert.equal(ui.focused.at(-1), 'h3');
});

test('only the selected SQL is attached and compared, replacement preserves prefix and suffix exactly', async t => {
  const prefix = '-- 前段 🧪\r\n' + 'x'.repeat(12000) + '\r\n';
  const suffix = ';\r\nselect private_tail;';
  const ui = setup(t, { script: prefix + sql + suffix, locale: 'zh-TW' });
  const readRange = t.mock.fn(() => ({ from: prefix.length, to: prefix.length + sql.length, text: sql }));
  ui.update({ readRange });
  assert.equal(readRange.mock.callCount(), 0);
  ui.click('SQL 助手');
  assert.equal(readRange.mock.callCount(), 1);
  assert.match(ui.content(), /想用 SQL 完成什麼？/);
  assert.match(ui.content(), /腳本需求/);
  assert.match(ui.content(), /附上選取的 SQL/);
  assert.equal(ui.checkbox().props.checked, false);
  ui.attach(true);
  assert.deepEqual(ui.all('pre').map(text), [sql]);
  ui.typePrompt('調整');
  ui.reviewAndSend('核對需求');
  assert.equal(ui.calls[0].body.script, sql);
  await ui.reply(sample('select 1'));
  await act(async () => ui.click('比對'));
  assert.deepEqual(ui.all('pre').map(text), [sql, 'select 1']);
  assert.doesNotMatch(ui.content(), /前段|private_tail/);
  ui.typePrompt('再調整');
  ui.click('調整預覽'); ui.reviewAndSend('核對修訂');
  assert.equal(ui.calls[1].body.script, 'select 1');
  await ui.reply(sample('select 2'));
  ui.click('只取代選取範圍');
  assert.deepEqual(ui.onApply.mock.calls[0].arguments, [prefix + 'select 2' + suffix,
    {from:prefix.length,to:prefix.length+sql.length,insert:'select 2'}]);
});

test('invalid, missing-sync and multiple ranges cannot fall back to the entire document', async t => {
  const ui = setup(t);
  for (const range of [null, { from: 0, to: 1, text: 'wrong' }, { from: 0, to: 0, text: '' },
    { from: -1, to: sql.length, text: 'o' }, { from: 0, to: 999, text: sql }]) {
    ui.update({ readRange: () => range });
    ui.click('SQL assistant');
    assert.match(ui.content(), /select one range/);
    assert.equal(ui.all('textarea').length, 0);
    ui.escape();
  }
  assert.equal(ui.calls.length, 0);
  ui.update({ readRange: () => undefined });
  ui.click('SQL assistant');
  assert.match(ui.content(), /Include entire SQL script/);
  ui.attach(true);
  ui.typePrompt('full');
  ui.reviewAndSend('Review request');
  assert.equal(ui.calls[0].body.script, sql);
  await ui.reply(sample());
  ui.click('Replace entire SQL script');
  assert.deepEqual(ui.onApply.mock.calls[0].arguments, ['select 42']);
});

for (const stage of ['send', 'response', 'apply']) test('rejects target drift at ' + stage + ' even for identical text', async t => {
  const ui = setup(t, { script: 'abc abc' });
  const range = { from: 0, to: 3, text: 'abc' };
  ui.update({ readRange: () => range });
  ui.click('SQL assistant');
  ui.typePrompt('replace');
  const move = () => Object.assign(range, { from: 4, to: 7 });
  if (stage === 'send') move();
  ui.reviewAndSend('Review request');
  if (stage === 'send') assert.equal(ui.calls.length, 0);
  else {
    assert.equal(ui.calls[0].body.script, '');
    if (stage === 'response') ui.update({ readRange: () => ({ from: 4, to: 7, text: 'abc' }) });
    await ui.reply(sample());
    if (stage === 'apply') {
      move();
      ui.click('Replace selection only');
    } else assert.equal(ui.all('pre').length, 0);
  }
  assert.match(ui.content(), /editor context changed/);
  assert.equal(ui.onApply.mock.callCount(), 0);
});

test('an edit outside the selection also invalidates the preview', async t => {
  const ui = setup(t);
  ui.update({ readRange: () => ({ from: 0, to: 6, text: 'select' }) });
  ui.click('SQL assistant');
  ui.typePrompt('change');
  ui.reviewAndSend('Review request');
  await ui.reply(sample());
  ui.update({ task: { ...ui.task, draft: { ...ui.task.draft, script: sql + ';' } } });
  assert.ok(ui.button('Replace selection only').props.disabled);
  assert.equal(ui.onApply.mock.callCount(), 0);
});

test('non-SQL tasks have no trigger, disabled tasks cannot open a conversation', t => {
  const ui = setup(t, { type: 'PYTHON' });
  assert.equal(ui.all('button').length, 0);
  ui.update({ task: { ...ui.task, draft: { ...ui.task.draft, type: 'SHELL' } } });
  assert.equal(ui.all('button').length, 0);
  ui.update({ task: { ...ui.task, draft: { ...ui.task.draft, type: 'HIVE_SQL' } }, disabled: true });
  assert.equal(ui.button('SQL assistant').props.disabled, true);
  assert.equal(ui.calls.length, 0);
});

test('prompt-only draft and follow-up send exact bodies, compare and copy require no editor mutation', async t => {
  const ui = setup(t);
  ui.click('SQL assistant');
  ui.click('Daily totals');
  assert.match(ui.input().props.value, /orders/);
  ui.typePrompt('  compute totals  ');
  assert.equal(ui.calls.length, 0);
  ui.reviewAndSend('Review request');
  assert.equal(ui.calls.length, 1);
  const { url, init, body } = ui.calls[0];
  assert.equal(url, '/api/v1/offline-tasks/script-assistant');
  assert.equal(init.method, 'POST');
  assert.equal(init.redirect, 'error');
  const common = { taskId: 17, engine: 'DORIS_SQL', datasourceId: 9 };
  assert.deepEqual(body, { ...common, prompt: 'compute totals', script: '' });
  assert.match(ui.content(), /Generating SQL/);
  assert.ok(ui.input().props.disabled);
  const first = sample('select total from demo');
  await ui.reply(first);
  assert.match(ui.content(), /fixture-model/);
  assert.match(ui.content(), /Sample summary/);
  assert.equal(ui.checkbox().props.checked, false);
  assert.equal(ui.button('Refine preview').props['aria-pressed'], false);
  assert.equal(ui.input().props.value, '');
  await act(async () => ui.click('Compare'));
  assert.deepEqual(ui.all('pre').map(text), [sql, first.script]);
  assert.ok(ui.all('mark').length >= 2);
  await act(async () => ui.click('Copy SQL'));
  assert.deepEqual(ui.writeText.mock.calls[0].arguments, [first.script]);
  assert.equal(ui.onApply.mock.callCount(), 0);
  ui.typePrompt('only active rows');
  ui.click('Refine preview'); ui.reviewAndSend('Review revision');
  assert.equal(ui.button('Replace entire SQL script').props.disabled, true);
  assert.deepEqual(ui.calls[1].body, { ...common, prompt: 'only active rows', script: first.script });
  const second = sample('select total from demo where active');
  await ui.reply(second);
  assert.match(ui.content(), /Earlier replies/);
  assert.equal(ui.onApply.mock.callCount(), 0);
  ui.click('Replace entire SQL script');
  assert.deepEqual(ui.onApply.mock.calls.map(call => call.arguments), [[second.script]]);
  assert.equal(ui.task.draft.script, sql);
  assert.equal(ui.calls.length, 2);
  ui.click('SQL assistant');
  assert.equal(ui.all('pre').length, 0);
  assert.equal(ui.checkbox().props.checked, false);
});

test('current SQL is opt-in per draft, new tasks can have a null source, identical SQL cannot be applied', async t => {
  const ui = setup(t, { id: 0, datasourceId: null });
  ui.click('SQL assistant');
  assert.doesNotMatch(ui.content(), /demo_db/);
  ui.attach(true);
  ui.typePrompt('review');
  assert.equal(ui.calls.length, 0);
  ui.reviewAndSend('Review request');
  assert.deepEqual(ui.calls[0].body, { taskId: 0, engine: 'DORIS_SQL', datasourceId: null, prompt: 'review', script: sql });
  await ui.reply(sample(sql));
  assert.equal(ui.button('Replace entire SQL script').props.disabled, true);
  ui.click('New SQL');
  assert.equal(ui.checkbox().props.checked, false);
  ui.typePrompt('another query');
  ui.reviewAndSend('Review request');
  assert.equal(ui.calls[1].body.script, '');
  assert.equal(ui.onApply.mock.callCount(), 0);
});

test('explicit attachment is inspectable and never follows refinements into later request bodies', async t => {
  const ui = setup(t);
  ui.click('SQL assistant');
  assert.doesNotMatch(ui.content(), /original/);
  ui.attach(true);
  assert.match(ui.content(), /Review attachment/);
  assert.deepEqual(ui.all('pre').map(text), [sql]);
  ui.typePrompt('review the current statement');
  ui.reviewAndSend('Review request');
  const results = ['select first', 'select second', 'select third'];
  for (const result of results) {
    await ui.reply(sample(result));
    if (result === results.at(-1)) break;
    ui.typePrompt('refine ' + result);
    ui.click('Refine preview'); ui.reviewAndSend('Review revision');
  }
  assert.deepEqual(ui.calls.map(call => call.body.script), [sql, ...results.slice(0, -1)]);
  assert.deepEqual(ui.all('pre').map(text), results);
  assert.equal(ui.calls.length, 3);
  assert.equal(ui.onApply.mock.callCount(), 0);
});

test('enforces both input limits without silently clipping SQL or blocking prompt-only work', async t => {
  const ui = setup(t, { script: 'x'.repeat(12001) });
  ui.click('SQL assistant');
  assert.equal(ui.input().props.maxLength, 2000);
  ui.typePrompt('   ');
  assert.ok(ui.button('Review request').props.disabled);
  ui.typePrompt('a'.repeat(2001));
  assert.ok(ui.button('Review request').props.disabled);
  ui.typePrompt('a'.repeat(2000));
  ui.attach(true);
  assert.match(ui.content(), /12001 \/ 12000/);
  assert.ok(ui.button('Review request').props.disabled);
  ui.attach(false);
  ui.reviewAndSend('Review request');
  assert.equal(ui.calls[0].body.script, '');
  assert.equal(ui.calls[0].body.prompt.length, 2000);
  await ui.reply(sample('y'.repeat(12000)));
  ui.typePrompt('refine');
  ui.click('Refine preview'); ui.reviewAndSend('Review revision');
  assert.equal(ui.calls[1].body.script.length, 12000);
  await ui.reply(sample('z'.repeat(12001)));
  ui.typePrompt('refine');
  ui.click('Refine preview');
  assert.ok(ui.button('Review revision').props.disabled);
  ui.click('New SQL');
  assert.equal(ui.button('Review request').props.disabled, false);
});

test('cancel and Escape abort outstanding requests, late responses cannot replace a newer preview', async t => {
  const ui = setup(t);
  ui.click('SQL assistant');
  ui.typePrompt('first');
  ui.reviewAndSend('Review request');
  ui.click('Cancel');
  assert.equal(ui.calls[0].init.signal.aborted, true);
  assert.equal(ui.input().props.value, 'first');
  ui.typePrompt('second');
  ui.reviewAndSend('Review request');
  await ui.reply(sample('newer'));
  await ui.reply(sample('older'), 200, ui.calls[0]);
  assert.deepEqual(ui.all('pre').map(text), ['newer']);
  ui.typePrompt('third');
  ui.click('Refine preview'); ui.reviewAndSend('Review revision');
  ui.escape();
  assert.equal(ui.calls[2].init.signal.aborted, true);
  ui.click('SQL assistant');
  await ui.reply(sample('too late'));
  assert.equal(ui.input().props.value, '');
  assert.equal(ui.all('pre').length, 0);
  assert.equal(ui.onApply.mock.callCount(), 0);
});

test('editing mid-request invalidates consent and aborts, changed revisions prevent stale apply and follow-up', async t => {
  const ui = setup(t);
  ui.click('SQL assistant');
  ui.attach(true);
  ui.typePrompt('first');
  ui.reviewAndSend('Review request');
  const edited = { ...ui.task, draft: { ...ui.task.draft, script: 'select edited' } };
  ui.update({ task: edited });
  assert.equal(ui.calls[0].init.signal.aborted, true);
  await ui.reply(sample());
  assert.equal(ui.all('pre').length, 0);
  ui.update({ task: ui.task });
  assert.equal(ui.all('input').length, 0, 'reverting cannot reinstate attachment consent');
  ui.click('Start over');
  assert.equal(ui.checkbox().props.checked, false);
  ui.typePrompt('second');
  ui.reviewAndSend('Review request');
  await ui.reply(sample());
  ui.update({ task: { ...ui.task, revision: ui.task.revision + 1 } });
  assert.match(ui.content(), /editor context changed/);
  assert.equal(ui.button('Replace entire SQL script').props.disabled, true);
  assert.equal(ui.all('textarea').length, 0);
  assert.equal(ui.onApply.mock.callCount(), 0);
});

test('source changes, disabled state and task switches cannot carry pending work across contexts', async t => {
  const ui = setup(t);
  ui.click('SQL assistant');
  ui.typePrompt('first');
  ui.reviewAndSend('Review request');
  await ui.reply(sample());
  ui.update({ source: { ...ui.source, database: 'other_db' } });
  assert.ok(ui.button('Replace entire SQL script').props.disabled);
  ui.click('Start over');
  ui.typePrompt('second');
  ui.reviewAndSend('Review request');
  ui.update({ disabled: true });
  assert.ok(ui.calls[1].init.signal.aborted);
  ui.update({ disabled: false });
  assert.equal(ui.all('textarea').length, 0);
  ui.click('SQL assistant');
  ui.typePrompt('third');
  ui.reviewAndSend('Review request');
  ui.update({ task: { ...ui.task, id: 21 } });
  assert.ok(ui.calls[2].init.signal.aborted);
  ui.click('SQL assistant');
  assert.equal(ui.input().props.value, '');
  assert.equal(ui.onApply.mock.callCount(), 0);
});

test('permission denial reports a localized error without replaying the prompt or rendering raw details', async t => {
  const ui = setup(t, { locale: 'zh-CN' });
  ui.click('SQL 助手');
  ui.typePrompt('查询总数');
  ui.reviewAndSend('核对需求');
  await ui.reply(null, 403);
  assert.match(text(ui.root.root.findByProps({ role: 'alert' })), /任务权限/);
  assert.doesNotMatch(ui.content(), /raw synthetic/);
  assert.equal(ui.calls.length, 1);
  assert.equal(ui.input().props.value, '查询总数');
  assert.equal(ui.onApply.mock.callCount(), 0);
});

test('malformed and failed responses leave the previous preview and request available for explicit retry', async t => {
  const ui = setup(t);
  ui.click('SQL assistant');
  ui.typePrompt('draft');
  ui.reviewAndSend('Review request');
  await ui.reply(sample());
  ui.typePrompt('fix');
  ui.click('Refine preview'); ui.reviewAndSend('Review revision');
  await ui.reply(sample(' '));
  assert.match(ui.content(), /No usable SQL/);
  ui.reviewAndSend('Review retry');
  await ui.reply(null, 503);
  assert.doesNotMatch(ui.content(), /raw synthetic/);
  assert.match(ui.content(), /Check Ollama on the BDP server/);
  assert.equal(ui.input().props.value, 'fix');
  assert.equal(ui.all('pre').map(text)[0], 'select 42');
  assert.equal(ui.calls.length, 3);
  ui.reviewAndSend('Review retry');
  assert.deepEqual(ui.calls[3].body, ui.calls[1].body);
  await ui.reply(sample('select 43'));
  ui.writeText.mock.mockImplementation(async () => { throw Error('unavailable'); });
  await act(async () => ui.click('Copy SQL'));
  assert.match(ui.content(), /copy it manually/);
  assert.equal(ui.onApply.mock.callCount(), 0);
});

test('a display rename keeps the selected target, remapping the same source to another physical cluster revokes it', async t => {
  const ui = setup(t);
  ui.update({ readRange: () => ({ from: 0, to: 6, text: 'select' }) });
  ui.click('SQL assistant');
  ui.typePrompt('change');
  ui.reviewAndSend('Review request');
  await ui.reply(sample());
  ui.update({ source: { ...ui.source, name: 'renamed' } });
  assert.equal(ui.button('Replace selection only').props.disabled, false);
  ui.update({ source: { ...ui.source, physicalClusterId: 'other' } });
  assert.ok(ui.button('Replace selection only').props.disabled);
  ui.update({ source: ui.source });
  assert.ok(ui.button('Replace selection only').props.disabled);
  assert.equal(ui.onApply.mock.callCount(), 0);
});

test('when the live editor refuses an edit, the stale preview never replaces the whole draft', async t => {
  const ui = setup(t);
  const reject=t.mock.fn(()=>false);
  ui.update({ onApply:reject, readRange:()=>({from:0,to:6,text:'select'}) });
  ui.click('SQL assistant');
  ui.typePrompt('change');
  ui.reviewAndSend('Review request');
  await ui.reply(sample('SELECT'));
  ui.click('Replace selection only');
  assert.equal(reject.mock.callCount(),1);
  assert.match(ui.content(), /editor context changed/);
  assert.ok(ui.button('Replace selection only').props.disabled);
});

test('review distinguishes BDP identifiers and exact model input, back and clearing revoke consent', async t => {
  const ui = setup(t);
  ui.click('SQL assistant');
  ui.typePrompt('  draft  ');
  ui.attach(true);
  ui.click('Review request');
  assert.deepEqual(ui.all('pre').map(text), ['draft', sql]);
  assert.match(ui.content(), /BDP only.*#17.*#9/);
  assert.match(ui.content(), /Ollama/);
  assert.doesNotMatch(ui.content(), /never include|demo_db/);
  ui.click('Back to edit');
  assert.equal(ui.input().props.value, '  draft  ');
  ui.typePrompt(' ');
  assert.equal(ui.checkbox().props.checked, false);
  assert.equal(ui.calls.length, 0);
  ui.typePrompt('changed');
  ui.click('Review request');
  assert.deepEqual(ui.all('pre').map(text), ['changed']);
  const confirm = ui.button('Confirm and send').props.onClick;
  act(() => { void confirm(); void confirm(); });
  assert.equal(ui.calls.length, 1);
  assert.equal(ui.calls[0].body.script, '');
  await ui.reply(sample());
  ui.click('Refine preview');
  ui.typePrompt('revise');
  ui.click('Review revision');
  assert.deepEqual(ui.all('pre').map(text), ['revise', 'select 42']);
  ui.click('Back to edit');
  ui.click('Clear chat');
  assert.equal(ui.input().props.value, '');
  assert.equal(ui.checkbox().props.checked, false);
  assert.equal(ui.all('pre').length, 0);
  assert.equal(ui.onApply.mock.callCount(), 0);
  assert.equal(ui.calls.length, 1);
});

for (const change of ['selection', 'revision', 'cluster', 'task', 'permission']) {
  test('assistant cancels consent when changing ' + change + ' during review', t => {
    const ui = setup(t, { script: 'abc abc' });
    const range = { from: 0, to: 3, text: 'abc' };
    ui.update({ readRange: () => range });
    ui.click('SQL assistant');
    ui.typePrompt('check scope');
    ui.attach(true);
    ui.click('Review request');
    assert.ok(ui.button('Confirm and send'));
    switch (change) {
      case 'selection':
        Object.assign(range, { from: 4, to: 7 });
        ui.click('Confirm and send');
        break;
      case 'revision': ui.update({ task: { ...ui.task, revision: 5 } }); break;
      case 'cluster': ui.update({ source: { ...ui.source, physicalClusterId: 'other' } }); break;
      case 'task': ui.update({ task: { ...ui.task, id: 21 } }); break;
      case 'permission': ui.update({ disabled: true }); break;
    }
    assert.equal(ui.root.root.findAllByProps({ 'data-testid': 'assistant-send' }).length, 0);
    assert.equal(ui.calls.length, 0);
    assert.equal(ui.onApply.mock.callCount(), 0);
  });
}
