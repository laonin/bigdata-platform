import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Sparkles } from 'lucide-react';
import { useI18n } from '../../i18n/I18nContext';
import {
  computeSqlCompletions,
  type SqlCompletionCatalog,
  type SqlSuggestionItem,
  type SqlSuggestionKind,
} from '../../utils/dorisSqlEditor';

interface DorisSqlCodeEditorProps {
  value: string;
  onChange: (nextValue: string) => void;
  onRunShortcut: (selectionStart?: number, selectionEnd?: number) => void;
  onSelectionChange: (selectionStart: number, selectionEnd: number) => void;
  catalog: SqlCompletionCatalog;
  onRequestPrefetchDb?: (dbName: string) => void;
  onReferencedTablesChange?: (tables: Array<{ database: string; table: string }>) => void;
  autocompleteEnabled: boolean;
  placeholder?: string;
  testId?: string;
}

const KIND_STYLES: Record<SqlSuggestionKind, string> = {
  COLUMN:
    'bg-emerald-100 text-emerald-800 dark:bg-emerald-500/20 dark:text-emerald-300',
  TABLE:
    'bg-amber-100 text-amber-800 dark:bg-amber-500/20 dark:text-amber-300',
  DATABASE:
    'bg-sky-100 text-sky-800 dark:bg-sky-500/20 dark:text-sky-300',
  FUNCTION:
    'bg-violet-100 text-violet-800 dark:bg-violet-500/20 dark:text-violet-300',
  KEYWORD:
    'bg-slate-200 text-slate-700 dark:bg-slate-700 dark:text-slate-200',
};

const KIND_SHORT: Record<SqlSuggestionKind, string> = {
  COLUMN: 'COL',
  TABLE: 'TBL',
  DATABASE: 'DB',
  FUNCTION: 'FN',
  KEYWORD: 'SQL',
};

