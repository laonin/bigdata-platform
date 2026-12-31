import { useEffect, useState } from 'react';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { useI18n } from '../../i18n/I18nContext';
import type { EnvironmentItem } from '../../types/api';

const copy = {
  'zh-TW': {
    title:'捨棄手動特徵需求？', stay:'保留並留下', discard:'捨棄並切換',
    note:'切換後會清除本頁編輯的需求文字。切回原環境也無法復原。',
  },
  'zh-CN': {
    title:'放弃手动特征需求？', stay:'保留并留下', discard:'放弃并切换',
    note:'切换后会清除本页编辑的需求文字。切回原环境也无法恢复。',
  },
  en: {
    title:'Discard manual feature edits?', stay:'Keep editing', discard:'Discard and switch',
    note:'Switching clears the requirement text edited here. Switching back will not restore it.',
  },
  ja: {
    title:'手動で編集した特徴量の要件を破棄しますか？', stay:'編集を続ける', discard:'破棄して切り替え',
    note:'環境を切り替えると、このページで編集した要件が消去されます。元の環境に戻っても復元できません。',
  },
};

type Destination = { scope: string; code: string; id: number };

// Guard only a voluntary switch. Policy invalidation must always retire the old workspace immediately.
export function useManualEnvironmentSwitch(
  notes: { manualOrigin?: string }, scope: string, current: string,
  environments: EnvironmentItem[], switchEnvironment: (code:string) => void,
  hasInterruptedText = false,
) {
  const { locale, t } = useI18n();
  const labels = copy[locale];
  const [pending, setPending] = useState<Destination>();
  const valid = pending?.scope === scope && environments.some(env =>
    env.envCode === pending.code && env.id === pending.id && env.status === 'ACTIVE');
  useEffect(() => {
    if (pending && !valid) setPending(undefined);
  }, [pending, valid]);

  function handleSwitchEnvironment(code:string) {
    if (code === current) return;
    const target = environments.find(env => env.envCode === code && env.status === 'ACTIVE');
    if (!target) return;
    if (notes.manualOrigin === undefined && !hasInterruptedText) return switchEnvironment(code);
    setPending({scope, code, id:target.id});
  }

  const manualSwitchDialog = <ConfirmDialog open={valid} title={labels.title}
    description={<><strong>{current} → {pending?.code}</strong><br/>{labels.note}</>}
    closeLabel={t('common.close')} cancelLabel={labels.stay} confirmLabel={labels.discard}
    onCancel={() => setPending(undefined)}
    onConfirm={() => {
      setPending(undefined);
      // Keep the note until the switch actually happens. Other unsaved guards may still cancel.
      if (valid && pending) switchEnvironment(pending.code);
    }} />;
  return {handleSwitchEnvironment, manualSwitchDialog};
}
