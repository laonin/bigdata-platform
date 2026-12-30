import {useMemo} from 'react';
import {useI18n} from '../../i18n/I18nContext';
import type {Task} from './model';
import {directLinks} from './graph';

export function Neighbors({tasks,id,open}:{tasks:Task[];id:number;open:(task:Task)=>void}){
  const {t}=useI18n();
  const links=useMemo(()=>directLinks(tasks,id),[tasks,id]);
  if(!links.upstream.length&&!links.downstream.length)return <p className="bd-muted" data-testid="no-links">{t('ux.noLinks')}</p>;
  return <div className="dag-links">
    {(['upstream','downstream'] as const).map(key=><div key={key}>
      <span>{t(`off.${key}`)} · {links[key].length}</span>
      {links[key].map(({task,offset},i)=><button key={task.id+'-'+offset+'-'+i} type="button"
        className="ops-link" onClick={()=>open(task)}>#{task.id} · {task.code} {offset?'(T'+offset+')':''}</button>)}
    </div>)}
  </div>
}
