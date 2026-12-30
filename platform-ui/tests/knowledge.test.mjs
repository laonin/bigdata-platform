import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import ts from 'typescript';
import { createElement as h } from 'react';
import renderer from 'react-test-renderer';
import { bdpApi } from '../src/api/client.ts';

const { create, act } = renderer;
const hooks = registerHooks({
  resolve(id, context, next) {
    if (id.startsWith('.')) for (const ext of ['.ts', '.tsx']) {
      const url = new URL(id + ext, context.parentURL);
      if (existsSync(url)) return next(url.href, context);
    }
    return next(id, context);
  },
  load(url, context, next) {
    if (!url.endsWith('.tsx')) return next(url, context);
    const { outputText } = ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
      compilerOptions: { jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2020 },
    });
    return { format: 'module', source: outputText, shortCircuit: true };
  },
});
after(() => hooks.deregister());
const { FeatureStudioPage } = await import('../src/pages/FeatureStudioPage.tsx');
const { PermissionContext } = await import('../src/security/PermissionGate.tsx');
const { I18nProvider } = await import('../src/i18n/I18nContext.tsx');

function textOf(node) {
  return typeof node === 'string' ? node : node.children.map(textOf).join('');
}

const view = ['tab:features:knowledge', 'features:knowledge:view'];
const rebuild = ['features:knowledge:rebuild', 'button:features:knowledge:rebuild'];
const row = featureCode => [{ featureCode, featureName: featureCode, featureStatus: 1 }];

async function mount(t, extra = [], locale = 'zh-TW') {
  const reads = [], writes = [], notices = [], timers = new Set();
  let tree, focus = 0;
  globalThis.document = { documentElement: {} };
  globalThis.window = {
    localStorage: { getItem: () => locale },
    setTimeout(fn) { timers.add(fn); return fn; },
    clearTimeout(fn) { timers.delete(fn); },
  };
  t.mock.method(globalThis, 'fetch', () => { throw new Error('Unexpected network request'); });
  t.mock.method(bdpApi, 'searchFeatureKnowledge', (q, status) => {
    const read = { q, status, ...Promise.withResolvers() };
    reads.push(read);
    return read.promise;
  });
  t.mock.method(bdpApi, 'rebuildFeatureKnowledge', () => {
    const write = Promise.withResolvers();
    writes.push(write);
    return write.promise;
  });
  const render = grants => h(PermissionContext.Provider, { value: new Set(grants) },
    h(I18nProvider, null, h(FeatureStudioPage, {
      datasources: [], jobs: [], features: [], onNotify: (...args) => notices.push(args),
    })));
  t.after(() => {
    act(() => tree?.unmount());
    delete globalThis.window;
    delete globalThis.document;
  });
  await act(async () => {
    tree = create(render([...view, ...extra]), {
      createNodeMock: el => el.props['data-testid'] === 'kb-search-input' ? { focus: () => focus++ } : null,
    });
  });
  const find = id => tree.root.findAllByProps({ 'data-testid': id })[0];
  const click = id => act(async () => { find(id).props.onClick(); });
  const change = (id, value) => act(async () => { find(id).props.onChange({ target: { value } }); });
  const tick = () => act(async () => {
    for (const fn of [...timers]) { timers.delete(fn); fn(); }
  });
  const permissions = grants => act(async () => { tree.update(render(grants)); });
  const settle = (call, items) => act(async () => {
    if (items instanceof Error) call.reject(items);
    else call.resolve(items);
  });
  await click('features-tab-knowledge');
  return { reads, writes, notices, find, click, change, tick, permissions, settle, focused: () => focus };
}

test('late results cannot replace newer cards or surface obsolete errors', async t => {
  const { reads, find, change, tick, settle, notices } = await mount(t);
  await change('kb-search-input', 'second');
  await tick();
  await change('kb-search-input', 'third');
  await tick();
  await settle(reads[2], row('latest'));
  await settle(reads[1], row('obsolete'));
  await settle(reads[0], new Error('old'));
  assert.ok(find('kb-card-latest'));
  assert.ok(!find('kb-card-obsolete'));
  assert.deepEqual(notices, []);
});

