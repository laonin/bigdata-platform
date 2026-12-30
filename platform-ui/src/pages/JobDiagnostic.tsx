import React, {useMemo, useRef, useState} from 'react';
import type {ComputeJob} from '../types/api';
import {useI18n} from '../i18n/I18nContext';
import {jobState, jobStateKey} from '../utils/jobSearch';

const size=20;
// In a long class name, the diagnostic part is the Exception suffix.
const errorPattern=/\b(?:error|fatal|failed|failure|caused by)\b|exception\b|錯誤|错误|失敗|失败|エラー|例外/i;
const scopeHint={
  'zh-TW':'摘要未標明所屬執行。',
  'zh-CN':'摘要未标明所属执行。',
  en:'The excerpt does not identify the attempt.',
  ja:'抜粋には実行 ID がありません。',
};

// The job API supplies one error excerpt, not a historical Flink log stream.
function Excerpt({message,hasAttempt}:{message:string;hasAttempt:boolean}) {
  const {t,locale}=useI18n();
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
    <p role="status">{t('ux.jobExcerpt')} · {start+1}–{end} / {lines.length}</p>
    {hasAttempt && <p data-job-scope="" className="bd-muted">{scopeHint[locale]}</p>}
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
        const hit=index===target ? errorPattern.exec(line) : null;
        return <Tag key={index} tabIndex={-1} data-line={index+1}>
          <span>{index+1}</span>
          <code>{hit ? <>{line.slice(0,hit.index)}<strong data-job-hit="">{hit[0]}</strong>{line.slice(hit.index+hit[0].length)}</> : line}</code>
        </Tag>;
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
    {message?.trim() ? <Excerpt key={job.activeAttemptId+'-'+message} message={message} hasAttempt={job.activeAttemptId!=null}/> :
      status==='FAILED' && <p>{t('ux.jobMissingCause')}</p>}
  </section>;
}
