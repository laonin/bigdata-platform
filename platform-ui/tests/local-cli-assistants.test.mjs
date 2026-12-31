import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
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
    if (url.endsWith('.css')) return { format: 'module', source: '', shortCircuit: true };
    if (url.endsWith('/react-dom/index.js')) return {
      format: 'module', source: 'export function createPortal(child) { return child }', shortCircuit: true,
    };
    if (!url.endsWith('.tsx') && !url.endsWith('.ts')) return next(url, context);
    const { outputText } = ts.transpileModule(readFileSync(new URL(url), 'utf8'), {
      compilerOptions: { jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2020 },
    });
    return { format: 'module', source: outputText, shortCircuit: true };
  },
});
after(() => hooks.deregister());

const { ScriptAssistant, sha256Hex } = await import('../src/pages/offline/ScriptAssistant.tsx');
const { ModelConsent, disclosure, isCliProvider, modelDestination } = await import('../src/components/AiModelConsent.tsx');
const { AiModelConfigModal } = await import('../src/components/AiModelConfigModal.tsx');
const { I18nProvider } = await import('../src/i18n/I18nContext.tsx');
const { newTask } = await import('../src/pages/offline/model.ts');

const text = node => typeof node === 'string' ? node : (node?.children || []).map(text).join('');

function installDomEnv(t, locale = 'en') {
  const frames = new Set();
  const dialogs = [];
  const window = Object.assign(new EventTarget(), {
    localStorage: { getItem: () => locale },
    requestAnimationFrame(fn) { frames.add(fn); return fn; },
    cancelAnimationFrame(fn) { frames.delete(fn); },
  });
  const document = {
    body: { style: {} },
    documentElement: {},
    activeElement: null,
    querySelectorAll: selector => selector === '[role="dialog"][aria-modal="true"]' ? dialogs : [],
  };
  function element(name) {
    return {
      getClientRects: () => [{ width: 20, height: 20 }],
      focus() { document.activeElement = this; },
      contains(node) { return node === this; },
    };
  }
  function createNodeMock(node) {
    const el = element(node.type);
    if (node.props.role === 'dialog' && node.props['aria-modal'] === 'true') {
      const controls = [element('drawer')];
      el.querySelectorAll = () => controls;
      el.contains = child => child === el || controls.includes(child) || child?.dialog === el;
      dialogs.push(el);
    } else {
      const index = dialogs.length;
      Object.defineProperty(el, 'dialog', { get: () => dialogs[index] });
    }
    return el;
  }
  const globals = { window, document, navigator: { clipboard: { writeText: async () => {} } } };
  const previous = Object.getOwnPropertyDescriptors(globalThis);
  for (const [k, v] of Object.entries(globals)) Object.defineProperty(globalThis, k, { configurable: true, value: v });
  t.after(() => {
    for (const k of Object.keys(globals)) {
      if (previous[k]) Object.defineProperty(globalThis, k, previous[k]);
      else delete globalThis[k];
    }
  });
  return {
    createNodeMock,
    flushFrames: () => { for (const f of frames) f(); frames.clear(); },
  };
}

const cliEnabledProvidersStatus = {
  environmentId: 57,
  environmentCode: 'staging',
  defaultProvider: 'ollama',
  localCliEnabled: true,
  providers: [
    {
      providerId: 'ollama',
      displayName: 'Ollama',
      modelName: 'qwen3.5:9b',
      available: true,
      localOnly: true,
      destination: 'LOOPBACK',
      requiresConsent: false,
      disclosure: 'Local Ollama',
    },
    {
      providerId: 'agy',
      displayName: 'agy',
      modelName: 'gemini-4-neon-medium',
      available: true,
      localOnly: false,
      destination: 'MAY_LEAVE',
      requiresConsent: true,
      disclosure: 'Cloud-backed CLI',
    },
    {
      providerId: 'codex-cli',
      displayName: 'Codex CLI',
      modelName: 'codex-cli',
      available: true,
      localOnly: false,
      destination: 'MAY_LEAVE',
      requiresConsent: true,
      disclosure: 'Cloud-backed CLI',
    },
    {
      providerId: 'claude-cli',
      displayName: 'Claude CLI',
      modelName: 'claude-cli',
      available: false,
      localOnly: false,
      destination: 'MAY_LEAVE',
      requiresConsent: true,
      disclosure: 'Cloud-backed CLI',
    },
  ],
};

