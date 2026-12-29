# BDP 權限矩陣與路由清單

本表依 V5 種子資料和 Spring MVC 映射整理。共 144 碼，含 59 個 API 權限。欄位「超、維、開、析、閱」依序代表 SUPER_ADMIN、PLATFORM_OPS、DATA_DEVELOPER、ANALYST、VIEWER。✓ 表示初始角色包含該碼，實際仍需帳戶、角色和權限定義全部啟用。

## 預設授權

| 權限碼 | 類型 | 父節點 | 超 | 維 | 開 | 析 | 閱 |
|---|---|---|:-:|:-:|:-:|:-:|:-:|
| `menu:ops` | MENU | — | ✓ | ✓ | ✓ | ✓ | ✓ |
| `tab:ops:components` | TAB | `menu:ops` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:ops:components:view` | BUTTON | `tab:ops:components` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `ops:components:view` | API | `button:ops:components:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:ops:components:probe` | BUTTON | `tab:ops:components` | ✓ | ✓ | — | — | — |
| `ops:components:probe` | API | `button:ops:components:probe` | ✓ | ✓ | — | — | — |
| `menu:datasources` | MENU | — | ✓ | ✓ | ✓ | ✓ | ✓ |
| `tab:datasources:datasource` | TAB | `menu:datasources` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:datasources:datasource:view` | BUTTON | `tab:datasources:datasource` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `datasources:datasource:view` | API | `button:datasources:datasource:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:datasources:datasource:create` | BUTTON | `tab:datasources:datasource` | ✓ | ✓ | — | — | — |
| `datasources:datasource:create` | API | `button:datasources:datasource:create` | ✓ | ✓ | — | — | — |
| `button:datasources:datasource:edit` | BUTTON | `tab:datasources:datasource` | ✓ | ✓ | — | — | — |
| `datasources:datasource:edit` | API | `button:datasources:datasource:edit` | ✓ | ✓ | — | — | — |
| `button:datasources:datasource:delete` | BUTTON | `tab:datasources:datasource` | ✓ | ✓ | — | — | — |
| `datasources:datasource:delete` | API | `button:datasources:datasource:delete` | ✓ | ✓ | — | — | — |
| `button:datasources:datasource:test` | BUTTON | `tab:datasources:datasource` | ✓ | ✓ | — | — | — |
| `datasources:datasource:test` | API | `button:datasources:datasource:test` | ✓ | ✓ | — | — | — |
| `menu:jobs` | MENU | — | ✓ | ✓ | ✓ | ✓ | ✓ |
| `tab:jobs:job` | TAB | `menu:jobs` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:jobs:job:view` | BUTTON | `tab:jobs:job` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `jobs:job:view` | API | `button:jobs:job:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:jobs:job:launch` | BUTTON | `tab:jobs:job` | ✓ | ✓ | — | — | — |
| `jobs:job:launch` | API | `button:jobs:job:launch` | ✓ | ✓ | — | — | — |
| `button:jobs:job:sync` | BUTTON | `tab:jobs:job` | ✓ | ✓ | — | — | — |
| `jobs:job:sync` | API | `button:jobs:job:sync` | ✓ | ✓ | — | — | — |
| `button:jobs:job:cancel` | BUTTON | `tab:jobs:job` | ✓ | ✓ | — | — | — |
| `jobs:job:cancel` | API | `button:jobs:job:cancel` | ✓ | ✓ | — | — | — |
| `button:jobs:job:reconcile` | BUTTON | `tab:jobs:job` | ✓ | ✓ | — | — | — |
| `jobs:job:reconcile` | API | `button:jobs:job:reconcile` | ✓ | ✓ | — | — | — |
| `menu:features` | MENU | — | ✓ | ✓ | ✓ | ✓ | ✓ |
| `tab:features:feature` | TAB | `menu:features` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:features:feature:view` | BUTTON | `tab:features:feature` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `features:feature:view` | API | `button:features:feature:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:features:feature:draft` | BUTTON | `tab:features:feature` | ✓ | ✓ | — | — | — |
| `features:feature:draft` | API | `button:features:feature:draft` | ✓ | ✓ | — | — | — |
| `button:features:feature:confirm` | BUTTON | `tab:features:feature` | ✓ | ✓ | — | — | — |
| `features:feature:confirm` | API | `button:features:feature:confirm` | ✓ | ✓ | — | — | — |
| `button:features:feature:verify` | BUTTON | `tab:features:feature` | ✓ | ✓ | — | — | — |
| `features:feature:verify` | API | `button:features:feature:verify` | ✓ | ✓ | — | — | — |
| `button:features:feature:query` | BUTTON | `tab:features:feature` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `features:feature:query` | API | `button:features:feature:query` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:features:feature:backfill` | BUTTON | `tab:features:feature` | ✓ | ✓ | — | — | — |
| `features:feature:backfill` | API | `button:features:feature:backfill` | ✓ | ✓ | — | — | — |
| `button:features:feature:ack` | BUTTON | `tab:features:feature` | ✓ | — | — | — | — |
| `features:feature:ack` | API | `button:features:feature:ack` | ✓ | — | — | — | — |
| `tab:features:knowledge` | TAB | `menu:features` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:features:knowledge:view` | BUTTON | `tab:features:knowledge` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `features:knowledge:view` | API | `button:features:knowledge:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:features:knowledge:rebuild` | BUTTON | `tab:features:knowledge` | ✓ | ✓ | — | — | — |
| `features:knowledge:rebuild` | API | `button:features:knowledge:rebuild` | ✓ | ✓ | — | — | — |
| `tab:features:ai` | TAB | `menu:features` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:features:ai:view` | BUTTON | `tab:features:ai` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `features:ai:view` | API | `button:features:ai:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:features:ai:dialogue` | BUTTON | `tab:features:ai` | ✓ | ✓ | — | — | — |
| `features:ai:dialogue` | API | `button:features:ai:dialogue` | ✓ | ✓ | — | — | — |
| `button:features:ai:archive` | BUTTON | `tab:features:ai` | ✓ | — | — | — | — |
| `features:ai:archive` | API | `button:features:ai:archive` | ✓ | — | — | — | — |
| `menu:explorer` | MENU | — | ✓ | ✓ | ✓ | ✓ | ✓ |
| `tab:explorer:kafka` | TAB | `menu:explorer` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:explorer:kafka:view` | BUTTON | `tab:explorer:kafka` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `explorer:kafka:view` | API | `button:explorer:kafka:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:explorer:kafka:create` | BUTTON | `tab:explorer:kafka` | ✓ | ✓ | — | — | — |
| `explorer:kafka:create` | API | `button:explorer:kafka:create` | ✓ | ✓ | — | — | — |
| `button:explorer:kafka:produce` | BUTTON | `tab:explorer:kafka` | ✓ | ✓ | — | — | — |
| `explorer:kafka:produce` | API | `button:explorer:kafka:produce` | ✓ | ✓ | — | — | — |
| `tab:explorer:hbase` | TAB | `menu:explorer` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:explorer:hbase:view` | BUTTON | `tab:explorer:hbase` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `explorer:hbase:view` | API | `button:explorer:hbase:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:explorer:hbase:sql` | BUTTON | `tab:explorer:hbase` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `explorer:hbase:sql` | API | `button:explorer:hbase:sql` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `tab:explorer:doris` | TAB | `menu:explorer` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:explorer:doris:view` | BUTTON | `tab:explorer:doris` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `explorer:doris:view` | API | `button:explorer:doris:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:explorer:doris:sql` | BUTTON | `tab:explorer:doris` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `explorer:doris:sql` | API | `button:explorer:doris:sql` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `menu:admin` | MENU | — | ✓ | — | — | — | — |
| `tab:admin:environment` | TAB | `menu:admin` | ✓ | — | — | — | — |
| `button:admin:environment:view` | BUTTON | `tab:admin:environment` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `admin:environment:view` | API | `button:admin:environment:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `tab:admin:cluster` | TAB | `menu:admin` | ✓ | — | — | — | — |
| `button:admin:cluster:view` | BUTTON | `tab:admin:cluster` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `admin:cluster:view` | API | `button:admin:cluster:view` | ✓ | ✓ | ✓ | ✓ | ✓ |
| `button:admin:environment:manage` | BUTTON | `tab:admin:environment` | ✓ | — | — | — | — |
| `admin:environment:manage` | API | `button:admin:environment:manage` | ✓ | — | — | — | — |
| `button:admin:cluster:manage` | BUTTON | `tab:admin:cluster` | ✓ | — | — | — | — |
| `admin:cluster:manage` | API | `button:admin:cluster:manage` | ✓ | — | — | — | — |
| `button:admin:cluster:test` | BUTTON | `tab:admin:cluster` | ✓ | — | — | — | — |
| `admin:cluster:test` | API | `button:admin:cluster:test` | ✓ | — | — | — | — |
| `tab:admin:user` | TAB | `menu:admin` | ✓ | — | — | — | — |
| `button:admin:user:view` | BUTTON | `tab:admin:user` | ✓ | — | — | — | — |
| `admin:user:view` | API | `button:admin:user:view` | ✓ | — | — | — | — |
| `button:admin:user:manage` | BUTTON | `tab:admin:user` | ✓ | — | — | — | — |
| `admin:user:manage` | API | `button:admin:user:manage` | ✓ | — | — | — | — |
| `tab:admin:audit` | TAB | `menu:admin` | ✓ | — | — | — | — |
| `button:admin:audit:view` | BUTTON | `tab:admin:audit` | ✓ | — | — | — | — |
| `admin:audit:view` | API | `button:admin:audit:view` | ✓ | — | — | — | — |
| `tab:admin:ai` | TAB | `menu:admin` | ✓ | — | — | — | — |
| `button:admin:ai:configure` | BUTTON | `tab:admin:ai` | ✓ | — | — | — | — |
| `admin:ai:configure` | API | `button:admin:ai:configure` | ✓ | — | — | — | — |
| `tab:admin:rbac` | TAB | `menu:admin` | ✓ | — | — | — | — |
| `button:admin:rbac:view` | BUTTON | `tab:admin:rbac` | ✓ | — | — | — | — |
| `admin:rbac:view` | API | `button:admin:rbac:view` | ✓ | — | — | — | — |
| `button:admin:rbac:manage` | BUTTON | `tab:admin:rbac` | ✓ | — | — | — | — |
| `admin:rbac:manage` | API | `button:admin:rbac:manage` | ✓ | — | — | — | — |
| `menu:scheduler` | MENU | — | ✓ | — | ✓ | — | — |
| `tab:scheduler:task` | TAB | `menu:scheduler` | ✓ | — | ✓ | — | — |
| `button:scheduler:task:view` | BUTTON | `tab:scheduler:task` | ✓ | — | ✓ | — | — |
| `scheduler:task:view` | API | `button:scheduler:task:view` | ✓ | — | ✓ | — | — |
| `button:scheduler:task:create` | BUTTON | `tab:scheduler:task` | ✓ | — | ✓ | — | — |
| `scheduler:task:create` | API | `button:scheduler:task:create` | ✓ | — | ✓ | — | — |
| `button:scheduler:task:edit` | BUTTON | `tab:scheduler:task` | ✓ | — | ✓ | — | — |
| `scheduler:task:edit` | API | `button:scheduler:task:edit` | ✓ | — | ✓ | — | — |
| `button:scheduler:task:delete` | BUTTON | `tab:scheduler:task` | ✓ | — | ✓ | — | — |
| `scheduler:task:delete` | API | `button:scheduler:task:delete` | ✓ | — | ✓ | — | — |
| `button:scheduler:task:publish` | BUTTON | `tab:scheduler:task` | ✓ | — | ✓ | — | — |
| `scheduler:task:publish` | API | `button:scheduler:task:publish` | ✓ | — | ✓ | — | — |
| `button:scheduler:task:testrun` | BUTTON | `tab:scheduler:task` | ✓ | — | ✓ | — | — |
| `scheduler:task:testrun` | API | `button:scheduler:task:testrun` | ✓ | — | ✓ | — | — |
| `button:scheduler:task:shell` | BUTTON | `tab:scheduler:task` | ✓ | — | — | — | — |
| `scheduler:task:shell` | API | `button:scheduler:task:shell` | ✓ | — | — | — | — |
| `button:scheduler:task:schedule` | BUTTON | `tab:scheduler:task` | ✓ | — | ✓ | — | — |
| `scheduler:task:schedule` | API | `button:scheduler:task:schedule` | ✓ | — | ✓ | — | — |
| `tab:scheduler:instance` | TAB | `menu:scheduler` | ✓ | — | ✓ | — | — |
| `button:scheduler:instance:view` | BUTTON | `tab:scheduler:instance` | ✓ | — | ✓ | — | — |
| `scheduler:instance:view` | API | `button:scheduler:instance:view` | ✓ | — | ✓ | — | — |
| `button:scheduler:instance:rerun` | BUTTON | `tab:scheduler:instance` | ✓ | — | ✓ | — | — |
| `scheduler:instance:rerun` | API | `button:scheduler:instance:rerun` | ✓ | — | ✓ | — | — |
| `button:scheduler:instance:cascade` | BUTTON | `tab:scheduler:instance` | ✓ | — | ✓ | — | — |
| `scheduler:instance:cascade` | API | `button:scheduler:instance:cascade` | ✓ | — | ✓ | — | — |
| `button:scheduler:instance:kill` | BUTTON | `tab:scheduler:instance` | ✓ | — | ✓ | — | — |
| `scheduler:instance:kill` | API | `button:scheduler:instance:kill` | ✓ | — | ✓ | — | — |
| `button:scheduler:instance:log` | BUTTON | `tab:scheduler:instance` | ✓ | — | ✓ | — | — |
| `scheduler:instance:log` | API | `button:scheduler:instance:log` | ✓ | — | ✓ | — | — |
| `tab:scheduler:backfill` | TAB | `menu:scheduler` | ✓ | — | ✓ | — | — |
| `button:scheduler:backfill:create` | BUTTON | `tab:scheduler:backfill` | ✓ | — | ✓ | — | — |
| `scheduler:backfill:create` | API | `button:scheduler:backfill:create` | ✓ | — | ✓ | — | — |
| `button:scheduler:backfill:cancel` | BUTTON | `tab:scheduler:backfill` | ✓ | — | ✓ | — | — |
| `scheduler:backfill:cancel` | API | `button:scheduler:backfill:cancel` | ✓ | — | ✓ | — | — |
| `tab:scheduler:lineage` | TAB | `menu:scheduler` | ✓ | — | ✓ | — | — |
| `button:scheduler:lineage:view` | BUTTON | `tab:scheduler:lineage` | ✓ | — | ✓ | — | — |
| `scheduler:lineage:view` | API | `button:scheduler:lineage:view` | ✓ | — | ✓ | — | — |
| `button:scheduler:lineage:manage` | BUTTON | `tab:scheduler:lineage` | ✓ | — | ✓ | — | — |
| `scheduler:lineage:manage` | API | `button:scheduler:lineage:manage` | ✓ | — | ✓ | — | — |

## 計算與前端行為

- 每個受保護請求從主庫合併 ALL 與當前環境主鍵的有效繫結。全域治理碼限 ALL，包含 admin 下的 user、audit、rbac、ai，另含 admin:environment:manage、features:ai:archive 與對應按鈕。SUPER_ADMIN 只可繫結 ALL。環境的選單可見性與業務 API 分開判斷。
- 角色樹勾父節點可選取下層 UI 資源。授予 API 需明確勾選，並補上可見性所需的父項。取消父項移除整棵子樹。矩陣 ALL 開關作用於單一權限碼，停用選單不會撤銷 API。要阻止請求，應停用對應 API 或移除繫結。管理入口、帳戶、環境與授權復原路徑受保護。
- 例子中 dev、staging、prod 的 ID 分別為 11、12、13。給同一帳戶 VIEWER@ALL、DATA_DEVELOPER@11，可在 dev 編輯調度任務。staging 和 prod 保留平台基本讀取。若需在 prod 查看調度，加授自訂角色 @13，僅勾選 scheduler:task:view 及必要上層。不能以本地角色抵銷已由 ALL 授予的能力。
- 更新角色或繫結時傳入矩陣的 revision。409 時重新取得政策與差異再提交，禁止直接改版本重送。自鎖或最後超管保護也會回覆 409。提交結果在下一次受保護請求生效。前端切環境時清空既有授權並重新取得 /auth/me。

## 路由與額外條件

126 條映射中，119 條採業務權限碼。另有四個認證入口及三個內部工作負載入口。表中省略共同前綴 `/api/v1`。新增調度與治理入口分別在 `/offline-tasks` 及 `/rbac` 下。

| 方法 | 路徑 | 基礎權限或身份 | 來源 |
|---|---|---|---|
| GET | `/clusters` | `admin:cluster:view` | ClusterController |
| GET | `/clusters/{id}` | `admin:cluster:view` | ClusterController |
| POST | `/clusters` | `admin:cluster:manage` | ClusterController |
| PUT | `/clusters/{id}` | `admin:cluster:manage` | ClusterController |
| DELETE | `/clusters/{id}` | `admin:cluster:manage` | ClusterController |
| POST | `/clusters/test-connection` | `admin:cluster:test` | ClusterController |
| POST | `/clusters/{id}/test-connection` | `admin:cluster:test` | ClusterController |
| GET | `/cluster-plugins` | `admin:cluster:view` | ClusterPluginController |
| GET | `/cluster-plugins/{typeCode}` | `admin:cluster:view` | ClusterPluginController |
| GET | `/environments` | `admin:environment:view` | EnvironmentController |
| GET | `/environments/{id}` | `admin:environment:view` | EnvironmentController |
| POST | `/environments` | `admin:environment:manage` | EnvironmentController |
| PUT | `/environments/{id}` | `admin:environment:manage` | EnvironmentController |
| DELETE | `/environments/{id}` | `admin:environment:manage` | EnvironmentController |
| GET | `/explorer/doris/{clusterId}/databases` | `explorer:doris:view` | DorisExplorerController |
| GET | `/explorer/doris/{clusterId}/databases/{database}/tables` | `explorer:doris:view` | DorisExplorerController |
| GET | `/explorer/doris/{clusterId}/databases/{database}/tables/{table}/schema` | `explorer:doris:view` | DorisExplorerController |
| POST | `/explorer/doris/{clusterId}/sql` | `explorer:doris:sql` | DorisExplorerController |
| GET | `/explorer/hbase/{clusterId}/namespaces` | `explorer:hbase:view` | HBaseExplorerController |
| GET | `/explorer/hbase/{clusterId}/tables` | `explorer:hbase:view` | HBaseExplorerController |
| GET | `/explorer/hbase/{clusterId}/tables/{table}` | `explorer:hbase:view` | HBaseExplorerController |
| GET | `/explorer/hbase/{clusterId}/tables/{table}/rows` | `explorer:hbase:view` | HBaseExplorerController |
| POST | `/explorer/hbase/{clusterId}/sql` | `explorer:hbase:sql` | HBaseSqlController |
| GET | `/explorer/clusters` | `admin:cluster:view` | ExplorerClustersController |
| GET | `/explorer/kafka/{clusterId}/overview` | `explorer:kafka:view` | KafkaExplorerController |
| GET | `/explorer/kafka/{clusterId}/topics` | `explorer:kafka:view` | KafkaExplorerController |
| POST | `/explorer/kafka/{clusterId}/topics` | `explorer:kafka:create` | KafkaExplorerController |
| GET | `/explorer/kafka/{clusterId}/topics/{topic}` | `explorer:kafka:view` | KafkaExplorerController |
| GET | `/explorer/kafka/{clusterId}/topics/{topic}/messages` | `explorer:kafka:view` | KafkaExplorerController |
| POST | `/explorer/kafka/{clusterId}/topics/{topic}/messages` | `explorer:kafka:produce` | KafkaExplorerController |
| GET | `/explorer/kafka/{clusterId}/consumer-groups` | `explorer:kafka:view` | KafkaExplorerController |
| GET | `/explorer/kafka/{clusterId}/consumer-groups/{groupId}` | `explorer:kafka:view` | KafkaExplorerController |
| POST | `/datasources` | `datasources:datasource:create` | DatasourceController |
| GET | `/datasources` | `datasources:datasource:view` | DatasourceController |
| GET | `/datasources/{id}` | `datasources:datasource:view` | DatasourceController |
| PUT | `/datasources/{id}` | `datasources:datasource:edit` | DatasourceController |
| DELETE | `/datasources/{id}` | `datasources:datasource:delete` | DatasourceController |
| POST | `/datasources/test-connection` | `datasources:datasource:test` | DatasourceController |
| GET | `/ai/status` | `features:ai:view` | AiFeatureDialogueController |
| GET | `/ai/models` | `features:ai:view` | AiFeatureDialogueController |
| GET | `/ai/config` | `admin:ai:configure` | AiFeatureDialogueController |
| PUT | `/ai/config` | `admin:ai:configure` | AiFeatureDialogueController |
| POST | `/ai/config/test` | `admin:ai:configure` | AiFeatureDialogueController |
| DELETE | `/ai/config` | `admin:ai:configure` | AiFeatureDialogueController |
| GET | `/ai/sessions` | `features:ai:view` | AiFeatureDialogueController |
| POST | `/ai/sessions` | `features:ai:dialogue` | AiFeatureDialogueController |
| GET | `/ai/sessions/{sessionId}` | `features:ai:view` | AiFeatureDialogueController |
| POST | `/ai/sessions/{sessionId}/turns` | `features:ai:dialogue` | AiFeatureDialogueController |
| POST | `/ai/sessions/{sessionId}/reset` | `features:ai:dialogue` | AiFeatureDialogueController |
| GET | `/features/metadata-context` | `features:feature:view` | FeatureOnboardingController |
| POST | `/features/draft` | `features:feature:draft` | FeatureOnboardingController |
| GET | `/features/draft/{draftId}` | `features:feature:view` | FeatureOnboardingController |
| PUT | `/features/draft/{draftId}` | `features:feature:draft` | FeatureOnboardingController |
| POST | `/features/draft/{draftId}/confirm` | `features:feature:confirm` | FeatureOnboardingController |
| POST | `/features/{id}/rebackfill` | `features:feature:backfill` | FeatureOnboardingController |
| POST | `/features/validate` | `features:feature:draft` | FeatureOnboardingController |
| POST | `/features/callback/load-ack` | `features:feature:ack` | FeatureOnboardingController |
| GET | `/features` | `features:feature:view` | FeatureOnboardingController |
| GET | `/features/pending` | `features:feature:view` | FeatureOnboardingController |
| GET | `/features/{id}` | `features:feature:view` | FeatureOnboardingController |
| POST | `/features/{featureId}/query-value` | `features:feature:query` | FeatureOnboardingController |
| POST | `/features/{featureId}/verify` | `features:feature:verify` | FeatureOnboardingController |
| GET | `/features/{featureId}/verify-logs` | `features:feature:view` | FeatureOnboardingController |
| GET | `/knowledge/features` | `features:knowledge:view` | FeatureKnowledgeController |
| GET | `/knowledge/features/{featureCode}` | `features:knowledge:view` | FeatureKnowledgeController |
| POST | `/knowledge/features/rebuild` | `features:knowledge:rebuild` | FeatureKnowledgeController |
| GET | `/ops/components` | `ops:components:view` | ComponentOpsController |
| GET | `/ops/components/{instanceCode}/health` | `ops:components:view` | ComponentOpsController |
| POST | `/ops/components/probe` | `ops:components:probe` | ComponentOpsController |
| POST | `/ops/components/{instanceCode}/probe` | `ops:components:probe` | ComponentOpsController |
| GET | `/ops/providers` | `ops:components:view` | ComponentOpsController |
| POST | `/jobs` | `jobs:job:launch` | ComputeJobController |
| GET | `/jobs` | `jobs:job:view` | ComputeJobController |
| GET | `/jobs/{id}` | `jobs:job:view` | ComputeJobController |
| POST | `/jobs/{id}/sync` | `jobs:job:sync` | ComputeJobController |
| POST | `/jobs/{id}/reconcile` | `jobs:job:reconcile` | ComputeJobController |
| POST | `/jobs/{id}/cancel` | `jobs:job:cancel` | ComputeJobController |
| GET | `/offline-tasks/batches` | `scheduler:instance:view` | BatchController |
| GET | `/offline-tasks/batches/downstream` | `scheduler:instance:view` | BatchController |
| POST | `/offline-tasks/batches/preview` | `scheduler:backfill:create` | BatchController |
| POST | `/offline-tasks/batches` | `scheduler:backfill:create` | BatchController |
| POST | `/offline-tasks/batches/{id}/pause` | `scheduler:backfill:cancel` | BatchController |
| POST | `/offline-tasks/batches/{id}/resume` | `scheduler:backfill:create` | BatchController |
| POST | `/offline-tasks/batches/{id}/cancel` | `scheduler:backfill:cancel` | BatchController |
| POST | `/offline-tasks/batches/{id}/retry` | `scheduler:backfill:create` | BatchController |
| GET | `/offline-tasks/{id}/features` | `scheduler:lineage:view` | LineageController |
| GET | `/offline-tasks/{id}/readiness` | `scheduler:lineage:view` | LineageController |
| PUT | `/offline-tasks/{id}/readiness` | `scheduler:lineage:manage` | LineageController |
| GET | `/offline-tasks/instances` | `scheduler:instance:view` | RunController |
| GET | `/offline-tasks/instances/{id}/logs` | `scheduler:instance:log` | RunController |
| POST | `/offline-tasks/instances/{id}/kill` | `scheduler:instance:kill` | RunController |
| GET | `/offline-tasks/workers` | `scheduler:instance:view` | RunController |
| GET | `/offline-tasks` | `scheduler:task:view` | TaskController |
| GET | `/offline-tasks/folders` | `scheduler:task:view` | TaskController |
| POST | `/offline-tasks/folders` | `scheduler:task:create` | TaskController |
| GET | `/offline-tasks/sources` | `scheduler:task:view` | TaskController |
| POST | `/offline-tasks` | `scheduler:task:create` | TaskController |
| PUT | `/offline-tasks/{id}` | `scheduler:task:edit` | TaskController |
| GET | `/offline-tasks/{id}/versions` | `scheduler:task:view` | TaskController |
| POST | `/offline-tasks/preview` | `scheduler:task:view` | TaskController |
| POST | `/offline-tasks/lineage` | `scheduler:lineage:view` | TaskController |
| POST | `/offline-tasks/{id}/publish` | `scheduler:task:publish` | TaskController |
| POST | `/offline-tasks/{id}/testrun` | `scheduler:task:testrun` | TaskController |
| DELETE | `/offline-tasks/{id}` | `scheduler:task:delete` | TaskController |
| POST | `/offline-tasks/{id}/pause` | `scheduler:task:schedule` | TaskController |
| POST | `/offline-tasks/{id}/resume` | `scheduler:task:schedule` | TaskController |
| POST | `/ai/sessions/{sessionId}/claim` | `features:ai:dialogue` | AiMigrationController |
| POST | `/ai/sessions/archive-unclaimed` | `features:ai:archive` | AiMigrationController |
| GET | `/audit-logs` | `admin:audit:view` | AuditLogService |
| GET | `/auth/csrf` | `公開` | AuthController |
| GET | `/auth/me` | `Session` | AuthController |
| POST | `/auth/login` | `公開` | AuthController |
| POST | `/auth/logout` | `Session` | AuthController |
| GET | `/internal/flink/attempts/{attemptId}/bootstrap-spec` | `工作負載身份` | InternalFlinkWorkloadController |
| GET | `/internal/flink/attempts/{attemptId}/metadata-snapshot` | `工作負載身份` | InternalFlinkWorkloadController |
| POST | `/internal/flink/acks` | `工作負載身份` | InternalFlinkWorkloadController |
| GET | `/rbac` | `admin:rbac:view` | RbacController |
| GET | `/rbac/users/{id}` | `admin:rbac:view` | RbacController |
| PUT | `/rbac/users/{id}` | `admin:rbac:manage` | RbacController |
| PUT | `/rbac/roles/{code}` | `admin:rbac:manage` | RbacController |
| PUT | `/rbac/permissions/{code}` | `admin:rbac:manage` | RbacController |
| DELETE | `/rbac/roles/{code}` | `admin:rbac:manage` | RbacController |
| GET | `/rbac/audit` | `admin:audit:view` | RbacController |
| GET | `/users` | `admin:user:view` | UserController |
| POST | `/users` | `admin:user:manage` | UserController |
| PUT | `/users/{id}` | `admin:user:manage` | UserController |

- 未登入回 401，缺權、環境衝突或無映射的業務入口按拒絕策略處理。登入仍遵循 CSRF 協定。環境清單與單筆資料按環境可見性過濾。內部 Flink 身份不能當作瀏覽器 Session 使用。
- 建帳及更換舊角色、密碼或帳戶狀態另需 admin:rbac:manage。一般帳戶管理者只能編輯顯示名稱。管理頁的使用者清單顯示相容欄位，完整授權以角色繫結與有效權限預覽為準。
- 批次重跑另查 scheduler:instance:rerun，級聯另查 scheduler:instance:cascade，逐項核對任務所屬環境及快照。Shell 另查 scheduler:task:shell 與部署開關。高風險既有自訂腳本與製品覆寫保留有效全域超管限制。

## 如何擴充

1. 用新 Flyway 版本加入 MENU、TAB、BUTTON、API 與明確的角色映射。沿用 `menu:模組`、`tab:模組:資源`、`button:模組:資源:操作`、`模組:資源:操作`。新權限預設不給一般角色，記得明確加入超管。
2. 在業務方法使用 `@RequirePermission`，共用環境解析器，讀寫查詢同時帶入資源 ID 與環境 ID。若為全域操作，同步更新 PermissionPolicy.global 與前端 preview。加入稽核分類並避免記錄請求體。
3. 在前端路由、分頁與行為元件使用 mayOpen、PermissionGate 或 act，補齊四語鍵與載入狀態。驗證直接輸入網址、缺少 API、不同環境、舊 Session 撤權及併發更新。
4. 執行 PlatformSecurityRbacAndWorkloadIntegrationTest 的映射檢查、前端 access 測試與正式建置，再更新此表及[遷移指引](rbac-migration-guide.md)。