test('rebuild completion refreshes only the current criteria, including status zero', async t => {
  const { reads, writes, click, change, settle, tick, find } = await mount(t, rebuild);
  await click('kb-rebuild-btn');
  await change('kb-search-input', '載入失敗');
  await change('kb-status-filter', '0');
  await tick();
  const count = reads.length;
  await settle(writes[0], { upsertedCount: 1, removedOrphanCount: 0 });
  await tick();
  assert.equal(reads.length, count + 1);
  assert.deepEqual([reads.at(-1).q, reads.at(-1).status], ['載入失敗', 0]);
  await settle(reads.at(-1), row('updated'));
  await settle(reads[count - 1], row('before'));
  assert.ok(find('kb-card-updated'));
  assert.equal(writes.length, 1);
});

test('failed search offers one manual read per retry, never a rebuild', async t => {
  const { reads, writes, notices, click, change, tick, settle, find } = await mount(t);
  await settle(reads[0], row('old'));
  await change('kb-search-input', '載入失敗');
  await tick();
  await settle(reads[1], new Error('unavailable'));
  assert.deepEqual(notices, []);
  assert.ok(find('kb-error'));
  assert.ok(!find('kb-empty') && !find('kb-no-match') && !find('kb-card-old'));
  await tick();
  assert.equal(reads.length, 2);
  await click('kb-retry');
  assert.ok(!find('kb-retry') && find('kb-loading'));
  await tick();
  assert.equal(reads.length, 3);
  assert.equal(reads[2].q, '載入失敗');
  await settle(reads[2], row('back'));
  assert.ok(find('kb-card-back') && !find('kb-error'));
  assert.equal(writes.length, 0);
});

test('editing invalidates an in-flight read immediately, including the debounce gap', async t => {
  const { reads, change, tick, settle, find } = await mount(t);
  await change('kb-search-input', 'fx');
  await settle(reads[0], row('old'));
  assert.ok(!find('kb-card-old'));
  assert.ok(find('kb-loading'));
  await change('kb-search-input', 'fx_multi_no_match');
  await tick();
  assert.equal(reads.length, 2);
  assert.equal(reads[1].q, 'fx_multi_no_match');
  await settle(reads[1], []);
  assert.ok(find('kb-no-match') && !find('kb-empty'));
});

test('leaving cancels debounce and invalidates reads, including after return or permission loss', async t => {
  const { reads, find, change, click, tick, settle, permissions } = await mount(t);
  await change('kb-search-input', 'resume');
  await click('features-tab-registry');
  await tick();
  assert.equal(reads.length, 1);
  await click('features-tab-knowledge');
  await tick();
  assert.equal(reads.length, 2);
  assert.equal(reads[1].q, 'resume');
  await click('features-tab-registry');
  await click('features-tab-knowledge');
  await settle(reads[2], row('current'));
  await settle(reads[1], row('previous'));
  assert.ok(find('kb-card-current') && !find('kb-card-previous'));
  await change('kb-status-filter', '3');
  assert.ok(!find('kb-card-current'));
  await permissions([]);
  await settle(reads[3], row('revoked'));
  assert.ok(!find('feature-knowledge-panel'));
  await permissions(view);
  assert.ok(find('kb-loading') && !find('kb-card-revoked'));
  assert.equal(reads[4].status, 3);
});

test('clear resets both fields, returns focus and invalidates pending filters and timers', async t => {
  const { reads, change, click, tick, settle, find, focused } = await mount(t, rebuild);
  await change('kb-status-filter', '2');
  await settle(reads[1], []);
  assert.ok(find('kb-no-match'));
  assert.doesNotMatch(textOf(find('kb-no-match')), /重建/);
  await click('kb-clear');
  assert.equal(focused(), 1);
  assert.equal(find('kb-status-filter').props.value, 'ALL');
  await change('kb-search-input', 'fx_multi_no_match');
  await change('kb-status-filter', '1');
  await change('kb-search-input', 'new text');
  await click('kb-clear');
  await tick();
  assert.equal(reads.length, 5);
  assert.deepEqual([reads[4].q, reads[4].status], ['', undefined]);
  assert.equal(focused(), 2);
  assert.equal(find('kb-search-input').props.value, '');
  assert.ok(!find('kb-clear'));
  await settle(reads[4], []);
  await settle(reads[3], row('not-current'));
  assert.ok(find('kb-empty') && !find('kb-no-match') && !find('kb-card-not-current'));
});

test('a rebuild finishing off-tab never reads while hidden or repeats the write', async t => {
  const { reads, writes, change, click, tick, settle } = await mount(t, rebuild);
  await click('kb-rebuild-btn');
  await change('kb-search-input', 'kept');
  await click('features-tab-registry');
  await settle(writes[0], { upsertedCount: 1, removedOrphanCount: 0 });
  await tick();
  assert.equal(reads.length, 1);
  await click('features-tab-knowledge');
  await tick();
  assert.equal(reads.length, 2);
  assert.equal(reads[1].q, 'kept');
  assert.equal(writes.length, 1);
});

