import React, {useLayoutEffect, useMemo, useRef, useState} from 'react';
import type {ComputeJob} from '../types/api';
import {useI18n} from '../i18n/I18nContext';
import {jobState, jobStateKey} from '../utils/jobSearch';
import {
  findFirstSubstringMatch,
  findMatchingLineIndices,
  nextSearchMatchLine,
  resolveLogProvenance,
  type LogProvenance,
} from './jobLogSearch';

const size=20;
// In a long class name, the diagnostic part is the Exception suffix.
const errorPattern=/\b(?:error|fatal|failed|failure|caused by)\b|exception\b|錯誤|错误|失敗|失败|エラー|例外/i;
const tailCopy={
  'zh-TW':{follow:'更新時跟到末行',pause:'停止跟隨末行'},
  'zh-CN':{follow:'更新时跟到末行',pause:'停止跟随末行'},
  en:{follow:'Follow end on refresh',pause:'Stop following end'},
  ja:{follow:'更新時に末尾を表示',pause:'末尾の追従を停止'},
};
const scopeHint={
  'zh-TW':'摘要未標明所屬執行。',
  'zh-CN':'摘要未标明所属执行。',
  en:'The excerpt does not identify the attempt.',
  ja:'抜粋には実行 ID がありません。',
};
const logCopy={
  'zh-TW':{
    attemptBadge:'執行歸屬',
    attemptDetail:(id:number,no?:number|null)=>`歸屬於執行 #${id}${no!=null?`（第 ${no} 次嘗試）`:''}`,
    jobSummaryBadge:'作業層摘要',
    searchPlaceholder:'跨分段搜尋關鍵字（支援中/日/英）',
    searchLabel:'跨分段搜尋日誌',
    prevMatch:'上一筆符合',
    nextMatch:'下一筆符合',
    clearSearch:'清除搜尋',
  },
  'zh-CN':{
    attemptBadge:'执行归属',
    attemptDetail:(id:number,no?:number|null)=>`归属于执行 #${id}${no!=null?`（第 ${no} 次尝试）`:''}`,
    jobSummaryBadge:'作业层摘要',
    searchPlaceholder:'跨分段搜索关键字（支持中/日/英）',
    searchLabel:'跨分段搜索日志',
    prevMatch:'上一条匹配',
    nextMatch:'下一条匹配',
    clearSearch:'清除搜索',
  },
  en:{
    attemptBadge:'Attempt log',
    attemptDetail:(id:number,no?:number|null)=>`Attributed to attempt #${id}${no!=null?` (run #${no})`:''}`,
    jobSummaryBadge:'Job summary',
    searchPlaceholder:'Search across all segments…',
    searchLabel:'Search log across all segments',
    prevMatch:'Previous match',
    nextMatch:'Next match',
    clearSearch:'Clear search',
  },
  ja:{
    attemptBadge:'実行ログ',
    attemptDetail:(id:number,no?:number|null)=>`実行 #${id}${no!=null?`（第 ${no} 回）`:''}に帰属`,
    jobSummaryBadge:'ジョブ要約',
    searchPlaceholder:'全セグメントを横断検索…',
    searchLabel:'全セグメントからログ検索',
    prevMatch:'前の一致',
    nextMatch:'次の一致',
    clearSearch:'検索をクリア',
  },
};

// The job API supplies one error excerpt, not a historical Flink log stream.
// A manual refresh hides the old detail while the list is re-authorized.
// Keep one in-memory reading position on its owner, never render a cached excerpt.
type Reading = {
  start:number;
  target?:number;
  following:boolean;
  searchQuery:string;
  hitMode?:'error'|'search';
};
export function useJobReading(job:ComputeJob|undefined,environment:string) {
  const attempt=job?.activeAttemptId;
  const message=job && jobState(job)==='FAILED' ? job.errorMessage?.trim() ? job.errorMessage : '' : '';
  const scope=JSON.stringify([environment,job?.environmentId,job?.id,attempt,job?.flinkJobId]);
  const empty=():Reading=>({start:0,following:false,searchQuery:''});
  const [snapshot,setSnapshot]=useState(()=>({scope,message,reading:empty(),offset:{top:0}}));
  if(snapshot.scope!==scope || snapshot.message!==message){
    // The API has no stable line IDs. Only append-only changes with an
    // identified attempt can keep the old page, marker, search query and follow preference.
    const append=scope===snapshot.scope && attempt!=null && snapshot.message.length>0 &&
      message.startsWith(snapshot.message);
    setSnapshot(append ? {...snapshot,message} : {scope,message,reading:empty(),offset:{top:0}});
  }
  const update=(reading:Reading)=>setSnapshot(prev=>prev===snapshot?{...prev,reading}:prev);
  return {reading:snapshot.reading,offset:snapshot.offset,update};
}
type Reader = ReturnType<typeof useJobReading>;

function Excerpt({
  message,
  hasAttempt,
  attemptId,
  attemptNo,
  provenance,
  reader,
}:{
  message:string;
  hasAttempt:boolean;
  attemptId?:number|null;
  attemptNo?:number|null;
  provenance:LogProvenance;
  reader:Reader;
}) {
  const {t,locale}=useI18n();
  const lines=useMemo(()=>message.split(/\r\n?|\n/),[message]);
  const errors=useMemo(()=>lines.flatMap((line,i)=>errorPattern.test(line)?[i]:[]),[lines]);
  const {reading:{following,target,start:manualStart,searchQuery,hitMode},offset,update}=reader;
  const trimmedSearch=searchQuery.trim();
  const searchMatches=useMemo(()=>findMatchingLineIndices(lines,trimmedSearch),[lines,trimmedSearch]);
  const start=following ? Math.floor((lines.length-1)/size)*size : manualStart;
  const tail=tailCopy[locale];
  const copy=logCopy[locale];
  const pane=useRef<HTMLDivElement>(null);
  const end=Math.min(start+size,lines.length);
  useLayoutEffect(()=>{
    const box=pane.current;
    if(!box)return;
    box.scrollTop=following?box.scrollHeight:offset.top;
  },[message,offset,following]);
  function show(from:number,line?:number,mode?:'error'|'search',nextQuery=searchQuery) {
    offset.top=0;
    update({start:from,target:line,following:false,searchQuery:nextQuery,hitMode:line!=null?mode:undefined});
    requestAnimationFrame(()=>{
      const box=pane.current;
      if(!box)return;
      const mark=box.querySelector<HTMLElement>('mark');
      box.scrollTop=mark?.offsetTop??0;
      // The first wrapped segment of a line may be many screens above its error or search hit.
      const hit=mark?.querySelector('[data-job-hit]')?.getBoundingClientRect();
      if(hit){
        const top=box.getBoundingClientRect().top+box.clientTop;
        if(hit.bottom>top+box.clientHeight || hit.top<top){
          box.scrollTop+=hit.top-top-box.clientHeight/3;
        }
      }
      box.parentElement?.scrollIntoView({block:'center'});
      const diagHeader=box.closest('.job-diagnostic')?.querySelector<HTMLElement>(':scope > header');
      const excerptTop=box.parentElement?.getBoundingClientRect().top;
      const headerBottom=diagHeader?.getBoundingClientRect().bottom;
      if(excerptTop!=null && headerBottom!=null && excerptTop<headerBottom){
        const column=box.closest<HTMLElement>('.app-canvas > .flex-1');
        const outer=column && /^(auto|scroll)$/.test(getComputedStyle(column).overflowY) ? column : window;
        outer.scrollBy(0,excerptTop-headerBottom-4);
      }
      (mark??box).focus({preventScroll:true});
    });
  }
  const next=errors.find(i=>i>(target??start-1))??errors[0];
  const activeSearchIndex=hitMode==='search' && target!=null ? searchMatches.indexOf(target) : -1;
  const jumpSearch=(direction:1|-1)=>{
    const line=nextSearchMatchLine(searchMatches,hitMode==='search'?target:undefined,start,size,direction);
    if(line==null)return;
    show(Math.floor(line/size)*size,line,'search');
  };
  const clearSearch=()=>{
    update({
      start,
      target:hitMode==='search'?undefined:target,
      following,
      searchQuery:'',
      hitMode:hitMode==='search'?undefined:hitMode,
    });
  };
  return <div className="job-excerpt">
    <div className="excerpt-status">
      <p role="status">{t('ux.jobExcerpt')} · {start+1}–{end} / {lines.length}</p>
      {hasAttempt && <button type="button" data-testid="job-log-follow" aria-pressed={following}
        onClick={()=>update({start,target,following:!following,searchQuery,hitMode})}>{following?tail.pause:tail.follow}</button>}
    </div>
    {hasAttempt ? (
      <p data-job-scope="" data-provenance={provenance} data-testid="job-log-provenance" className="bd-muted excerpt-provenance">
        <span className="excerpt-badge" data-provenance={provenance}>
          {provenance==='attempt'?copy.attemptBadge:copy.jobSummaryBadge}
        </span>{' '}
        {provenance==='attempt' && attemptId!=null ? copy.attemptDetail(attemptId,attemptNo) : scopeHint[locale]}
      </p>
    ) : (
      <p data-provenance="job-summary" data-testid="job-log-provenance" className="bd-muted excerpt-provenance">
        <span className="excerpt-badge" data-provenance="job-summary">{copy.jobSummaryBadge}</span>{' '}
        {scopeHint[locale]}
      </p>
    )}
    <div className="excerpt-tools">
      <button type="button" data-testid="job-log-prev" disabled={!start} onClick={()=>show(start-size)}>{t('ux.jobPrev')}</button>
      <button type="button" data-testid="job-log-next" disabled={end===lines.length} onClick={()=>show(end)}>{t('ux.jobNext')}</button>
      <button type="button" data-testid="job-error-jump" disabled={!errors.length}
        onClick={()=>show(Math.floor(next/size)*size,next,'error')}>{t('ux.jobJump')} ({errors.length})</button>
    </div>
    <div className="excerpt-search">
      <input
        type="search"
        data-testid="job-log-search"
        aria-label={copy.searchLabel}
        placeholder={copy.searchPlaceholder}
        value={searchQuery}
        onChange={e=>{
          const nextValue=e.target.value;
          update({
            start,
            target:hitMode==='search'?undefined:target,
            following,
            searchQuery:nextValue,
            hitMode:hitMode==='search'?undefined:hitMode,
          });
        }}
        onKeyDown={e=>{
          if(e.key==='Enter'){
            e.preventDefault();
            jumpSearch(e.shiftKey?-1:1);
          } else if(e.key==='Escape' && searchQuery){
            e.preventDefault();
            e.stopPropagation();
            clearSearch();
          }
        }}
      />
      {trimmedSearch && <>
        <span role="status" className="bd-muted excerpt-search-count" data-testid="job-log-search-count">
          {activeSearchIndex>=0?`${activeSearchIndex+1} / ${searchMatches.length}`:`0 / ${searchMatches.length}`}
        </span>
        <button type="button" data-testid="job-log-search-prev" aria-label={copy.prevMatch} title={copy.prevMatch}
          disabled={!searchMatches.length} onClick={()=>jumpSearch(-1)}>↑</button>
        <button type="button" data-testid="job-log-search-next" aria-label={copy.nextMatch} title={copy.nextMatch}
          disabled={!searchMatches.length} onClick={()=>jumpSearch(1)}>↓</button>
        <button type="button" data-testid="job-log-search-clear" aria-label={copy.clearSearch} title={copy.clearSearch}
          onClick={clearSearch}>×</button>
      </>}
    </div>
    <div className="excerpt-lines" ref={pane} tabIndex={0} role="region" aria-label={t('ux.jobExcerpt')}
      onScroll={e=>{
        const box=e.currentTarget;
        offset.top=box.scrollTop;
        if(following && box.scrollHeight-box.clientHeight-box.scrollTop>1){
          update({start,target,following:false,searchQuery,hitMode});
        }
      }}>
      {lines.slice(start,end).map((line,i)=>{
        const index=start+i;
        const isTarget=index===target;
        const Tag=isTarget?'mark':'div';
        let hitIndex=-1;
        let hitLen=0;
        if(isTarget){
          if(hitMode==='search' && trimmedSearch){
            const m=findFirstSubstringMatch(line,trimmedSearch);
            if(m){hitIndex=m.index;hitLen=m.length;}
          } else {
            const m=errorPattern.exec(line);
            if(m){hitIndex=m.index;hitLen=m[0].length;}
          }
        }
        const passiveSearch=!isTarget && trimmedSearch ? findFirstSubstringMatch(line,trimmedSearch) : null;
        return <Tag key={index} tabIndex={-1} data-line={index+1}>
          <span>{index+1}</span>
          <code>
            {hitIndex>=0 ? (
              <>{line.slice(0,hitIndex)}<strong data-job-hit="">{line.slice(hitIndex,hitIndex+hitLen)}</strong>{line.slice(hitIndex+hitLen)}</>
            ) : passiveSearch ? (
              <>{line.slice(0,passiveSearch.index)}<span data-job-search-match="">{line.slice(passiveSearch.index,passiveSearch.index+passiveSearch.length)}</span>{line.slice(passiveSearch.index+passiveSearch.length)}</>
            ) : line}
          </code>
        </Tag>;
      })}
    </div>
  </div>;
}

export function JobDiagnostic({job,environment,reader,back}:{job:ComputeJob;environment:string;reader:Reader;back:()=>void}) {
  const {t}=useI18n();
  const status=jobState(job);
  const message=status==='FAILED'?job.errorMessage:null;
  const provenance=resolveLogProvenance(job);
  return <section className="job-diagnostic" data-testid="job-diagnostic">
    <header data-testid="job-identity">
      <strong>{t('env.label')} {environment} · #{job.id} · {job.jobCode}
        {job.activeAttemptId!=null && ' · '+t('ux.jobAttempt')+' #'+job.activeAttemptId}
        {job.attemptNo!=null && ' (#'+job.attemptNo+')'} · {t(jobStateKey(status))}</strong>
      <button type="button" data-testid="job-back" onClick={back}>↑ {t('ux.jobBack')}</button>
    </header>
    {message?.trim() ? <Excerpt
      reader={reader}
      message={message}
      hasAttempt={job.activeAttemptId!=null}
      attemptId={job.errorAttemptId ?? job.activeAttemptId}
      attemptNo={job.attemptNo}
      provenance={provenance}
    /> :
      status==='FAILED' && <p>{t('ux.jobMissingCause')}</p>}
  </section>;
}
