import { useRef } from 'react';
import { createPortal } from 'react-dom';
import { useModalBehavior } from '../../hooks/useModalBehavior';
import { useI18n } from '../../i18n/I18nContext';
import { dorisCopy } from './dorisCopy';

interface Props {
  onStay: () => void;
  onKeep?: () => void;
  onDiscard: () => void;
  target?: string;
}

export function DorisDraftDialog({onStay, onKeep, onDiscard, target}: Props) {
  const {t, locale} = useI18n();
  const copy = dorisCopy[locale];
  const stay = useRef<HTMLButtonElement>(null);
  const dialog = useModalBehavior(true, onStay, {
    initialFocusRef: stay,
    returnFocusSelector: '[data-testid="header-env-switcher"]',
  });
  const button = 'min-h-[44px] px-4 py-2.5 rounded-xl text-sm font-semibold focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-sky-500';

  // The mobile More drawer (z-index 80) can be the trigger for sign-out.
  return createPortal(
    <div role="dialog" aria-modal="true" aria-labelledby="draft-title" aria-describedby="draft-details"
      data-testid="confirm-dialog-overlay" onClick={onStay}
      className="fixed inset-0 !mt-0 z-[90] bg-slate-900/50 dark:bg-black/70 backdrop-blur-sm flex items-end sm:items-center justify-center sm:p-4">
      <div ref={dialog} onClick={event => event.stopPropagation()}
        className="w-full sm:max-w-md max-h-[90dvh] overflow-y-auto bg-white dark:bg-slate-900 border-t sm:border border-slate-200 dark:border-slate-700 rounded-t-3xl sm:rounded-2xl p-5 sm:p-6 shadow-2xl safe-bottom">
        <h2 id="draft-title" className="text-base font-semibold text-slate-900 dark:text-slate-100">{copy.title}</h2>
        <p id="draft-details" className="text-sm text-slate-600 dark:text-slate-300 mt-2 leading-relaxed break-words">
          {target && <strong className="block mb-1">{t('env.selectAria')} → <bdi className="font-mono">{target}</bdi></strong>}
          {onKeep ? copy.warning : t('ux.exitConsole')}
        </p>
        <div className="flex flex-col gap-3 mt-5">
          <button type="button" ref={stay} data-testid="confirm-dialog-cancel" onClick={onStay}
            className={button + ' bg-sky-700 hover:bg-sky-800 text-white'}>{copy.stay}</button>
          {onKeep && <button type="button" data-testid="keep-doris-draft" onClick={onKeep}
            className={button + ' border border-sky-500 text-sky-800 hover:bg-sky-50 dark:text-sky-200 dark:hover:bg-sky-950'}>{copy.keep}</button>}
          <button type="button" data-testid="confirm-dialog-confirm" onClick={onDiscard}
            className={button + ' text-rose-700 hover:bg-rose-50 dark:text-rose-300 dark:hover:bg-rose-950'}>
            {target ? copy.discard : t('ux.discardContinue')}
          </button>
        </div>
      </div>
    </div>, document.body,
  );
}
