import {useEffect,useRef} from 'react';
import {useI18n} from '../../i18n/I18nContext';

const transition='bdp-before-query-switch';
export const allowSwitch=()=>window.dispatchEvent(new Event(transition,{cancelable:true}));

export function useQueryDraft(){
  const authored=useRef(false);
  const {t}=useI18n();
  useEffect(()=>{
    const guard=(event:Event)=>{
      if(authored.current && !window.confirm(t('ux.loseUnsaved')))event.preventDefault();
    };
    const warn=(event:BeforeUnloadEvent)=>{
      if(authored.current){event.preventDefault();event.returnValue='';}
    };
    window.addEventListener(transition,guard);
    window.addEventListener('beforeunload',warn);
    return ()=>{window.removeEventListener(transition,guard);window.removeEventListener('beforeunload',warn);};
  },[t]);
  return authored;
}
