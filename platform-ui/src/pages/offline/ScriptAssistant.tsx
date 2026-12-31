import { useEffect, useId, useLayoutEffect, useRef, useState, type ReactNode, type RefObject } from 'react';
import { AlertTriangle, Check, Columns2, Copy, Database, LoaderCircle, Eye, ShieldCheck, Sparkles } from 'lucide-react';
import { ApiError, isAbortError, request } from '../../api/client';
import { WorkbenchDrawer } from '../../components/WorkbenchDrawer';
import { useI18n } from '../../i18n/I18nContext';
import { assistantLocales } from './assistantLocales';
import type { Source, Task } from './model';
import './scriptAssistant.css';

export interface ScriptAssistantProviderOption {
  providerId: string;
  displayName: string;
  modelName: string;
  models?: string[];
  available: boolean;
  localOnly: boolean;
  destination: string;
  requiresConsent: boolean;
  disclosure: string;
}

export interface ScriptAssistantProvidersStatus {
  environmentId: number;
  environmentCode: string;
  defaultProvider: string;
  localCliEnabled: boolean;
  providers: ScriptAssistantProviderOption[];
}

interface SqlRange { from: number; to: number; text: string }
interface Props {
  task: Task;
  source?: Source;
  providersStatus?: ScriptAssistantProvidersStatus | null;
  readRange?: () => SqlRange | null | undefined;
  onApply: (script: string, edit?: {from:number; to:number; insert:string}) => void | boolean;
  disabled?: boolean;
}

interface Result { script: string; summary: string; model: string }
type Context = 'promptOnly' | 'current' | 'preview';
type Submission = {
  taskId: number;
  engine: string;
  datasourceId: number | null;
  prompt: string;
  script: string;
  provider: string;
  modelName: string;
  environmentId: number | null;
  requiresConsent: boolean;
};
type Reply = Result & { prompt: string; context: Context; provider: string };
type Failure = 'empty' | 'denied' | 'failed' | 'cliConsentStale' | 'cliNoFallback';
const PROMPT_LIMIT = 2000;
const SQL_LIMIT = 12000;
const CLI_PROVIDERS = new Set(['agy', 'codex-cli', 'claude-cli']);

// Deterministic FIPS 180-4 SHA-256 over UTF-8 bytes (works in both HTTP/HTTPS browsers and Node tests).
const SHA256_K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
]);

export function sha256Hex(input: string): string {
  const bytes = new TextEncoder().encode(input);
  const bitLen = bytes.length * 8;
  const paddedLen = Math.ceil((bytes.length + 9) / 64) * 64;
  const buf = new Uint8Array(paddedLen);
  buf.set(bytes);
  buf[bytes.length] = 0x80;
  const view = new DataView(buf.buffer);
  view.setUint32(paddedLen - 8, Math.floor(bitLen / 0x100000000), false);
  view.setUint32(paddedLen - 4, bitLen >>> 0, false);

  let h0 = 0x6a09e667, h1 = 0xbb67ae85, h2 = 0x3c6ef372, h3 = 0xa54ff53a;
  let h4 = 0x510e527f, h5 = 0x9b05688c, h6 = 0x1f83d9ab, h7 = 0x5be0cd19;
  const w = new Uint32Array(64);

  for (let offset = 0; offset < paddedLen; offset += 64) {
    for (let i = 0; i < 16; i++) w[i] = view.getUint32(offset + i * 4, false);
    for (let i = 16; i < 64; i++) {
      const s0 = ((w[i - 15] >>> 7) | (w[i - 15] << 25)) ^ ((w[i - 15] >>> 18) | (w[i - 15] << 14)) ^ (w[i - 15] >>> 3);
      const s1 = ((w[i - 2] >>> 17) | (w[i - 2] << 15)) ^ ((w[i - 2] >>> 19) | (w[i - 2] << 13)) ^ (w[i - 2] >>> 10);
      w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0;
    }
    let a = h0, b = h1, c = h2, d = h3, e = h4, f = h5, g = h6, h = h7;
    for (let i = 0; i < 64; i++) {
      const S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
      const ch = (e & f) ^ (~e & g);
      const temp1 = (h + S1 + ch + SHA256_K[i] + w[i]) >>> 0;
      const S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
      const maj = (a & b) ^ (a & c) ^ (b & c);
      const temp2 = (S0 + maj) >>> 0;
      h = g; g = f; f = e; e = (d + temp1) >>> 0;
      d = c; c = b; b = a; a = (temp1 + temp2) >>> 0;
    }
    h0 = (h0 + a) >>> 0; h1 = (h1 + b) >>> 0; h2 = (h2 + c) >>> 0; h3 = (h3 + d) >>> 0;
    h4 = (h4 + e) >>> 0; h5 = (h5 + f) >>> 0; h6 = (h6 + g) >>> 0; h7 = (h7 + h) >>> 0;
  }
  return [h0, h1, h2, h3, h4, h5, h6, h7].map(n => n.toString(16).padStart(8, '0')).join('');
}

