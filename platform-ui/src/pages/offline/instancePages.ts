import {useContext, useLayoutEffect, useMemo, useRef, useState} from 'react';
import {WorkspaceVisible} from '../../hooks/useVisibleOverlay';
import {offlineApi} from '../../api/offline';
import type {Run} from './model';
import type {Workspace} from './useOffline';

// RunStore.list: descending IDs, exclusive cursor, no total or lookahead.
export const batchLimit=500;
interface Page {before:number; rows:Run[]; full:boolean}
type Read={index:number; before:number};

function tail(page:Page){return page.rows[page.rows.length-1]?.id}

export function runPage(rows:Run[],before=Infinity):Page {
  const unique=new Map<number,Run>();
  for(const row of rows){
    if(!Number.isSafeInteger(row.id) || row.id<=0 || row.id>=before)continue;
    if(!unique.has(row.id))unique.set(row.id,row);
  }
  return {before,full:rows.length>=batchLimit,rows:[...unique.values()].sort((a,b)=>b.id-a.id)};
}

export function matchesRun(run:Run,term:string,name:string,code?:string){
  const q=term.trim().toLowerCase();
  if(/^#\d+$/.test(q))return run.id===Number(q.slice(1));
  return [name,code,String(run.id),run.reason].some(value=>value?.toLowerCase().includes(q));
}

/** Pages are snapshots. Only the head polls. Each manual refresh also reads the visible cursor. */
export function useInstancePages(data:Workspace,active:boolean,criteria:string){
  const visible=useContext(WorkspaceVisible);
  const head=useMemo(()=>runPage(data.runs),[data.runs]);
  const [history,setHistory]=useState<Page[]>([]);
  const [index,setIndex]=useState(0);
  const [end,setEnd]=useState<number>();
  const [pending,setPending]=useState<Read>();
  const [failed,setFailed]=useState<Read>();
  const current=useRef<Read>();
  const manual=useRef(data.runRefresh);
  const pages=useMemo(()=>[head,...history],[head,history]);
  const page=pages[index];
  const cursor=tail(page);
  const more=!!cursor && page.full && cursor!==end;
  // A live first page can advance while someone reads a historical snapshot.
  // A gap between two page boundaries is not evidence that a search is exhaustive.
  const complete=pages.every((entry,i)=>i+1===pages.length
    ? !entry.full || tail(entry)===end
    : tail(entry)===pages[i+1].before);

  function invalidate(){
    current.current=undefined;
    setPending(undefined);
    setFailed(undefined);
  }

  async function load(read:Read){
    current.current=read;
    setPending(read);
    setFailed(undefined);
    try{
      const rows=await offlineApi.runs(read.before);
      if(current.current!==read)return;
      const result=runPage(rows,read.before);
      if(rows.length && !result.rows.length)throw new Error('Non-advancing instance cursor');
      // A full last page requires one empty probe. Keep the last real page visible.
      if(!result.rows.length){
        setEnd(read.before);
        setHistory(old=>old.slice(0,read.index-1));
        setIndex(read.index-1);
        return;
      }
      setHistory(old=>{
        const previous=old[read.index-1];
        const same=previous?.before===read.before && tail(previous)===tail(result);
        return [...old.slice(0,read.index-1),result,...(same && result.full?old.slice(read.index):[])];
      });
      setIndex(read.index);
      setEnd(undefined);
    }catch{
      if(current.current===read)setFailed(read);
    }finally{
      if(current.current===read){current.current=undefined;setPending(undefined)}
    }
  }

  useLayoutEffect(()=>{
    invalidate();
    return ()=>{current.current=undefined};
  },[visible,active,criteria]);
  useLayoutEffect(()=>{
    if(manual.current===data.runRefresh)return;
    manual.current=data.runRefresh;
    invalidate();
    setEnd(undefined);
    if(visible && active && index)void load({index,before:page.before});
  },[data.runRefresh]);

  function go(to:number){
    invalidate();
    if(!to){setIndex(0);return}
    const before=to===index+1 ? cursor : pages[to]?.before;
    if(before)void load({index:to,before});
  }
  const all=useMemo(()=>pages.length===1 ? head.rows : runPage(pages.flatMap(p=>p.rows)).rows,[head,pages]);
  return {pages,index,page,all,more,complete,go,pending,failed,retry:()=>{if(failed)void load(failed)}};
}
