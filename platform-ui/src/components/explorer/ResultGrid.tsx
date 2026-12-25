import React from 'react';
import { useI18n } from '../../i18n/I18nContext';

interface ResultGridProps {
  columns: string[];
  rows: Array<Record<string, string | null | undefined>>;
  binaryFlags?: Record<string, Record<string, boolean>>;
  rowkeyBinaryFlags?: Record<number, boolean>;
  onCellClick?: (rowIndex: number, column: string, value: string | null | undefined) => void;
  emptyText?: string;
  stickyFirstColumn?: boolean;
  testId?: string;
}

export const ResultGrid: React.FC<ResultGridProps> = ({
  columns,
  rows,
  binaryFlags,
  rowkeyBinaryFlags,
  onCellClick,
  emptyText,
  stickyFirstColumn = true,
  testId,
}) => {
  const { t } = useI18n();

  if (rows.length === 0) {
    return (
      <div
        data-testid={testId}
        className="rounded-2xl border border-dashed border-slate-300 dark:border-slate-700 py-10 px-4 text-center text-sm text-slate-500 dark:text-slate-400"
      >
        {emptyText || t('exp.s.noResults')}
      </div>
    );
  }

  return (
    <div
      data-testid={testId}
      className="rounded-2xl border border-slate-200 dark:border-slate-800 bg-white dark:bg-slate-900/70 overflow-hidden"
    >
      <div className="overflow-x-auto max-h-[540px]">
        <table className="w-full text-left border-collapse text-xs">
          <thead className="sticky top-0 z-10 bg-slate-100/95 dark:bg-slate-800/95 backdrop-blur border-b border-slate-200 dark:border-slate-700">
            <tr>
              {columns.map((col, idx) => (
                <th
                  key={col}
                  className={`px-3 py-2.5 font-mono font-semibold text-slate-700 dark:text-slate-200 whitespace-nowrap ${
                    stickyFirstColumn && idx === 0
                      ? 'sticky left-0 z-20 bg-slate-100/95 dark:bg-slate-800/95 border-r border-slate-200 dark:border-slate-700'
                      : ''
                  }`}
                >
                  {col}
                </th>
              ))}
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-100 dark:divide-slate-800/80">
            {rows.map((row, rIdx) => (
              <tr
                key={rIdx}
                className="hover:bg-sky-50/50 dark:hover:bg-slate-800/40 transition-colors"
              >
                {columns.map((col, cIdx) => {
                  const raw = row[col];
                  const isNull = raw === null || raw === undefined;
                  const isBin =
                    (cIdx === 0 && col === 'rowkey' && Boolean(rowkeyBinaryFlags?.[rIdx])) ||
                    Boolean(binaryFlags?.[String(rIdx)]?.[col]);
                  const interactive = Boolean(onCellClick) && !isNull;
                  return (
                    <td
                      key={col}
                      tabIndex={interactive ? 0 : undefined}
                      role={interactive ? 'button' : undefined}
                      onClick={() => interactive && onCellClick?.(rIdx, col, raw)}
                      onKeyDown={(e) => {
                        if (interactive && (e.key === 'Enter' || e.key === ' ')) {
                          e.preventDefault();
                          onCellClick?.(rIdx, col, raw);
                        }
                      }}
                      title={isNull ? 'null' : String(raw)}
                      className={`px-3 py-2 font-mono max-w-[280px] truncate align-top ${
                        stickyFirstColumn && cIdx === 0
                          ? 'sticky left-0 bg-white/95 dark:bg-slate-900/95 border-r border-slate-200/80 dark:border-slate-800 font-semibold text-slate-900 dark:text-cyan-200'
                          : 'text-slate-700 dark:text-slate-300'
                      } ${interactive ? 'cursor-pointer hover:text-sky-700 dark:hover:text-cyan-300' : ''}`}
                    >
                      {isNull ? (
                        <span className="italic text-slate-400 dark:text-slate-500">null</span>
                      ) : (
                        <span className="inline-flex items-center gap-1.5 max-w-full">
                          {isBin && (
                            <span className="shrink-0 px-1 py-0.2 rounded text-[9px] font-bold bg-amber-100 text-amber-700 dark:bg-amber-500/20 dark:text-amber-300">
                              {t('exp.h.binary')}
                            </span>
                          )}
                          <span className="truncate">{raw}</span>
                        </span>
                      )}
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
};
