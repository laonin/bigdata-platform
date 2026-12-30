import React, { useMemo, useState } from 'react';
import { Check, Copy, AlertTriangle } from 'lucide-react';
import { useI18n } from '../../i18n/I18nContext';

interface ValueViewerProps {
  text: string | null | undefined;
  format?: string;
  truncated?: boolean;
  originalBytes?: number;
  maxHeightClass?: string;
}

export const ValueViewer: React.FC<ValueViewerProps> = ({
  text,
  format = 'TEXT',
  truncated = false,
  originalBytes,
  maxHeightClass = 'max-h-72',
}) => {
  const { t } = useI18n();
  const [copied, setCopied] = useState(false);
  const [copyError,setCopyError]=useState(false);

  const formatted = useMemo(() => {
    if (text === null || text === undefined) return '';
    if (format === 'JSON' && !truncated) {
      try {
        return JSON.stringify(JSON.parse(text), null, 2);
      } catch {
        return text;
      }
    }
    return text;
  }, [text, format, truncated]);

  const badgeTone =
    format === 'JSON'
      ? 'bg-sky-50 text-sky-700 border-sky-200 dark:bg-sky-500/15 dark:text-cyan-300 dark:border-cyan-500/30'
      : format === 'BINARY'
        ? 'bg-amber-50 text-amber-700 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/30'
        : format === 'NULL'
          ? 'bg-slate-100 text-slate-500 border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700'
          : 'bg-emerald-50 text-emerald-700 border-emerald-200 dark:bg-emerald-500/15 dark:text-emerald-300 dark:border-emerald-500/30';

  const handleCopy = async () => {
    if (!formatted) return;
    setCopyError(false);
    try {
      await navigator.clipboard.writeText(formatted);
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch {
      setCopied(false);
      setCopyError(true);
    }
  };

  if (text === null || text === undefined || format === 'NULL') {
    return (
      <span className="inline-flex items-center px-2 py-0.5 rounded-md text-[11px] font-mono italic bg-slate-100 text-slate-500 border border-slate-200 dark:bg-slate-800 dark:text-slate-400 dark:border-slate-700">
        null
      </span>
    );
  }

  return (
    <div className="rounded-xl border border-slate-200 dark:border-slate-800 bg-slate-50/90 dark:bg-slate-950/80 overflow-hidden">
      <div className="flex items-center justify-between gap-2 px-3 py-1.5 border-b border-slate-200/80 dark:border-slate-800/80 bg-white/70 dark:bg-slate-900/70">
        <div className="flex items-center gap-2 min-w-0">
          <span className={`px-1.5 py-0.5 rounded text-[10px] font-mono font-semibold border ${badgeTone}`}>
            {format}
          </span>
          {originalBytes !== undefined && (
            <span className="text-[10px] font-mono text-slate-500 dark:text-slate-400 tabular-nums">
              {originalBytes.toLocaleString()} B
            </span>
          )}
          {truncated && (
            <span className="inline-flex items-center gap-1 text-[10px] font-medium text-amber-600 dark:text-amber-300">
              <AlertTriangle className="w-3 h-3" />
              {t('exp.k.truncated')}
            </span>
          )}
        </div>
        <button
          type="button"
          onClick={handleCopy} disabled={!formatted}
          className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md text-[11px] text-slate-600 hover:text-slate-900 hover:bg-slate-100 dark:text-slate-400 dark:hover:text-white dark:hover:bg-slate-800 transition"
        >
          {copied ? <Check className="w-3 h-3 text-emerald-500" /> : <Copy className="w-3 h-3" />}
          <span role="status">{copyError?t('exp.d.copyFailed'):copied?t('common.copied'):t('common.copy')}</span>
        </button>
      </div>
      <pre
        className={`p-3 text-xs font-mono leading-relaxed text-slate-800 dark:text-slate-200 whitespace-pre-wrap break-all overflow-auto ${maxHeightClass}`}
      >
        {formatted}
      </pre>
    </div>
  );
};
