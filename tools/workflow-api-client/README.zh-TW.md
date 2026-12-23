[ English ](README.md) | [ 繁體中文 ](README.zh-TW.md)

# VBear 獨立工作流程 API 用戶端（Java 25）

零外部相依的 Java 25 CLI 工具與可內嵌 SDK（使用內建 `java.net.http.HttpClient`），用於查詢已開放外部 API 的工作流程、即時檢視動態表單結構（Schema）、透過純 JSON 或 Multipart 含附件觸發簽核（支援本人或代理員工發起），以及執行端到端 API 與本機 Webhook 驗證。

## 快速開始（單檔直跑，JDK 25+）

```bash
# 1. 列出所有已啟用外部 API 的工作流程
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 \
  --api-key fbv_YOUR_API_KEY \
  --list-workflows

# 2. 即時檢視流程表單欄位與範例 JSON（工作流程儲存後即刻同步更新）
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 \
  --api-key fbv_YOUR_API_KEY \
  --inspect leave-request

# 3. 觸發工作流程（純 JSON，代理員工發起；Windows PowerShell 建議使用 --form-file）
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 \
  --api-key fbv_ADMIN_API_KEY \
  --trigger leave-request \
  --initiator alice_chang \
  --title "Annual Leave via ERP" \
  --form-file tools/workflow-api-client/samples/leave-form.json

# 4. 夾帶 1～N 個附件觸發（重複使用 --file 可於單一原子請求上傳多檔）
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 \
  --api-key fbv_ADMIN_API_KEY \
  --trigger iso-doc-review \
  --initiator alice_chang \
  --title "SOP-001 Rev 2.0" \
  --form-json '{"doc_type":"ISO13485"}' \
  --file tools/workflow-api-client/samples/SOP-001.pdf \
  --file tools/workflow-api-client/samples/checklist.txt

# 5. 自動化端到端驗證
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 \
  --api-key fbv_ADMIN_API_KEY \
  --verify --workflow leave-request

# 6. 內建本機 Webhook 測試接收器（無需額外架設外部 ERP 伺服器）
#    - 監聽 http://127.0.0.1:9090/webhook 並回傳 HTTP 200
#    - 印出每筆推播事件（WEBHOOK_TEST、ROUTE_COMPLETED、ROUTE_REJECTED、ROUTE_CANCELLED、STEP_PROGRESS）與完整 JSON 快照
#    - 提供 --secret 時自動驗證 X-VBear-Signature（HMAC-SHA256）
#    - 提示：測試 127.0.0.1 前請先至「設定 → 系統設定」啟用「允許本機迴路 Webhook」
java tools/workflow-api-client/VBearWorkflowClient.java \
  --webhook-receiver --port 9090 --secret whsec_YOUR_SECRET
```

> **Windows 終端機 UTF-8 編碼提醒**：在 Windows CMD 或 PowerShell 5.1 預設字碼頁（例如 Big5 / MS950）下，直接於命令列傳遞 `--title` / `--description` 參數時，非 Big5 字元（如簡體中文、日文假名、越南文音標）可能被系統轉為 `?`。在 Windows 觸發多語系流程時，建議改用 **`--payload-file <json路徑>`** 直接從 **UTF-8（無 BOM）** JSON 檔案讀取完整 `title`、`description`、`initiator_username`、`external_ref` 與 `form_data`（完全繞開 Windows 命令列字碼頁限制），並搭配 `chcp 65001` 與 `-Dfile.encoding=UTF-8` 確保終端輸出不亂碼。

## 本機端到端 Webhook 測試流程與正式環境提醒

```mermaid
sequenceDiagram
    autonumber
    participant T1 as 終端機 1 - 本機 9090 接收器
    participant UI as VBear 網頁介面
    participant API as VBear 伺服器 8080
    participant T2 as 終端機 2 - WorkflowClient CLI

    Note over UI,API: 步驟 1 - 設定 -> 系統設定 -> 啟用「允許本機迴路 Webhook」
    Note over T1: 步驟 2 - 啟動 --webhook-receiver --port 9090 --secret whsec_xxx
    UI->>API: 步驟 3 - 啟用外部 API、設定 http://127.0.0.1:9090/webhook 與 Secret、測試並儲存
    API->>T1: POST WEBHOOK_TEST（含 HMAC-SHA256 簽章）
    T1-->>API: HTTP 200 並印出 Signature VALID

    T2->>API: 步驟 4 - --trigger leave-request --external-ref ERP-001 --form-file ...
    API-->>T2: HTTP 200 回傳 route_id 與 document_id
    UI->>API: 簽核人於網頁完成核准或駁回
    API->>T1: 非同步 POST ROUTE_COMPLETED（含 external_ref、form_data 與各關紀錄）
    T1-->>API: HTTP 200（測試接收器僅列印 Payload）
```

1. **步驟 1（系統設定）**：於 VBear **設定 → 系統設定** 啟用 **允許本機迴路工作流程 Webhook（Allow Loopback Workflow Webhooks）**（僅供本機開發測試，正式環境請務必關閉）。
2. **步驟 2（終端機 1 — 啟動 `:9090` 接收器）**：執行 `java tools/workflow-api-client/VBearWorkflowClient.java --webhook-receiver --port 9090 --secret whsec_YOUR_SECRET`。
3. **步驟 3（設定工作流程）**：於 **工作流程管理 → 編輯工作流程** 啟用外部 API、設定 `api_slug`、將 Webhook URL 設為 `http://127.0.0.1:9090/webhook` 並填入相同 Secret，點選 **測試 Webhook**（確認 `SUCCESS (HTTP 200)`）後 **儲存**。
4. **步驟 4（終端機 2 — 觸發與簽核）**：執行 `--trigger ... --external-ref ERP-001 --form-file ...`（Windows CMD 建議使用 `--form-file` 避免引號跳脫問題），於網頁完成簽核後即可在終端機 1 觀察到 `ROUTE_COMPLETED` 與 `Signature: VALID`。

> **重要 — 正式環境提醒**：內建於 Port `9090` 的 `--webhook-receiver` **僅限本機開發與驗證使用**。它只會驗證 HMAC-SHA256 簽章、將收到的 JSON 印到終端機並回傳 `HTTP 200`，**不包含任何商業邏輯**。正式環境請務必由工程師於自家後端系統（ERP / HR / MES / Spring Boot / Node.js / Python / .NET）實作專屬 Webhook 接收端點，驗證 `X-VBear-Signature`、比對 `external_ref` 並更新資料庫或觸發後續作業，完成後再將工作流程的 Webhook URL 改指向正式端點並關閉本機迴路 Webhook。

完整 REST API 規格請參閱 [WORKFLOW_API_GUIDE.zh-TW.md](../../WORKFLOW_API_GUIDE.zh-TW.md) / [WORKFLOW_API_GUIDE.md](../../WORKFLOW_API_GUIDE.md)。

> **想用 AI 快速開發整合介面或正式版 Webhook 接收端點？** 請直接將 [AI_INTEGRATION_SPEC.md](AI_INTEGRATION_SPEC.md) 提供給 AI 助手（ChatGPT、Claude、Gemini、Cursor）——內含完整 `/api-spec` 結構、全部 11 種動態表單欄位 JSON 格式、完整 Webhook 推播範例、HMAC-SHA256 驗證規則、Java SDK 介面簽名與可直接貼上的 Prompt 範本（含 Prompt C 正式版 Webhook 接收器生成範本）。
