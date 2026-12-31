import { useEffect, useRef, useState, type ReactNode } from 'react';
import { basicSetup } from 'codemirror';
import { isolateHistory } from '@codemirror/commands';
import {currentStatement} from './currentStatement';
import { Annotation, EditorState, Prec, Transaction } from '@codemirror/state';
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
export type EditorRangeReader=()=>{from:number;to:number;text:string}|null|undefined;
export type ReplaceSelection=(original:string, edit:{from:number;to:number;insert:string})=>boolean;
export type ReturnToEditor=(range?:{from:number;to:number})=>void;
// Loading a revision synchronizes the view. Only local edits invalidate the draft's lineage.
const syncDraft = Annotation.define<boolean>();

export function ScriptEditor({replaceSelection,returnToEditor,value,type,change,schema,readOnly,report,cursorKey,cursors,actions,rangeReader}: {
  replaceSelection?:{current:ReplaceSelection|null};
  returnToEditor?:{current:ReturnToEditor|null};
  rangeReader?:{current:EditorRangeReader|null};
  actions?:(selected:boolean,getSql:()=>string|undefined,button:React.RefObject<HTMLButtonElement>,
    statement:()=>ReturnType<typeof currentStatement>)=>ReactNode;
  cursorKey:number; cursors:Map<number,{anchor:number;head:number}>;
  value:string; type:Engine; change:(text:string)=>void; schema:Record<string,string[]>;
  readOnly:boolean; report:(e:unknown)=>void;
}) {
  const root = useRef<HTMLDivElement>(null);
  const view = useRef<EditorView>();
  const runButton=useRef<HTMLButtonElement>(null);
  const readStatement=()=>{
    const state=view.current?.state;
    if(!state || !state.selection.main.empty || state.selection.ranges.length!==1 || state.doc.toString()!==value)return;
    return currentStatement(value,state.selection.main.head);
  };
  const [selected,setSelected] = useState(false);
  // Read the live primary selection at review time. Never execute the full buffer on a stale selection.
  const readSql = () => {
    const state = view.current?.state;
    if (!state || state.doc.toString() !== value || state.selection.ranges.length !== 1) return;
    const {empty,from,to} = state.selection.main;
    if (selected !== !empty) return;
    return empty ? value : state.sliceDoc(from,to);
  };
  const listener = useRef(change);
  listener.current = change;
  const { isDark } = useTheme();
  const { t,locale } = useI18n();
  useEffect(() => {
    const language = type === 'PYTHON' ? python() : type === 'SHELL' ? StreamLanguage.define(shell)
      : sql({dialect: MySQL, schema, upperCaseKeywords:true});
    const editor = new EditorView({parent:root.current!,doc:value,extensions:[
      EditorState.phrases.of(Object.fromEntries(Object.entries(words).map(([key,id])=>[key,t(('ux.'+id) as Parameters<typeof t>[0])]))),
      Prec.highest(EditorView.domEventHandlers({
        keydown(event,view){
          const button=runButton.current;
          if(!button || !view.hasFocus || event.isComposing || view.composing || event.key!=='Enter' ||
             !(event.ctrlKey||event.metaKey) || event.shiftKey || event.altKey ||
             !view.contentDOM.contains(event.target as Node))return false;
          event.preventDefault();
          if(!event.repeat && !button.disabled && !document.querySelector('[role="dialog"]'))button.click();
          return true;
        },
      })),
      basicSetup,language,isDark ? oneDark : [],EditorState.readOnly.of(readOnly),
      EditorView.updateListener.of(update => {
        if (update.selectionSet || update.docChanged) setSelected(!update.state.selection.main.empty);
        if (!readOnly && update.transactions.some(tr=>tr.docChanged && !tr.annotation(syncDraft))) {
          listener.current(update.state.doc.toString());
        }
      }),
    ]});
    const caret=cursors.get(cursorKey);
    if(caret && Math.max(caret.anchor,caret.head)<=value.length)editor.dispatch({selection:caret,scrollIntoView:true});
    setSelected(!editor.state.selection.main.empty);
    view.current = editor;
    if(returnToEditor)returnToEditor.current=range=>{
      if(view.current!==editor)return;
      if(range && range.to<=editor.state.doc.length)
        editor.dispatch({selection:{anchor:range.from,head:range.to},scrollIntoView:true});
      editor.focus();
      editor.dispatch({effects:EditorView.scrollIntoView(editor.state.selection.main,{y:'center'})});
      root.current?.closest('.bd-editor')?.scrollIntoView({block:'center'});
    };
    // Apply in the editor's own history. A whole-document dispatch expands a nonempty
    // selection to the entire script, including statements the user never selected.
    if (replaceSelection) replaceSelection.current=(original,{from,to,insert})=>{
      const state=editor.state;
      if(view.current!==editor || readOnly || state.selection.ranges.length!==1 ||
         state.selection.main.empty || state.selection.main.from!==from || state.selection.main.to!==to ||
         state.doc.toString()!==original) return false;
      const text=state.toText(insert);
      editor.dispatch({
        changes:{from,to,insert:text},selection:{anchor:from,head:from+text.length},scrollIntoView:true,
        // A quick keystroke after Apply must be independently undoable.
        annotations:isolateHistory.of('full'),
      });
      requestAnimationFrame(()=>{
        if(view.current===editor && root.current?.getClientRects().length && !document.querySelector('[role="dialog"]'))
          editor.focus();
      });
      return true;
    };
    if (rangeReader) rangeReader.current=()=>{
      const state=editor.state;
      if (view.current!==editor || state.selection.ranges.length!==1) return null;
      const {from,to,empty}=state.selection.main;
      return empty?undefined:{from,to,text:state.sliceDoc(from,to)};
    };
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
      if(replaceSelection)replaceSelection.current=null;
      if(rangeReader)rangeReader.current=null;
      if(returnToEditor)returnToEditor.current=null;
      window.removeEventListener('bdp-fonts',measure);
      window.removeEventListener('bdp-studio-line',jump); editor.destroy(); view.current = undefined; };
  },[type,isDark,schema,readOnly,locale]);

  useEffect(() => {
    const editor = view.current;
    if (editor && editor.state.doc.toString() !== value) {
      editor.dispatch({
        changes:{from:0,to:editor.state.doc.length,insert:value},
        selection:{anchor:0},
        annotations:[syncDraft.of(true),Transaction.addToHistory.of(false)],
      });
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
    <div className="bd-row bd-editor-tools px-2 py-1 border-y border-slate-200 dark:border-slate-800">
      {actions?.(selected,readSql,runButton,readStatement)}
      <span className="mr-auto"/>
      {type.endsWith('_SQL') && !readOnly && <button className="bd-btn" aria-label={t('off.format')} title={t('off.format')} onClick={formatDocument}>
        <WandSparkles size={16}/><span>{t('off.format')}</span></button>}
      <button className="bd-btn" aria-label={t('off.replace')} title={t('off.replace')} onClick={() => { if (view.current) openSearchPanel(view.current); }}>
        <Search size={16}/><span>{t('off.replace')}</span></button>
    </div>
    <div ref={root} className="bd-editor-body"/>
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
