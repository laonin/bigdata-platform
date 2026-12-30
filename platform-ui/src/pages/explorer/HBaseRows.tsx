import {useLayoutEffect, useState} from 'react';
import {ChevronDown, ChevronRight} from 'lucide-react';
import type {HBaseRowPageResponse} from '../../types/api';
import {useI18n} from '../../i18n/I18nContext';
import {hbaseCopy, visibleColumns} from './hbaseDisplay';
import './hbaseRows.css';

interface Props {
  page: HBaseRowPageResponse | null;
  family: string;
  emptyText: string;
  onOpen: (index: number, column: string) => void;
}

export function HBaseRows({page, family, emptyText, onOpen}: Props) {
  const {t, locale} = useI18n();
  const copy = hbaseCopy[locale];
  const [expanded, setExpanded] = useState<number>();
  useLayoutEffect(()=>setExpanded(undefined),[page]);
  if (!page?.rows.length) return <div data-testid="hbase-rows-grid" className="py-8 text-center bd-muted">{emptyText}</div>;
  const columns = visibleColumns(page.columns, family);
  const fields = ['rowkey', ...columns];
  return <>
    {family && !columns.length && <p role="status" data-testid="hbase-empty-family" className="text-sm">{copy.absent}</p>}
    <div className="hb-results" data-testid="hbase-rows-grid">
      <table>
        <thead><tr>{fields.map(col=><th scope="col" key={col}>{col}</th>)}</tr></thead>
        <tbody>
          {page.rows.map((row,i) => {
            const open = expanded === i;
            return <tr key={i} data-expanded={open}>
              {columns.length > 0 && <th scope="row" className="hb-fold">
                <button type="button" aria-expanded={open} data-testid={'hbase-toggle-'+i}
                  aria-label={(open ? copy.collapse : copy.expand)+' · '+(i+1)}
                  onClick={()=>setExpanded(open ? undefined : i)}>
                  {open ? <ChevronDown size={18}/> : <ChevronRight size={18}/>}
                </button>
              </th>}
              {fields.map(col => {
                const key = col === 'rowkey';
                const cell = key ? undefined : row.cells[col];
                const text = key ? row.rowkey : cell?.value;
                const binary = key ? row.rowkeyBinary : cell?.binary;
                const label = text === undefined ? copy.missing : text === '' ? copy.empty :
                  !text.trim() ? copy.spaces : undefined;
                const show = () => onOpen(i,col);
                return <td key={col} title={text} data-key={key}
                  role={text !== undefined ? 'button' : undefined} tabIndex={text !== undefined ? 0 : undefined}
                  onClick={text !== undefined ? show : undefined}
                  onKeyDown={e=>{
                    if (text !== undefined && (e.key==='Enter'||e.key===' ')) {
                      e.preventDefault();
                      show();
                    }
                  }}>
                  <span className="hb-field">{col}</span>
                  <span className="hb-value">
                    {binary && <b>{t('exp.h.binary')}</b>}
                    {cell?.truncated && <b>{t('exp.k.truncated')}</b>}
                    {label ? <em>{label}{cell && ' · '+cell.originalBytes+' B'}</em> : <span>{text}</span>}
                  </span>
                </td>;
              })}
            </tr>;
          })}
        </tbody>
      </table>
    </div>
  </>;
}
