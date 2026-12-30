import { useEffect, useRef } from 'react';
import { basicSetup } from 'codemirror';
import { EditorState } from '@codemirror/state';
import { EditorView } from '@codemirror/view';
import { sql, MySQL } from '@codemirror/lang-sql';
import { python } from '@codemirror/lang-python';
import { StreamLanguage } from '@codemirror/language';
import { shell } from '@codemirror/legacy-modes/mode/shell';
import { oneDark } from '@codemirror/theme-one-dark';
import { openSearchPanel } from '@codemirror/search';
import { Search, WandSparkles } from 'lucide-react';
import { useTheme } from '../../theme/ThemeContext';
import { useI18n } from '../../i18n/I18nContext';
import type { Engine } from './model';

const words:Record<string,string>={
  Find:'find',Replace:'replace',next:'nextHit',previous:'previousHit',all:'allHit',
  'match case':'caseMatch',regexp:'regex','by word':'word',replace:'replace','replace all':'replaceAll',close:'close'
};

/** 只在頁籤、方言或主題變更時重建編輯器，外部回填內容時保持游標與歷史可用。 */
export function ScriptEditor({value,type,change,schema,readOnly,report,cursorKey,cursors}: {
  cursorKey:number; cursors:Map<number,{anchor:number;head:number}>;
  value:string; type:Engine; change:(text:string)=>void; schema:Record<string,string[]>;
  readOnly:boolean; report:(e:unknown)=>void;
}) {
  const root = useRef<HTMLDivElement>(null);
  const view = useRef<EditorView>();
  const listener = useRef(change);
  listener.current = change;
  const { isDark } = useTheme();
  const { t,locale } = useI18n();
  useEffect(() => {
    const language = type === 'PYTHON' ? python() : type === 'SHELL' ? StreamLanguage.define(shell)
      : sql({dialect: MySQL, schema, upperCaseKeywords:true});
    const editor = new EditorView({parent:root.current!,doc:value,extensions:[
      EditorState.phrases.of(Object.fromEntries(Object.entries(words).map(([key,id])=>[key,t(('ux.'+id) as Parameters<typeof t>[0])]))),
      basicSetup,language,isDark ? oneDark : [],EditorState.readOnly.of(readOnly),
      EditorView.updateListener.of(update => {
        if (!readOnly && update.docChanged) listener.current(update.state.doc.toString());
      }),
    ]});
    const caret=cursors.get(cursorKey);
    if(caret && Math.max(caret.anchor,caret.head)<=value.length)editor.dispatch({selection:caret,scrollIntoView:true});
    view.current = editor;
    // 只接受目前編輯器中可定位的行號，不從失敗訊息猜測缺失的來源位置。
    const jump=(event:Event)=>{
      const n=Number((event as CustomEvent).detail);
      if(!Number.isInteger(n)||n<1||n>editor.state.doc.lines)return;
      const line=editor.state.doc.line(n);
      editor.dispatch({selection:{anchor:line.from,head:line.to},scrollIntoView:true});
      editor.focus();
    };
    const measure=()=>editor.requestMeasure();
    window.addEventListener('bdp-fonts',measure);
    window.addEventListener('bdp-studio-line',jump);
    return () => {
      const {anchor,head}=editor.state.selection.main;
      cursors.set(cursorKey,{anchor,head});
      window.removeEventListener('bdp-fonts',measure);
      window.removeEventListener('bdp-studio-line',jump); editor.destroy(); view.current = undefined; };
  },[type,isDark,schema,readOnly,locale]);

  useEffect(() => {
    const editor = view.current;
    if (editor && editor.state.doc.toString() !== value) {
      editor.dispatch({changes:{from:0,to:editor.state.doc.length,insert:value}});
    }
  }, [value]);
  async function formatDocument() {
    const editor = view.current;
    if (!editor) return;
    try {
      const { format } = await import('sql-formatter');
      // 格式化模組為延遲載入，載入期間若切換任務或繼續輸入，絕不寫回舊文字。
      if (editor !== view.current || value !== editor.state.doc.toString()) return;
      const insert = format(value, {language:type === 'HIVE_SQL' ? 'hive' : 'mysql',
        keywordCase:'upper',paramTypes:{custom:[{regex:'\\$\\{[^}]+\\}'}]}});
      editor.dispatch({changes:{from:0,to:editor.state.doc.length,insert}});
    } catch (e) { report(e); }
  }
  return <div className="bd-editor">
    <div ref={root}/>
    <div className="bd-row px-2 py-1 border-y border-slate-200 dark:border-slate-800">
      <span className="mr-auto"/>
      {type.endsWith('_SQL') && !readOnly && <button className="bd-btn" onClick={formatDocument}>
        <WandSparkles size={13}/>{t('off.format')}</button>}
      <button className="bd-btn" onClick={() => { if (view.current) openSearchPanel(view.current); }}>
        <Search size={13}/>{t('off.replace')}</button>
    </div>
  </div>;
}

/** 逐區塊比對，歷史快照只讀，還原只回填當前草稿。 */
export function ScriptDiff({before,after}:{before:string;after:string}) {
  const root = useRef<HTMLDivElement>(null);
  const {isDark} = useTheme();
  useEffect(() => {
    const extensions = [EditorState.readOnly.of(true),EditorView.lineWrapping,isDark ? oneDark : []];
    let disposed = false;
    let merged: import('@codemirror/merge').MergeView | undefined;
    void import('@codemirror/merge').then(({MergeView}) => {
      if (!disposed && root.current) merged = new MergeView({parent:root.current,a:{doc:before,extensions},b:{doc:after,extensions},
        collapseUnchanged:{margin:3,minSize:7}});
    }).catch(() => {
      // 差異元件載入失敗時仍保留可讀文字，禁止直接插入腳本 HTML。
      if (!disposed && root.current) root.current.textContent = before + '\n────────\n' + after;
    });
    return () => { disposed = true; merged?.destroy(); };
  },[before,after,isDark]);
  return <div className="bd-editor" ref={root}/>;
}
