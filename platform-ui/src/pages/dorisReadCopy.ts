/** Codes returned by the Doris source read probe. Never render raw JDBC exceptions. */
export const dorisReadCopy = {
  'zh-TW': {
    note:'儲存時會核對叢集身分、資料表和登記欄位的讀取權限。未驗證型別或寫入權限。',
    failed:'來源驗證未通過', passed:'來源驗證通過',
    DORIS_TABLE_MISSING:'找不到資料表。請核對資料庫與表名。',
    DORIS_COLUMN_MISSING:'資料表缺少已登記的欄位。請核對欄位映射。',
    DORIS_READ_DENIED:'來源帳號沒有指定表或欄位的讀取權限。請洽資料管理員。',
    DORIS_IDENTITY_MISMATCH:'實體叢集身分與登記不符。請核對叢集和連線目標。',
    DORIS_IDENTITY_UNKNOWN:'無法核對實體身分。請選擇已驗證的叢集。',
    DORIS_CONNECTION_FAILED:'無法透過來源帳號連線。請核對叢集和連線設定。',
    DORIS_MAPPING_INVALID:'請核對資料庫、資料表和欄位識別名稱。',
    DORIS_MASKED_SECRET:'測試時需重新輸入來源密碼。儲存時會使用已保留的密碼重新驗證。',
    DORIS_READ_UNCONFIRMED:'無法確認可讀性。請核對資料表、欄位和讀取權限。',
    DORIS_TABLE_READABLE:'叢集身分相符，資料表可讀。未登記個別欄位。',
    DORIS_FIELDS_READABLE:'叢集身分相符，資料表和已登記欄位可讀。',
  },
  'zh-CN': {
    note:'保存时会核对集群身份、数据表和登记字段的读取权限。未验证类型或写入权限。',
    failed:'来源验证未通过', passed:'来源验证通过',
    DORIS_TABLE_MISSING:'找不到数据表。请核对数据库和表名。',
    DORIS_COLUMN_MISSING:'数据表缺少已登记的字段。请核对字段映射。',
    DORIS_READ_DENIED:'来源账号没有指定表或字段的读取权限。请联系数据管理员。',
    DORIS_IDENTITY_MISMATCH:'物理集群身份与登记不符。请核对集群和连接目标。',
    DORIS_IDENTITY_UNKNOWN:'无法核对物理身份。请选择已验证的集群。',
    DORIS_CONNECTION_FAILED:'无法通过来源账号连接。请核对集群和连接设置。',
    DORIS_MAPPING_INVALID:'请核对数据库、数据表和字段标识名称。',
    DORIS_MASKED_SECRET:'测试时需重新输入来源密码。保存时会使用已保留的密码重新验证。',
    DORIS_READ_UNCONFIRMED:'无法确认可读性。请核对数据表、字段和读取权限。',
    DORIS_TABLE_READABLE:'集群身份相符，数据表可读。未登记单独字段。',
    DORIS_FIELDS_READABLE:'集群身份相符，数据表和已登记字段可读。',
  },
  en: {
    note:'Saving checks cluster identity and read access to the table and registered columns. Types and write access are not tested.',
    failed:'Source verification failed', passed:'Source verified',
    DORIS_TABLE_MISSING:'Table not found. Check the database and table name.',
    DORIS_COLUMN_MISSING:'A registered column is missing. Check the field mapping.',
    DORIS_READ_DENIED:'Read access denied for this table or column. Contact the data administrator.',
    DORIS_IDENTITY_MISMATCH:'Physical cluster identity mismatch. Check the cluster and endpoint.',
    DORIS_IDENTITY_UNKNOWN:'Physical identity unavailable. Select a verified cluster.',
    DORIS_CONNECTION_FAILED:'Cannot connect with the source account. Check cluster and connection settings.',
    DORIS_MAPPING_INVALID:'Check the database, table and column identifiers.',
    DORIS_MASKED_SECRET:'Re-enter the source password to test. Saving checks the retained password again.',
    DORIS_READ_UNCONFIRMED:'Read access unconfirmed. Check the table, columns and permissions.',
    DORIS_TABLE_READABLE:'Cluster identity matches and the table is readable. No individual columns registered.',
    DORIS_FIELDS_READABLE:'Cluster identity matches and the table and registered columns are readable.',
  },
  ja: {
    note:'保存時にクラスタの識別情報、テーブルと登録列の読み取り権限を検証します。型と書き込み権限は検証しません。',
    failed:'ソースの検証に失敗しました', passed:'ソースの検証に成功しました',
    DORIS_TABLE_MISSING:'テーブルが見つかりません。データベースとテーブル名を確認してください。',
    DORIS_COLUMN_MISSING:'登録された列が見つかりません。列の対応を確認してください。',
    DORIS_READ_DENIED:'テーブルまたは列の読み取り権限がありません。データ管理者にご相談ください。',
    DORIS_IDENTITY_MISMATCH:'物理クラスタの識別情報が登録内容と一致しません。接続先を確認してください。',
    DORIS_IDENTITY_UNKNOWN:'物理クラスタを識別できません。検証済みのクラスタを選んでください。',
    DORIS_CONNECTION_FAILED:'ソースアカウントで接続できません。クラスタと接続設定を確認してください。',
    DORIS_MAPPING_INVALID:'データベース、テーブル、列の識別子を確認してください。',
    DORIS_MASKED_SECRET:'テストにはパスワードの再入力が必要です。保存時に保持されたパスワードで再検証します。',
    DORIS_READ_UNCONFIRMED:'読み取りを確認できません。テーブル、列、権限を確認してください。',
    DORIS_TABLE_READABLE:'クラスタの識別情報が一致し、テーブルは読み取り可能です。個別の列は未登録です。',
    DORIS_FIELDS_READABLE:'クラスタの識別情報が一致し、テーブルと登録列は読み取り可能です。',
  },
};

export function dorisReadMessage(locale: keyof typeof dorisReadCopy, code?: string) {
  const messages = dorisReadCopy[locale];
  return code?.startsWith('DORIS_') && Object.prototype.hasOwnProperty.call(messages, code)
    ? messages[code as keyof typeof messages] : undefined;
}
