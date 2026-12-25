import React, { useState } from 'react';
import { Copy, Check, Edit3, Eye } from 'lucide-react';
import type { ScriptViolation } from '../types/api';
import { useI18n } from '../i18n/I18nContext';

interface CodeViewerProps {
  code: string;
  language: 'groovy' | 'python' | 'sql';
  editable?: boolean;
  onChange?: (val: string) => void;
  violations?: ScriptViolation[];
  maxHeightClass?: string;
}

/**
 * Dual-theme syntax highlighter (GitHub-Light in Day Mode, One-Dark Pro in Night Mode).
 */
function highlightLine(line: string, lang: 'groovy' | 'python' | 'sql'): React.ReactNode {
  const trimmed = line.trim();
  if (
    (lang === 'groovy' && (trimmed.startsWith('//') || trimmed.startsWith('/*') || trimmed.startsWith('*'))) ||
    (lang === 'python' && (trimmed.startsWith('#') || trimmed.startsWith('"""'))) ||
    (lang === 'sql' && trimmed.startsWith('--'))
  ) {
    if (trimmed.includes('====') || trimmed.includes('@')) {
      return <span className="text-sky-600 dark:text-cyan-300 font-medium">{line}</span>;
    }
    return <span className="text-slate-400 dark:text-slate-500 italic">{line}</span>;
  }

  const tokenRegex =
    lang === 'groovy'
      ? /('[^']*'|"[^"]*"|\b(?:import|boolean|def|if|else|return|new|Map|List|String|Object|BigDecimal|RoundingMode|EventRow|LookupContext|WindowView|instanceof|null|true|false)\b|\b\d+(?:\.\d+)?\b)/g
      : lang === 'python'
        ? /('[^']*'|"[^"]*"|\b(?:from|import|def|if|else|elif|return|for|in|not|and|or|raise|None|True|False|Dict|List|Any|Decimal|ROUND_HALF_UP|CONFIG_HEADER)\b|\b\d+(?:\.\d+)?\b)/g
        : /('[^']*'|\b(?:WITH|SELECT|FROM|INNER|LEFT|JOIN|ON|WHERE|AND|OR|GROUP|ORDER|BY|AS|CAST|CASE|WHEN|THEN|ELSE|END|COALESCE|ROUND|FLOOR|SUM|COUNT|MIN|MAX|STDDEV_POP|VAR_POP|UPPER|CONCAT|CONCAT_WS|INSERT|INTO|VALUES|IS|NOT|NULL|LIMIT)\b|\b\d+(?:\.\d+)?\b)/gi;

  const parts: React.ReactNode[] = [];
  let lastIndex = 0;
  let match: RegExpExecArray | null;
  let key = 0;

  while ((match = tokenRegex.exec(line)) !== null) {
    if (match.index > lastIndex) {
      parts.push(<span key={key++}>{line.slice(lastIndex, match.index)}</span>);
    }
    const token = match[0];
    if (token.startsWith("'") || token.startsWith('"')) {
      parts.push(
        <span key={key++} className="text-emerald-700 dark:text-emerald-300">
          {token}
        </span>,
      );
    } else if (/^\d/.test(token)) {
      parts.push(
        <span key={key++} className="text-amber-700 dark:text-amber-300">
          {token}
        </span>,
      );
    } else {
      parts.push(
        <span key={key++} className="text-indigo-700 dark:text-sky-300 font-semibold">
          {token}
        </span>,
      );
    }
    lastIndex = match.index + token.length;
  }
  if (lastIndex < line.length) {
    parts.push(<span key={key++}>{line.slice(lastIndex)}</span>);
  }
  return parts.length > 0 ? parts : line;
}

