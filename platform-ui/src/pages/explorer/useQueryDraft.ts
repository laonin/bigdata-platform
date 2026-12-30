import { createElement, useCallback, useEffect, useImperativeHandle, useRef, useState, type Ref } from 'react';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { useI18n } from '../../i18n/I18nContext';
import { getActiveEnvironment, getActiveEnvironmentSignal } from '../../api/client';
import { DorisDraftDialog } from './DorisDraftDialog';

const descriptions = {
  example: 'ux.fromExample',
  history: 'ux.fromHistory',
  table: 'ux.fromTable',
  switch: 'ux.switchConsole',
  scope: 'ux.exitConsole',
} as const;

type Change = { source: keyof typeof descriptions; apply: () => void; target?: string; signal?: AbortSignal };
export type SwitchQuery = (apply: Change['apply'], source?: 'scope') => void;

// The page remounts on a scope change. Only the immediately following environment
// generation can receive a confirmed draft, even on a rapid A → B → A switch.
const transfers = new WeakMap<AbortSignal, QueryNote>();

export function useExplorerNote(allowDoris: boolean): QueryNoteRef {
  const signal = getActiveEnvironmentSignal();
  const note = useRef<QueryNote | undefined>(allowDoris && signal ? transfers.get(signal) : undefined);
  useEffect(() => {
    if (signal) transfers.delete(signal);
  }, [signal]);
  return note;
}

function changeWithDraft(note: QueryNote, apply: () => void, target: string) {
  const from = getActiveEnvironment();
  const previous = getActiveEnvironmentSignal();
  apply();
  // Logout uses the same guard but does not synchronously switch environments.
  const next = getActiveEnvironmentSignal();
  const to = getActiveEnvironment();
  if (!from || to !== target || from === to || !next || next === previous) return;
  transfers.set(next, {
    engine: 'doris', clusterId: '', sql: note.sql,
    origin: note.origin ?? {environment: from, clusterId: note.clusterId, database: note.previousDb ?? note.database},
  });
}

export function useQueryDraft(switchRef?: Ref<SwitchQuery>, active = true, initialAuthored = false, doris?: {note?: QueryNoteRef}) {
  const authored = useRef(initialAuthored);
  const { t } = useI18n();
  const [pending, setPending] = useState<Change>();
  // The shell calls the same synchronous 'scope' guard for logout and switching.
  // Only accept a destination during dispatch of the header select's own change.
  const switchingEnvironment = useRef<Event>();
  const watchEnvironment = !!doris && active;
  useEffect(() => {
    if (!watchEnvironment) return;
    const capture = (event: Event) => {
      if (event.target instanceof HTMLSelectElement && event.target.matches('[data-testid="header-env-switcher"]')) {
        switchingEnvironment.current = event;
      }
    };
    const clear = () => { switchingEnvironment.current = undefined; };
    window.addEventListener('change', capture, true);
    window.addEventListener('change', clear);
    return () => {
      window.removeEventListener('change', capture, true);
      window.removeEventListener('change', clear);
      clear();
    };
  }, [watchEnvironment]);
  const request = useCallback((source: Change['source'], apply: Change['apply']) => {
    if (!authored.current) return apply();
    const event = switchingEnvironment.current;
    const target = source === 'scope' && event?.eventPhase === Event.BUBBLING_PHASE && event.target instanceof HTMLSelectElement
      ? event.target.value : undefined;
    setPending({source, apply, target, signal: getActiveEnvironmentSignal()});
  }, []);

  // Only the mounted console may approve a change of cluster or explorer tab.
  useImperativeHandle(switchRef, () => (apply, source) => request(source ?? 'switch', apply), [request]);
  useEffect(() => {
    if (!active) setPending(current => current?.source === 'scope' ? current : undefined);
  }, [active]);
  useEffect(() => {
    const warn = (event: BeforeUnloadEvent) => {
      if (authored.current) {
        event.preventDefault();
        event.returnValue = '';
      }
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, []);

  const switching = pending?.source === 'switch' || pending?.source === 'scope';
  if (doris && pending?.source === 'scope') {
    const {target, signal, apply} = pending;
    const current = doris.note?.current;
    const stay = () => setPending(undefined);
    const canKeep = active && target && target !== getActiveEnvironment() && signal && !signal.aborted &&
      current?.engine === 'doris' && current.sql.trim() !== '';
    const keep = canKeep ? () => {
      stay();
      const draft = doris.note?.current;
      if (signal === getActiveEnvironmentSignal() && !signal.aborted && draft?.engine === 'doris' && draft.sql === current.sql) {
        changeWithDraft(draft, apply, target);
      }
    } : undefined;
    const dialog = createElement(DorisDraftDialog, {
      target, onStay: stay, onKeep: keep, onDiscard: () => { stay(); apply(); },
    });
    return {authored, request, dialog};
  }
  const dialog = pending && createElement(ConfirmDialog, {
    open: true,
    destructive: switching,
    title: t(pending.source === 'scope' ? 'ux.discardExplorer' : switching ? 'ux.discardQuery' : 'ux.replaceQuery'),
    description: t(descriptions[pending.source]),
    cancelLabel: t('common.cancel'),
    confirmLabel: t(pending.source === 'scope' ? 'ux.discardContinue' : switching ? 'ux.confirmSwitch' : 'ux.useQuery'),
    onCancel: () => setPending(undefined),
    onConfirm: () => {
      setPending(undefined);
      pending.apply();
    },
  });
  return {authored, request, dialog};
}


// Refresh may unmount a console. Keep only handwritten SQL and its context
// in the permission-scoped explorer, never query results or connection data.
export type QueryNote = {
  engine:'sql'|'doris'; clusterId:string; sql:string;
  database?:string; previousDb?:string; includeSystem?:boolean;
  origin?: { environment:string; clusterId:string; database?:string };
};
export type QueryNoteRef = {current:QueryNote|undefined};
