import React, { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Type } from 'lucide-react';
import { useI18n } from '../i18n/I18nContext';
import { useModalBehavior } from '../hooks/useModalBehavior';
import { automatic, editors, fontKey, interfaces, readFonts, stacks, type Fonts } from './typography';

const hints = {
  'zh-TW': {undo:'復原此項', fallback:'此字體目前無法使用。保留選擇，改用本機回退字體。'},
  'zh-CN': {undo:'还原此项', fallback:'此字体当前不可用。保留选择，改用本机回退字体。'},
  en: {undo:'Revert', fallback:'This font is unavailable. Your choice is kept while a local fallback is used.'},
  ja: {undo:'元に戻す', fallback:'このフォントは利用できません。選択を保持し、端末の代替フォントで表示します。'},
};

function initialFonts() {
  try { return readFonts(localStorage.getItem(fontKey)); }
  catch { return automatic; }
}

// Keyboard focus on a native select only reveals the control. Include the
// sample when both fit, without displacing focus at large text sizes.
function revealSample(control: HTMLElement) {
  const group=control.closest<HTMLElement>('.type-sample');
  const viewport=group?.parentElement;
  if(group && viewport && group.offsetHeight+20<=viewport.clientHeight){
    group.scrollIntoView({block:'nearest',behavior:'instant'});
  }
}

const Preferences=React.createContext(()=>{});
export function FontProvider({children}:{children:React.ReactNode}) {
  const [open,setOpen]=useState(false);
  return <Preferences.Provider value={()=>setOpen(true)}>
    {children}
    <FontSettings open={open} close={()=>setOpen(false)}/>
  </Preferences.Provider>;
}

export function FontButton({onClick, compact=false}: {onClick?:()=>void; compact?:boolean}) {
  const {t}=useI18n();
  const show=React.useContext(Preferences);
  return <button type="button" data-testid="font-settings" className="font-launch" aria-haspopup="dialog"
    aria-label={t('ux.fonts')} title={t('ux.fonts')} onClick={()=>{onClick?.();show();}}>
    <Type size={17}/>{t(compact?'ux.fontShort':'ux.fonts')}
  </button>;
}

export function FontSettings({open, close}: {open:boolean; close:()=>void}) {
  const {t,locale}=useI18n();
  const [saved,setSaved]=useState(initialFonts);
  const [draft,setDraft]=useState<Fonts>();
  const [missing,setMissing]=useState<string[]>([]);
  const [temporary,setTemporary]=useState(false);
  const first=useRef<HTMLSelectElement>(null);
  const code=useRef<HTMLSelectElement>(null);
  const cancel=()=>{setTemporary(false);setDraft(undefined);close();};
  const modal=useModalBehavior(open,cancel,{
    initialFocusRef:first,
    returnFocusSelector:'[data-testid="mobile-menu-btn"], [data-testid="header-user-menu-btn"], [data-testid="font-settings"]',
  });
  const current=open && draft ? draft : saved;

  useLayoutEffect(()=>{
    const family=stacks(current,locale);
    const style=document.documentElement.style;
    style.setProperty('--bdp-ui',family.ui);
    style.setProperty('--bdp-code',family.code);
    window.dispatchEvent(new Event('bdp-fonts'));
  },[current,locale]);

  useLayoutEffect(()=>{
    if(!open)return;
    const active=document.activeElement;
    if(active instanceof HTMLSelectElement && (active===first.current || active===code.current)) revealSample(active);
  },[open,current,missing,locale]);

  useEffect(()=>{
    if(!open || typeof FontFace==='undefined')return;
    let disposed=false;
    // Probe only the listed local faces, never enumerate installed fonts or fetch a file.
    Promise.all(Object.values({...interfaces,...editors}).map(async name=>{
      try {await new FontFace('bdp-local-probe','local("'+name+'")').load();return '';}
      catch {return name;}
    })).then(names=>{if(!disposed)setMissing(names.filter(Boolean));});
    return ()=>{disposed=true;};
  },[open]);

  if(!open)return null;
  const save=()=>{
    try {
      localStorage.setItem(fontKey,JSON.stringify(current));
      setSaved(current);
      cancel();
    } catch {setTemporary(true);}
  };
  const field=(kind:keyof Fonts,fonts:Record<string,string>)=>{
    const ref=kind==='ui'?first:code;
    const name=t(kind==='ui'?'ux.uiFont':'ux.codeFont');
    const id='font-'+kind;
    const unavailable=missing.includes(fonts[current[kind]]);
    return <div className="type-field">
      <label htmlFor={id}>{name}</label>
      <select ref={ref} id={id} data-testid={id} value={current[kind]} onFocus={e=>revealSample(e.currentTarget)}
        aria-describedby={unavailable?id+'-fallback':undefined}
        onChange={e=>setDraft({...current,[kind]:e.target.value})}>
        <option value="auto">{t(kind==='ui'?'ux.byLocale':'ux.bySystem')}</option>
        {Object.entries(fonts).map(([value,face])=><option value={value} key={value} disabled={missing.includes(face)}>
          {face}{missing.includes(face)?' · '+t('ux.fontMissing'):''}
        </option>)}
      </select>
      {current[kind]!==saved[kind] && <button type="button" data-testid={'font-undo-'+kind}
        aria-label={hints[locale].undo+' · '+name}
        onClick={()=>{
          setDraft({...current,[kind]:saved[kind]});
          ref.current?.focus();
        }}>{hints[locale].undo}</button>}
      {unavailable && <p role="status" id={id+'-fallback'}>{hints[locale].fallback}</p>}
    </div>;
  };
  return createPortal(<div className="type-backdrop" role="dialog" aria-modal="true" aria-labelledby="font-heading"
    onClick={e=>{if(e.target===e.currentTarget)cancel();}}>
    <div className="type-sheet" ref={modal}>
      <div className="type-content">
        <h2 id="font-heading">{t('ux.fonts')}</h2>
        <p>{t('ux.fontHint')} {t('ux.fontLocal')}</p>
        <div className="type-sample">
          {field('ui',interfaces)}
          <div className="type-preview" data-testid="preview-ui">訂單 · 订单 · 注文 · Orders 0123456789</div>
        </div>
        <div className="type-sample">
          {field('code',editors)}
          <pre className="type-preview" data-testid="preview-code">-- 訂單 订单 注文 Orders{'\n'}SELECT 100.50 AS amount</pre>
        </div>
      </div>
      {temporary && <p role="status" className="type-temporary">{t('ux.tempFont')} <button type="button" data-testid="font-once" className="underline" onClick={()=>{setSaved(current);cancel();}}>{t('ux.applyOnce')}</button></p>}
      <footer>
        <button type="button" data-testid="font-reset" onClick={()=>setDraft(automatic)}>{t('ux.fontReset')}</button>
        <button type="button" data-testid="font-cancel" onClick={cancel}>{t('common.cancel')}</button>
        <button type="button" className="type-primary" data-testid="font-save" onClick={save}>{t('common.save')}</button>
      </footer>
    </div>
  </div>,document.body);
}