test('sha256Hex matches Node crypto SHA-256 for empty, ASCII, and CJK SQL attachments', () => {
  for (const sample of ['', 'SELECT 1', 'SELECT * FROM 測試表 WHERE amount > 0 -- 中文']) {
    const expected = createHash('sha256').update(sample, 'utf8').digest('hex');
    assert.equal(sha256Hex(sample), expected);
  }
});

test('ScriptAssistant keeps Ollama default, hides CLI picker when disabled, and requires explicit cloud consent for CLI', async t => {
  const dom = installDomEnv(t, 'en');
  const calls = [];
  t.mock.method(globalThis, 'fetch', (url, init) => {
    const { promise, resolve } = Promise.withResolvers();
    calls.push({ url, init, body: JSON.parse(init.body), resolve });
    return promise;
  });

  const task = newTask('fixture');
  Object.assign(task, { id: 17, revision: 4 });
  Object.assign(task.draft, { type: 'DORIS_SQL', script: 'SELECT id FROM orders', datasourceId: 9 });
  const source = { id: 9, type: 'DORIS_SQL', database: 'demo_db', name: 'fixture', physicalClusterId: 'syn' };
  const onApply = t.mock.fn();

  // 1. Machine gate OFF -> no provider select rendered
  let root;
  const render = (providersStatus) => {
    const el = h(I18nProvider, null, h(ScriptAssistant, { task, source, providersStatus, onApply }));
    act(() => {
      if (root) root.update(el);
      else root = create(el, { createNodeMock: dom.createNodeMock });
    });
    dom.flushFrames();
  };

  render({ ...cliEnabledProvidersStatus, localCliEnabled: false });
  act(() => root.root.findByType('button').props.onClick());
  dom.flushFrames();
  assert.equal(root.root.findAllByProps({ 'data-testid': 'assistant-provider-select' }).length, 0);

  // 2. Machine gate ON -> defaults to Ollama, shows only available CLIs (agy, codex-cli; not unavailable claude-cli)
  render(cliEnabledProvidersStatus);
  const select = root.root.findByProps({ 'data-testid': 'assistant-provider-select' });
  assert.equal(select.props.value, 'ollama');
  const optionValues = select.findAllByType('option').map(o => o.props.value);
  assert.deepEqual(optionValues, ['ollama', 'agy', 'codex-cli']);

  // 3. Switch to agy -> shows cloud/billing badge
  act(() => select.props.onChange({ target: { value: 'agy' } }));
  assert.equal(root.root.findAllByProps({ 'data-testid': 'assistant-cli-badge' }).length, 1);
  assert.match(text(root.root), /Cloud model|May leave server/i);

  // Attach SQL, type prompt, enter review
  const attachBox = root.root.findAllByType('input').find(i => i.props.type === 'checkbox');
  act(() => attachBox.props.onChange({ target: { checked: true } }));
  act(() => root.root.findByType('textarea').props.onChange({ target: { value: 'group by user' } }));
  act(() => root.root.findByProps({ 'data-testid': 'assistant-prepare' }).props.onClick());

  // In review: cloud disclosure visible, Confirm button DISABLED until consent checkbox is checked!
  assert.equal(root.root.findAllByProps({ 'data-testid': 'assistant-cli-disclosure' }).length, 1);
  assert.equal(root.root.findByProps({ 'data-testid': 'assistant-send' }).props.disabled, true);
  assert.equal(calls.length, 0);

  // Check consent checkbox -> Confirm becomes enabled
  const consentCheckbox = root.root.findByProps({ 'data-testid': 'assistant-cli-consent' });
  act(() => consentCheckbox.props.onChange({ target: { checked: true } }));
  assert.equal(root.root.findByProps({ 'data-testid': 'assistant-send' }).props.disabled, false);

  // Changing providersStatus environmentId during review MUST invalidate consent & close review!
  render({ ...cliEnabledProvidersStatus, environmentId: 58 });
  assert.equal(root.root.findAllByProps({ 'data-testid': 'assistant-review' }).length, 0);
  assert.equal(calls.length, 0);

  // Re-open review under env 58, confirm consent, and send
  act(() => root.root.findByProps({ 'data-testid': 'assistant-prepare' }).props.onClick());
  assert.equal(root.root.findByProps({ 'data-testid': 'assistant-send' }).props.disabled, true);
  act(() => root.root.findByProps({ 'data-testid': 'assistant-cli-consent' }).props.onChange({ target: { checked: true } }));
  act(() => { void root.root.findByProps({ 'data-testid': 'assistant-send' }).props.onClick(); });

  assert.equal(calls.length, 1);
  assert.equal(calls[0].body.provider, 'agy');
  assert.deepEqual(calls[0].body.consent, {
    confirmed: true,
    providerId: 'agy',
    modelName: 'gemini-4-neon-medium',
    destination: 'MAY_LEAVE',
    environmentId: 58,
    taskId: 17,
    datasourceId: 9,
    engine: 'DORIS_SQL',
    attachmentHash: sha256Hex('SELECT id FROM orders'),
  });

  // Simulate 412 stale consent -> shows localized stale-consent error and does NOT fallback to Ollama
  await act(async () => calls[0].resolve(Response.json({ success: false, code: 'SCRIPT_AI_CONSENT_STALE', message: 'stale' }, { status: 412 })));
  assert.match(text(root.root.findByProps({ role: 'alert' })), /re-confirm|changed/i);
  assert.equal(root.root.findByProps({ 'data-testid': 'assistant-provider-select' }).props.value, 'agy');
  assert.equal(calls.length, 1);

  // Retry & simulate 504 timeout -> shows no-fallback error and keeps selected provider = agy
  act(() => root.root.findByProps({ 'data-testid': 'assistant-prepare' }).props.onClick());
  act(() => root.root.findByProps({ 'data-testid': 'assistant-cli-consent' }).props.onChange({ target: { checked: true } }));
  act(() => { void root.root.findByProps({ 'data-testid': 'assistant-send' }).props.onClick(); });
  await act(async () => calls[1].resolve(Response.json({ success: false, code: 'SCRIPT_AI_TIMEOUT', message: 'timeout' }, { status: 504 })));
  assert.match(text(root.root.findByProps({ role: 'alert' })), /did not auto-switch to Ollama/i);
  assert.equal(root.root.findByProps({ 'data-testid': 'assistant-provider-select' }).props.value, 'agy');
  assert.equal(onApply.mock.callCount(), 0);
  act(() => root.unmount());
});

