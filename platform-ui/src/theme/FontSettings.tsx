import React, { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Type } from 'lucide-react';
import { useI18n } from '../i18n/I18nContext';
import { useModalBehavior } from '../hooks/useModalBehavior';
import { automatic, editors, fontKey, interfaces, readFonts, stacks, type Fonts } from './typography';

function initialFonts() {
  try { return readFonts(localStorage.getItem(fontKey)); }
  catch { return automatic; }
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
  const field=(kind:keyof Fonts,fonts:Record<string,string>)=><label>
    {t(kind==='ui'?'ux.uiFont':'ux.codeFont')}
    <select ref={kind==='ui'?first:undefined} data-testid={'font-'+kind} value={current[kind]}
      onChange={e=>setDraft({...current,[kind]:e.target.value})}>
      <option value="auto">{t(kind==='ui'?'ux.byLocale':'ux.bySystem')}</option>
      {Object.entries(fonts).map(([id,name])=><option value={id} key={id} disabled={missing.includes(name)}>
        {name}{missing.includes(name)?' · '+t('ux.fontMissing'):''}
      </option>)}
    </select>
  </label>;
  return createPortal(<div className="type-backdrop" role="dialog" aria-modal="true" aria-labelledby="font-heading"
    onClick={e=>{if(e.target===e.currentTarget)cancel();}}>
    <div className="type-sheet" ref={modal}>
      <h2 id="font-heading">{t('ux.fonts')}</h2>
      <p>{t('ux.fontHint')} {t('ux.fontLocal')}</p>
      {field('ui',interfaces)}
      <div className="type-preview" data-testid="preview-ui">{t('nav.schedulerFull')}  ·  Orders 2026 / 12 / 30</div>
      {field('code',editors)}
      <pre className="type-preview" data-testid="preview-code">-- {t('ux.codeSample')}{'\n'}SELECT COUNT(*) FROM orders{'\n'}WHERE amount &gt;= 100.50</pre>
      {temporary && <p role="status">{t('ux.tempFont')} <button type="button" className="underline" onClick={()=>{setSaved(current);cancel();}}>{t('ux.applyOnce')}</button></p>}
      <footer>
        <button type="button" data-testid="font-reset" onClick={()=>setDraft(automatic)}>{t('ux.fontReset')}</button>
        <button type="button" data-testid="font-cancel" onClick={cancel}>{t('common.cancel')}</button>
        <button type="button" className="type-primary" data-testid="font-save" onClick={save}>{t('common.save')}</button>
      </footer>
    </div>
  </div>,document.body);
}