function useLabels(selected = false) {
  const labels = assistantLocales[useI18n().locale];
  return selected ? { ...labels, attach: labels.attachSelection, current: labels.selection,
    apply: labels.applySelection, same: labels.sameSelection } : labels;
}

function checkedRange(read: Props['readRange'], original: string) {
  try {
    const range = read?.();
    if (range === undefined || range === null) return range;
    const { from, to, text } = range;
    if (!Number.isInteger(from) || !Number.isInteger(to) || from < 0 || from >= to ||
        to > original.length || original.slice(from, to) !== text) return null;
    return { from, to, text };
  } catch {
    return null;
  }
}

export function ScriptAssistant(props: Props) {
  if (!props.task.draft.type.endsWith('_SQL')) return null;
  return <AssistantAction key={props.task.id} {...props}/>;
}

function AssistantAction({ task, source, providersStatus, disabled, onApply, readRange }: Props) {
  const labels = useLabels();
  const [open, setOpen] = useState(false);
  const [range, setRange] = useState<SqlRange | null>();
  const [session, setSession] = useState(0);
  const input = useRef<HTMLTextAreaElement>(null);
  const close = () => { setOpen(false); setRange(undefined); };
  useLayoutEffect(() => { if (disabled) close(); }, [disabled]);
  // Let the drawer capture the toolbar trigger before moving focus into the prompt.
  useEffect(() => {
    if (!open || disabled) return;
    const frame = window.requestAnimationFrame(() => input.current?.focus());
    return () => window.cancelAnimationFrame(frame);
  }, [open, disabled, session]);

  return <>
    <button className="bd-btn" type="button" aria-haspopup="dialog" aria-expanded={open && !disabled}
      disabled={disabled} onClick={() => {
        setRange(checkedRange(readRange, task.draft.script));
        setOpen(true);
      }}>
      <Sparkles size={14} aria-hidden/>{labels.title}
    </button>
    {open && !disabled && <WorkbenchDrawer title={labels.title} close={close}>
      {range === null ? <div role="alert" className="bd-error">{labels.reselect}</div> :
      <Conversation clear={() => setSession(n => n + 1)} key={session} task={task} source={source}
        providersStatus={providersStatus} input={input} range={range} readRange={readRange}
        restart={readRange || range ? close : () => setSession(n => n + 1)}
        onApply={(sql, edit) => {
          if ((edit ? onApply(sql, edit) : onApply(sql)) === false) return false;
          close();
        }}/>}
    </WorkbenchDrawer>}
  </>;
}