for (const locale of ['zh-TW', 'zh-CN', 'en', 'ja']) {
  test(`Feature Studio ModelConsent classifies CLI providers as MAY_LEAVE and renders cloud/billing disclosure (${locale})`, t => {
    const dom = installDomEnv(t, locale);
    for (const cliId of ['agy', 'codex-cli', 'claude-cli']) {
      assert.equal(isCliProvider(cliId), true);
      const status = {
        environmentId: 1,
        environmentCode: 'prod',
        optVersion: 3,
        enabled: true,
        reachable: true,
        modelAvailable: true,
        localOnly: false,
        modelDestination: 'MAY_LEAVE',
        providerId: cliId,
        availableProviders: ['ollama', 'agy', 'codex-cli', 'claude-cli'],
        localCliEnabled: true,
        modelName: cliId === 'agy' ? 'gemini-4-neon-medium' : cliId,
        endpointSummary: `local-cli://${cliId} (cloud-backed)`,
        skillId: 's',
        skillVersion: 'v1',
        skillChecksum: 'abc',
        maxTurnsPerSession: 0,
        message: 'ok',
      };
      assert.equal(modelDestination(status), 'MAY_LEAVE');

      let allowed = false;
      const root = create(
        h(I18nProvider, null, h(ModelConsent, {
          status,
          source: 'kafka_orders',
          onCancel: () => {},
          onAllow: () => { allowed = true; },
        })),
        { createNodeMock: dom.createNodeMock },
      );
      const box = root.root.findByProps({ 'data-testid': 'ai-cli-cloud-disclosure' });
      assert.equal(text(box), disclosure[locale].cliCloud);
      assert.match(text(root.root), new RegExp(disclosure[locale].MAY_LEAVE));
      act(() => root.root.findByProps({ 'data-testid': 'ai-model-allow' }).props.onClick());
      assert.equal(allowed, true);
      act(() => root.unmount());
    }
  });
}

