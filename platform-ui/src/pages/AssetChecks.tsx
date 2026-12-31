import {useI18n} from '../i18n/I18nContext';
import {usePermission} from '../security/PermissionGate';
import type {DatasourceAsset} from '../types/api';
import {assetProbeKey} from '../utils/assetStatus';

export const assetCopy = {
  'zh-TW': {
    mismatch:'清單中的資料源與目前環境不符。已隱藏清單，請核對環境後重試。',
    probe:'叢集上次探測', object:'目標實體', mapping:'欄位型別', access:'我的權限',
    locked:'座標已鎖定，存在性未確認', unknown:'存在性未確認',
    declared:'已登記型別，未核對實體', missing:'未提供型別映射',
    allowed:'可開啟瀏覽頁，物件讀寫未確認', denied:'無此引擎瀏覽入口，物件讀寫未確認',
    scope:'僅測試目前連線，不代表目標存在、欄位相符或有讀寫權。',
    mapped:'執行端已映射，執行前驗證', unmapped:'僅開發，執行端待映射',
  },
  'zh-CN': {
    mismatch:'清单中的数据源与当前环境不符。已隐藏清单，请核对环境后重试。',
    probe:'集群上次探测', object:'目标实体', mapping:'字段类型', access:'我的权限',
    locked:'坐标已锁定，存在性未确认', unknown:'存在性未确认',
    declared:'已登记类型，未核对实体', missing:'未提供类型映射',
    allowed:'可打开浏览页，对象读写未确认', denied:'无此引擎浏览入口，对象读写未确认',
    scope:'仅测试当前连接，不代表目标存在、字段相符或有读写权限。',
    mapped:'执行端已映射，执行前验证', unmapped:'仅开发，执行端待映射',
  },
  en: {
    mismatch:'A data source did not match this environment. The list is hidden. Check your environment and retry.',
    probe:'Last cluster probe', object:'Target', mapping:'Field types', access:'My access',
    locked:'Coordinates locked. Existence unconfirmed', unknown:'Existence unconfirmed',
    declared:'Types registered, not checked against target', missing:'No type mapping provided',
    allowed:'Explorer available. Object access unknown', denied:'No explorer access. Object access unknown',
    scope:'Only the connection was tested. Target existence, field types and read/write access remain unconfirmed.',
    mapped:'Worker mapped. Check before execution', unmapped:'Design only. Worker mapping pending',
  },
  ja: {
    mismatch:'データソースが現在の環境と一致しません。一覧を非表示にしました。環境を確認して再試行してください。',
    probe:'前回のクラスタ疎通', object:'対象の実体', mapping:'列の型', access:'自分の権限',
    locked:'座標確定済み、存在は未確認', unknown:'存在は未確認',
    declared:'型は登録済み、実体と未照合', missing:'型の対応情報なし',
    allowed:'閲覧画面を利用可。読み書き権限は未確認', denied:'閲覧画面を利用不可。読み書き権限は未確認',
    scope:'接続のみをテストしました。対象の存在、列の型、読み書き権限は未確認です。',
    mapped:'実行先は設定済み、実行前に検証', unmapped:'設計のみ、実行先は未設定',
  },
};

export function AssetChecks({asset,health}:{asset:DatasourceAsset;health?:string}) {
  const {t,locale}=useI18n();
  const copy=assetCopy[locale];
  const {has}=usePermission();
  const engine=asset.datasourceType.split('_')[0].toLowerCase();
  const browse=has('menu:explorer') && has('tab:explorer:'+engine) && has('explorer:'+engine+':view');
  const fields=asset.schemaMetadata?.fields;
  const declared=fields && typeof fields==='object' && !Array.isArray(fields)
    && Object.entries(fields).some(([key,type])=>key.trim() && typeof type==='string' && type.trim());
  const rows=[
    [copy.probe,t(assetProbeKey(health))],
    [copy.object,asset.physicalVerified ? copy.locked : copy.unknown],
    [copy.mapping,asset.catalogIssue ? t('ops.statusUnknown') : declared ? copy.declared : copy.missing],
    [copy.access,browse ? copy.allowed : copy.denied],
  ];
  return <dl data-testid={'asset-checks-'+asset.id}
    className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-3 gap-y-1 text-xs leading-5 mb-2">
    {rows.map(([name,value])=><div key={name} className="contents">
      <dt className="bd-muted">{name}</dt><dd>{value}</dd>
    </div>)}
  </dl>;
}
