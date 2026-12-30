import {useRef,useState} from 'react';
import {useI18n} from '../../../i18n/I18nContext';
import {inspect} from './design';
import {copy} from './copy';
import {libraryCopy} from './libraryCopy';
import {endpoint,type Named} from './library';
import type {IntegrationProps} from './Integration';
import type {useDesignLibrary} from './useDesignLibrary';

interface Props{
  context:IntegrationProps;
  book:ReturnType<typeof useDesignLibrary>;
  ready:boolean;
}

export function DesignList({context,book,ready}:Props){
  const {locale,formatDateTime,t}=useI18n();
  const l=libraryCopy(locale),c=copy(locale);
  const [query,search]=useState('');
  const filter=useRef<HTMLInputElement>(null);
  const {assets,environment,error}=context;
  function describe(row:Named){
    const ends=(['input','output'] as const).map(role=>{
      const p=row[role];
      const {asset,reason}=endpoint(p,role,assets,environment);
      const label='#'+p?.id+(asset?' '+asset.datasourceName:'');
      const text=reason && c(role==='input'?'source':'target')+' · '+l(reason)+
        (reason==='changedVersion'?' v'+p?.version+' → v'+asset?.version:'');
      return {label,text,code:asset?.datasourceCode};
    });
    const issue=inspect(row,assets,environment).issue;
    const problems=ends.map(end=>end.text).filter(Boolean);
    if(!problems.length&&issue)problems.push(c(issue));
    return {row,ends,problems};
  }
  const matches=ready?book.rows.map(describe).filter(({row,ends})=>
    [book.title(row),...ends.flatMap(end=>[end.label,end.code])].join(' ').toLowerCase().includes(query.toLowerCase().trim())):[];
  return <section id="stream-library" className="stream-library" hidden={!book.expanded} aria-label={l('library')}>
    <div className="stream-find">
      <input type="search" ref={filter} aria-label={l('filter')} placeholder={l('filter')} value={query}
        onChange={e=>search(e.target.value)} data-testid="stream-search"/>
      {query&&<button type="button" className="ops-link" onClick={()=>{search('');filter.current?.focus()}}>{l('clear')}</button>}
      {ready&&<span role="status">{matches.length} / {book.rows.length}</span>}
    </div>
    {!ready?<p>{error?c('loadingError'):t('common.loading')}</p>:!matches.length?<p>{l('none')}</p>:
      <div className="stream-entries">
        <div className="stream-columns" aria-hidden="true">
          <span>{l('name')}</span><span>{l('route')}</span><span>{l('check')}</span><span>{l('updated')}</span>
        </div>
        {matches.map(({row,ends,problems})=><button type="button" key={row.id} className="stream-entry"
          data-testid="stream-row" aria-current={book.base?.id===row.id&&!book.stale?'true':undefined}
          disabled={book.saving} onClick={()=>book.switchTo(row.id)}>
          <strong>{book.title(row)}{book.base?.id===row.id && <small> · {l(book.stale?'later':'active')}</small>}</strong>
          <span>{ends[0].label} → {ends[1].label}</span>
          <span className={problems.length?'stream-problem':''}>{problems.length?problems.map(text=><span className="block" key={text}>{text}</span>):l('valid')}</span>
          <small>r{row.revision} · {formatDateTime(row.changed)}</small>
        </button>)}
      </div>}
  </section>;
}
