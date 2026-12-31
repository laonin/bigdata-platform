import { useRef, useState } from 'react';

type Message = { key: string; value: string; partition: string; headers: string };
const empty: Message = { key:'', value:'', partition:'', headers:'' };

// Owned by DataExplorerPage, keyed by App's environment generation, user and exact grants.
// Only the current page keeps drafts. Neither the address nor the message is persisted.
export function useKafkaDrafts() {
  const [messages, setMessages] = useState(new Map<string,Message>());
  const [sending, setSending] = useState(new Set<string>());
  const pending = useRef(new Set<string>());
  return {
    read: (id:string) => messages.get(id) ?? empty,
    edit(id:string, change:Partial<Message>) {
      if (pending.current.has(id)) return;
      setMessages(previous => {
        const next = new Map(previous);
        const message = {...(previous.get(id) ?? empty), ...change};
        if (Object.values(message).some(Boolean)) next.set(id, message);
        else next.delete(id);
        return next;
      });
    },
    sending: (id:string) => sending.has(id),
    start(id:string) {
      if (pending.current.has(id)) return false;
      pending.current.add(id);
      setSending(new Set(pending.current));
      return true;
    },
    finish(id:string, confirmed:boolean) {
      pending.current.delete(id);
      setSending(new Set(pending.current));
      if (confirmed) setMessages(previous => {
        const next=new Map(previous);
        next.delete(id);
        return next;
      });
    },
  };
}

export const destinationCopy = {
  'zh-TW': {
    invalidPartition: '請選擇此主題的有效分區或清空以自動分配。',
    target:'目的地', cluster:'叢集', partition:'分區（選填）', auto:'自動分配',
    inventoryDenied:'無權讀取叢集清單，請向管理員核對目前環境的存取權限。',
    groupsDenied:'無權讀取消費組，請向管理員核對叢集與消費組的讀取權限。',
    denied:'無權發送至此目的地，請核對權限。', verify:'尚未確認寫入，請先查看目標主題，再決定是否重送。',
  },
  'zh-CN': {
    invalidPartition: '请选择此主题的有效分区或清空以自动分配。',
    target:'目标', cluster:'集群', partition:'分区（选填）', auto:'自动分配',
    inventoryDenied:'无权读取集群清单，请向管理员核对当前环境的访问权限。',
    groupsDenied:'无权读取消费组，请向管理员核对集群与消费组的读取权限。',
    denied:'无权发送至此目标，请核对权限。', verify:'尚未确认写入，请先查看目标主题，再决定是否重发。',
  },
  en: {
    invalidPartition: 'Choose an available partition or clear the field for automatic assignment.',
    target:'Destination', cluster:'Cluster', partition:'Partition (optional)', auto:'Automatic',
    inventoryDenied:'Cluster list access denied. Ask your administrator to check permissions for this environment.',
    groupsDenied:'Consumer group access denied. Ask your administrator to check cluster and consumer group read access.',
    denied:'Send access denied. Check permissions for this destination.', verify:'Write unconfirmed. Check the destination topic before resending.',
  },
  ja: {
    invalidPartition: '有効なパーティションを選択するか、空にして自動割り当てにしてください。',
    target:'送信先', cluster:'クラスター', partition:'パーティション（任意）', auto:'自動割り当て',
    inventoryDenied:'クラスター一覧を読み取る権限がありません。管理者にこの環境の権限を確認してください。',
    groupsDenied:'コンシューマーグループを読み取る権限がありません。管理者にクラスターとグループの参照権限を確認してください。',
    denied:'送信先への書き込み権限を確認してください。', verify:'書き込みを確認できません。再送する前に送信先のトピックを確認してください。',
  },
};