function Conversation({ task, source, providersStatus, onApply, restart, input, range, readRange, clear }: Props & {
  clear: () => void; restart: () => void; input: RefObject<HTMLTextAreaElement>; range?: SqlRange;
}) {
  const labels = useLabels(!!range);
  const { type: engine, datasourceId, script: original } = task.draft;
  const binding = source?.id === datasourceId && source.type === engine ? source : undefined;
  const database = binding?.database;
  const physical = binding?.physicalClusterId;
  const [base] = useState({ engine, datasourceId, database, physical, original, revision: task.revision, hasReader: !!readRange });
  const current = range?.text ?? base.original;
  const [stale, setStale] = useState(false);
  const reader = useRef(readRange);
  useLayoutEffect(() => { reader.current = readRange; }, [readRange]);

  const selectableCliProviders = providersStatus?.localCliEnabled
    ? (providersStatus.providers || []).filter(p => CLI_PROVIDERS.has(p.providerId) && p.available)
    : [];
  const ollamaOption = (providersStatus?.providers || []).find(p => p.providerId === 'ollama');
  const [selectedProvider, setSelectedProvider] = useState<string>('ollama');
  const [selectedCliModels, setSelectedCliModels] = useState<Record<string, string>>({});
  const activeCliOption = selectableCliProviders.find(p => p.providerId === selectedProvider);
  const effectiveProvider = activeCliOption ? activeCliOption.providerId : 'ollama';
  const isCli = CLI_PROVIDERS.has(effectiveProvider);
  const providerEnvironmentId = providersStatus?.environmentId ?? null;
  const activeCliModels = (activeCliOption?.models || []).filter(Boolean);
  const defaultCliModel = activeCliOption
    ? (activeCliModels.length > 0
        ? (activeCliModels.includes(activeCliOption.modelName) ? activeCliOption.modelName : activeCliModels[0])
        : activeCliOption.modelName)
    : '';
  const selectedCliModel = activeCliOption
    ? (selectedCliModels[activeCliOption.providerId] &&
        (activeCliModels.length === 0 || activeCliModels.includes(selectedCliModels[activeCliOption.providerId]))
          ? selectedCliModels[activeCliOption.providerId]
          : defaultCliModel)
    : '';
  const providerModelName = isCli ? selectedCliModel : (ollamaOption?.modelName ?? '');

  // Only opening the drawer chooses a target. Later reads can veto it, never redirect it.
  function targetValid() {
    const live = checkedRange(reader.current, task.draft.script);
    if (live === null || live?.from !== range?.from || live?.to !== range?.to ||
        live?.text !== range?.text || task.draft.script !== base.original || base.hasReader !== !!reader.current) {
      setStale(true);
      return false;
    }
    return true;
  }

  const [replies, setReplies] = useState<Reply[]>([]);
  const [context, setContext] = useState<Context>('promptOnly');
  const [prompt, setPrompt] = useState('');
  const [failure, setFailure] = useState<Failure>();
  const [cancelled, setCancelled] = useState(false);
  const [review, setReview] = useState<Submission>();
  const [cliConfirmed, setCliConfirmed] = useState(false);
  const back = useRef<HTMLButtonElement>(null);
  const editing = useRef(false);
  const [busy, setBusy] = useState(false);
  const pending = useRef<AbortController>();
  const cancelButton = useRef<HTMLButtonElement>(null);
  const restartButton = useRef<HTMLButtonElement>(null);
  const promptId = useId();
  const latest = replies[replies.length - 1];
  const refining = context === 'preview';
  const script = refining ? latest.script : context === 'current' ? current : '';
  const canSend = !stale && !busy && !!prompt.trim() && prompt.length <= PROMPT_LIMIT && script.length <= SQL_LIMIT;
  const canApply = !stale && !busy && !!latest && latest.script !== current;

  // A revert must not silently restore earlier attachment consent.
  useLayoutEffect(() => {
    if (base.original !== original || base.revision !== task.revision || base.engine !== engine ||
        base.datasourceId !== datasourceId || base.database !== database || base.physical !== physical) {
      setStale(true);
      setReview(undefined);
      setCliConfirmed(false);
      setBusy(false);
    }
    return () => {
      const controller = pending.current;
      pending.current = undefined;
      controller?.abort();
    };
  }, [base, original, task.revision, engine, datasourceId, database, physical]);

  // Any change to provider, model, environment, or CLI availability invalidates review consent.
  useLayoutEffect(() => {
    setReview(undefined);
    setCliConfirmed(false);
  }, [effectiveProvider, providerModelName, providerEnvironmentId]);

  useLayoutEffect(() => {
    if (stale) restartButton.current?.focus();
    else if (review) back.current?.focus();
    else if (busy) cancelButton.current?.focus();
    else if (editing.current) { editing.current = false; input.current?.focus(); }
    else if (failure || cancelled) input.current?.focus();
  }, [stale, busy, failure, cancelled, input, review]);

  function edit(value: string, nextContext = context) {
    setPrompt(value);
    setContext(nextContext);
    setFailure(undefined);
    setCancelled(false);
    setCliConfirmed(false);
  }

  function changeProvider(nextProvider: string) {
    setSelectedProvider(nextProvider);
    setReview(undefined);
    setCliConfirmed(false);
    setFailure(undefined);
    setCancelled(false);
  }

  function changeCliModel(nextModel: string) {
    if (!activeCliOption) return;
    setSelectedCliModels(prev => ({ ...prev, [activeCliOption.providerId]: nextModel }));
    setReview(undefined);
    setCliConfirmed(false);
    setFailure(undefined);
    setCancelled(false);
  }

  function cancel() {
    pending.current?.abort();
    pending.current = undefined;
    setBusy(false);
    setCancelled(true);
  }

  function prepare() {
    if (!canSend || pending.current || !targetValid()) return;
    setCliConfirmed(false);
    setReview({
      taskId: task.id,
      engine,
      datasourceId,
      prompt: prompt.trim(),
      script,
      provider: effectiveProvider,
      modelName: providerModelName,
      environmentId: providerEnvironmentId,
      requiresConsent: isCli,
    });
  }

  function backToEdit() {
    editing.current = true;
    setReview(undefined);
    setCliConfirmed(false);
  }

  async function send() {
    if (!review || !canSend || pending.current || !targetValid()) return;
    if (review.requiresConsent && !cliConfirmed) return;
    const submission = review;
    setReview(undefined);
    setCliConfirmed(false);
    const controller = new AbortController();
    pending.current = controller;
    setBusy(true);
    setFailure(undefined);
    setCancelled(false);
    const text = submission.prompt;
    const payload: Record<string, unknown> = {
      taskId: submission.taskId,
      engine: submission.engine,
      datasourceId: submission.datasourceId,
      prompt: submission.prompt,
      script: submission.script,
    };
    if (submission.requiresConsent) {
      payload.provider = submission.provider;
      if (submission.modelName) {
        payload.model = submission.modelName;
      }
      payload.consent = {
        confirmed: true,
        providerId: submission.provider,
        modelName: submission.modelName,
        destination: 'MAY_LEAVE',
        environmentId: submission.environmentId,
        taskId: submission.taskId,
        datasourceId: submission.datasourceId,
        engine: submission.engine,
        attachmentHash: sha256Hex(submission.script),
      };
    }
    try {
      const result = await request<Result>('/api/v1/offline-tasks/script-assistant', {
        method: 'POST', signal: controller.signal, redirect: 'error',
        body: JSON.stringify(payload),
      });
      if (pending.current !== controller || !targetValid()) return;
      if (typeof result?.script !== 'string' || !result.script.trim() ||
          typeof result.summary !== 'string' || typeof result.model !== 'string') {
        setFailure('empty');
        return;
      }
      const { script: generated, summary, model } = result;
      setReplies(previous => [...previous, {
        script: generated,
        summary,
        model,
        prompt: text,
        context,
        provider: submission.provider,
      }]);
      edit('', 'promptOnly');
    } catch (error) {
      if (pending.current !== controller) return;
      if (isAbortError(error)) setCancelled(true);
      else if (error instanceof ApiError && [401, 403].includes(error.status ?? 0)) setFailure('denied');
      else if (error instanceof ApiError && error.status === 412) setFailure('cliConsentStale');
      else setFailure(submission.requiresConsent ? 'cliNoFallback' : 'failed');
    } finally {
      if (pending.current === controller) {
        pending.current = undefined;
        setBusy(false);
      }
    }
  }

  if (review && !stale) {
    const attached = context === 'current' && range;
    const start = attached ? base.original.slice(0, attached.from).split('\n').length : 0;
    const end = attached ? start + attached.text.slice(0, -1).split('\n').length - 1 : 0;
    const canConfirmSend = canSend && (!review.requiresConsent || cliConfirmed);
    return <div className="sql-assistant">
      <section className="sa-review" data-testid="assistant-review" data-context={context}
        data-provider={review.provider}
        aria-labelledby={promptId+'-review'} onKeyDown={e => {
          if (e.key !== 'Escape') return;
          e.preventDefault();
          e.stopPropagation();
          backToEdit();
        }}>
        <h3 id={promptId+'-review'}>{labels.check}</h3>
        <p>{review.requiresConsent ? labels.cliService : labels.service}</p>
        <div className="sa-routing">
          <p>{labels.dialect} <strong>{review.engine.replace('_SQL',' SQL')}</strong></p>
          {review.requiresConsent && (
            <p data-testid="assistant-review-route">
              <strong>{review.provider}</strong> · {review.modelName} · MAY_LEAVE
              {review.environmentId != null && ' · #' + review.environmentId}
            </p>
          )}
          <p>{labels.platform} · {labels.taskId} #{review.taskId} · {labels.sourceId} {review.datasourceId === null ? labels.noDatabase : '#' + review.datasourceId}</p>
        </div>
        {review.requiresConsent && (
          <div className="sa-cloud-box" data-testid="assistant-cli-disclosure">
            <p>{labels.cliCloudWarning}</p>
            <label>
              <input
                type="checkbox"
                data-testid="assistant-cli-consent"
                checked={cliConfirmed}
                onChange={e => setCliConfirmed(e.target.checked)}
              />
              <span>{labels.cliConsentCheckbox}</span>
            </label>
          </div>
        )}
        <h4>{labels.prompt}</h4>
        <pre dir="auto" tabIndex={0} data-testid="assistant-prompt">{review.prompt}</pre>
        {review.script ? <>
          <h4>{refining ? labels.attachPreview : labels.current}
            {attached && ' · '+labels.line+' '+start+(start===end?'':'–'+end)}
          </h4>
          <pre dir="ltr" tabIndex={0} data-testid="assistant-sql">{review.script}</pre>
        </> : <strong>{labels.none}</strong>}
        <p className="bd-muted">{labels.scope}</p>
        <div className="bd-row justify-end">
          <button type="button" className="bd-btn" data-testid="assistant-back" ref={back} onClick={backToEdit}>{labels.backEdit}</button>
          <button type="button" className="bd-btn primary" data-testid="assistant-send" onClick={send} disabled={!canConfirmSend}>{labels.confirmSend}</button>
        </div>
      </section>
    </div>;
  }

  return <div className="sql-assistant">
    <div className="sa-meta bd-row">
      <span className="sa-target">{labels.target} <strong>{labels.current}</strong></span>
      {isCli ? (
        <span className="sa-cloud" data-testid="assistant-cli-badge">
          <AlertTriangle size={15} aria-hidden/>{labels.cliCloudBadge}
        </span>
      ) : (
        <span className="sa-local"><ShieldCheck size={15} aria-hidden/>{labels.local}</span>
      )}
      {selectableCliProviders.length > 0 && (
        <label className="sa-provider-picker">
          <span>{labels.providerLabel}</span>
          <select
            data-testid="assistant-provider-select"
            value={effectiveProvider}
            disabled={busy || stale}
            onChange={e => changeProvider(e.target.value)}
          >
            <option value="ollama">Ollama</option>
            {selectableCliProviders.map(p => (
              <option key={p.providerId} value={p.providerId}>
                {p.displayName} ({selectedCliModels[p.providerId] || p.modelName}) · MAY_LEAVE
              </option>
            ))}
          </select>
        </label>
      )}
      {isCli && activeCliModels.length > 1 && (
        <label className="sa-provider-picker">
          <span>{labels.cliModelLabel}</span>
          <select
            aria-label={labels.cliModelLabel}
            data-testid="script-ai-cli-model-select"
            value={providerModelName}
            disabled={busy || stale}
            onChange={e => changeCliModel(e.target.value)}
          >
            {activeCliModels.map(m => (
              <option key={m} value={m}>{m}</option>
            ))}
          </select>
        </label>
      )}
      <span>{labels.dialect} <strong>{engine.replace('_SQL', ' SQL')}</strong></span>
      <span><Database size={14} aria-hidden/>{labels.database} <strong>
        {datasourceId === null ? labels.noDatabase : '#' + datasourceId + ' / ' + (database || labels.unknown)}
      </strong></span>
    </div>
    {stale && <div className="bd-row bd-error" role="alert">
      <span className="flex-1">{labels.stale} {base.hasReader && labels.reopen}</span>
      <button type="button" className="bd-btn" ref={restartButton} onClick={restart}>
        {readRange || range ? labels.back : labels.reset}
      </button>
    </div>}
    {!latest && !stale && <section className="sa-welcome">
      <h3>{labels.welcome}</h3>
      <p className="bd-muted">{labels.hint}</p>
      <div className="bd-row">
        {(['daily', 'top'] as const).map(example =>
          <button type="button" className="bd-btn" key={example} disabled={busy || !!prompt.trim()}
            onClick={() => { edit(labels[example === 'daily' ? 'dailyPrompt' : 'topPrompt']); input.current?.focus(); }}>
            {labels[example]}
          </button>)}
      </div>
    </section>}
    {replies.length > 1 && <details className="sa-history" key={'history-' + replies.length}>
      <summary tabIndex={0}>{labels.history} ({replies.length - 1})</summary>
      {replies.slice(0, -1).map((reply, index) => <article key={index}>
        <div className="sa-question"><small>{labels[reply.context]}</small>{reply.prompt}</div>
        <p>{reply.summary}</p>
        <pre tabIndex={0} dir="ltr">{reply.script}</pre>
      </article>)}
    </details>}
    {latest && <Preview key={replies.length} reply={latest} current={current} canApply={canApply} labels={labels}
      apply={() => {
        if (!canApply || pending.current || !targetValid()) return;
        if (!range) { onApply(latest.script); return; }
        const {from,to}=range;
        const insert=latest.script;
        if (onApply(base.original.slice(0,from)+insert+base.original.slice(to), {from,to,insert}) === false)
          setStale(true);
      }}/>}
    {!stale && <section className="sa-compose">
      {latest && <div className="bd-row">
        <button type="button" className="bd-btn" data-testid="assistant-refine" aria-pressed={refining} disabled={busy}
          onClick={() => edit(prompt, 'preview')}>{labels.refine}</button>
        <button type="button" className="bd-btn" aria-pressed={!refining} disabled={busy}
          onClick={() => { if (refining) edit(prompt, 'promptOnly'); }}>{labels.draft}</button>
      </div>}
      <div className="bd-row justify-between">
        <label htmlFor={promptId}>{refining ? labels.followUp : labels.prompt}</label>
        <span className="bd-muted" id={promptId + '-count'}>{prompt.length} / {PROMPT_LIMIT}</span>
      </div>
      <textarea ref={input} id={promptId} rows={refining ? 2 : 4} value={prompt} maxLength={PROMPT_LIMIT}
        disabled={busy} placeholder={refining ? labels.followUpHint : labels.placeholder}
        aria-describedby={promptId + '-count ' + promptId + '-privacy'} autoComplete="off" spellCheck={false}
        onChange={event => edit(event.target.value, event.target.value.trim() ? context : 'promptOnly')}/>
      <div className="sa-context bd-row">
        {refining ? <span>{labels.previewOnly}</span> :
          <label className="bd-row">
            <input type="checkbox" checked={context === 'current'} disabled={busy || !current.trim()}
              aria-describedby={promptId + '-sql-count'}
              onChange={event => edit(prompt, event.target.checked ? 'current' : 'promptOnly')}/>
            {labels.attach}
          </label>}
        <span className="bd-muted" id={promptId + '-sql-count'}>{script.length} / {SQL_LIMIT}</span>
      </div>
      {context === 'current' && <details>
        <summary tabIndex={0}>{labels.inspect}</summary>
        <pre role="region" tabIndex={0} aria-label={labels.current} dir="ltr">{script}</pre>
      </details>}
      {script.length > SQL_LIMIT && <p role="alert" className="bd-error">{labels.tooLong}</p>}
      <p className="bd-muted" id={promptId + '-privacy'}>{isCli ? labels.cliCloudWarning : labels.privacy}</p>
      {failure && <p role="alert" className="bd-error">{labels[failure]}</p>}
      <div className="bd-row justify-between">
        {!busy && (latest || prompt || script) && <button type="button" className="bd-btn" data-testid="assistant-clear" onClick={clear}>{labels.clear}</button>}
        <span role="status" className="sa-status">
          {busy ? <><LoaderCircle size={15} className="motion-safe:animate-spin" aria-hidden/>{labels.loading}</>
            : cancelled ? labels.cancelled : labels[context]}
        </span>
        {busy ? <button type="button" className="bd-btn" ref={cancelButton} onClick={cancel}>{labels.cancel}</button>
          : <button type="button" className={'bd-btn' + (latest ? '' : ' primary')} data-testid="assistant-prepare" disabled={!canSend} onClick={prepare}>
            <Eye size={14} aria-hidden/>{failure ? labels.retry : refining ? labels.revise : labels.generate}
          </button>}
      </div>
    </section>}
  </div>;
}

