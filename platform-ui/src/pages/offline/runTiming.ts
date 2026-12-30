import type {Locale} from '../../i18n/I18nContext';
import {ended,type Run} from './model';

export const runCopy = {
  'zh-TW': {back:'回編輯器',selection:'回到選取處',sent:'本次送出的 SQL',changed:'原稿已變更，保留目前游標。',wait:'首次派發前',attempt:'最近一次派發至結束',total:'總計',waiting:'尚未派發',active:'已派發，尚未收到結束時間',note:'派發耗時含節點通訊，並非純 SQL 執行時間。',wholeUnknown:'尚未確認全稿是否送出。在本工作區重試同一已存修訂將沿用原請求編號。請先核對執行紀錄，再重新載入或修改。',history:'執行紀錄'},
  'zh-CN': {back:'回编辑器',selection:'回到选中处',sent:'本次提交的 SQL',changed:'原稿已变更，保留当前光标。',wait:'首次派发前',attempt:'最近一次派发至结束',total:'总计',waiting:'尚未派发',active:'已派发，尚未收到结束时间',note:'派发耗时含节点通信，并非纯 SQL 执行时间。',wholeUnknown:'尚未确认全稿是否提交。在本工作区重试同一已保存修订将沿用原请求编号。请先核对执行记录，再重新加载或修改。',history:'执行记录'},
  en: {back:'Back to editor',selection:'Back to selection',sent:'Submitted SQL',changed:'Script changed. Keeping your current cursor.',wait:'Before first dispatch',attempt:'Last dispatch to finish',total:'Total',waiting:'Not dispatched yet',active:'Dispatched, no finish time yet',note:'Includes worker communication. SQL engine time is unavailable.',wholeUnknown:'Saved script submission is unconfirmed. Retrying this revision here reuses its request ID. Check history before editing or reloading.',history:'Run history'},
  ja: {back:'編集に戻る',selection:'選択箇所に戻る',sent:'送信した SQL',changed:'編集内容が変わったため、現在のカーソル位置を保持します。',wait:'初回送信まで',attempt:'最終送信から終了まで',total:'合計',waiting:'未送信',active:'送信済み、終了時刻は未取得',note:'ワーカーとの通信を含みます。SQL 単体の実行時間は不明です。',wholeUnknown:'全文の送信結果は未確認です。この画面で同じ保存済みリビジョンを再試行すると同じ ID を使用します。変更や再読み込みの前に履歴を確認してください。',history:'実行履歴'},
} satisfies Record<Locale,Record<string,string>>;

function duration(from?:number|null,to?:number|null) {
  if(from==null||to==null||!Number.isSafeInteger(from)||!Number.isSafeInteger(to)||from<0||to<from)return;
  const ms=to-from;
  return ms<1000?ms+' ms':ms/1000+' s';
}

// Timestamps are from a single server observation. Never substitute browser
// time, the last heartbeat or total instance life for an attempt boundary.
export function runTiming(run:Run,locale:Locale) {
  const l=runCopy[locale];
  const waiting=duration(run.createdAt,run.firstDispatchAt);
  const span=duration(run.attemptStartedAt,run.attemptFinishedAt);
  const total=ended(run.state)?duration(run.createdAt,run.updatedAt):undefined;
  const parts=[];
  if(waiting)parts.push(l.wait+' '+waiting);
  else if(run.attemptNo===0 && run.state==='QUEUED')parts.push(l.waiting);
  if(span)parts.push(l.attempt+' '+span);
  else if(run.attemptStartedAt!=null && run.attemptFinishedAt==null && !ended(run.state))parts.push(l.active);
  if(total)parts.push(l.total+' '+total);
  return parts.join(' · ');
}
