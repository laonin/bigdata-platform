package com.bdp.offline;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;

/** 由控制面裝配的執行通道。實作需可多執行緒共用，限定 mTLS、簽名及有界連線時間。 */
public interface WorkerGateway {
    /** 送出不含憑證的操作，回傳已驗證結果。拒絕及通道失敗以脫敏 BdpException 表示。 */
    JsonNode call(Map<String,Object> payload);
}