test('Admin AiModelConfigModal hides CLI cards when gate disabled, shows detected CLIs with MAY_LEAVE disclosure and zero executable path inputs when enabled', async t => {
  const dom = installDomEnv(t, 'en');
  let mockCfg = {
    environmentId: 1,
    environmentCode: 'default',
    configSource: 'SERVER_DEFAULT',
    optVersion: 2,
    provider: 'ollama',
    availableProviders: ['ollama', 'openai-compatible', 'disabled'],
    localCliEnabled: false,
    cliProviders: [],
    ollama: { baseUrl: 'http://127.0.0.1:11434', model: 'qwen3.5:9b', timeoutSeconds: 180, numCtx: 8192, temperature: 0, think: false, allowedHosts: ['127.0.0.1'] },
    openai: { baseUrl: '', model: '', hasApiKey: false, apiKeyMasked: '', timeoutSeconds: 60, temperature: 0, maxTokens: 2048, structuredOutputMode: 'json_schema', allowInsecureHttp: false, allowedHosts: [] },
  };
  const savedBodies = [];
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    if (String(url).includes('/api/v1/ai/config') && (!init?.method || init.method === 'GET')) {
      return Response.json({ success: true, data: mockCfg });
    }
    if (String(url).includes('/api/v1/ai/models')) {
      return Response.json({ success: true, data: [] });
    }
    if (String(url).includes('/api/v1/ai/config') && init?.method === 'PUT') {
      const body = JSON.parse(init.body);
      savedBodies.push(body);
      return Response.json({ success: true, data: { ...mockCfg, provider: body.provider, optVersion: 3 } });
    }
    return Response.json({ success: true, data: {} });
  });

  // 1. Gate OFF -> no CLI provider cards
  let root;
  await act(async () => {
    root = create(
      h(I18nProvider, null, h(AiModelConfigModal, {
        open: true,
        onClose: () => {},
        onSaved: () => {},
        onNotify: () => {},
      })),
      { createNodeMock: dom.createNodeMock },
    );
  });
  assert.equal(root.root.findAllByProps({ 'data-testid': 'ai-provider-card-agy' }).length, 0);
  act(() => root.unmount());

  // 2. Gate ON -> agy detected, claude not installed (disabled card), disclosure shown, zero executable path inputs
  mockCfg = {
    ...mockCfg,
    availableProviders: ['ollama', 'openai-compatible', 'disabled', 'agy', 'codex-cli', 'claude-cli'],
    localCliEnabled: true,
    cliProviders: [
      { providerId: 'agy', displayName: 'agy', modelName: 'gemini-4-neon-medium', enabled: true, available: true, localOnly: false, destination: 'MAY_LEAVE', endpointSummary: 'local-cli://agy (cloud-backed)', disclosure: 'Cloud' },
      { providerId: 'claude-cli', displayName: 'Claude CLI', modelName: 'claude-cli', enabled: true, available: false, localOnly: false, destination: 'MAY_LEAVE', endpointSummary: 'local-cli://claude-cli (not installed)', disclosure: 'Cloud' },
    ],
  };
  await act(async () => {
    root = create(
      h(I18nProvider, null, h(AiModelConfigModal, {
        open: true,
        onClose: () => {},
        onSaved: () => {},
        onNotify: () => {},
      })),
      { createNodeMock: dom.createNodeMock },
    );
  });
  const agyCard = root.root.findByProps({ 'data-testid': 'ai-provider-card-agy' });
  const claudeCard = root.root.findByProps({ 'data-testid': 'ai-provider-card-claude-cli' });
  assert.equal(agyCard.props.disabled, false);
  assert.equal(claudeCard.props.disabled, true);

  act(() => agyCard.props.onClick());
  assert.equal(root.root.findByProps({ 'data-testid': 'ai-config-destination' }).props['data-route'], 'MAY_LEAVE');
  const cliDisclosure = root.root.findByProps({ 'data-testid': 'ai-cli-config-disclosure' });
  assert.match(text(cliDisclosure), /Cloud & Billing Disclosure/i);
  assert.match(text(cliDisclosure), /cannot be edited by users/i);
  // No text/url inputs for executable paths when a CLI provider is active!
  const textInputs = root.root.findAllByType('input').filter(i => i.props.type === 'text');
  assert.equal(textInputs.length, 0);

  await act(async () => {
    await root.root.findByProps({ 'data-testid': 'ai-config-save-btn' }).props.onClick();
  });
  assert.equal(savedBodies.length, 1);
  assert.equal(savedBodies[0].provider, 'agy');
  act(() => root.unmount());
});