function Preview({ reply, current, canApply, apply, labels }: {
  reply: Reply; current: string; canApply: boolean; apply: () => void; labels: ReturnType<typeof useLabels>;
}) {
  const [compare, setCompare] = useState(false);
  const [copyState, setCopyState] = useState<'copied' | 'copyFailed'>();
  const heading = useRef<HTMLHeadingElement>(null);
  useLayoutEffect(() => { heading.current?.focus(); }, []);

  async function copy() {
    try {
      await navigator.clipboard.writeText(reply.script);
      setCopyState('copied');
    } catch {
      setCopyState('copyFailed');
    }
  }

  return <section className="sa-preview">
    <div className="sa-question"><small>{labels[reply.context]}</small>{reply.prompt}</div>
    <div className="bd-row">
      <h3 className="sa-ready" ref={heading} tabIndex={-1}><Sparkles size={15} aria-hidden/>{labels.ready}</h3>
      <span className="bd-muted">{reply.model}</span>
    </div>
    {reply.summary && <p>{reply.summary}</p>}
    <div className="bd-row">
      <button type="button" className="bd-btn" aria-pressed={compare} onClick={() => setCompare(value => !value)}>
        <Columns2 size={14} aria-hidden/>{labels.compare}
      </button>
      <button type="button" className="bd-btn" onClick={copy}><Copy size={14} aria-hidden/>{labels.copy}</button>
      {copyState && <span role="status">{labels[copyState]}</span>}
    </div>
    {compare ? <Comparison before={current} after={reply.script} labels={labels}/> :
      <pre role="region" tabIndex={0} aria-label={labels.preview} dir="ltr">{reply.script}</pre>}
    <div className="sa-apply bd-row">
      <p className="bd-muted">{current === reply.script ? labels.same : labels.review}</p>
      <button type="button" className="bd-btn primary" disabled={!canApply} onClick={apply}>
        <Check size={15} aria-hidden/>{labels.apply}
      </button>
    </div>
  </section>;
}

