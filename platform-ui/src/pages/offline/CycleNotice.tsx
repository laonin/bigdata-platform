import {useI18n} from '../../i18n/I18nContext';
import {usePermission} from '../../security/PermissionGate';
import type {Task} from './model';

const copy = {
  'zh-TW':{
    stopped:'發佈已阻擋。只在草稿排除依賴，不會改變線上關係。',
    link:'依賴', proposed:'本次擬發佈', published:'已發佈', draft:'草稿',
    review:'請核對本次依賴方向。若需解除已發佈的依賴，請先在該任務核對血緣並發佈變更，再回來複核。',
    contact:'請聯絡有血緣管理及發佈權限的維護者核對依賴方向。'
  },
  'zh-CN':{
    stopped:'发布已阻止。仅在草稿排除依赖，不会改变线上关系。',
    link:'依赖', proposed:'本次拟发布', published:'已发布', draft:'草稿',
    review:'请核对本次依赖方向。如需解除已发布的依赖，请先在该任务核对血缘并发布变更，再回来复核。',
    contact:'请联系有血缘管理及发布权限的维护者核对依赖方向。'
  },
  en:{
    stopped:'Publish blocked. Excluding a dependency in a draft leaves the published graph unchanged.',
    link:'depends on', proposed:'Proposed', published:'Published', draft:'Draft',
    review:'Check the direction of the proposed dependency. To remove a published link, review lineage and publish the change on that task first. Then review this task again.',
    contact:'Ask a maintainer with lineage management and publishing access to check the direction of the dependencies.'
  },
  ja:{
    stopped:'公開を停止しました。下書きから依存を除いても公開中の関係は変わりません。',
    link:'の依存先は', proposed:'今回の公開案', published:'公開済み', draft:'下書き',
    review:'今回の依存の向きを確認してください。公開済みの依存を解除するには、該当タスクでリネージを確認し、変更を公開してからここで再確認してください。',
    contact:'リネージ管理と公開の権限を持つ担当者に依存の向きの確認を依頼してください。'
  }
};

export function CycleNotice({tasks,path,publishId}:{
  tasks:Task[]; path:{id:number;name?:string}[]; publishId?:number;
}) {
  const {locale}=useI18n();
  const t=copy[locale];
  const {has,act}=usePermission();
  const publishing=publishId!==undefined;
  // TaskGraph checks task -> upstream. Only the publishing task replaces its published edges.
  const codes=new Map(tasks.map(task=>[task.id,task.code]));
  const labelOf=(node:{id:number;name?:string})=>codes.get(node.id) ?? node.name ?? ('#'+node.id);
  const visible=has('scheduler:lineage:view') && path.length>1 && path.every(node=>codes.has(node.id) || !!node.name);
  const review=visible && act('scheduler:lineage:manage') && act('scheduler:task:edit') && act('scheduler:task:publish');
  return <>
    {publishing && <span> {t.stopped}</span>}
    {visible && <p className="font-mono text-xs my-1 break-all" data-testid="cycle-chain">
      {path.map(labelOf).join(' → ')}
    </p>}
    {visible && <ol className="my-1 max-h-32 overflow-auto break-all" tabIndex={0}>
      {path.slice(0,-1).map((node,index)=>{
        const id=node.id;
        const kind=!publishing?'draft':id===publishId?'proposed':'published';
        const upstream=path[index+1];
        return <li key={index} data-cycle-edge={kind}>
          <strong>{t[kind]}</strong> · {labelOf(node)} #{id} {t.link} {labelOf(upstream)} #{upstream.id}
        </li>;
      })}
    </ol>}
    {publishing && <p data-cycle-recovery={review?'review':'contact'}>{review?t.review:t.contact}</p>}
  </>;
}
