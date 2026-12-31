import React, {useLayoutEffect, useRef, useState} from 'react';
import {useI18n} from '../i18n/I18nContext';
import type {ComputeJob} from '../types/api';

export const actionCopy = {
  'zh-TW': {
    stopping: '等待停止請求回覆，尚未確認引擎停止。',
    checking: '等待狀態回覆。畫面仍為上次查詢的資料。',
    leave: '停止等待',
    detached: '已停止等待。請求可能仍在處理，引擎狀態尚未確認。',
    uncertain: '未能確認操作結果。請先重新查詢，不要直接重送。',
    read: '重新查詢狀態',
    requested: '停止尚未確認。請先核對引擎狀態，再決定是否重新請求。',
    repeat: '再次請求停止',
    reload: '正在讀取作業狀態。若連線中斷，可重新整理清單。',
  },
  'zh-CN': {
    stopping: '等待停止请求回复，尚未确认引擎停止。',
    checking: '等待状态回复。画面仍为上次查询的数据。',
    leave: '停止等待',
    detached: '已停止等待。请求可能仍在处理，引擎状态尚未确认。',
    uncertain: '未能确认操作结果。请先重新查询，不要直接重发。',
    read: '重新查询状态',
    requested: '停止尚未确认。请先核对引擎状态，再决定是否重新请求。',
    repeat: '再次请求停止',
    reload: '正在读取作业状态。如果连接中断，可刷新列表。',
  },
  en: {
    stopping: 'Waiting for a stop response. Engine shutdown is unconfirmed.',
    checking: 'Waiting for status. The last snapshot is still shown.',
    leave: 'Stop waiting',
    detached: 'Stopped waiting. The request may still be processing. Engine status is unconfirmed.',
    uncertain: 'Outcome unknown. Check status before sending another request.',
    read: 'Check status again',
    requested: 'Stop unconfirmed. Check engine status before requesting another stop.',
    repeat: 'Request stop again',
    reload: 'Reading job status. Refresh the list if the connection drops.',
  },
  ja: {
    stopping: '停止要求の応答を待っています。エンジンの停止は未確認です。',
    checking: '状態の応答を待っています。前回の照会結果を表示しています。',
    leave: '待機を終了',
    detached: '待機を終了しました。要求は処理中の可能性があり、エンジンの状態は未確認です。',
    uncertain: '操作結果を確認できません。再送する前に状態を照会してください。',
    read: '状態を再照会',
    requested: '停止は未確認です。再度停止を要求する前にエンジンの状態を確認してください。',
    repeat: '再度停止を要求',
    reload: 'ジョブの状態を取得中です。切断された場合は一覧を更新してください。',
  },
};

type Phase = 'stopping' | 'checking' | 'detached' | 'uncertain';

// Mutation endpoints do not support cancellation. Detach only the UI waiter.
// A newer list read owns the screen, including when it fails or changes attempts.
export function useJobActions(jobs: ComputeJob[], environmentId: number | null | undefined,
  initialized: boolean, refresh: () => Promise<void>, unverifiedStops: WeakSet<ComputeJob>) {
  const waiting = useRef(new Map<number, ComputeJob>());
  const [phases, setPhases] = useState<Record<number, Phase>>({});

  useLayoutEffect(() => {
    setPhases({});
    const active = waiting.current;
    return () => active.clear();
  }, [jobs, environmentId, initialized]);

  const finish = (job: ComputeJob, phase: 'detached' | 'uncertain') => {
    if (waiting.current.get(job.id) !== job) return;
    waiting.current.delete(job.id);
    setPhases(prev => ({...prev, [job.id]: phase}));
  };

  // Leaving the page detaches the waiter, but cannot make the pre-stop snapshot safe
  // to submit again. A successful list read supplies fresh row objects.
  const phaseFor = (job: ComputeJob) => phases[job.id] ?? (unverifiedStops.has(job) ? 'uncertain' : undefined);
  async function run(job: ComputeJob, phase: 'checking' | 'stopping', send: () => Promise<ComputeJob>) {
    if (!initialized || !jobs.includes(job) || phaseFor(job) || waiting.current.has(job.id)) return;
    if (phase === 'stopping') unverifiedStops.add(job);
    waiting.current.set(job.id, job);
    setPhases(prev => ({...prev, [job.id]: phase}));
    try {
      const result = await send();
      if (waiting.current.get(job.id) !== job) return;
      if (result?.id !== job.id || result.activeAttemptId !== job.activeAttemptId ||
          (result.environmentId != null && result.environmentId !== environmentId)) {
        finish(job, 'uncertain');
        return;
      }
      // A 200 may describe a no-op, an unconfirmed stop or an unchanged observation.
      // Only the refreshed list supplies the displayed state.
      await refresh();
    } catch {
      finish(job, 'uncertain');
    }
  }

  return {phaseFor, run, detach: (job: ComputeJob) => finish(job, 'detached')};
}

export function JobActionStatus({phase, detach, refresh}: {
  phase: Phase; detach: () => void; refresh: () => Promise<void>;
}) {
  const {locale} = useI18n();
  const copy = actionCopy[locale];
  const waiting = phase === 'stopping' || phase === 'checking';
  return <div className="flex flex-wrap items-center gap-2 text-sm" data-testid="job-action-status">
    <span className="flex-1 min-w-[10rem]" role="status">{copy[phase]}</span>
    <button type="button" className="bd-btn min-h-[44px]" data-testid={waiting?'job-stop-waiting':'job-read-again'}
      onClick={waiting ? detach : refresh}>{waiting ? copy.leave : copy.read}</button>
  </div>;
}
