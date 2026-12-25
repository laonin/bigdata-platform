import React from 'react';
import { CheckCircle2, AlertTriangle, Info, X } from 'lucide-react';
import { useI18n } from '../i18n/I18nContext';

export interface ToastMessage {
  id: string;
  type: 'success' | 'error' | 'info';
  title: string;
  detail?: string;
}

export const ToastContainer: React.FC<{
  toasts: ToastMessage[];
  onDismiss: (id: string) => void;
}> = ({ toasts, onDismiss }) => {
  const { t } = useI18n();
  if (toasts.length === 0) return null;

  return (
    <div
      className="fixed bottom-24 md:bottom-5 left-4 right-4 md:left-auto md:right-5 z-50 flex flex-col gap-2.5 md:max-w-md pointer-events-none"
      aria-live="polite"
    >
      {toasts.map((item) => {
        const tone =
          item.type === 'success'
            ? 'border-emerald-300/80 bg-white/95 text-emerald-950 dark:border-emerald-500/40 dark:bg-emerald-950/90 dark:text-emerald-100'
            : item.type === 'error'
              ? 'border-rose-300/80 bg-white/95 text-rose-950 dark:border-rose-500/45 dark:bg-rose-950/90 dark:text-rose-100'
              : 'border-sky-300/80 bg-white/95 text-sky-950 dark:border-sky-500/40 dark:bg-slate-900/95 dark:text-sky-100';

        const iconTone =
          item.type === 'success'
            ? 'text-emerald-600 dark:text-emerald-400'
            : item.type === 'error'
              ? 'text-rose-600 dark:text-rose-400'
              : 'text-sky-600 dark:text-sky-400';

        const Icon = item.type === 'success' ? CheckCircle2 : item.type === 'error' ? AlertTriangle : Info;
        return (
          <div
            key={item.id}
            className={`toast-enter pointer-events-auto flex items-start gap-3 rounded-2xl border px-4 py-3 shadow-xl backdrop-blur-md ${tone}`}
          >
            <Icon className={`w-5 h-5 mt-0.5 shrink-0 ${iconTone}`} />
            <div className="flex-1 min-w-0">
              <div className="text-sm font-semibold break-words">{item.title}</div>
              {item.detail && <div className="text-xs opacity-85 mt-0.5 break-words">{item.detail}</div>}
            </div>
            <button
              type="button"
              onClick={() => onDismiss(item.id)}
              className="opacity-70 hover:opacity-100 transition p-1 -mr-1 rounded-lg min-w-[32px] min-h-[32px] flex items-center justify-center"
              aria-label={t('common.dismiss')}
            >
              <X className="w-4 h-4" />
            </button>
          </div>
        );
      })}
    </div>
  );
};
