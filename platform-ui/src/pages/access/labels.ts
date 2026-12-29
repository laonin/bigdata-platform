import { useI18n } from '../../i18n/I18nContext';

const vocabulary = {
  admin:'nav.admin', scheduler:'nav.schedulerFull', features:'nav.featuresFull', jobs:'nav.jobsFull',
  ops:'nav.opsFull', datasources:'nav.datasources', explorer:'nav.explorerFull', user:'perm.user',
  audit:'admin.tabAudit', environment:'admin.tabEnvironments', cluster:'admin.tabClusters', rbac:'perm.title',
  task:'off.task', lineage:'off.lineage', instance:'off.instances', backfill:'off.batch',
  configure:'ux.configure', view:'ux.read', manage:'ux.manage', test:'ux.test', create:'ux.create',
  edit:'common.edit', delete:'common.delete', testrun:'off.run', schedule:'ux.schedule',
  kill:'off.kill', log:'off.logs', cancel:'common.cancel', rerun:'off.rerun', cascade:'off.cascade',
  publish:'off.publish', confirm:'common.confirm', sync:'common.refresh'
} as const;

export const sensitive = (code:string) => !/^(button|menu|tab):/.test(code) && !code.endsWith(':view');

export function useResourceLabel() {
  const {t}=useI18n();
  return (code:string) => {
    const words=code.replace(/^(button|menu|tab):/,'').split(':');
    return words.map(word=>{
      const key=vocabulary[word as keyof typeof vocabulary];
      return key ? t(key) : word.toUpperCase();
    }).join(' / ');
  };
}