test('ScriptAssistant fast CLI model picker binds model into request and consent and invalidates review on change', async t => {
  const dom = installDomEnv(t, 'en');
  const calls = [];
  t.mock.method(globalThis, 'fetch', (url, init) => {
    const { promise, resolve } = Promise.withResolvers();
    calls.push({ url, init, body: JSON.parse(init.body), resolve });
    return promise;
  });

  const providersStatus = {
    environmentId: 57,
    environmentCode: 'staging',
    defaultProvider: 'ollama',
    localCliEnabled: true,
    providers: [
      {
        providerId: 'ollama',
        displayName: 'Ollama',
        modelName: 'qwen3.5:9b',
        models: ['qwen3.5:9b'],
        available: true,
        localOnly: true,
        destination: 'LOOPBACK',
        requiresConsent: false,
        disclosure: 'Local Ollama',
      },
      {
        providerId: 'agy',
        displayName: 'agy',
        modelName: 'gemini-4-neon-medium',
        models: ['gemini-4-neon-low', 'gemini-helium-low', 'gemini-4-hydrogen-low', 'claude-sonnet-5-5-low', 'gemini-4-neon-medium'],
        available: true,
        localOnly: false,
        destination: 'MAY_LEAVE',
        requiresConsent: true,
        disclosure: 'Cloud-backed CLI',
      },
      {
        providerId: 'claude-cli',
        displayName: 'Claude CLI',
        modelName: 'claude-cli',
        models: ['haiku', 'sonnet', 'claude-cli'],
        available: true,
        localOnly: false,
        destination: 'MAY_LEAVE',
        requiresConsent: true,
        disclosure: 'Cloud-backed CLI',
      },
    ],
  };

  const task = newTask('fixture');
  Object.assign(task, { id: 17, revision: 4 });
  Object.assign(task.draft, { type: 'DORIS_SQL', script: 'SELECT id FROM orders', datasourceId: 9 });
  const source = { id: 9, type: 'DORIS_SQL', database: 'demo_db', name: 'fixture', physicalClusterId: 'syn' };

  let root;
  act(() => {
    root = create(
      h(I18nProvider, null, h(ScriptAssistant, { task, source, providersStatus, onApply: () => {} })),
      { createNodeMock: dom.createNodeMock },
    );
  });
  dom.flushFrames();

  act(() => root.root.findByType('button').props.onClick());
  dom.flushFrames();

  // Ollama selected -> no CLI model select
  assert.equal(root.root.findAllByProps({ 'data-testid': 'script-ai-cli-model-select' }).length, 0);

  // Switch to agy -> model select appears with fast models
  act(() => root.root.findByProps({ 'data-testid': 'assistant-provider-select' }).props.onChange({ target: { value: 'agy' } }));
  const modelSelect = root.root.findByProps({ 'data-testid': 'script-ai-cli-model-select' });
  assert.equal(modelSelect.props.value, 'gemini-4-neon-medium');
  assert.deepEqual(
    modelSelect.findAllByType('option').map(o => o.props.value),
    ['gemini-4-neon-low', 'gemini-helium-low', 'gemini-4-hydrogen-low', 'claude-sonnet-5-5-low', 'gemini-4-neon-medium'],
  );

  // Pick fast model gemini-4-neon-low, enter review, confirm consent, send
  act(() => modelSelect.props.onChange({ target: { value: 'gemini-4-neon-low' } }));
  act(() => root.root.findByType('textarea').props.onChange({ target: { value: 'sum amount' } }));
  act(() => root.root.findByProps({ 'data-testid': 'assistant-prepare' }).props.onClick());
  assert.match(text(root.root.findByProps({ 'data-testid': 'assistant-review-route' })), /gemini-4-neon-low/);
  act(() => root.root.findByProps({ 'data-testid': 'assistant-cli-consent' }).props.onChange({ target: { checked: true } }));
  act(() => { void root.root.findByProps({ 'data-testid': 'assistant-send' }).props.onClick(); });

  assert.equal(calls.length, 1);
  assert.equal(calls[0].body.provider, 'agy');
  assert.equal(calls[0].body.model, 'gemini-4-neon-low');
  assert.equal(calls[0].body.consent.modelName, 'gemini-4-neon-low');
  act(() => root.unmount());
});

