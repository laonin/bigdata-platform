import {MySQL} from '@codemirror/lang-sql';

// Only choose a range. The server still parses and authorizes the exact submitted SQL.
export function currentStatement(text:string,caret:number) {
  if(caret<0 || caret>text.length || !text.trim() || text.length>262144)return;
  const tree=MySQL.language.parser.parse(text);
  const statements=tree.topNode.getChildren('Statement');
  if(!statements.length)return;
  // A cursor immediately after a delimiter belongs to the preceding statement.
  const match=statements.find(node=>node.from===caret) ??
    statements.find(node=>node.to>=caret) ?? statements[statements.length-1];
  const {from,to}=match;
  return {from,to,text:text.slice(from,to)};
}
