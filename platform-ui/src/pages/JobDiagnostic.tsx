import React, {useLayoutEffect, useMemo, useRef, useState} from 'react';
import type {ComputeJob} from '../types/api';
import {useI18n} from '../i18n/I18nContext';
import {jobState, jobStateKey} from '../utils/jobSearch';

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

// The job API supplies one error excerpt, not a historical Flink log stream.
// A manual refresh hides the old detail while the list is re-authorized.
// Keep one in-memory reading position on its owner, never render a cached excerpt.
type Reading = {start:number;target?:number;following:boolean};
export function useJobReading(job:ComputeJob|undefined,environment:string) {
  const attempt=job?.activeAttemptId;
  const message=job && jobState(job)==='FAILED' ? job.errorMessage?.trim() ? job.errorMessage : '' : '';
  const scope=JSON.stringify([environment,job?.environmentId,job?.id,attempt,job?.flinkJobId]);
  const empty=():Reading=>({start:0,following:false});
  const [snapshot,setSnapshot]=useState(()=>({scope,message,reading:empty(),offset:{top:0}}));
  if(snapshot.scope!==scope || snapshot.message!==message){
    // The API has no stable line IDs. Only append-only changes with an
    // identified attempt can keep the old page, marker and follow preference.
    const append=scope===snapshot.scope && attempt!=null && snapshot.message.length>0 &&
      message.startsWith(snapshot.message);
    setSnapshot(append ? {...snapshot,message} : {scope,message,reading:empty(),offset:{top:0}});
  }
  const update=(reading:Reading)=>setSnapshot(prev=>prev===snapshot?{...prev,reading}:prev);
  return {reading:snapshot.reading,offset:snapshot.offset,update};
}
type Reader = ReturnType<typeof useJobReading>;

function Excerpt({message,hasAttempt,reader}:{message:string;hasAttempt:boolean;reader:Reader}) {
  const {t,locale}=useI18n();
  const lines=useMemo(()=>message.split(/\r\n?|\n/),[message]);
  const errors=useMemo(()=>lines.flatMap((line,i)=>errorPattern.test(line)?[i]:[]),[lines]);
  const {reading:{following,target,start:manualStart},offset,update}=reader;
  const start=following ? Math.floor((lines.length-1)/size)*size : manualStart;
  const tail=tailCopy[locale];
  const pane=useRef<HTMLDivElement>(null);
  const end=Math.min(start+size,lines.length);
  useLayoutEffect(()=>{
    const box=pane.current;
    if(!box)return;
    box.scrollTop=following?box.scrollHeight:offset.top;
  },[message,offset,following]);
  function show(from:number,line?:number) {
    offset.top=0;
    update({start:from,target:line,following:false});
    requestAnimationFrame(()=>{
      const box=pane.current;
      if(!box)return;
      const mark=box.querySelector<HTMLElement>('mark');
      box.scrollTop=mark?.offsetTop??0;
      // The first wrapped segment of a line may be many screens above its error.
      const hit=mark?.querySelector('[data-job-hit]')?.getBoundingClientRect();
      if(hit){
        const top=box.getBoundingClientRect().top+box.clientTop;
        if(hit.bottom>top+box.clientHeight){
          box.scrollTop+=hit.top-top-box.clientHeight/3;
        }
      }
      box.parentElement?.scrollIntoView({block:'center'});
      (mark??box).focus({preventScroll:true});
    });
  }
  const next=errors.find(i=>i>(target??start-1))??errors[0];
  return <div className="job-excerpt">
    <div className="excerpt-status">
      <p role="status">{t('ux.jobExcerpt')} · {start+1}–{end} / {lines.length}</p>
      {hasAttempt && <button type="button" data-testid="job-log-follow" aria-pressed={following}
        onClick={()=>update({start,following:!following})}>{following?tail.pause:tail.follow}</button>}
    </div>
    {hasAttempt && <p data-job-scope="" className="bd-muted">{scopeHint[locale]}</p>}
    <div className="excerpt-tools">
      <button type="button" data-testid="job-log-prev" disabled={!start} onClick={()=>show(start-size)}>{t('ux.jobPrev')}</button>
      <button type="button" data-testid="job-log-next" disabled={end===lines.length} onClick={()=>show(end)}>{t('ux.jobNext')}</button>
      <button type="button" data-testid="job-error-jump" disabled={!errors.length}
        onClick={()=>show(Math.floor(next/size)*size,next)}>{t('ux.jobJump')} ({errors.length})</button>
    </div>
    <div className="excerpt-lines" ref={pane} tabIndex={0} role="region" aria-label={t('ux.jobExcerpt')}
      onScroll={e=>{
        const box=e.currentTarget;
        offset.top=box.scrollTop;
        if(following && box.scrollHeight-box.clientHeight-box.scrollTop>1)update({start,following:false});
      }}>
      {lines.slice(start,end).map((line,i)=>{
        const index=start+i;
        const Tag=index===target?'mark':'div';
        const hit=index===target ? errorPattern.exec(line) : null;
        return <Tag key={index} tabIndex={-1} data-line={index+1}>
          <span>{index+1}</span>
          <code>{hit ? <>{line.slice(0,hit.index)}<strong data-job-hit="">{hit[0]}</strong>{line.slice(hit.index+hit[0].length)}</> : line}</code>
        </Tag>;
      })}
    </div>
  </div>;
}

export function JobDiagnostic({job,environment,reader,back}:{job:ComputeJob;environment:string;reader:Reader;back:()=>void}) {
  const {t}=useI18n();
  const status=jobState(job);
  const message=status==='FAILED'?job.errorMessage:null;
  return <section className="job-diagnostic" data-testid="job-diagnostic">
    <header data-testid="job-identity">
      <strong>{t('env.label')} {environment} · #{job.id} · {job.jobCode}
        {job.activeAttemptId!=null && ' · '+t('ux.jobAttempt')+' #'+job.activeAttemptId} · {t(jobStateKey(status))}</strong>
      <button type="button" data-testid="job-back" onClick={back}>↑ {t('ux.jobBack')}</button>
    </header>
    {message?.trim() ? <Excerpt reader={reader} message={message} hasAttempt={job.activeAttemptId!=null}/> :
      status==='FAILED' && <p>{t('ux.jobMissingCause')}</p>}
  </section>;
}