export const DorisSqlCodeEditor: React.FC<DorisSqlCodeEditorProps> = ({
  value,
  onChange,
  onRunShortcut,
  onSelectionChange,
  catalog,
  onRequestPrefetchDb,
  onReferencedTablesChange,
  autocompleteEnabled,
  placeholder,
  testId = 'doris-sql-editor',
}) => {
  const { t } = useI18n();
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
  const blurTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [cursorPos, setCursorPos] = useState<number>(value.length);
  const [hasRangeSelection, setHasRangeSelection] = useState<boolean>(false);
  const [menuOpen, setMenuOpen] = useState<boolean>(false);
  const [forceOpen, setForceOpen] = useState<boolean>(false);
  const [activeIndex, setActiveIndex] = useState<number>(0);

  useEffect(() => {
    return () => {
      if (blurTimerRef.current !== null) {
        clearTimeout(blurTimerRef.current);
      }
    };
  }, []);

  const completion = useMemo(() => {
    if ((!autocompleteEnabled && !forceOpen) || hasRangeSelection) {
      return {
        items: [] as SqlSuggestionItem[],
        replaceStart: cursorPos,
        replaceEnd: cursorPos,
        referencedTables: [] as Array<{ database: string; table: string }>,
      };
    }
    return computeSqlCompletions(value, cursorPos, catalog, forceOpen);
  }, [autocompleteEnabled, forceOpen, hasRangeSelection, value, cursorPos, catalog]);

  useEffect(() => {
    if (completion.prefetchDb && onRequestPrefetchDb) {
      onRequestPrefetchDb(completion.prefetchDb);
    }
  }, [completion.prefetchDb, onRequestPrefetchDb]);

  useEffect(() => {
    if (completion.referencedTables.length > 0 && onReferencedTablesChange) {
      onReferencedTablesChange(completion.referencedTables);
    }
  }, [completion.referencedTables, onReferencedTablesChange]);

  const visibleItems = menuOpen ? completion.items : [];

  useEffect(() => {
    setActiveIndex(0);
  }, [completion.replaceStart, completion.items.length]);

  const syncSelection = useCallback(
    (el: HTMLTextAreaElement | null | undefined) => {
      if (!el) return;
      const start = typeof el.selectionStart === 'number' ? el.selectionStart : value.length;
      const end = typeof el.selectionEnd === 'number' ? el.selectionEnd : start;
      setCursorPos(end);
      setHasRangeSelection(start !== end);
      onSelectionChange(start, end);
    },
    [onSelectionChange, value.length],
  );

  const applySuggestion = useCallback(
    (item: SqlSuggestionItem) => {
      const nextSql =
        value.slice(0, completion.replaceStart) +
        item.insertText +
        value.slice(completion.replaceEnd);
      const nextCursor =
        completion.replaceStart + item.insertText.length - (item.cursorBackOffset ?? 0);

      onChange(nextSql);
      setMenuOpen(false);
      setForceOpen(false);
      setCursorPos(nextCursor);
      setHasRangeSelection(false);
      onSelectionChange(nextCursor, nextCursor);

      const focusEditor = () => {
        const el = textareaRef.current;
        if (el && typeof el.setSelectionRange === 'function') {
          el.focus();
          el.setSelectionRange(nextCursor, nextCursor);
        }
      };
      if (typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function') {
        window.requestAnimationFrame(focusEditor);
      } else {
        focusEditor();
      }
    },
    [value, completion.replaceStart, completion.replaceEnd, onChange, onSelectionChange],
  );

  return (
    <div className="relative">
      <textarea
        ref={textareaRef}
        rows={6}
        value={value}
        onChange={(e) => {
          const next = e.target?.value ?? '';
          const pos = typeof e.target?.selectionStart === 'number' ? e.target.selectionStart : next.length;
          onChange(next);
          setCursorPos(pos);
          setHasRangeSelection(false);
          setForceOpen(false);
          setMenuOpen(autocompleteEnabled);
          onSelectionChange(pos, pos);
        }}
        onSelect={(e) => syncSelection(e.currentTarget)}
        onClick={(e) => syncSelection(e.currentTarget)}
        onKeyUp={(e) => {
          if (
            e.key !== 'ArrowDown' &&
            e.key !== 'ArrowUp' &&
            e.key !== 'Enter' &&
            e.key !== 'Tab' &&
            e.key !== 'Escape'
          ) {
            syncSelection(e.currentTarget);
          }
        }}
        onBlur={() => {
          if (blurTimerRef.current !== null) {
            clearTimeout(blurTimerRef.current);
          }
          blurTimerRef.current = setTimeout(() => {
            setMenuOpen(false);
            setForceOpen(false);
          }, 120);
        }}
        onKeyDown={(e) => {
          // Ctrl/Cmd + Enter always runs selected or cursor SQL immediately
          if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
            e.preventDefault();
            setMenuOpen(false);
            setForceOpen(false);
            const el = e.currentTarget;
            const start = typeof el?.selectionStart === 'number' ? el.selectionStart : undefined;
            const end = typeof el?.selectionEnd === 'number' ? el.selectionEnd : undefined;
            onRunShortcut(start, end);
            return;
          }

          // Ctrl + Space explicitly triggers SQL autocomplete menu at cursor
          if (e.ctrlKey && (e.key === ' ' || e.code === 'Space')) {
            e.preventDefault();
            syncSelection(e.currentTarget);
            setForceOpen(true);
            setMenuOpen(true);
            return;
          }

          if (visibleItems.length > 0) {
            if (e.key === 'ArrowDown') {
              e.preventDefault();
              setActiveIndex((prev) => (prev + 1) % visibleItems.length);
              return;
            }
            if (e.key === 'ArrowUp') {
              e.preventDefault();
              setActiveIndex((prev) => (prev - 1 + visibleItems.length) % visibleItems.length);
              return;
            }
            if (e.key === 'Tab' || (e.key === 'Enter' && !e.shiftKey)) {
              e.preventDefault();
              const chosen = visibleItems[activeIndex] ?? visibleItems[0];
              if (chosen) {
                applySuggestion(chosen);
              }
              return;
            }
            if (e.key === 'Escape') {
              e.preventDefault();
              if (typeof e.stopPropagation === 'function') {
                e.stopPropagation();
              }
              setMenuOpen(false);
              setForceOpen(false);
              return;
            }
          }
        }}
        placeholder={placeholder}
        data-testid={testId}
        spellCheck={false}
        autoCorrect="off"
        autoCapitalize="off"
        className="w-full p-3.5 rounded-xl bg-slate-50 dark:bg-slate-950 border border-slate-200 dark:border-slate-700 font-mono text-xs sm:text-sm text-slate-900 dark:text-slate-100 focus:outline-none focus:ring-2 focus:ring-amber-500/30"
      />

      {/* SQL Autocomplete / IntelliSense Popup */}
      {visibleItems.length > 0 && (
        <div
          role="listbox"
          aria-label={t('exp.d.autocompleteAria')}
          data-testid="doris-sql-autocomplete-popup"
          className="mt-1.5 rounded-xl border border-slate-200 dark:border-slate-700 bg-white dark:bg-slate-900 shadow-lg overflow-hidden z-30"
        >
          <div className="px-3 py-1.5 bg-slate-50/90 dark:bg-slate-800/80 border-b border-slate-200/80 dark:border-slate-800 flex flex-wrap items-center justify-between gap-2 text-[10px] text-slate-500 dark:text-slate-400">
            <span className="inline-flex items-center gap-1 font-medium">
              <Sparkles className="w-3 h-3 text-amber-500" />
              {t('exp.d.autocompleteTitle')}
            </span>
            <span className="font-mono">{t('exp.d.autocompleteKeysHint')}</span>
          </div>
          <div className="max-h-[210px] overflow-y-auto divide-y divide-slate-100 dark:divide-slate-800/70">
            {visibleItems.map((item, idx) => {
              const active = idx === activeIndex;
              return (
                <button
                  key={`${item.kind}:${item.label}`}
                  type="button"
                  role="option"
                  aria-selected={active}
                  data-testid={`doris-sql-suggestion-${idx}`}
                  onMouseDown={(e) => {
                    e.preventDefault();
                    applySuggestion(item);
                  }}
                  onMouseEnter={() => setActiveIndex(idx)}
                  className={`w-full px-3 py-1.5 text-left flex items-center justify-between gap-3 text-xs transition ${
                    active
                      ? 'bg-amber-50 dark:bg-amber-500/15 text-slate-900 dark:text-white'
                      : 'hover:bg-slate-50 dark:hover:bg-slate-800/60 text-slate-700 dark:text-slate-200'
                  }`}
                >
                  <span className="inline-flex items-center gap-2 min-w-0">
                    <span
                      className={`shrink-0 px-1.5 py-0.5 rounded text-[9px] font-mono font-bold ${KIND_STYLES[item.kind]}`}
                    >
                      {KIND_SHORT[item.kind]}
                    </span>
                    <span className="font-mono font-semibold truncate">{item.label}</span>
                  </span>
                  {item.detail && (
                    <span className="text-[11px] font-mono text-slate-400 dark:text-slate-500 truncate max-w-[48%] shrink-0">
                      {item.detail}
                    </span>
                  )}
                </button>
              );
            })}
          </div>
        </div>
      )}
    </div>
  );
};
