import {createContext, useContext, useEffect, useRef} from 'react';

// Portals are mounted outside the hidden workspace. Dismiss only the overlay,
// leaving its owning document and editor mounted.
export const WorkspaceVisible=createContext(true);

export function useVisibleOverlay(open:boolean, dismiss:()=>void) {
  const visible=useContext(WorkspaceVisible);
  const cancel=useRef(dismiss);
  useEffect(()=>{cancel.current=dismiss;},[dismiss]);
  useEffect(()=>{
    if(open && !visible){
      cancel.current();
      const main=document.querySelector<HTMLElement>('main');
      if(document.activeElement===document.body) main?.focus({preventScroll:true});
    }
  },[open,visible]);
  return visible && open;
}