for (const [locale, search, status] of [
  ['zh-TW', '搜尋特徵知識庫', '特徵狀態'], ['zh-CN', '搜索特征知识库', '特征状态'],
  ['en', 'Search the feature knowledge base', 'Feature status'], ['ja', '特徴量ナレッジを検索', '特徴量の状態'],
]) {
  test(locale + ' read-only names, empty content and filtered miss', async t => {
    const { reads, writes, change, click, settle, tick, find, focused } = await mount(t, [rebuild[0]], locale);
    assert.equal(find('kb-search-input').props['aria-label'], search);
    assert.equal(find('kb-status-filter').props['aria-label'], status);
    assert.ok(!find('kb-rebuild-btn'));
    await settle(reads[0], []);
    assert.ok(find('kb-empty'));
    assert.doesNotMatch(textOf(find('kb-empty')), /重建|再構築|rebuild/i);
    await change('kb-search-input', 'fx_multi_no_match');
    await tick();
    await settle(reads[1], []);
    assert.ok(find('kb-no-match') && !find('kb-empty'));
    assert.doesNotMatch(textOf(find('kb-no-match')), /重建|再構築|rebuild/i);
    await click('kb-clear');
    assert.equal(focused(), 1);
    await settle(reads[2], row('back'));
    assert.ok(find('kb-card-back') && !find('kb-ask-ai-back'));
    assert.equal(writes.length, 0);
  });
}

test('failed rebuild keeps valid cards, failed refresh retries only the read', async t => {
  const { reads, writes, notices, click, find, change, settle, tick } = await mount(t, rebuild);
  await settle(reads[0], row('valid'));
  await click('kb-rebuild-btn');
  assert.equal(find('kb-rebuild-btn').props.disabled, true);
  await settle(writes[0], new Error('write failed'));
  assert.deepEqual(notices[0].slice(0, 2), ['error', '重建特徵知識庫失敗']);
  assert.ok(find('kb-card-valid'));
  assert.equal(reads.length, 1);

  await click('kb-rebuild-btn');
  await change('kb-status-filter', '0');
  await change('kb-search-input', 'during debounce');
  await settle(writes[1], { upsertedCount: 0, removedOrphanCount: 0 });
  await tick();
  assert.equal(reads.length, 3);
  assert.equal(notices[1][0], 'success');
  await settle(reads[2], new Error('read failed'));
  assert.ok(find('kb-error'));
  assert.equal(notices.length, 2);
  await click('kb-retry');
  assert.deepEqual([reads[3].q, reads[3].status], ['during debounce', 0]);
  await settle(reads[3], row('restored'));
  await settle(reads[1], new Error('expired'));
  assert.ok(find('kb-card-restored') && !find('kb-error'));
  assert.equal(writes.length, 2);
  assert.equal(notices.length, 2);
});

test('missing list payload is a read failure, while a valid empty list is not', async t => {
  const { reads, settle, click, find, writes } = await mount(t);
  await settle(reads[0], undefined);
  assert.ok(find('kb-error') && !find('kb-empty'));
  await click('kb-retry');
  await settle(reads[1], []);
  assert.ok(find('kb-empty') && !find('kb-error'));
  assert.equal(writes.length, 0);
});


test('malformed cards do not masquerade as an empty index or crash a reader', async t => {
  const { reads, find, click, settle } = await mount(t);
  await settle(reads[0], [null]);
  assert.ok(find('kb-error') && !find('kb-empty'));
  await click('kb-retry');
  await settle(reads[1], [{ featureCode: 'x', dimensions: 'broken' }]);
  assert.ok(find('kb-error') && !find('kb-card-x'));
});

test('revoking maintenance while a write is pending suppresses late responses', async t => {
  const { reads, writes, notices, click, permissions, settle, find } = await mount(t, rebuild);
  await settle(reads[0], row('visible'));
  await click('kb-rebuild-btn');
  await permissions(view);
  await settle(writes[0], { upsertedCount: 1, removedOrphanCount: 0 });
  assert.equal(reads.length, 1);
  assert.ok(!find('kb-rebuild-btn') && find('kb-card-visible'));
  assert.deepEqual(notices, []);
});