export const CodeViewer: React.FC<CodeViewerProps> = ({
  code,
  language,
  editable = false,
  onChange,
  violations = [],
  maxHeightClass = 'max-h-[420px]',
}) => {
  const { t, formatNumber } = useI18n();
  const [editing, setEditing] = useState(false);
  const [copied, setCopied] = useState(false);

  const errorLines = new Map<number, ScriptViolation[]>();
  for (const v of violations) {
    if (v.language.toLowerCase() === language.toLowerCase()) {
      const existing = errorLines.get(v.lineNumber) || [];
      existing.push(v);
      errorLines.set(v.lineNumber, existing);
    }
  }

  const lines = (code || '').split(/\r?\n/);

  const handleCopy = async () => {
    try {
      await navigator.clipboard.writeText(code);
      setCopied(true);
      setTimeout(() => setCopied(false), 1800);
    } catch {
      // ignore clipboard errors
    }
  };

  const langBadgeTone =
    language === 'groovy'
      ? 'bg-sky-100 text-sky-700 border-sky-200 dark:bg-sky-500/15 dark:text-sky-300 dark:border-sky-500/30'
      : language === 'python'
        ? 'bg-amber-100 text-amber-800 border-amber-200 dark:bg-amber-500/15 dark:text-amber-300 dark:border-amber-500/30'
        : 'bg-indigo-100 text-indigo-700 border-indigo-200 dark:bg-indigo-500/15 dark:text-indigo-300 dark:border-indigo-500/30';

  return (
    <div className="rounded-xl border border-slate-200/90 dark:border-slate-700/80 bg-slate-50/95 dark:bg-[#0a101d] overflow-hidden min-w-0 shadow-inner">
      <div className="flex flex-wrap items-center justify-between gap-2 px-3.5 py-2 border-b border-slate-200/90 dark:border-slate-800 bg-slate-100/90 dark:bg-slate-900/90">
        <div className="flex items-center gap-2 text-xs text-slate-600 dark:text-slate-400 font-mono">
          <div className="hidden sm:flex items-center gap-1.5 mr-1">
            <span className="w-2.5 h-2.5 rounded-full bg-rose-400/80" />
            <span className="w-2.5 h-2.5 rounded-full bg-amber-400/80" />
            <span className="w-2.5 h-2.5 rounded-full bg-emerald-400/80" />
          </div>
          <span className={`uppercase tracking-wider px-2 py-0.5 rounded-md text-[11px] font-semibold border ${langBadgeTone}`}>
            {language}
          </span>
          <span className="text-slate-300 dark:text-slate-600">·</span>
          <span className="tabular-nums">{t('code.lines', { n: formatNumber(lines.length) })}</span>
          {errorLines.size > 0 && (
            <span className="px-2 py-0.5 rounded-md bg-rose-100 text-rose-700 border border-rose-200 dark:bg-rose-500/15 dark:text-rose-300 dark:border-rose-500/35 font-sans">
              {t('code.violations', { n: errorLines.size })}
            </span>
          )}
        </div>
        <div className="flex items-center gap-1.5">
          {editable && (
            <button
              type="button"
              onClick={() => setEditing((e) => !e)}
              className={`min-h-[34px] inline-flex items-center gap-1.5 px-2.5 rounded-lg text-xs font-medium border transition ${
                editing
                  ? 'bg-sky-100 text-sky-700 border-sky-300 dark:bg-sky-500/20 dark:text-sky-300 dark:border-sky-500/40'
                  : 'bg-white text-slate-700 border-slate-200 hover:bg-slate-50 dark:bg-slate-800 dark:text-slate-200 dark:border-slate-700 dark:hover:text-white'
              }`}
            >
              {editing ? <Eye className="w-3.5 h-3.5" /> : <Edit3 className="w-3.5 h-3.5" />}
              <span>{editing ? t('code.previewMode') : t('code.editMode')}</span>
            </button>
          )}
          <button
            type="button"
            onClick={handleCopy}
            className="min-h-[34px] inline-flex items-center gap-1 px-2.5 rounded-lg text-xs bg-white text-slate-700 border border-slate-200 hover:bg-slate-50 dark:bg-slate-800 dark:text-slate-200 dark:border-slate-700 dark:hover:text-white transition"
          >
            {copied ? (
              <Check className="w-3.5 h-3.5 text-emerald-600 dark:text-emerald-400" />
            ) : (
              <Copy className="w-3.5 h-3.5" />
            )}
            <span>{copied ? t('common.copied') : t('common.copy')}</span>
          </button>
        </div>
      </div>

      {editing && editable ? (
        <textarea
          value={code}
          onChange={(e) => onChange?.(e.target.value)}
          spellCheck={false}
          className={`w-full min-h-[320px] ${maxHeightClass} p-4 bg-white dark:bg-[#080d18] text-slate-900 dark:text-slate-100 font-mono text-xs leading-6 focus:outline-none focus:ring-2 focus:ring-sky-400/50 resize-y`}
        />
      ) : (
        <div className={`overflow-x-auto overflow-y-auto ${maxHeightClass} font-mono text-xs leading-6 py-2.5`}>
          {lines.map((line, idx) => {
            const lineNo = idx + 1;
            const lineErrors = errorLines.get(lineNo);
            return (
              <div
                key={lineNo}
                className={`flex px-3 min-w-max ${
                  lineErrors
                    ? 'bg-rose-100/80 dark:bg-rose-500/15 border-l-2 border-rose-500'
                    : 'hover:bg-slate-200/45 dark:hover:bg-slate-800/50'
                }`}
              >
                <span className="select-none w-9 shrink-0 text-right pr-3.5 text-slate-400 dark:text-slate-600 tabular-nums">
                  {lineNo}
                </span>
                <pre className="whitespace-pre text-slate-800 dark:text-slate-200">
                  {highlightLine(line, language)}
                  {lineErrors && (
                    <span className="ml-3 text-xs font-sans text-rose-700 dark:text-rose-200 bg-rose-100 dark:bg-rose-950/90 px-2 py-0.5 rounded border border-rose-300 dark:border-rose-500/40">
                      [{lineErrors[0].ruleCode}] {lineErrors[0].message}
                    </span>
                  )}
                </pre>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
};
