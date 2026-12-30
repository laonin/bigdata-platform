import { createElement, useCallback, useEffect, useImperativeHandle, useRef, useState, type Ref } from 'react';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { useI18n } from '../../i18n/I18nContext';
import { getActiveEnvironment, getActiveEnvironmentSignal } from '../../api/client';
import { dorisCopy } from './dorisCopy';

const descriptions = {
  example: 'ux.fromExample',
  history: 'ux.fromHistory',
  table: 'ux.fromTable',
  switch: 'ux.switchConsole',
  scope: 'ux.exitConsole',
} as const;

type Change = { source: keyof typeof descriptions; apply: () => void };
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

function changeWithDraft(note: QueryNote, apply: () => void) {
  const from = getActiveEnvironment();
  const previous = getActiveEnvironmentSignal();
  apply();
  // Logout uses the same guard but does not synchronously switch environments.
  const next = getActiveEnvironmentSignal();
  const to = getActiveEnvironment();
  if (!from || !to || from === to || !next || next === previous) return;
  transfers.set(next, {
    engine: 'doris', clusterId: '', sql: note.sql,
    origin: note.origin ?? {environment: from, clusterId: note.clusterId, database: note.previousDb ?? note.database},
  });
}

export function useQueryDraft(switchRef?: Ref<SwitchQuery>, active = true, initialAuthored = false, note?: QueryNoteRef) {
  const authored = useRef(initialAuthored);
  const { t, locale } = useI18n();
  const copy = dorisCopy[locale];
  const [keep, setKeep] = useState(false);
  const [pending, setPending] = useState<Change>();
  const request = useCallback((source: Change['source'], apply: Change['apply']) => {
    setKeep(false);
    if (authored.current) setPending({source, apply});
    else apply();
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
  const transfer = pending?.source === 'scope' && active && note?.current?.engine === 'doris';
  const dialog = pending && createElement(ConfirmDialog, {
    open: true,
    destructive: switching && !(transfer && keep),
    title: transfer ? copy.title : t(pending.source === 'scope' ? 'ux.discardExplorer' : switching ? 'ux.discardQuery' : 'ux.replaceQuery'),
    description: transfer ? createElement('span', null, copy.warning,
      createElement('label', {className:'mt-3 flex items-center gap-2 min-h-[44px] cursor-pointer font-semibold'},
        createElement('input', {type:'checkbox', 'data-testid':'keep-doris-draft', checked:keep,
          onChange:()=>setKeep(value=>!value)}), copy.keep)) : t(descriptions[pending.source]),
    cancelLabel: t('common.cancel'),
    confirmLabel: transfer && keep ? copy.proceed : t(pending.source === 'scope' ? 'ux.discardContinue' : switching ? 'ux.confirmSwitch' : 'ux.useQuery'),
    onCancel: () => setPending(undefined),
    onConfirm: () => {
      setPending(undefined);
      if (transfer && keep && note.current) changeWithDraft(note.current, pending.apply);
      else pending.apply();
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
