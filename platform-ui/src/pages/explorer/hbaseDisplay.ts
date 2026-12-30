import type {Locale} from '../../i18n/I18nContext';

export const hbaseCopy = {
  'zh-TW': {
    family:'本頁顯示的列族', all:'全部列族', absent:'本頁沒有此列族的欄位，仍顯示列鍵。',
    empty:'空內容', missing:'未回傳', spaces:'只有空白', column:'欄位', expand:'展開欄位', collapse:'收合欄位',
    display:'顯示文字', hex:'十六進位', preview:'依 HBase 跳脫文字換算，僅供檢視。複製的是目前顯示文字。',
    unavailable:'無法核對跳脫格式，僅顯示回傳文字。', mismatch:'回應與所選資料表不符，已忽略。請重新查詢。',
  },
  'zh-CN': {
    family:'本页显示的列族', all:'全部列族', absent:'本页没有此列族的字段，仍显示行键。',
    empty:'空内容', missing:'未返回', spaces:'仅空白', column:'字段', expand:'展开字段', collapse:'收起字段',
    display:'显示文本', hex:'十六进制', preview:'按 HBase 转义文本换算，仅供查看。复制的是当前显示文本。',
    unavailable:'无法核对转义格式，仅显示返回文本。', mismatch:'响应与所选数据表不符，已忽略。请重新查询。',
  },
  en: {
    family:'Families shown on this page', all:'All families', absent:'No columns from this family on this page. Row keys are still shown.',
    empty:'Empty', missing:'Not returned', spaces:'Whitespace only', column:'Column', expand:'Show columns', collapse:'Hide columns',
    display:'Display text', hex:'Hex', preview:'Preview from HBase escapes. Copy takes the displayed text only.',
    unavailable:'Unrecognized escapes. Only the returned text is available.', mismatch:'Response for a different table ignored. Fetch again.',
  },
  ja: {
    family:'このページの列ファミリー', all:'すべて', absent:'このページに該当する列はありません。行キーは表示されます。',
    empty:'空の値', missing:'未返却', spaces:'空白のみ', column:'列', expand:'列を展開', collapse:'列を折りたたむ',
    display:'表示文字列', hex:'16 進数', preview:'HBase のエスケープ表記から変換したプレビューです。表示文字列のみコピーします。',
    unavailable:'エスケープ形式を確認できないため、表示文字列のみ利用できます。', mismatch:'別のテーブルの応答を破棄しました。再取得してください。',
  },
} satisfies Record<Locale, unknown>;

// HBaseCellCodec → Bytes.toStringBinary (2.6.2): printable ASCII except backslash,
// otherwise \xHH. This projection is never a startRow or a continuation token.
export function binaryKeyHex(key: string, binary: boolean): string | undefined {
  if (!binary) return;
  const parts: string[] = [];
  let escaped = false;
  for (let i = 0; i < key.length; i++) {
    const c = key.charCodeAt(i);
    if (c < 32 || c > 126) return;
    if (c !== 92) {
      parts.push(c.toString(16).toUpperCase());
      continue;
    }
    const token = key.slice(i, i+4);
    if (!/^\\x[0-9A-F]{2}$/.test(token)) return;
    const value = parseInt(token.slice(2),16);
    if (value >= 32 && value <= 126 && value !== 92) return;
    parts.push(token.slice(2));
    escaped = true;
    i += 3;
  }
  if (escaped) return parts.join(' ');
}

export function visibleColumns(columns: string[], family: string) {
  return family ? columns.filter(name => name.startsWith(family + ':')) : columns;
}
