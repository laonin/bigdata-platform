import { createElement, useCallback, useEffect, useImperativeHandle, useRef, useState, type Ref } from 'react';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { useI18n } from '../../i18n/I18nContext';

const descriptions = {
  example: 'ux.fromExample',
  history: 'ux.fromHistory',
  table: 'ux.fromTable',
  switch: 'ux.switchConsole',
  scope: 'ux.exitConsole',
} as const;

type Change = { source: keyof typeof descriptions; apply: () => void };
export type SwitchQuery = (apply: Change['apply'], source?: 'scope') => void;

export function useQueryDraft(switchRef?: Ref<SwitchQuery>, active = true) {
  const authored = useRef(false);
  const { t } = useI18n();
  const [pending, setPending] = useState<Change>();
  const request = useCallback((source: Change['source'], apply: Change['apply']) => {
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
