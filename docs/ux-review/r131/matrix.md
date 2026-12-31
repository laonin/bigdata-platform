# R131　腳本助手本機端點

獨立開發樹基線 `82d79c5756de9cc7dfc824827a619c585c88bb26`。只修改 [LocalOllamaClient](../../../platform-server/src/main/java/com/bdp/server/scriptassistant/LocalOllamaClient.java)，新增 [本機端點與 MockMvc 測試](../../../platform-server/src/test/java/com/bdp/server/scriptassistant/LocalOllamaEndpointTest.java)。未改動既有掃描、白名單政策或 [ScriptAssistantTest](../../../platform-server/src/test/java/com/bdp/server/scriptassistant/ScriptAssistantTest.java)。

## 原因及處理

- R130 報告列出的 [原始檢查](../../../platform-server/src/test/java/com/bdp/server/PlatformSecurityStartupAndConfigurationTest.java) 在本基線第 120 行重現。命中的是正式程式把 localhost 改寫為固定 IPv4 回環 URL 的字面值。
- 保持原來的檢查順序。先驗證原始主機、協定、回環、模型及根路徑。只對已核准的 localhost 用 `InetAddress.getByAddress(byte[])` 建立 IPv4 回環，取數值位址交給七參數 URI 建構器，保留協定與原埠，包括沒有明示埠時的 -1。明選 IPv4 或 IPv6 時保留原目的地。此處固定 IPv4 可避免 JVM 偏好 IPv6 時更換 localhost 的目的地，也不需主機名解析。
- 新測試在 HTTP 傳送前攔截，檢查完整請求 URI、POST、停用代理和重新導向，按順序提供合成的模型資訊和候選。沒有啟動 HTTP 服務，沒有連至端點或呼叫模型。

## 結果

|執行|掃描原方法|既有助手測試|新端點測試|退出碼與 Maven 耗時|
|---|---|---|---|---|
|改前，只重現指定失敗方法|失敗 1|未選取|尚未新增|1，30.427 秒|
|改後，JDK 預設|1/1|15/15|22/22|0，19.953 秒|
|改後，同一組加 IPv6 偏好|1/1|15/15|22/22|0，12.469 秒|

兩次各 38 項均為 0 失敗、0 錯誤、0 跳過。核對 Surefire XML，第二次三份報告均載明 JDK 17.0.10、隔離 hosts 和 `java.net.preferIPv6Addresses=true`。同一套測試重跑，不重複計為 76 個獨立案例。

|新測試|可核對的行為|
|---|---|
|8 組合法端點|localhost 大小寫、空路徑或根路徑、HTTP / HTTPS、無埠、明示預設埠及非預設埠、IPv4 和 IPv6、白名單含或不含 IPv6 方括號。逐項比對 /api/show 與 /api/chat 的 URI。|
|12 組拒絕|localhost 和數值位址的白名單不可互換。非回環、非根路徑、查詢字串、片段、使用者資訊、不支援的協定與雲端模型均在傳送前遭拒，攔截到的請求數為 0。|
|2 組 MockMvc|呼叫 POST /api/v1/offline-tasks/script-assistant。核准的合成設定依序驗證模型與產出候選，HTTP 200。帶 /proxy 的設定回 503 SCRIPT_AI_LOCAL_ONLY，沒有任何模型請求。|

## 離線重跑

在本工作樹根目錄，使用 JDK 17、Maven 3.9.6、最小化子程序環境和獨立 user.home、暫存目錄。預備空白 Maven settings（僅 settings 根元素）、空白 hosts 檔、獨立可寫 Maven 庫與已有依賴的離線快取。將下列變數指定為對應絕對路徑。JAVA_TOOL_OPTIONS 僅供測試子程序。

```powershell
$env:JAVA_TOOL_OPTIONS = "-XX:ActiveProcessorCount=2 -Xmx1024m -Dfile.encoding=UTF-8 -Duser.home=$homeDir -Djava.io.tmpdir=$tempDir -Djdk.net.hosts.file=$hostsFile"
$scan = 'PlatformSecurityStartupAndConfigurationTest#noPersonalEndpointsOrMachinePathsInRuntimeSources'
$selection = "$scan,ScriptAssistantTest,LocalOllamaEndpointTest"
$args131 = @('-B','-o','-ntp','-gs',$settings,'-s',$settings,
  "-Dmaven.repo.local=$repo","-Dmaven.repo.local.tail=$cache",
  '-Dmaven.repo.local.tail.ignoreAvailability=true','-pl','platform-server','-am',
  '-DforkCount=1','-DreuseForks=true','-Dsurefire.failIfNoSpecifiedTests=false',"-Dtest=$selection",'test')
mvn.cmd @args131
$env:JAVA_TOOL_OPTIONS += ' -Djava.net.preferIPv6Addresses=true'
mvn.cmd @args131
```

改前複現只選取 $scan。其他模組未指定測試，實際選取的三組以 platform-server 的 Surefire 報告核對。僅驗收以上範圍，未測真實模型、網路連線、TLS 握手、完整 Spring 安全鏈或主站。未改動 R123 連續觀察版本及其他工作樹。
