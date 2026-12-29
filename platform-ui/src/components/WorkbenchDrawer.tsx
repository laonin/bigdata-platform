import { X } from 'lucide-react';
import { createPortal } from 'react-dom';
import { type ReactNode } from 'react';
import { useI18n } from '../i18n/I18nContext';
import { useModalBehavior } from '../hooks/useModalBehavior';

/** 工作台共用側欄。沿用平臺的焦點圈選與 Escape 復原。 */
export function WorkbenchDrawer({title, children, close, wide = false}: {
  title: string; children: ReactNode; close: () => void; wide?: boolean;
}) {
  const ref = useModalBehavior(true, close);
  const { t } = useI18n();
  return createPortal(
    <div className="fixed inset-0 z-50 flex justify-end bg-slate-950/40 backdrop-blur-sm" onMouseDown={e => {
      if (e.currentTarget === e.target) close();
    }}>
      <div role="dialog" aria-modal="true" aria-label={title} ref={ref}
        className={'bd-work w-full shadow-2xl h-full overflow-y-auto bg-white dark:bg-slate-950 ' + (wide ? 'max-w-5xl' : 'max-w-2xl')}>
        <header className="sticky top-0 z-20 flex items-center justify-between bg-white dark:bg-slate-950 border-b border-slate-200 dark:border-slate-800 p-4">
          <h2 className="truncate font-bold text-base">{title}</h2>
          <button className="bd-btn" aria-label={t('common.close')} onClick={close}><X size={16}/></button>
        </header>
        <div className="space-y-4 p-4">{children}</div>
      </div>
    </div>, document.body,
  );
}
