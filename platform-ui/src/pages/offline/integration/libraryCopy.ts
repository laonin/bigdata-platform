import type { Locale } from '../../../i18n/I18nContext';

const labels={"library":["本機設計","本机设计","Local designs","ローカル設計"],
  "local":["僅存於這個瀏覽器，依帳號與環境分開。","仅保存在此浏览器，按账号和环境隔离。","Saved only in this browser, by account and environment.","このブラウザー内でアカウント・環境別に保存します。"],
  "name":["設計名稱","设计名称","Design name","設計名"],
  "create":["新增設計","新建设计","New design","新規作成"],
  "copy":["複製為新稿","复制为新稿","Duplicate draft","下書きを複製"],
  "copyName":["副本","副本","Copy","コピー"],
  "legacy":["舊版單稿","旧版单稿","Legacy draft","以前の下書き"],
  "legacyHelp":["原稿保留。輸入名稱後另存為新設計。","保留原稿。输入名称后另存为新设计。","The original is kept. Name your copy to save a new design.","元の下書きを残し、名前を付けて新規保存します。"],
  "filter":["搜尋名稱、來源、去向或 ID","搜索名称、来源、去向或 ID","Find a name, endpoint or ID","名前、入出力、ID で検索"],
  "none":["找不到符合的設計","没有匹配的设计","No matching designs","一致する設計はありません"],
  "clear":["清除搜尋","清除搜索","Clear search","検索をクリア"],
  "later":["較新版本","较新版本","Newer revision","新しい版"],
  "route":["來源 → 去向","来源 → 去向","Source → destination","入力 → 出力"],
  "check":["資產與映射","资产与映射","Assets and mapping","資産と対応"],
  "active":["目前開啟","当前打开","Open","編集中"],
  "valid":["映射有效","映射有效","Mapping valid","対応確認済み"],
  "inactive":["已停用或未啟用","已停用或未启用","Inactive","無効"],
  "unverified":["未通過實體驗證","未通过物理验证","Not verified","未検証"],
  "ambiguous":["識別碼重複","标识重复","Ambiguous ID","ID 重複"],
  "missing":["目前目錄不可見","当前目录不可见","Unavailable in this catalog","一覧にありません"],
  "changedRole":["資產類型已變更","资产类型已变更","Asset type changed","種類変更"],
  "changedCluster":["叢集已變更","集群已变更","Cluster changed","クラスター変更"],
  "changedVersion":["資產版本已變更","资产版本已变更","Asset revision changed","資産バージョン変更"],
  "badName":["請輸入 1–80 字的單行名稱。","请输入 1–80 字的单行名称。","Enter a single-line name of 1–80 characters.","1～80 文字の名前を 1 行で入力してください。"],
  "duplicate":["本機已有同名設計，請換個名稱。","本机已有同名设计，请换个名称。","Name already in use. Choose a different name.","同名の設計があります。別の名前を入力してください。"],
  "conflict":["另一分頁已更新。可另存保留輸入，或重開最新版本。","另一标签页已更新。可另存保留输入，或重新打开最新版本。","Updated in another tab. Save a copy to keep your changes or reopen the latest revision.","別のタブで更新されました。コピーを保存するか、最新版を開いてください。"],
  "discard":["捨棄未儲存的變更？","放弃未保存的更改？","Discard unsaved changes?","未保存の変更を破棄しますか？"],
  "discardOpen":["捨棄並切換","放弃并切换","Discard and switch","破棄して切り替え"],
  "keep":["繼續編輯","继续编辑","Keep editing","編集を続ける"],
  "to":["切換至","切换到","Switch to","切り替え先"],
  "saving":["儲存中…","保存中…","Saving…","保存中…"],
  "damaged":["部分本機資料無法讀取，已保留原檔。","部分本机数据无法读取，已保留原文件。","Some local records cannot be read. Originals were preserved.","読み込めないデータがあります。元のデータは保持しています。"],
  "reload":["重開最新版本","重新打开最新版本","Reopen latest","最新版を開く"],
  "updated":["更新時間","更新时间","Updated","更新日時"]} as const;

export function libraryCopy(locale:Locale) {
  const index=locale==='zh-TW'?0:locale==='zh-CN'?1:locale==='ja'?3:2;
  return (key:keyof typeof labels)=>labels[key][index];
}
