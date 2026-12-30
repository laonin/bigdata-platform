import { useI18n } from '../i18n/I18nContext';
import type { DatasourceAsset } from '../types/api';

export function CatalogIssue({ asset }: { asset: DatasourceAsset }) {
  const { t } = useI18n();
  if (!asset.catalogIssue) return null;
  return (
    <p className="text-xs break-words text-amber-800 dark:text-amber-300" data-testid={'catalog-issue-' + asset.id}>
      {asset.catalogIssue === 'DORIS_USERNAME_REQUIRED' ? t('ds.dorisUsernameRequired') : t('ux.regUnavailable')}
    </p>
  );
}

export function UnavailableSinks({ assets }: { assets: DatasourceAsset[] }) {
  const blocked = assets.filter(asset => asset.datasourceType === 'DORIS_SINK' && asset.catalogIssue);
  if (!blocked.length) return null;
  return <ul className="space-y-1 my-2" role="status">
    {blocked.map(asset => <li className="text-xs break-all" key={asset.id}>
      #{asset.id} · {asset.datasourceCode} · {asset.clusterCode}
      <CatalogIssue asset={asset} />
    </li>)}
  </ul>;
}
