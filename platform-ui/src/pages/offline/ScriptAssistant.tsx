import { useEffect, useId, useLayoutEffect, useRef, useState, type ReactNode, type RefObject } from 'react';
import { Check, Columns2, Copy, Database, LoaderCircle, Eye, ShieldCheck, Sparkles } from 'lucide-react';
import { ApiError, isAbortError, request } from '../../api/client';
import { WorkbenchDrawer } from '../../components/WorkbenchDrawer';
import { useI18n } from '../../i18n/I18nContext';
import { assistantLocales } from './assistantLocales';
import type { Source, Task } from './model';
import './scriptAssistant.css';

interface SqlRange { from: number; to: number; text: string }
interface Props {
  task: Task;
  source?: Source;
  readRange?: () => SqlRange | null | undefined;
  onApply: (script: string, edit?: {from:number; to:number; insert:string}) => void | boolean;
  disabled?: boolean;
}

interface Result { script: string; summary: string; model: string }
type Context = 'promptOnly' | 'current' | 'preview';
type Submission = { taskId: number; engine: string; datasourceId: number | null; prompt: string; script: string };
type Reply = Result & { prompt: string; context: Context };
type Failure = 'empty' | 'denied' | 'failed';
const PROMPT_LIMIT = 2000;
const SQL_LIMIT = 12000;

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

function AssistantAction({ task, source, disabled, onApply, readRange }: Props) {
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
      <Conversation clear={() => setSession(n => n + 1)} key={session} task={task} source={source} input={input} range={range} readRange={readRange}
        restart={readRange || range ? close : () => setSession(n => n + 1)}
        onApply={(sql, edit) => {
          if ((edit ? onApply(sql, edit) : onApply(sql)) === false) return false;
          close();
        }}/>}
    </WorkbenchDrawer>}
  </>;
}

function Conversation({ task, source, onApply, restart, input, range, readRange, clear }: Props & {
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
      setBusy(false);
    }
    return () => {
      const controller = pending.current;
      pending.current = undefined;
      controller?.abort();
    };
  }, [base, original, task.revision, engine, datasourceId, database, physical]);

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
  }

  function cancel() {
    pending.current?.abort();
    pending.current = undefined;
    setBusy(false);
    setCancelled(true);
  }

  function prepare() {
    if (!canSend || pending.current || !targetValid()) return;
    setReview({ taskId: task.id, engine, datasourceId, prompt: prompt.trim(), script });
  }

  function backToEdit() {
    editing.current = true;
    setReview(undefined);
  }

  async function send() {
    if (!review || !canSend || pending.current || !targetValid()) return;
    setReview(undefined);
    const controller = new AbortController();
    pending.current = controller;
    setBusy(true);
    setFailure(undefined);
    setCancelled(false);
    const text = review.prompt;
    try {
      const result = await request<Result>('/api/v1/offline-tasks/script-assistant', {
        method: 'POST', signal: controller.signal, redirect: 'error',
        body: JSON.stringify(review),
      });
      if (pending.current !== controller || !targetValid()) return;
      if (typeof result?.script !== 'string' || !result.script.trim() ||
          typeof result.summary !== 'string' || typeof result.model !== 'string') {
        setFailure('empty');
        return;
      }
      const { script: generated, summary, model } = result;
      setReplies(previous => [...previous, { script: generated, summary, model, prompt: text, context }]);
      edit('', 'promptOnly');
    } catch (error) {
      if (pending.current !== controller) return;
      if (isAbortError(error)) setCancelled(true);
      else setFailure(error instanceof ApiError && [401, 403].includes(error.status ?? 0) ? 'denied' : 'failed');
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
    return <div className="sql-assistant">
      <section className="sa-review" data-testid="assistant-review" data-context={context}
        aria-labelledby={promptId+'-review'} onKeyDown={e => {
          if (e.key !== 'Escape') return;
          e.preventDefault();
          e.stopPropagation();
          backToEdit();
        }}>
        <h3 id={promptId+'-review'}>{labels.check}</h3>
        <p>{labels.service}</p>
        <div className="sa-routing">
          <p>{labels.dialect} <strong>{review.engine.replace('_SQL',' SQL')}</strong></p>
          <p>{labels.platform} · {labels.taskId} #{review.taskId} · {labels.sourceId} {review.datasourceId === null ? labels.noDatabase : '#' + review.datasourceId}</p>
        </div>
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
          <button type="button" className="bd-btn primary" data-testid="assistant-send" onClick={send} disabled={!canSend}>{labels.confirmSend}</button>
        </div>
      </section>
    </div>;
  }

  return <div className="sql-assistant">
    <div className="sa-meta bd-row">
      <span className="sa-target">{labels.target} <strong>{labels.current}</strong></span>
      <span className="sa-local"><ShieldCheck size={15} aria-hidden/>{labels.local}</span>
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
      <p className="bd-muted" id={promptId + '-privacy'}>{labels.privacy}</p>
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
