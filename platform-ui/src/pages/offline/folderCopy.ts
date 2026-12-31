// Folder writes never include task contents. A missing folder stays explicit in local drafts.
export const folderCopy={
  'zh-TW':{
    manage:'管理目錄',to:'移到',move:'移動目錄',choose:'選擇新位置',path:'目前位置',
    impact:'子目錄與任務一同移動。未存編輯和已發佈版本不會改變。',
    remove:'刪除空目錄',confirm:'此操作無法復原。若已新增任務或子目錄，系統將拒絕刪除。',
    occupied:'請先移出全部任務和子目錄。',local:'本頁有未存草稿使用此目錄，請先將草稿移到別處。',
    stale:'目錄已變更或不存在。請重新整理並核對位置。',missing:'目錄不可用，請另選位置。',duplicate:'此位置已有同名目錄。',
    failed:'未能確認變更，請先重新整理目錄。',denied:'無權執行此操作。',reload:'重新整理目錄',
  },
  'zh-CN':{
    manage:'管理目录',to:'移至',move:'移动目录',choose:'选择新位置',path:'当前位置',
    impact:'子目录与任务一起移动。未保存的编辑和已发布版本不会改变。',
    remove:'删除空目录',confirm:'此操作无法恢复。若已新增任务或子目录，系统将拒绝删除。',
    occupied:'请先移出全部任务和子目录。',local:'本页有未保存的草稿使用此目录，请先将草稿移到别处。',
    stale:'目录已变更或不存在。请刷新并核对位置。',missing:'目录不可用，请另选位置。',duplicate:'此位置已有同名目录。',
    failed:'未能确认变更，请先刷新目录。',denied:'无权执行此操作。',reload:'刷新目录',
  },
  en:{
    manage:'Manage folder',to:'Move to',move:'Move folder',choose:'Choose a destination',path:'Current location',
    impact:'Tasks and subfolders move together. Unsaved edits and published versions stay unchanged.',
    remove:'Delete empty folder',confirm:'This cannot be undone. Deletion will stop if a task or folder has been added.',
    occupied:'Move all tasks and subfolders out first.',local:'An unsaved draft on this page uses this folder. Move the draft first.',
    stale:'The folder changed or is unavailable. Refresh and review the location.',missing:'Folder unavailable. Choose another location.',duplicate:'A folder with this name already exists here.',
    failed:'Change unconfirmed. Refresh the folder list first.',denied:'You do not have permission for this action.',reload:'Refresh folder list',
  },
  ja:{
    manage:'フォルダーを管理',to:'移動先',move:'フォルダーを移動',choose:'移動先を選択',path:'現在の場所',
    impact:'タスクとサブフォルダーも移動します。未保存の編集内容と公開済みのバージョンは変わりません。',
    remove:'空のフォルダーを削除',confirm:'この操作は元に戻せません。タスクやフォルダーが追加されていた場合は削除を中止します。',
    occupied:'先にすべてのタスクとサブフォルダーを移動してください。',local:'このページに未保存の下書きがあります。先に別の場所へ移動してください。',
    stale:'フォルダーが変更されたか利用できません。更新して場所を確認してください。',missing:'フォルダーを利用できません。別の場所を選択してください。',duplicate:'同じ名前のフォルダーがあります。',
    failed:'変更を確認できません。先に一覧を更新してください。',denied:'この操作を行う権限がありません。',reload:'一覧を更新',
  },
};
