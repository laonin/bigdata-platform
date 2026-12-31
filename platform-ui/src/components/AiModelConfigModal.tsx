import React, { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import {
  AlertTriangle,
  CheckCircle2,
  Cpu,
  Globe,
  KeyRound,
  PowerOff,
  RefreshCw,
  RotateCcw,
  Save,
  ShieldCheck,
  Terminal,
  X,
} from 'lucide-react';
import { bdpApi, isAbortError } from '../api/client';
import type {
  AiDiscoveredModel,
  AiModelConfigResponse,
  AiModelConfigUpdateRequest,
  AiStatusResponse,
} from '../types/api';
import { useI18n } from '../i18n/I18nContext';
import {disclosure,isCliProvider,modelDestination} from './AiModelConsent';
import { useModalBehavior } from '../hooks/useModalBehavior';

interface AiModelConfigModalProps {
  activeStatus?: AiStatusResponse | null;
  open: boolean;
  onClose: () => void;
  onSaved: () => Promise<void> | void;
  onNotify: (type: 'success' | 'error' | 'info', title: string, detail?: string) => void;
}

const MAX_MODEL_ID_LEN = 64;

function normalizeOriginKey(rawUrl: string): string {
  const trimmed = (rawUrl || '').trim();
  if (!trimmed) return '';
  try {
    const u = new URL(trimmed);
    const scheme = u.protocol.replace(':', '').toLowerCase();
    const host = u.hostname.toLowerCase();
    const port = u.port ? Number(u.port) : scheme === 'https' ? 443 : 80;
    return `${scheme}://${host}:${port}`;
  } catch {
    return trimmed.toLowerCase();
  }
}

function formatBytes(sizeBytes?: number | null): string | null {
  if (sizeBytes == null || !Number.isFinite(sizeBytes) || sizeBytes <= 0) return null;
  const gb = sizeBytes / (1024 * 1024 * 1024);
  if (gb >= 1) return `${gb.toFixed(1)} GB`;
  const mb = sizeBytes / (1024 * 1024);
  return `${Math.round(mb)} MB`;
}

function buildCatalogEndpointSignature(
  prov: 'ollama' | 'openai-compatible',
  rawUrl: string,
  keyMode: 'keep' | 'replace' | 'clear' = 'keep',
  keyInput = '',
): string {
  const cleanUrl = (rawUrl || '').trim().replace(/\/+$/, '');
  if (!cleanUrl) return '';
  if (prov === 'ollama') return `ollama|${cleanUrl}`;
  const keySig = keyMode === 'keep' ? 'keep' : keyMode === 'clear' ? 'clear' : `replace:${keyInput.trim()}`;
  return `openai|${cleanUrl}|${keySig}`;
}

export const AiModelConfigModal: React.FC<AiModelConfigModalProps> = ({
  open,
  activeStatus,
  onClose,
  onSaved,
  onNotify,
}) => {
  const { t,locale } = useI18n();
  const notice=disclosure[locale];
  const modalRef = useModalBehavior(open, onClose);

  // Separate session epoch (rotates on open/close) from per-operation sequence so close -> reopen
  // cleanly resets all busy flags and prevents any stale save/test/reset completion from mutating or closing the new modal.
  const modalSessionRef = useRef(0);
  const opSeqRef = useRef(0);
  const opAbortRef = useRef<AbortController | null>(null);

  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [resetting, setResetting] = useState(false);
  const [loadedConfig, setLoadedConfig] = useState<AiModelConfigResponse | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [probeStatus, setProbeStatus] = useState<AiStatusResponse | null>(null);
  const [discoveredModels, setDiscoveredModels] = useState<AiDiscoveredModel[]>([]);
  const baselineModelsRef = useRef<AiDiscoveredModel[]>([]);
  const [catalogSignatureByProvider, setCatalogSignatureByProvider] = useState<{
    ollama: string;
    'openai-compatible': string;
  }>({ ollama: '', 'openai-compatible': '' });

  // Form state
  type ProviderChoice = 'ollama' | 'openai-compatible' | 'disabled' | 'agy' | 'codex-cli' | 'claude-cli';
  const [provider, setProvider] = useState<ProviderChoice>('ollama');
  const [verifyConnectivity, setVerifyConnectivity] = useState(true);

  // Ollama fields
  const [ollamaBaseUrl, setOllamaBaseUrl] = useState('http://127.0.0.1:11434');
  const [ollamaModel, setOllamaModel] = useState('qwen3.5:9b');
  const [ollamaNumCtx, setOllamaNumCtx] = useState(8192);
  const [ollamaTimeoutSec, setOllamaTimeoutSec] = useState(60);
  const [ollamaTemp, setOllamaTemp] = useState(0);
  const [ollamaThink, setOllamaThink] = useState(false);

  // OpenAI-compatible fields
  const [openaiBaseUrl, setOpenaiBaseUrl] = useState('');
  const [openaiModel, setOpenaiModel] = useState('');
  const [openaiKeyMode, setOpenaiKeyMode] = useState<'keep' | 'replace' | 'clear'>('replace');
  const [openaiApiKeyInput, setOpenaiApiKeyInput] = useState('');
  const [openaiTimeoutSec, setOpenaiTimeoutSec] = useState(60);
  const [openaiTemp, setOpenaiTemp] = useState(0);
  const [openaiMaxTokens, setOpenaiMaxTokens] = useState(2048);
  const [openaiStructuredMode, setOpenaiStructuredMode] = useState<'json_schema' | 'json_object'>('json_schema');

  // Local CLI model fields (allowlisted dropdown selection only; never executable paths)
  const [cliAgyModel, setCliAgyModel] = useState('');
  const [cliCodexModel, setCliCodexModel] = useState('');
  const [cliClaudeModel, setCliClaudeModel] = useState('');

  const hydrateFromResponse = (cfg: AiModelConfigResponse, models: AiDiscoveredModel[]) => {
    setLoadedConfig(cfg);
    const p: ProviderChoice =
      cfg.provider === 'openai-compatible' ||
      cfg.provider === 'disabled' ||
      cfg.provider === 'agy' ||
      cfg.provider === 'codex-cli' ||
      cfg.provider === 'claude-cli'
        ? cfg.provider
        : 'ollama';
    setProvider(p);
    const olUrl = cfg.ollama.baseUrl || 'http://127.0.0.1:11434';
    const oaUrl = cfg.openai.baseUrl || '';
    const oaKeyMode: 'keep' | 'replace' = cfg.openai.hasApiKey ? 'keep' : 'replace';
    setOllamaBaseUrl(olUrl);
    setOllamaModel(cfg.ollama.model || 'qwen3.5:9b');
    setOllamaNumCtx(cfg.ollama.numCtx || 8192);
    setOllamaTimeoutSec(cfg.ollama.timeoutSeconds || 180);
    setOllamaTemp(cfg.ollama.temperature ?? 0);
    setOllamaThink(Boolean(cfg.ollama.think));

    setOpenaiBaseUrl(oaUrl);
    setOpenaiModel(cfg.openai.model || '');
    setOpenaiKeyMode(oaKeyMode);
    setOpenaiApiKeyInput('');
    setOpenaiTimeoutSec(cfg.openai.timeoutSeconds || 60);
    setOpenaiTemp(cfg.openai.temperature ?? 0);
    setOpenaiMaxTokens(cfg.openai.maxTokens || 2048);
    setOpenaiStructuredMode(cfg.openai.structuredOutputMode === 'json_object' ? 'json_object' : 'json_schema');
    const agyInfo = (cfg.cliProviders || []).find((c) => c.providerId === 'agy');
    const codexInfo = (cfg.cliProviders || []).find((c) => c.providerId === 'codex-cli');
    const claudeInfo = (cfg.cliProviders || []).find((c) => c.providerId === 'claude-cli');
    setCliAgyModel(cfg.localCli?.agyModel || agyInfo?.modelName || agyInfo?.models?.[0] || '');
    setCliCodexModel(cfg.localCli?.codexModel || codexInfo?.modelName || codexInfo?.models?.[0] || '');
    setCliClaudeModel(cfg.localCli?.claudeModel || claudeInfo?.modelName || claudeInfo?.models?.[0] || '');
    baselineModelsRef.current = models;
    setDiscoveredModels(models);
    setCatalogSignatureByProvider({
      ollama: buildCatalogEndpointSignature('ollama', olUrl),
      'openai-compatible': buildCatalogEndpointSignature('openai-compatible', oaUrl, oaKeyMode, ''),
    });
  };

  useEffect(() => {
    if (!open) {
      modalSessionRef.current++;
      opSeqRef.current++;
      opAbortRef.current?.abort();
      opAbortRef.current = null;
      setLoading(false);
      setSaving(false);
      setTesting(false);
      setResetting(false);
      return;
    }

    const sessionEpoch = ++modalSessionRef.current;
    const seq = ++opSeqRef.current;
    opAbortRef.current?.abort();
    const controller = new AbortController();
    opAbortRef.current = controller;

    setLoading(true);
    setSaving(false);
    setTesting(false);
    setResetting(false);
    setLoadedConfig(null);
    setDiscoveredModels([]);
    setErrorMsg(null);
    setProbeStatus(null);

    (async () => {
      try {
        const cfg = await bdpApi.getAiConfig(controller.signal);
        let models: AiDiscoveredModel[] = [];
        try {
          models = await bdpApi.listAiModels('all', controller.signal);
        } catch (err) {
          if (isAbortError(err)) return;
        }
        if (modalSessionRef.current !== sessionEpoch || opSeqRef.current !== seq) return;
        hydrateFromResponse(cfg, models);
      } catch (err) {
        if (isAbortError(err) || modalSessionRef.current !== sessionEpoch || opSeqRef.current !== seq) return;
        setLoadedConfig(null);
        setErrorMsg(err instanceof Error ? err.message : String(err));
      } finally {
        if (modalSessionRef.current === sessionEpoch && opSeqRef.current === seq) {
          setLoading(false);
        }
      }
    })();

    return () => {
      modalSessionRef.current++;
      opSeqRef.current++;
      controller.abort();
      opAbortRef.current?.abort();
      opAbortRef.current = null;
    };
  }, [open]);

  useEffect(()=>setProbeStatus(null),[provider,ollamaBaseUrl,openaiBaseUrl,ollamaModel,openaiModel,openaiKeyMode,openaiApiKeyInput,cliAgyModel,cliCodexModel,cliClaudeModel]);
  if (!open) return null;

  const savedOrigin = normalizeOriginKey(loadedConfig?.openai.baseUrl || '');
  const nextOrigin = normalizeOriginKey(openaiBaseUrl);
  const hostChangedWithStoredKey =
    provider === 'openai-compatible' &&
    Boolean(loadedConfig?.openai.hasApiKey) &&
    Boolean(nextOrigin) &&
    savedOrigin !== nextOrigin &&
    openaiKeyMode === 'keep';

  const reconcileInactiveProfilesFromConfig = (
    nextProvider: ProviderChoice,
    cfg: AiModelConfigResponse | null,
  ) => {
    if (!cfg) return;
    if (nextProvider !== 'ollama') {
      const olUrl = cfg.ollama.baseUrl || 'http://127.0.0.1:11434';
      setOllamaBaseUrl(olUrl);
      setOllamaModel(cfg.ollama.model || 'qwen3.5:9b');
      setOllamaNumCtx(cfg.ollama.numCtx || 8192);
      setOllamaTimeoutSec(cfg.ollama.timeoutSeconds || 180);
      setOllamaTemp(cfg.ollama.temperature ?? 0);
      setOllamaThink(Boolean(cfg.ollama.think));
      setDiscoveredModels((prev) => [
        ...prev.filter((m) => m.providerId !== 'ollama'),
        ...baselineModelsRef.current.filter((m) => m.providerId === 'ollama'),
      ]);
      setCatalogSignatureByProvider((prev) => ({
        ...prev,
        ollama: buildCatalogEndpointSignature('ollama', olUrl),
      }));
    }
    if (nextProvider !== 'openai-compatible') {
      const oaUrl = cfg.openai.baseUrl || '';
      const oaKeyMode: 'keep' | 'replace' = cfg.openai.hasApiKey ? 'keep' : 'replace';
      setOpenaiBaseUrl(oaUrl);
      setOpenaiModel(cfg.openai.model || '');
      setOpenaiKeyMode(oaKeyMode);
      setOpenaiApiKeyInput('');
      setOpenaiTimeoutSec(cfg.openai.timeoutSeconds || 60);
      setOpenaiTemp(cfg.openai.temperature ?? 0);
      setOpenaiMaxTokens(cfg.openai.maxTokens || 2048);
      setOpenaiStructuredMode(cfg.openai.structuredOutputMode === 'json_object' ? 'json_object' : 'json_schema');
      setDiscoveredModels((prev) => [
        ...prev.filter((m) => m.providerId !== 'openai-compatible'),
        ...baselineModelsRef.current.filter((m) => m.providerId === 'openai-compatible'),
      ]);
      setCatalogSignatureByProvider((prev) => ({
        ...prev,
        'openai-compatible': buildCatalogEndpointSignature('openai-compatible', oaUrl, oaKeyMode, ''),
      }));
    }
  };

  const buildPayload = (cfg: AiModelConfigResponse, withVerify: boolean): AiModelConfigUpdateRequest => {
    let resolvedKey: string | null | undefined;
    if (openaiKeyMode === 'keep') {
      resolvedKey = '******';
    } else if (openaiKeyMode === 'clear') {
      resolvedKey = '';
    } else {
      resolvedKey = openaiApiKeyInput.trim();
    }

    return {
      environmentId: cfg.environmentId ?? undefined,
      environmentCode: cfg.environmentCode || undefined,
      optVersion: cfg.optVersion,
      provider,
      verifyConnectivity: withVerify && provider !== 'disabled',
      ollama:
        provider === 'ollama'
          ? {
              baseUrl: ollamaBaseUrl.trim(),
              model: ollamaModel.trim(),
              numCtx: Number(ollamaNumCtx) || 8192,
              timeoutSeconds: Number(ollamaTimeoutSec) || 60,
              temperature: Number.isFinite(Number(ollamaTemp)) ? Number(ollamaTemp) : 0,
              think: ollamaThink,
            }
          : undefined,
      openai:
        provider === 'openai-compatible'
          ? {
              baseUrl: openaiBaseUrl.trim(),
              model: openaiModel.trim(),
              apiKey: resolvedKey,
              timeoutSeconds: Number(openaiTimeoutSec) || 60,
              temperature: Number.isFinite(Number(openaiTemp)) ? Number(openaiTemp) : 0,
              maxTokens: Number(openaiMaxTokens) || 2048,
              structuredOutputMode: openaiStructuredMode,
            }
          : undefined,
      localCli:
        provider === 'agy' && cliAgyModel.trim()
          ? { agyModel: cliAgyModel.trim() }
          : provider === 'codex-cli' && cliCodexModel.trim()
            ? { codexModel: cliCodexModel.trim() }
            : provider === 'claude-cli' && cliClaudeModel.trim()
              ? { claudeModel: cliClaudeModel.trim() }
              : undefined,
    };
  };

  const startOperation = () => {
    opAbortRef.current?.abort();
    const ctrl = new AbortController();
    opAbortRef.current = ctrl;
    return {
      sessionEpoch: modalSessionRef.current,
      seq: ++opSeqRef.current,
      signal: ctrl.signal,
    };
  };

  const currentFormCatalogSignature =
    provider === 'ollama'
      ? buildCatalogEndpointSignature('ollama', ollamaBaseUrl)
      : provider === 'openai-compatible'
        ? buildCatalogEndpointSignature('openai-compatible', openaiBaseUrl, openaiKeyMode, openaiApiKeyInput)
        : '';

  const selectedCliInfo = (loadedConfig?.cliProviders || []).find((c) => c.providerId === provider) ?? null;
  const activeCliModel =
    provider === 'agy'
      ? cliAgyModel
      : provider === 'codex-cli'
        ? cliCodexModel
        : provider === 'claude-cli'
          ? cliClaudeModel
          : '';
  const setActiveCliModel = (val: string) => {
    if (provider === 'agy') setCliAgyModel(val);
    else if (provider === 'codex-cli') setCliCodexModel(val);
    else if (provider === 'claude-cli') setCliClaudeModel(val);
  };
  const selectedCliModels = (() => {
    const base = (selectedCliInfo?.models || []).filter(Boolean);
    if (activeCliModel && !base.includes(activeCliModel)) {
      return [...base, activeCliModel];
    }
    return base;
  })();

  const activeUnchanged=loadedConfig && activeStatus && activeStatus.environmentId!=null &&
    loadedConfig.environmentId===activeStatus.environmentId && loadedConfig.optVersion===activeStatus.optVersion &&
    provider===loadedConfig.provider && provider===activeStatus.providerId &&
    (provider==='ollama' ? ollamaBaseUrl===loadedConfig.ollama.baseUrl && ollamaModel===activeStatus.modelName :
      provider==='openai-compatible' ? openaiBaseUrl===loadedConfig.openai.baseUrl && openaiModel===activeStatus.modelName :
      isCliProvider(provider) ? activeCliModel===activeStatus.modelName :
      true);
  const destination=provider==='disabled'?'DISABLED':isCliProvider(provider)?'MAY_LEAVE':modelDestination(probeStatus??(activeUnchanged?activeStatus:null));

  const probeCandidateAndRefreshCatalog = async (updateBanner: boolean) => {
    if (!loadedConfig || provider === 'disabled') return;
    const { sessionEpoch, seq, signal } = startOperation();
    const testedProvider = provider;
    const testedSignature = currentFormCatalogSignature;
    setTesting(true);
    setErrorMsg(null);
    try {
      const st = await bdpApi.testAiConfig(buildPayload(loadedConfig, false), signal);
      if (modalSessionRef.current !== sessionEpoch || opSeqRef.current !== seq) return;
      if (updateBanner) {
        setProbeStatus(st);
      }
      if (testedProvider === 'ollama' || testedProvider === 'openai-compatible') {
        const refreshedForProvider = (st.installedModels || []).filter((m) => m.providerId === testedProvider);
        setDiscoveredModels((prev) => [
          ...prev.filter((m) => m.providerId !== testedProvider),
          ...refreshedForProvider,
        ]);
        setCatalogSignatureByProvider((prev) => ({
          ...prev,
          [testedProvider]: st.reachable ? testedSignature : '',
        }));
      }
      if (!updateBanner && !st.reachable) {
        setErrorMsg(st.message);
      }
    } catch (err) {
      if (isAbortError(err) || modalSessionRef.current !== sessionEpoch || opSeqRef.current !== seq) return;
      if (updateBanner) {
        setProbeStatus(null);
      }
      setErrorMsg(err instanceof Error ? err.message : String(err));
    } finally {
      if (modalSessionRef.current === sessionEpoch && opSeqRef.current === seq) {
        setTesting(false);
      }
    }
  };

  const handleTest = async () => {
    await probeCandidateAndRefreshCatalog(true);
  };

  const handleSave = async () => {
    if (!loadedConfig) return;
    const { sessionEpoch, seq, signal } = startOperation();
    setSaving(true);
    setErrorMsg(null);
    try {
      const saved = await bdpApi.updateAiConfig(buildPayload(loadedConfig, verifyConnectivity), signal);
      if (modalSessionRef.current !== sessionEpoch || opSeqRef.current !== seq) return;
      setLoadedConfig(saved);
      const activeModel =
        saved.provider === 'ollama'
          ? saved.ollama.model
          : saved.provider === 'openai-compatible'
            ? saved.openai.model
            : isCliProvider(saved.provider)
              ? (saved.cliProviders || []).find((c) => c.providerId === saved.provider)?.modelName || saved.provider
              : 'disabled';
      onNotify('success', t('ai.cfgSavedToast', { provider: saved.provider, model: activeModel }));
      await onSaved();
      if (modalSessionRef.current !== sessionEpoch || opSeqRef.current !== seq) return;
      onClose();
    } catch (err) {
      if (isAbortError(err) || modalSessionRef.current !== sessionEpoch || opSeqRef.current !== seq) return;
      setErrorMsg(err instanceof Error ? err.message : String(err));
    } finally {
      if (modalSessionRef.current === sessionEpoch && opSeqRef.current === seq) {
        setSaving(false);
      }
    }
  };

  const handleReset = async () => {
    if (!loadedConfig) return;
    const { sessionEpoch, seq, signal } = startOperation();
    setResetting(true);
    setErrorMsg(null);
    setProbeStatus(null);
    try {
      const defaults = await bdpApi.resetAiConfig(
        loadedConfig.optVersion,
        loadedConfig.environmentId,
        loadedConfig.environmentCode,
        signal,
      );
      // Refresh parent FeatureStudioPage status immediately after confirmed DB reset,
      // independently of optional catalog discovery or subsequent modal dismissal!
      onNotify('info', t('ai.cfgResetToast'));
      const parentRefresh = Promise.resolve(onSaved()).catch(() => {});

      if (modalSessionRef.current === sessionEpoch && opSeqRef.current === seq) {
        hydrateFromResponse(defaults, []);
      }

      if (defaults.provider === 'ollama' || defaults.provider === 'openai-compatible') {
        try {
          const models = await bdpApi.listAiModels('all', signal);
          if (modalSessionRef.current === sessionEpoch && opSeqRef.current === seq) {
            baselineModelsRef.current = models;
            setDiscoveredModels(models);
          }
        } catch (err) {
          if (isAbortError(err)) {
            await parentRefresh;
            return;
          }
        }
      }
      await parentRefresh;
    } catch (err) {
      if (isAbortError(err) || modalSessionRef.current !== sessionEpoch || opSeqRef.current !== seq) return;
      setErrorMsg(err instanceof Error ? err.message : String(err));
    } finally {
      if (modalSessionRef.current === sessionEpoch && opSeqRef.current === seq) {
        setResetting(false);
      }
    }
  };

  const handleRescanModels = async () => {
    await probeCandidateAndRefreshCatalog(false);
  };

  const catalogMatchesEditedEndpoint =
    (provider === 'ollama' || provider === 'openai-compatible') &&
    Boolean(currentFormCatalogSignature) &&
    catalogSignatureByProvider[provider] === currentFormCatalogSignature;
  const providerModels = catalogMatchesEditedEndpoint
    ? discoveredModels.filter((m) => m.providerId === provider)
    : [];
  const activeModelInput = provider === 'ollama' ? ollamaModel : openaiModel;
  const busy = loading || saving || testing || resetting;
  const configReady = loadedConfig !== null;

  return createPortal(
    <div
      className="fixed inset-0 z-50 bg-slate-950/60 backdrop-blur-xs flex items-end sm:items-center justify-center p-0 sm:p-4"
      onClick={onClose}
    >
      <div
        ref={modalRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby="ai-model-config-title"
        data-testid="ai-model-config-modal"
        onClick={(e) => e.stopPropagation()}
        className="w-full sm:max-w-2xl max-h-[90vh] rounded-t-2xl sm:rounded-2xl bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 shadow-2xl flex flex-col overflow-hidden"
      >
        {/* Header */}
        <div className="px-4 sm:px-5 py-3.5 border-b border-slate-200 dark:border-slate-800 flex items-start justify-between gap-3">
          <div className="space-y-1 min-w-0">
            <div className="flex flex-wrap items-center gap-2">
              <Cpu className="w-4 h-4 text-sky-600 dark:text-cyan-400 shrink-0" />
              <h3 id="ai-model-config-title" className="text-sm sm:text-base font-bold text-slate-900 dark:text-white">
                {t('ai.cfgTitle')}
              </h3>
              {loadedConfig && (
                <span
                  data-testid="ai-config-source-badge"
                  className={`px-2 py-0.5 rounded-full text-[11px] font-mono font-semibold border ${
                    loadedConfig.configSource === 'RUNTIME_OVERRIDE'
                      ? 'bg-indigo-50 text-indigo-700 border-indigo-200 dark:bg-indigo-500/15 dark:text-indigo-300 dark:border-indigo-500/30'
                      : 'bg-slate-100 text-slate-700 border-slate-200 dark:bg-slate-800 dark:text-slate-300 dark:border-slate-700'
                  }`}
                >
                  {loadedConfig.configSource === 'RUNTIME_OVERRIDE'
                    ? t('ai.cfgSourceOverride', { ver: loadedConfig.optVersion })
                    : t('ai.cfgSourceDefault')}
                </span>
              )}
            </div>
            <p className="text-xs text-slate-500 dark:text-slate-400">{t('ai.cfgSubtitle')}</p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label={t('common.close')}
            className="w-8 h-8 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-800 flex items-center justify-center text-slate-500 shrink-0"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        {/* Body */}
        <div className="p-4 sm:p-5 overflow-y-auto space-y-4">
          <section className="text-sm leading-5 space-y-1" data-testid="ai-config-destination" data-route={destination} aria-live="polite">
            <strong>{notice[destination]} {loadedConfig?.environmentCode&&' · '+loadedConfig.environmentCode}</strong>
            {destination==='LOOPBACK'&&<p>{notice.route}</p>}
            <p>{notice.settings}</p>
            <p>{notice.rule}</p>
          </section>
          {errorMsg && (
            <div
              data-testid="ai-config-error-banner"
              className="rounded-xl p-3 bg-rose-50 border border-rose-200 text-rose-800 dark:bg-rose-500/10 dark:border-rose-500/30 dark:text-rose-200 text-xs flex items-start gap-2"
            >
              <AlertTriangle className="w-4 h-4 shrink-0 mt-0.5 text-rose-600 dark:text-rose-400" />
              <span className="break-words">{errorMsg}</span>
            </div>
          )}

          {probeStatus && (
            <div
              data-testid="ai-config-probe-banner"
              className={`rounded-xl p-3 border text-xs flex items-start gap-2 ${
                probeStatus.reachable && (probeStatus.modelAvailable || !probeStatus.enabled)
                  ? 'bg-emerald-50 border-emerald-200 text-emerald-800 dark:bg-emerald-500/10 dark:border-emerald-500/30 dark:text-emerald-200'
                  : 'bg-amber-50 border-amber-200 text-amber-800 dark:bg-amber-500/10 dark:border-amber-500/30 dark:text-amber-200'
              }`}
            >
              {probeStatus.reachable && (probeStatus.modelAvailable || !probeStatus.enabled) ? (
                <CheckCircle2 className="w-4 h-4 shrink-0 mt-0.5 text-emerald-600 dark:text-emerald-400" />
              ) : (
                <AlertTriangle className="w-4 h-4 shrink-0 mt-0.5 text-amber-600 dark:text-amber-400" />
              )}
              <div className="space-y-0.5 min-w-0">
                <div className="font-semibold font-mono">
                  {probeStatus.providerId} · {probeStatus.modelName || '-'} ({probeStatus.endpointSummary})
                </div>
                <div className="break-words">{probeStatus.message}</div>
              </div>
            </div>
          )}

          {/* Provider Selector */}
          <div className="space-y-1.5">
            <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200">
              {t('ai.cfgProviderLabel')}
            </label>
            <div className="grid grid-cols-1 sm:grid-cols-3 gap-2">
              {(
                [
                  {
                    id: 'ollama' as ProviderChoice,
                    title: t('ai.cfgProviderOllama'),
                    desc: t('ai.cfgProviderOllamaDesc'),
                    icon: Cpu,
                    disabledCard: false,
                  },
                  {
                    id: 'openai-compatible' as ProviderChoice,
                    title: t('ai.cfgProviderOpenai'),
                    desc: t('ai.cfgProviderOpenaiDesc'),
                    icon: Globe,
                    disabledCard: false,
                  },
                  {
                    id: 'disabled' as ProviderChoice,
                    title: t('ai.cfgProviderDisabled'),
                    desc: t('ai.cfgProviderDisabledDesc'),
                    icon: PowerOff,
                    disabledCard: false,
                  },
                  ...(loadedConfig?.localCliEnabled
                    ? (loadedConfig.cliProviders || []).map((cli) => ({
                        id: cli.providerId as ProviderChoice,
                        title: cli.displayName,
                        desc: `${cli.available ? t('ai.cfgCliDetected') : t('ai.cfgCliNotDetected')} · ${t('ai.cfgProviderCliDesc')}`,
                        icon: Terminal,
                        disabledCard: !cli.available && provider !== cli.providerId,
                      }))
                    : []),
                ]
              ).map((item) => {
                const Icon = item.icon;
                const active = provider === item.id;
                return (
                  <button
                    key={item.id}
                    type="button"
                    disabled={busy || !configReady || item.disabledCard}
                    data-testid={`ai-provider-card-${item.id}`}
                    onClick={() => {
                      reconcileInactiveProfilesFromConfig(item.id, loadedConfig);
                      setProvider(item.id);
                      setProbeStatus(null);
                      setErrorMsg(null);
                    }}
                    className={`text-left rounded-xl p-3 border transition space-y-1 disabled:opacity-50 ${
                      active
                        ? 'bg-sky-50/90 border-sky-400 ring-1 ring-sky-400/50 dark:bg-sky-500/15 dark:border-cyan-400/70'
                        : 'bg-slate-50/70 hover:bg-slate-100 border-slate-200 dark:bg-slate-800/50 dark:hover:bg-slate-800 dark:border-slate-700'
                    }`}
                  >
                    <div className="flex items-center gap-1.5 text-xs font-bold text-slate-900 dark:text-white">
                      <Icon className="w-3.5 h-3.5 text-sky-600 dark:text-cyan-400 shrink-0" />
                      <span>{item.title}</span>
                    </div>
                    <p className="text-[11px] text-slate-500 dark:text-slate-400 leading-snug">{item.desc}</p>
                  </button>
                );
              })}
            </div>
          </div>

          {isCliProvider(provider) && (
            <div
              data-testid="ai-cli-config-disclosure"
              className="rounded-xl p-3.5 border border-amber-300 bg-amber-50/90 text-amber-950 dark:border-amber-500/40 dark:bg-amber-500/10 dark:text-amber-100 space-y-2 text-xs"
            >
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="font-bold inline-flex items-center gap-1.5">
                  <Terminal className="w-3.5 h-3.5 shrink-0" />
                  <span>{selectedCliInfo?.displayName || provider} · {activeCliModel || selectedCliInfo?.modelName || provider}</span>
                </span>
                <span className={`px-2 py-0.5 rounded-full text-[11px] font-mono font-semibold border ${
                  selectedCliInfo?.available
                    ? 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/35'
                    : 'bg-rose-50 text-rose-700 border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/35'
                }`}>
                  {selectedCliInfo?.available ? t('ai.cfgCliDetected') : t('ai.cfgCliNotDetected')}
                </span>
              </div>
              {selectedCliModels.length > 0 && (
                <div className="space-y-1 pt-0.5">
                  <label className="block text-xs font-semibold text-amber-950 dark:text-amber-100">
                    {t('ai.cfgSelectUsableModel')}
                  </label>
                  <select
                    value={activeCliModel || selectedCliModels[0]}
                    onChange={(e) => setActiveCliModel(e.target.value)}
                    disabled={busy || !configReady}
                    data-testid="ai-cli-model-select"
                    className="w-full px-3 py-2 rounded-xl bg-white dark:bg-slate-950 border border-amber-300 dark:border-amber-500/40 text-xs font-mono font-semibold text-slate-900 dark:text-white"
                  >
                    {selectedCliModels.map((m) => (
                      <option key={m} value={m}>
                        {m}
                      </option>
                    ))}
                  </select>
                </div>
              )}
              <p className="font-medium leading-relaxed">{t('ai.cfgCliCloudBanner')}</p>
              <p className="text-[11px] text-amber-800/90 dark:text-amber-200/85">{t('ai.cfgCliFixedPathNotice')}</p>
            </div>
          )}

          {provider === 'ollama' && (
            <div className="space-y-3.5 pt-1">
              <div>
                <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200 mb-1">
                  {t('ai.cfgBaseUrl')}
                </label>
                <input
                  type="text"
                  value={ollamaBaseUrl}
                  onChange={(e) => setOllamaBaseUrl(e.target.value)}
                  disabled={busy || !configReady}
                  data-testid="ai-ollama-baseurl-input"
                  placeholder="http://127.0.0.1:11434"
                  className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                />
                {loadedConfig && loadedConfig.ollama.allowedHosts.length > 0 && (
                  <p className="mt-1 text-[11px] text-slate-500 dark:text-slate-400 font-mono">
                    {t('ai.cfgAllowedHostsHint', { hosts: loadedConfig.ollama.allowedHosts.join(', ') })}
                  </p>
                )}
              </div>

              <div className="space-y-2">
                <div className="flex items-center justify-between gap-2">
                  <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200">
                    {t('ai.cfgSelectUsableModel')}
                  </label>
                  <button
                    type="button"
                    onClick={handleRescanModels}
                    disabled={busy || !configReady}
                    data-testid="ai-rescan-models-btn"
                    className="px-2 py-1 rounded-lg bg-slate-100 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 text-[11px] font-medium text-sky-700 dark:text-cyan-300 inline-flex items-center gap-1 transition disabled:opacity-50"
                  >
                    <RefreshCw className={`w-3 h-3 ${testing ? 'animate-spin' : ''}`} />
                    <span>{t('ai.cfgRescanModels')}</span>
                  </button>
                </div>

                {providerModels.length > 0 && (
                  <select
                    value={
                      providerModels.some((m) => m.name === ollamaModel.trim())
                        ? ollamaModel.trim()
                        : '__custom__'
                    }
                    onChange={(e) => {
                      if (e.target.value !== '__custom__') {
                        setOllamaModel(e.target.value);
                      }
                    }}
                    disabled={busy || !configReady}
                    data-testid="ai-ollama-model-select"
                    className="w-full px-3 py-2 rounded-xl bg-sky-50/70 dark:bg-sky-950/30 border border-sky-200 dark:border-sky-500/35 text-xs font-mono font-semibold text-slate-900 dark:text-white"
                  >
                    {providerModels.map((m) => {
                      const metaParts = [m.parameterSize, m.quantizationLevel, formatBytes(m.sizeBytes)].filter(Boolean);
                      return (
                        <option key={m.name} value={m.name}>
                          {metaParts.length > 0 ? `${m.name} (${metaParts.join(' · ')})` : m.name}
                        </option>
                      );
                    })}
                    <option value="__custom__">{t('ai.cfgCustomModelOption')}</option>
                  </select>
                )}

                <div>
                  <label className="block text-[11px] font-medium text-slate-500 dark:text-slate-400 mb-1">
                    {t('ai.cfgModelLabel')}
                  </label>
                  <input
                    type="text"
                    maxLength={MAX_MODEL_ID_LEN}
                    value={ollamaModel}
                    onChange={(e) => setOllamaModel(e.target.value)}
                    disabled={busy || !configReady}
                    data-testid="ai-ollama-model-input"
                    placeholder="qwen3.5:9b"
                    className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                  />
                </div>
              </div>

              {/* Discovered Ollama models */}
              <div className="space-y-1.5">
                <div className="text-xs font-semibold text-slate-700 dark:text-slate-200">
                  {t('ai.cfgInstalledModels')}
                </div>
                {providerModels.length === 0 ? (
                  <p className="text-[11px] text-slate-500 dark:text-slate-400">{t('ai.cfgNoInstalledModels')}</p>
                ) : (
                  <div className="flex flex-wrap gap-1.5" data-testid="ai-discovered-models-list">
                    {providerModels.map((m) => {
                      const selected = activeModelInput.trim() === m.name;
                      const metaParts = [m.parameterSize, m.quantizationLevel, formatBytes(m.sizeBytes)].filter(
                        Boolean,
                      );
                      return (
                        <button
                          key={m.name}
                          type="button"
                          disabled={busy || !configReady}
                          data-testid={`ai-model-chip-${m.name}`}
                          onClick={() => setOllamaModel(m.name)}
                          className={`px-2.5 py-1.5 rounded-xl border text-xs font-mono transition inline-flex items-center gap-1.5 ${
                            selected
                              ? 'bg-sky-600 text-white border-sky-600 dark:bg-cyan-500 dark:text-slate-950 dark:border-cyan-400 font-bold'
                              : 'bg-slate-100 hover:bg-slate-200 text-slate-800 border-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 dark:text-slate-200 dark:border-slate-700'
                          }`}
                        >
                          <span>{m.name}</span>
                          {metaParts.length > 0 && (
                            <span
                              className={`text-[10px] ${
                                selected ? 'text-sky-100 dark:text-slate-800' : 'text-slate-500 dark:text-slate-400'
                              }`}
                            >
                              ({metaParts.join(' · ')})
                            </span>
                          )}
                        </button>
                      );
                    })}
                  </div>
                )}
              </div>

              <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
                <div>
                  <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200 mb-1">
                    {t('ai.cfgNumCtx')}
                  </label>
                  <select
                    value={ollamaNumCtx}
                    onChange={(e) => setOllamaNumCtx(Number(e.target.value))}
                    disabled={busy || !configReady}
                    className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                  >
                    {[4096, 8192, 16384, 32768, 65536].map((ctx) => (
                      <option key={ctx} value={ctx}>
                        {ctx}
                      </option>
                    ))}
                  </select>
                </div>
                <div>
                  <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200 mb-1">
                    {t('ai.cfgTimeoutSec')}
                  </label>
                  <input
                    type="number"
                    min={5}
                    max={600}
                    value={ollamaTimeoutSec}
                    onChange={(e) => setOllamaTimeoutSec(Number(e.target.value))}
                    disabled={busy || !configReady}
                    className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                  />
                </div>
                <div>
                  <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200 mb-1">
                    {t('ai.cfgTemperature')}
                  </label>
                  <input
                    type="number"
                    min={0}
                    max={2}
                    step={0.1}
                    value={ollamaTemp}
                    onChange={(e) => setOllamaTemp(Number(e.target.value))}
                    disabled={busy || !configReady}
                    className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                  />
                </div>
              </div>

              <label className="inline-flex items-center gap-2 text-xs text-slate-700 dark:text-slate-200 cursor-pointer">
                <input
                  type="checkbox"
                  checked={ollamaThink}
                  onChange={(e) => setOllamaThink(e.target.checked)}
                  disabled={busy || !configReady}
                  className="rounded border-slate-300 dark:border-slate-700"
                />
                <span>{t('ai.cfgThinkMode')}</span>
              </label>
            </div>
          )}

          {provider === 'openai-compatible' && (
            <div className="space-y-3.5 pt-1">
              <div>
                <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200 mb-1">
                  {t('ai.cfgBaseUrl')}
                </label>
                <input
                  type="text"
                  value={openaiBaseUrl}
                  onChange={(e) => setOpenaiBaseUrl(e.target.value)}
                  disabled={busy || !configReady}
                  data-testid="ai-openai-baseurl-input"
                  placeholder="https://api.deepseek.com/v1  |  http://127.0.0.1:8000/v1"
                  className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                />
                {loadedConfig && loadedConfig.openai.allowedHosts.length > 0 && (
                  <p className="mt-1 text-[11px] text-slate-500 dark:text-slate-400 font-mono">
                    {t('ai.cfgAllowedHostsHint', { hosts: loadedConfig.openai.allowedHosts.join(', ') })}
                  </p>
                )}
              </div>

              {/* AES-256-GCM Encrypted API Key */}
              <div className="space-y-1.5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <label className="text-xs font-semibold text-slate-700 dark:text-slate-200 inline-flex items-center gap-1.5">
                    <KeyRound className="w-3.5 h-3.5 text-amber-500" />
                    <span>{t('ai.cfgApiKey')}</span>
                  </label>
                  {loadedConfig?.openai.hasApiKey && (
                    <div className="flex items-center gap-1.5">
                      {openaiKeyMode === 'keep' ? (
                        <>
                          <span className="px-2 py-0.5 rounded-full text-[10px] font-mono bg-emerald-50 text-emerald-700 border border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/30">
                            {t('admin.secretConfiguredBadge')}
                          </span>
                          <button
                            type="button"
                            onClick={() => setOpenaiKeyMode('replace')}
                            disabled={busy || !configReady}
                            className="px-2 py-0.5 rounded-lg text-[11px] bg-slate-100 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 text-slate-700 dark:text-slate-200"
                          >
                            {t('admin.secretReplaceBtn')}
                          </button>
                          <button
                            type="button"
                            onClick={() => {
                              setOpenaiKeyMode('clear');
                              setOpenaiApiKeyInput('');
                            }}
                            disabled={busy || !configReady}
                            className="px-2 py-0.5 rounded-lg text-[11px] bg-rose-50 hover:bg-rose-100 dark:bg-rose-500/15 text-rose-700 dark:text-rose-300"
                          >
                            {t('ai.cfgApiKeyClearBtn')}
                          </button>
                        </>
                      ) : (
                        <button
                          type="button"
                          onClick={() => {
                            setOpenaiKeyMode('keep');
                            setOpenaiApiKeyInput('');
                          }}
                          disabled={busy || !configReady}
                          className="px-2 py-0.5 rounded-lg text-[11px] bg-slate-100 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 text-slate-700 dark:text-slate-200"
                        >
                          {t('admin.secretKeepBtn')}
                        </button>
                      )}
                    </div>
                  )}
                </div>

                {openaiKeyMode === 'keep' ? (
                  <input
                    type="password"
                    value="******"
                    disabled
                    className="w-full px-3 py-2 rounded-xl bg-slate-100 dark:bg-slate-800/70 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-500"
                  />
                ) : openaiKeyMode === 'clear' ? (
                  <div className="px-3 py-2 rounded-xl bg-amber-50/80 dark:bg-amber-500/10 border border-amber-200 dark:border-amber-500/30 text-xs text-amber-800 dark:text-amber-200">
                    {t('ai.cfgApiKeyClearBtn')}
                  </div>
                ) : (
                  <input
                    type="password"
                    value={openaiApiKeyInput}
                    onChange={(e) => setOpenaiApiKeyInput(e.target.value)}
                    disabled={busy || !configReady}
                    data-testid="ai-openai-apikey-input"
                    placeholder={t('ai.cfgApiKeyPlaceholder')}
                    autoComplete="off"
                    className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                  />
                )}

                {hostChangedWithStoredKey && (
                  <p className="text-[11px] text-amber-700 dark:text-amber-300">
                    {t('ai.cfgHostChangedKeyNotice')}
                  </p>
                )}
              </div>

              <div className="space-y-2">
                <div className="flex items-center justify-between gap-2">
                  <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200">
                    {t('ai.cfgSelectUsableModel')}
                  </label>
                  <button
                    type="button"
                    onClick={handleRescanModels}
                    disabled={busy || !configReady || hostChangedWithStoredKey}
                    data-testid="ai-openai-rescan-models-btn"
                    className="px-2 py-1 rounded-lg bg-slate-100 hover:bg-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 text-[11px] font-medium text-sky-700 dark:text-cyan-300 inline-flex items-center gap-1 transition disabled:opacity-50"
                  >
                    <RefreshCw className={`w-3 h-3 ${testing ? 'animate-spin' : ''}`} />
                    <span>{t('ai.cfgRescanModels')}</span>
                  </button>
                </div>

                {providerModels.length > 0 && (
                  <select
                    value={
                      providerModels.some((m) => m.name === openaiModel.trim())
                        ? openaiModel.trim()
                        : '__custom__'
                    }
                    onChange={(e) => {
                      if (e.target.value !== '__custom__') {
                        setOpenaiModel(e.target.value);
                      }
                    }}
                    disabled={busy || !configReady}
                    data-testid="ai-openai-model-select"
                    className="w-full px-3 py-2 rounded-xl bg-sky-50/70 dark:bg-sky-950/30 border border-sky-200 dark:border-sky-500/35 text-xs font-mono font-semibold text-slate-900 dark:text-white"
                  >
                    {providerModels.map((m) => (
                      <option key={m.name} value={m.name}>
                        {m.name}
                      </option>
                    ))}
                    <option value="__custom__">{t('ai.cfgCustomModelOption')}</option>
                  </select>
                )}

                <div>
                  <label className="block text-[11px] font-medium text-slate-500 dark:text-slate-400 mb-1">
                    {t('ai.cfgModelLabel')}
                  </label>
                  <input
                    type="text"
                    maxLength={MAX_MODEL_ID_LEN}
                    value={openaiModel}
                    onChange={(e) => setOpenaiModel(e.target.value)}
                    disabled={busy || !configReady}
                    data-testid="ai-openai-model-input"
                    placeholder="deepseek-chat  |  gpt-4.1-mini  |  qwen-plus"
                    className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                  />
                </div>
              </div>

              {providerModels.length > 0 && (
                <div className="space-y-1.5">
                  <div className="text-xs font-semibold text-slate-700 dark:text-slate-200">
                    {t('ai.cfgInstalledModels')}
                  </div>
                  <div className="flex flex-wrap gap-1.5 max-h-28 overflow-y-auto">
                    {providerModels.map((m) => {
                      const selected = activeModelInput.trim() === m.name;
                      return (
                        <button
                          key={m.name}
                          type="button"
                          disabled={busy || !configReady}
                          onClick={() => setOpenaiModel(m.name)}
                          className={`px-2.5 py-1 rounded-lg border text-xs font-mono transition ${
                            selected
                              ? 'bg-sky-600 text-white border-sky-600 dark:bg-cyan-500 dark:text-slate-950 dark:border-cyan-400 font-bold'
                              : 'bg-slate-100 hover:bg-slate-200 text-slate-800 border-slate-200 dark:bg-slate-800 dark:hover:bg-slate-700 dark:text-slate-200 dark:border-slate-700'
                          }`}
                        >
                          {m.name}
                        </button>
                      );
                    })}
                  </div>
                </div>
              )}

              <div className="grid grid-cols-1 sm:grid-cols-3 gap-3">
                <div>
                  <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200 mb-1">
                    {t('ai.cfgMaxTokens')}
                  </label>
                  <input
                    type="number"
                    min={256}
                    max={32768}
                    value={openaiMaxTokens}
                    onChange={(e) => setOpenaiMaxTokens(Number(e.target.value))}
                    disabled={busy || !configReady}
                    className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                  />
                </div>
                <div>
                  <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200 mb-1">
                    {t('ai.cfgTimeoutSec')}
                  </label>
                  <input
                    type="number"
                    min={5}
                    max={300}
                    value={openaiTimeoutSec}
                    onChange={(e) => setOpenaiTimeoutSec(Number(e.target.value))}
                    disabled={busy || !configReady}
                    className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                  />
                </div>
                <div>
                  <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200 mb-1">
                    {t('ai.cfgTemperature')}
                  </label>
                  <input
                    type="number"
                    min={0}
                    max={2}
                    step={0.1}
                    value={openaiTemp}
                    onChange={(e) => setOpenaiTemp(Number(e.target.value))}
                    disabled={busy || !configReady}
                    className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs font-mono text-slate-900 dark:text-white"
                  />
                </div>
              </div>

              <div>
                <label className="block text-xs font-semibold text-slate-700 dark:text-slate-200 mb-1">
                  {t('ai.cfgStructuredMode')}
                </label>
                <select
                  value={openaiStructuredMode}
                  onChange={(e) =>
                    setOpenaiStructuredMode(e.target.value === 'json_object' ? 'json_object' : 'json_schema')
                  }
                  disabled={busy || !configReady}
                  className="w-full px-3 py-2 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 text-xs text-slate-900 dark:text-white"
                >
                  <option value="json_schema">{t('ai.cfgModeJsonSchema')}</option>
                  <option value="json_object">{t('ai.cfgModeJsonObject')}</option>
                </select>
              </div>
            </div>
          )}

          {provider !== 'disabled' && (
            <label className="pt-1 inline-flex items-center gap-2 text-xs text-slate-700 dark:text-slate-200 cursor-pointer">
              <input
                type="checkbox"
                checked={verifyConnectivity}
                onChange={(e) => setVerifyConnectivity(e.target.checked)}
                disabled={busy || !configReady}
                data-testid="ai-verify-before-save-checkbox"
                className="rounded border-slate-300 dark:border-slate-700"
              />
              <ShieldCheck className="w-3.5 h-3.5 text-emerald-600 dark:text-emerald-400" />
              <span>{t('ai.cfgVerifyBeforeSave')}</span>
            </label>
          )}
        </div>

        {/* Footer */}
        <div className="px-4 sm:px-5 py-3 border-t border-slate-200 dark:border-slate-800 bg-slate-50/70 dark:bg-slate-950/60 flex flex-wrap items-center justify-between gap-2">
          <button
            type="button"
            onClick={handleReset}
            disabled={busy || !configReady || loadedConfig?.configSource !== 'RUNTIME_OVERRIDE'}
            data-testid="ai-config-reset-btn"
            className="min-h-[36px] px-3 rounded-xl border border-slate-200 dark:border-slate-700 bg-white hover:bg-slate-100 dark:bg-slate-900 dark:hover:bg-slate-800 text-xs font-medium text-slate-700 dark:text-slate-200 disabled:opacity-45 inline-flex items-center gap-1.5 transition"
          >
            <RotateCcw className={`w-3.5 h-3.5 ${resetting ? 'animate-spin' : ''}`} />
            <span>{t('ai.cfgResetBtn')}</span>
          </button>

          <div className="flex items-center gap-2">
            {provider !== 'disabled' && (
              <button
                type="button"
                onClick={handleTest}
                disabled={busy || !configReady || hostChangedWithStoredKey}
                data-testid="ai-config-test-btn"
                className="min-h-[36px] px-3 rounded-xl border border-sky-200 dark:border-sky-500/35 bg-sky-50 hover:bg-sky-100 dark:bg-sky-500/15 dark:hover:bg-sky-500/25 text-xs font-semibold text-sky-700 dark:text-cyan-300 disabled:opacity-50 inline-flex items-center gap-1.5 transition"
              >
                <RefreshCw className={`w-3.5 h-3.5 ${testing ? 'animate-spin' : ''}`} />
                <span>{testing ? t('ai.cfgTestingBtn') : t('ai.cfgTestBtn')}</span>
              </button>
            )}
            <button
              type="button"
              onClick={handleSave}
              disabled={busy || !configReady || hostChangedWithStoredKey}
              data-testid="ai-config-save-btn"
              className="min-h-[36px] px-3.5 rounded-xl bg-sky-600 hover:bg-sky-500 dark:bg-cyan-500 dark:hover:bg-cyan-400 text-xs font-bold text-white dark:text-slate-950 disabled:opacity-50 inline-flex items-center gap-1.5 shadow-sm transition"
            >
              <Save className="w-3.5 h-3.5" />
              <span>{t('ai.cfgSaveBtn')}</span>
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
};
