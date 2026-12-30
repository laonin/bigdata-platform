import React, {useMemo, useRef, useState} from 'react';
import type {ComputeJob} from '../types/api';
import {useI18n} from '../i18n/I18nContext';
import {jobState, jobStateKey} from '../utils/jobSearch';

const size=20;
const errorPattern=/\b(?:error|fatal|failed|failure|caused by|\w*exception)\b|錯誤|错误|失敗|失败|エラー|例外/i;

// The job API supplies one error excerpt, not a historical Flink log stream.
function Excerpt({message}:{message:string}) {
  const {t}=useI18n();
  const lines=useMemo(()=>message.split(/\r\n?|\n/),[message]);
  const errors=useMemo(()=>lines.flatMap((line,i)=>errorPattern.test(line)?[i]:[]),[lines]);
  const [start,setStart]=useState(0);
  const [target,setTarget]=useState<number>();
  const pane=useRef<HTMLDivElement>(null);
  const end=Math.min(start+size,lines.length);
  function show(from:number,line?:number) {
    setStart(from);
    setTarget(line);
    requestAnimationFrame(()=>{
      const box=pane.current;
      if(!box)return;
      const mark=box.querySelector<HTMLElement>('mark');
      box.scrollTop=mark?.offsetTop??0;
      box.parentElement?.scrollIntoView({block:'center'});
      (mark??box).focus({preventScroll:true});
    });
  }
  const next=errors.find(i=>i>(target??start-1))??errors[0];
  return <div className="job-excerpt">
    <p role="status">{t('ux.jobExcerpt')} · {start+1}–{end} / {lines.length}</p>
    <div className="excerpt-tools">
      <button type="button" data-testid="job-log-prev" disabled={!start} onClick={()=>show(start-size)}>{t('ux.jobPrev')}</button>
      <button type="button" data-testid="job-log-next" disabled={end===lines.length} onClick={()=>show(end)}>{t('ux.jobNext')}</button>
      <button type="button" data-testid="job-error-jump" disabled={!errors.length}
        onClick={()=>show(Math.floor(next/size)*size,next)}>{t('ux.jobJump')} ({errors.length})</button>
    </div>
    <div className="excerpt-lines" ref={pane} tabIndex={0} role="region" aria-label={t('ux.jobExcerpt')}>
      {lines.slice(start,end).map((line,i)=>{
        const index=start+i;
        const Tag=index===target?'mark':'div';
        return <Tag key={index} tabIndex={-1} data-line={index+1}><span>{index+1}</span><code>{line}</code></Tag>;
      })}
    </div>
  </div>;
}

export function JobDiagnostic({job,environment,back}:{job:ComputeJob;environment:string;back:()=>void}) {
  const {t}=useI18n();
  const status=jobState(job);
  const message=status==='FAILED'?job.errorMessage:null;
  return <section className="job-diagnostic" data-testid="job-diagnostic">
    <header data-testid="job-identity">
      <strong>{t('env.label')} {environment} · #{job.id} · {job.jobCode}
        {job.activeAttemptId!=null && ' · '+t('ux.jobAttempt')+' #'+job.activeAttemptId} · {t(jobStateKey(status))}</strong>
      <button type="button" data-testid="job-back" onClick={back}>↑ {t('ux.jobBack')}</button>
    </header>
    {message?.trim() ? <Excerpt key={job.activeAttemptId+'-'+message} message={message}/> :
      status==='FAILED' && <p>{t('ux.jobMissingCause')}</p>}
  </section>;
}