// Keep both texts selectable, including on narrow screens and if the diff chunk fails to load.
function Comparison({ before, after, labels }: { before: string; after: string; labels: ReturnType<typeof useLabels> }) {
  const [marked, setMarked] = useState<ReactNode[]>();
  useEffect(() => {
    let active = true;
    setMarked(undefined);
    void import('@codemirror/merge').then(({ presentableDiff }) => {
      if (!active) return;
      const changes = presentableDiff(before, after, { scanLimit: 500, timeout: 50 });
      setMarked([before, after].map((text, side) => {
        let offset = 0;
        const parts: ReactNode[] = [];
        for (const change of changes) {
          const from = side ? change.fromB : change.fromA;
          const to = side ? change.toB : change.toA;
          parts.push(text.slice(offset, from));
          if (from < to) parts.push(<mark key={from}>{text.slice(from, to)}</mark>);
          offset = to;
        }
        return [...parts, text.slice(offset)];
      }));
    }).catch(() => { /* Plain text remains available. */ });
    return () => { active = false; };
  }, [before, after]);

  return <div className="sa-compare">
    {[labels.current, labels.preview].map((label, index) => <div key={index}>
      <h4>{label}</h4>
      <pre role="region" tabIndex={0} aria-label={label} dir="ltr">{marked?.[index] ?? (index ? after : before)}</pre>
    </div>)}
  </div>;
}
