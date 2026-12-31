import type {Locale} from '../i18n/I18nContext';

export const probeCopy = {
  'zh-TW':{
    read:'清單讀取',stale:'已過期',ahead:'時間超前',undated:'無探測時間',never:'未探測',untimed:'無有效耗時',
    scope:'近 3 分鐘',rule:'採樣說明',prior:'上次紀錄',excluded:'未計入平均',
    explanation:'全環境每個組件取最近一次探測，含失敗和 0 ms，不隨篩選改變。依本機時間判斷，逾 3 分鐘、超前逾 5 秒或無探測時間的狀態列為未知。重新讀取快取不會主動探測。'
  },
  'zh-CN':{
    read:'列表读取',stale:'已过期',ahead:'时间超前',undated:'无探测时间',never:'未探测',untimed:'无有效耗时',
    scope:'近 3 分钟',rule:'采样说明',prior:'上次记录',excluded:'未计入平均',
    explanation:'全环境每个组件取最近一次探测，含失败和 0 ms，不随筛选改变。按本机时间判断，超过 3 分钟、超前超过 5 秒或无探测时间的状态列为未知。重新读取缓存不会主动探测。'
  },
  en:{
    read:'List read',stale:'Stale',ahead:'Clock ahead',undated:'No timestamp',never:'Not probed',untimed:'No valid duration',
    scope:'Last 3 minutes',rule:'Sample criteria',prior:'Last record',excluded:'Excluded from mean',
    explanation:'One latest check per component in this environment, including failures and 0 ms, regardless of filters. Status is unknown if the time is missing, over 3 minutes old or more than 5 seconds ahead of this device. Reading the cache does not run a probe.'
  },
  ja:{
    read:'一覧取得',stale:'期限切れ',ahead:'未来の時刻',undated:'測定時刻なし',never:'未測定',untimed:'所要時間なし',
    scope:'直近 3 分',rule:'集計条件',prior:'前回の記録',excluded:'平均の対象外',
    explanation:'フィルターに関係なく環境内の各コンポーネントの最新の測定を使用し、失敗と 0 ms を含めます。端末時刻より 3 分超古い、5 秒超進んでいる、または時刻がない場合は状態を不明とします。キャッシュの再読み込みでは測定しません。'
  }
} satisfies Record<Locale,Record<string,string>>;