test('AiModelConfigModal lets admins pick fast CLI models from allowlisted dropdown and sends localCli patch with zero text inputs', async t => {
  const dom = installDomEnv(t, 'en');
  const mockCfg = {
    environmentId: 1,
    environmentCode: 'default',
    configSource: 'SERVER_DEFAULT',
    optVersion: 4,
    provider: 'agy',
    availableProviders: ['ollama', 'openai-compatible', 'disabled', 'agy', 'codex-cli', 'claude-cli'],
    localCliEnabled: true,
    localCli: { agyModel: 'gemini-4-neon-medium', codexModel: 'codex-cli', claudeModel: 'claude-cli' },
    cliProviders: [
      {
        providerId: 'agy',
        displayName: 'agy',
        modelName: 'gemini-4-neon-medium',
        models: ['gemini-4-neon-low', 'gemini-helium-low', 'gemini-4-neon-medium'],
        enabled: true,
        available: true,
        localOnly: false,
        destination: 'MAY_LEAVE',
        endpointSummary: 'local-cli://agy (cloud-backed)',
        disclosure: 'Cloud',
      },
      {
        providerId: 'claude-cli',
        displayName: 'Claude CLI',
        modelName: 'claude-cli',
        models: ['haiku', 'sonnet', 'claude-cli'],
        enabled: true,
        available: true,
        localOnly: false,
        destination: 'MAY_LEAVE',
        endpointSummary: 'local-cli://claude-cli (cloud-backed)',
        disclosure: 'Cloud',
      },
    ],
    ollama: { baseUrl: 'http://127.0.0.1:11434', model: 'qwen3.5:9b', timeoutSeconds: 180, numCtx: 8192, temperature: 0, think: false, allowedHosts: ['127.0.0.1'] },
    openai: { baseUrl: '', model: '', hasApiKey: false, apiKeyMasked: '', timeoutSeconds: 60, temperature: 0, maxTokens: 2048, structuredOutputMode: 'json_schema', allowInsecureHttp: false, allowedHosts: [] },
  };
  const savedBodies = [];
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    if (String(url).includes('/api/v1/ai/config') && (!init?.method || init.method === 'GET')) {
      return Response.json({ success: true, data: mockCfg });
    }
    if (String(url).includes('/api/v1/ai/models')) {
      return Response.json({ success: true, data: [] });
    }
    if (String(url).includes('/api/v1/ai/config') && init?.method === 'PUT') {
      const body = JSON.parse(init.body);
      savedBodies.push(body);
      return Response.json({ success: true, data: { ...mockCfg, provider: body.provider, localCli: body.localCli, optVersion: 5 } });
    }
    return Response.json({ success: true, data: {} });
  });

  let root;
  await act(async () => {
    root = create(
      h(I18nProvider, null, h(AiModelConfigModal, {
        open: true,
        onClose: () => {},
        onSaved: () => {},
        onNotify: () => {},
      })),
      { createNodeMock: dom.createNodeMock },
    );
  });

  const cliSelect = root.root.findByProps({ 'data-testid': 'ai-cli-model-select' });
  assert.equal(cliSelect.props.value, 'gemini-4-neon-medium');
  act(() => cliSelect.props.onChange({ target: { value: 'gemini-4-neon-low' } }));
  assert.equal(root.root.findAllByType('input').filter(i => i.props.type === 'text').length, 0);

  await act(async () => {
    await root.root.findByProps({ 'data-testid': 'ai-config-save-btn' }).props.onClick();
  });
  assert.equal(savedBodies.length, 1);
  assert.equal(savedBodies[0].provider, 'agy');
  assert.deepEqual(savedBodies[0].localCli, { agyModel: 'gemini-4-neon-low' });
  act(() => root.unmount());
});
