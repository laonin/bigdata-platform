import {Component, Suspense, useEffect, useRef, useState, type ReactNode} from 'react';
import {ExternalLink, RefreshCw} from 'lucide-react';
import {useI18n} from '../i18n/I18nContext';

interface Props {children:ReactNode; back?:()=>void}
type Failure='asset'|'render';
export function moduleFailure(error:unknown):Failure {
  return error instanceof Error && /ChunkLoadError|dynamically imported module|module script|Loading chunk|preload CSS/i.test(error.name+' '+error.message)
    ? 'asset':'render';
}

// Keep the fallback in the application bundle. Never retry a rejected lazy import in a loop.
class Boundary extends Component<Props,{failure?:Failure}> {
  state:{failure?:Failure}={};
  static getDerivedStateFromError(error:unknown){return {failure:moduleFailure(error)};}
  render(){return this.state.failure?<Unavailable reason={this.state.failure} back={this.props.back}/>:this.props.children;}
}

function Unavailable({reason,back}:{reason:Failure;back?:()=>void}) {
  const {t}=useI18n();
  const [confirm,setConfirm]=useState(false);
  const heading=useRef<HTMLHeadingElement>(null);
  useEffect(()=>{if(!heading.current?.closest('[hidden]'))heading.current?.focus();},[]);
  return <section className="max-w-2xl p-5 space-y-4" data-testid="module-recovery" onKeyDown={e=>{if(e.key==='Escape')setConfirm(false);}}>
    <h2 ref={heading} tabIndex={-1} role="alert" className="font-semibold text-base">{t(reason==='asset'?'ux.versionChanged':'ux.moduleError')}</h2>
    <p className="text-sm leading-6">{t('ux.versionHint')}</p>
    <div className="flex flex-wrap gap-3">
      {back && <button className="bd-btn primary" onClick={back}>← {t('ux.toStudio')}</button>}
      <a className="bd-btn" href={window.location.pathname} target="_blank" rel="noopener noreferrer"><ExternalLink size={14}/>{t('ux.openLatest')}</a>
      <button className="bd-btn" aria-expanded={confirm} onClick={()=>setConfirm(!confirm)}><RefreshCw size={14}/>{t('ux.reloadPage')}</button>
    </div>
    {confirm && <div className="flex items-center gap-3 flex-wrap text-sm">
      <span>{t('ux.loseUnsaved')}</span>
      <button className="bd-btn" onClick={()=>setConfirm(false)}>{t('common.cancel')}</button>
      <button className="bd-btn danger" onClick={()=>window.location.reload()}>{t('ux.reloadPage')}</button>
    </div>}
  </section>;
}

export function ModuleBoundary({children,back}:Props){
  const {t}=useI18n();
  return <Boundary back={back}><Suspense fallback={<p role="status">{t('common.loading')}</p>}>{children}</Suspense></Boundary>;
}
