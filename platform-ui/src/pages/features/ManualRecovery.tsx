import {useState} from 'react';
import {ConfirmDialog} from '../../components/ConfirmDialog';
import {useI18n} from '../../i18n/I18nContext';

const copy = {
  'zh-TW': {
    title:'登入前有未儲存的手動需求', detail:'只暫存於這個分頁，重新整理後會清除。',
    restore:'恢復文字', discard:'捨棄暫存', ask:'恢復登入前的需求？', forget:'捨棄登入前的需求？',
    replace:'將取代目前的需求文字。請重新核對來源、結果庫和規則設定，系統不會自動產稿。',
    remove:'只清除暫存的需求文字，保留目前的輸入。捨棄後無法復原。',
  },
  'zh-CN': {
    title:'登录前有未保存的手动需求', detail:'只暂存于这个标签页，刷新后会清除。',
    restore:'恢复文字', discard:'放弃暂存', ask:'恢复登录前的需求？', forget:'放弃登录前的需求？',
    replace:'将替换当前的需求文字。请重新核对来源、结果库和规则设置，系统不会自动生成草稿。',
    remove:'只清除暂存的需求文字，保留当前输入。放弃后无法恢复。',
  },
  en: {
    title:'Unsaved manual requirement from before sign-in', detail:'Available only in this tab until you reload.',
    restore:'Restore text', discard:'Discard copy', ask:'Restore the earlier requirement?', forget:'Discard the earlier requirement?',
    replace:'This replaces the current requirement text. Check your source, destination and rule settings again. No draft will be generated automatically.',
    remove:'This permanently removes the temporary copy. Your current text will stay in place.',
  },
  ja: {
    title:'ログイン前に編集した未保存の要件があります', detail:'このタブにのみ保持され、再読み込みすると消えます。',
    restore:'テキストを復元', discard:'一時保存を破棄', ask:'ログイン前の要件を復元しますか？', forget:'ログイン前の要件を破棄しますか？',
    replace:'現在の要件のテキストを置き換えます。ソース、出力先とルール設定を再確認してください。下書きは自動生成されません。',
    remove:'現在の入力は残し、一時保存した要件のみを削除します。元に戻せません。',
  },
};

export function ManualRecovery({text, disabled, onRestore, onDiscard}: {
  text:string; disabled:boolean; onRestore:()=>void; onDiscard:()=>void;
}) {
  const {locale,t} = useI18n();
  const labels = copy[locale];
  const [action,setAction] = useState<'restore'|'discard'>();
  const restore = action === 'restore';
  return (
    <section data-testid="manual-recovery" aria-label={labels.title}
      className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-200 dark:border-slate-700 pb-2 text-sm">
      <div role="status"><strong>{labels.title}</strong><p className="bd-muted">{labels.detail}</p></div>
      <div className="flex flex-wrap gap-2">
        <button type="button" className="ops-link min-h-[44px] px-2" data-testid="manual-restore"
          disabled={disabled} onClick={()=>setAction('restore')}>{labels.restore}</button>
        <button type="button" className="min-h-[44px] px-2" data-testid="manual-discard"
          onClick={()=>setAction('discard')}>{labels.discard}</button>
      </div>
      <ConfirmDialog open={!!action} title={restore?labels.ask:labels.forget}
        description={<>{restore?labels.replace:labels.remove}
          <span className="block mt-2 whitespace-pre-wrap break-words" data-testid="manual-recovery-text">{text}</span></>}
        destructive={!restore} cancelLabel={t('common.cancel')} closeLabel={t('common.close')}
        confirmLabel={restore?labels.restore:labels.discard} confirmDisabled={restore && disabled}
        onCancel={()=>setAction(undefined)} onConfirm={restore?onRestore:onDiscard}/>
    </section>
  );
}
