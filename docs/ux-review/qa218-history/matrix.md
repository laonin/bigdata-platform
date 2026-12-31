# QA218 明確撤銷舊條件

在合成對話中，僅對明確作廢的舊歷史範圍接受完整日級新需求。以十四日、入金、用戶及渠道、逐筆折 U 取最大為對照。保留全部歷史、否定作廢、僅成功及全部交易限制四項均無稿。沒有改變小時或分鐘分桶契約。

H2 與 MockMvc 重跑 `AiFeatureDialogueTest#explicitHistoryCancellationRequiresCompleteReplacement`。驗證範圍限規則模式，無模型請求。