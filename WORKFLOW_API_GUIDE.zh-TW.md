[ English ](WORKFLOW_API_GUIDE.md) | [ 繁體中文 ](WORKFLOW_API_GUIDE.zh-TW.md) | **設計期匯入規格：**[工作流程 JSON 規格書](WORKFLOW_JSON_GUIDE.zh-TW.md)

# 工作流程資料存取指南（REST API 與資料庫 SQL）

本文件以系統內建之英文請假範例工作流程 **`Leave Request`（ID：`default-leave-request`）** 為完整範例，說明外部系統、報表工具或自動化腳本如何透過 **REST API（JSON）** 或 **直接查詢資料庫（SQL）** 取得工作流程發起內容、動態表單資料與各關卡簽核狀態。

---

## 一、內建請假範例結構（`default-leave-request`）

系統於資料庫 v50 自動建立內建範例工作流程 **`Leave Request`**（預設開放 `READ` 權限予所有登入使用者，管理員可隨時於「設定 → 工作流程」調整對象與權限）：

- **模型 ID (`routeModelId`)**：`default-leave-request`
- **模型名稱 (`route_name`)**：`Leave Request`
- **發起表單元件（`T_ROUTE.RTE_FORMDATA_C`）**：
  | 欄位代碼 (`key`) | 元件類型 | 顯示名稱 | 必填 | 值格式範例 |
  |---|---|---|---|---|
  | `leave_type` | `SELECT` | `Leave Type` | 是 | `"Annual Leave"`（選項：`Annual Leave`、`Sick Leave`、`Personal Leave`、`Official Leave`、`Marriage Leave`、`Bereavement Leave`） |
  | `leave_period` | `DATETIME_RANGE` | `Leave Period` | 是 | `{"start":"2026-12-15T09:00","end":"2026-12-18T17:00"}` |
  | `deputy` | `USER_PICKER` | `Deputy` | 是 | `"bob"`（系統帳號） |
- **簽核關卡（`T_ROUTE_STEP`，3 關完整動態簽核）**：
  1. **關卡 1：`Deputy Confirmation`**（`VALIDATE`，動態對象 `FORM_USER: deputy` — 自動指派給發起人選的代理人，不可選自己）
  2. **關卡 2：`Direct Manager Approval`**（`APPROVE`，動態對象 `DIRECT_MANAGER` — 自動指派給發起人的直屬主管，允許上傳證明附件 `allow_upload: true`）
  3. **關卡 3：`HR Confirmation`**（`VALIDATE`，群組 `GROUP: administrators`，含關卡表單元件：`hr_verified` 必填勾選框、`hr_note` 選填備註）

---

## 二、透過 REST API 存取（推薦）

### 1. 認證方式（支援 `Authorization: Bearer` 與 `Cookie`）

所有工作流程 API 均需驗證身分（系統已永久停用 `guest` 訪客登入）：
- **步驟 1：登入取得長效 Token**（帶入 `remember=true` 發放長效 Token，外部程式可保存重複使用）：
  ```bash
  curl -i -X POST "https://<your-host>/api/user/login" \
    -d "username=<your-account>&password=<your-password>&remember=true"
  ```
  從回應標頭 `Set-Cookie: auth_token=<TOKEN>; ...` 取出 `<TOKEN>`。
- **步驟 2：呼叫 API 時帶入 Token（擇一皆可）**：
  - **標準 Header（推薦）**：`Authorization: Bearer <TOKEN>`
  - **Cookie**：`Cookie: auth_token=<TOKEN>`

> **權限說明**：管理員（`ADMIN`）可查詢全系統所有紀錄；一般使用者僅回傳自己發起、參與簽核或對該文件具 `READ` 權限的紀錄。

---

### 2. 查詢所有請假單並下條件篩選：`GET /api/route/records`

```bash
curl -G "https://<your-host>/api/route/records" \
  -H "Authorization: Bearer <TOKEN>" \
  --data-urlencode "routeModelId=default-leave-request" \
  --data-urlencode "status=COMPLETED" \
  --data-urlencode "dateFrom=2026-12-01" \
  --data-urlencode "dateTo=2026-12-31" \
  --data-urlencode "fieldKey=leave_type" \
  --data-urlencode "fieldValue=Annual Leave" \
  --data-urlencode "tz_offset=-480" \
  --data-urlencode "offset=0" \
  --data-urlencode "limit=50"
```

#### 支援查詢參數一覽
| 參數 | 必填 | 說明 | 範例 |
|---|---|---|---|
| `routeModelId` | 否 | 依流程模型 ID 篩選（請假範例固定為 `default-leave-request`） | `default-leave-request` |
| `category` | 否 | 依流程模型分類篩選（傳 `__uncategorized__` 可查詢未分類流程） | `HR` |
| `status` | 否 | 流程狀態：`PENDING`、`COMPLETED`、`REJECTED`、`CANCELLED` | `COMPLETED` |
| `dateFrom` / `dateTo` | 否 | 發起日期（`yyyy-MM-dd`）；只傳單日則查該整天 | `2026-12-01` |
| `tz_offset` | 否 | 時區偏移分鐘數（台灣 UTC+8 為 `-480`） | `-480` |
| `fieldKey` | 否 | 表單欄位代碼（如 `leave_type`、`deputy`、`hr_verified`），同時比對發起表單與關卡表單 | `deputy` |
| `fieldValue` | 否 | 搭配 `fieldKey` 使用，不分大小寫包含比對 | `bob` |
| `q` | 否 | 全文關鍵字（比對主旨、說明、發起人、所有表單 JSON 與簽核留言） | `Annual` |
| `offset` / `limit` | 否 | 分頁位移與筆數（預設 `0` / `50`，上限 `200`） | `0` / `100` |

#### 回傳 JSON 範例
```json
{
  "total": 1,
  "records": [
    {
      "route_id": "8e1c...9a",
      "route_model_id": "default-leave-request",
      "route_name": "Leave Request",
      "route_category": "HR",
      "route_version": 1,
      "status": "COMPLETED",
      "document_id": "9f2a...77",
      "subject": "December Annual Leave",
      "description": "",
      "creator_username": "alice",
      "creator_name": "Alice Wang",
      "create_date": 1765411200000,
      "form_fields": [
        { "key": "leave_type", "type": "SELECT", "label": "Leave Type", "required": true, "options": ["Annual Leave", "Sick Leave", "Personal Leave", "Official Leave", "Marriage Leave", "Bereavement Leave"] },
        { "key": "leave_period", "type": "DATETIME_RANGE", "label": "Leave Period", "required": true },
        { "key": "deputy", "type": "USER_PICKER", "label": "Deputy", "required": true }
      ],
      "form_data": {
        "leave_type": "Annual Leave",
        "leave_period": { "start": "2026-12-15T09:00", "end": "2026-12-18T17:00" },
        "deputy": "bob"
      },
      "steps": [
        {
          "name": "Manager Approval",
          "type": "APPROVE",
          "transition": "APPROVED",
          "validator_username": "admin",
          "end_date": 1765420000000,
          "comment": "Approved",
          "form_fields": [],
          "form_data": {}
        },
        {
          "name": "HR Confirmation",
          "type": "VALIDATE",
          "transition": "VALIDATED",
          "validator_username": "admin",
          "end_date": 1765425000000,
          "comment": "",
          "form_fields": [
            { "key": "hr_verified", "type": "CHECKBOX", "label": "HR Verified", "required": true },
            { "key": "hr_note", "type": "TEXT", "label": "HR Note", "required": false }
          ],
          "form_data": {
            "hr_verified": true,
            "hr_note": "Recorded in payroll"
          }
        }
      ]
    }
  ]
}
```

### 3. 依帳號或 Email 查詢待處理工作流程數量：`GET /api/route/pending_count`

適合外部入口網站、HR/ERP 儀表板、通知機器人或隨附之 **JDK 21+ 桌面系統匣小工具**（[`tools/workflow-tray-client/README.zh-TW.md`](tools/workflow-tray-client/README.zh-TW.md)）呼叫，快速查詢指定使用者目前有多少筆待處理工作流程——同時統計「直接指派給本人」、「指派給遞迴所屬群組」以及「目前有效別人代理給我（自動扣除與本人同群組重疊之 `route_id`）」的待審關卡。

```bash
# 依帳號查詢（不分大小寫，管理員登入態）
curl -G "https://<your-host>/api/route/pending_count" \
  -H "Authorization: Bearer <ADMIN_TOKEN>" \
  --data-urlencode "username=alice"

# 依 Email 查詢（不分大小寫，管理員登入態）
curl -G "https://<your-host>/api/route/pending_count" \
  -H "Authorization: Bearer <ADMIN_TOKEN>" \
  --data-urlencode "email=alice@example.com"

# 兩者皆不傳則查詢目前登入者自己的待處理數量
curl "https://<your-host>/api/route/pending_count" \
  -H "Authorization: Bearer <USER_TOKEN>"

# 內網白名單免登入查詢（須於系統組態啟用且真實 TCP 來源 IP 命中 CIDR 白名單）
curl -G "http://192.168.1.10:8080/api/route/pending_count" \
  --data-urlencode "username=E12345"
```

#### 參數與權限說明
| 參數 | 必填 | 說明 |
|---|---|---|
| `username` | 條件必填 | 目標使用者帳號（不分大小寫；若同時傳 `username` 與 `email`，以 `username` 為主；免登入內網查詢時須至少提供 `username` 或 `email`） |
| `email` | 條件必填 | 目標使用者 Email（不分大小寫） |

- **登入態權限規則**：任何已登入的非訪客使用者皆可查詢自己；若查詢**其他使用者**則須具備 `ADMIN` 權限（否則回傳 `403 ForbiddenError`）。查無此帳號／Email 或帳號已停用時回傳 `404`。
- **選配內網 CIDR 白名單免登入模式（預設關閉）**：管理員可於「**設置 → 系統組態 → 桌面待簽核小工具（內網免登入查詢）**」（`GET/POST /api/app/config_pending_count_intranet`）啟用並設定 IPv4／IPv6 CIDR 白名單（嚴格禁止 `0.0.0.0/0` 與 `::/0`）。後端僅檢核真實 TCP `remoteAddr`（絕不信任 `X-Forwarded-For`），且免登入回應自動省略 `email` 達資料最小化。
- **有效代理待簽核去重**：僅統計啟用中、在有效起迄期間內、雙方皆未停用刪除且非 `guest`／`ADMIN` 的「別人代理給我（incoming）」紀錄，並扣除與本人已可簽核重疊之相同 `route_id`，避免同群組關卡重複計算。

#### 回傳 JSON 範例
```json
{
  "username": "e12345",
  "name": "王大明",
  "email": "e12345@example.com",
  "pending_count": 2,
  "delegated_pending_count": 1,
  "total_pending_count": 3,
  "delegations": [
    {
      "username": "m88888",
      "name": "陳經理",
      "pending_count": 1
    }
  ]
}
```
*（註：免登入內網白名單請求之回應會省略 `email` 欄位。）*

### 4. 其他常用 API（以 `default-leave-request` 為例）
- **透過 API 直接發起一張請假單**：
  ```bash
  curl -X POST "https://<your-host>/api/route/quick_start" \
    -H "Authorization: Bearer <TOKEN>" \
    --data-urlencode "routeModelId=default-leave-request" \
    --data-urlencode "title=December Annual Leave" \
    --data-urlencode 'formData={"leave_type":"Annual Leave","leave_period":{"start":"2026-12-15T09:00","end":"2026-12-18T17:00"},"deputy":"bob"}'
  ```
- **匯出該張請假單簽核 PDF**：
  `GET /api/route/export?routeId=<routeId>&lang=zh_TW&tz_offset=-480`
- **開關已結束簽核單的免登入 PDF 專屬分享連結**：
  `POST /api/route/{routeId}/share`（`enabled=true|false`）→ 開啟後可直接於瀏覽器免登入開啟 `GET /api/route/export?shareToken=<token>&lang=zh_TW&tz_offset=-480`。

---

## 三、直接透過資料庫（SQL）存取

### 1. 核心資料表結構（DB v52）

| 資料表 | 用途 | 關鍵欄位 |
|---|---|---|
| `T_ROUTE_MODEL` | 工作流程範本 | `RTM_ID_C`（`default-leave-request`）、`RTM_NAME_C`、`RTM_CATEGORY_C`、`RTM_VERSION_N`、`RTM_FORMFIELDS_C`、`RTM_STEPS_C` |
| `T_ROUTE` | 每一筆請假單實例（一筆假單 = 一列） | `RTE_ID_C`、`RTE_IDROUTEMODEL_C`、`RTE_IDDOCUMENT_C`、`RTE_NAME_C`、`RTE_VERSION_N`、`RTE_CREATEDATE_D`、`RTE_DESCRIPTION_C`、`RTE_FORMFIELDS_C`、`RTE_FORMDATA_C` |
| `T_ROUTE_STEP` | 每張假單的各關卡簽核紀錄 | `RTP_ID_C`、`RTP_IDROUTE_C`、`RTP_ORDER_N`、`RTP_NAME_C`、`RTP_TYPE_C`、`RTP_TRANSITION_C`、`RTP_IDVALIDATORUSER_C`、`RTP_ENDDATE_D`、`RTP_COMMENT_C`、`RTP_FORMDATA_C` |
| `T_DOCUMENT` | 對應文件容器（存主旨） | `DOC_ID_C`、`DOC_TITLE_C`（主旨）、`DOC_WORKFLOWONLY_B` |

---

### 2. 請假單 SQL 查詢範例

#### (A) 查詢所有請假單與最終簽核狀態（H2 / PostgreSQL / MariaDB 通用）
```sql
SELECT
    r.RTE_ID_C            AS route_id,
    r.RTE_CREATEDATE_D    AS create_date,
    d.DOC_TITLE_C         AS subject,
    u.USE_USERNAME_C      AS applicant_username,
    u.USE_NAME_C          AS applicant_name,
    r.RTE_FORMDATA_C      AS form_data_json,
    CASE
        WHEN EXISTS (SELECT 1 FROM T_ROUTE_STEP s WHERE s.RTP_IDROUTE_C = r.RTE_ID_C AND s.RTP_DELETEDATE_D IS NULL AND s.RTP_ENDDATE_D IS NULL)
            THEN 'PENDING'
        WHEN EXISTS (SELECT 1 FROM T_ROUTE_STEP s WHERE s.RTP_IDROUTE_C = r.RTE_ID_C AND s.RTP_DELETEDATE_D IS NULL AND s.RTP_TRANSITION_C = 'REJECTED')
            THEN 'REJECTED'
        WHEN EXISTS (SELECT 1 FROM T_ROUTE_STEP s WHERE s.RTP_IDROUTE_C = r.RTE_ID_C AND s.RTP_DELETEDATE_D IS NULL AND s.RTP_TRANSITION_C = 'CANCELLED')
            THEN 'CANCELLED'
        ELSE 'COMPLETED'
    END AS status
FROM T_ROUTE r
JOIN T_DOCUMENT d
    ON d.DOC_ID_C = r.RTE_IDDOCUMENT_C AND d.DOC_DELETEDATE_D IS NULL
LEFT JOIN T_AUDIT_LOG al
    ON al.LOG_IDENTITY_C = r.RTE_ID_C
   AND al.LOG_CLASSENTITY_C = 'Route'
   AND al.LOG_TYPE_C = 'CREATE'
LEFT JOIN T_USER u
    ON u.USE_ID_C = al.LOG_IDUSER_C
WHERE r.RTE_DELETEDATE_D IS NULL
  AND r.RTE_IDROUTEMODEL_C = 'default-leave-request'
ORDER BY r.RTE_CREATEDATE_D DESC;
```

#### (B) PostgreSQL：拆解請假類型、起訖時間與代理人並篩選
```sql
SELECT
    r.RTE_CREATEDATE_D                                         AS create_date,
    u.USE_USERNAME_C                                           AS applicant,
    d.DOC_TITLE_C                                              AS subject,
    r.RTE_FORMDATA_C::jsonb ->> 'leave_type'                   AS leave_type,
    r.RTE_FORMDATA_C::jsonb -> 'leave_period' ->> 'start'      AS leave_start,
    r.RTE_FORMDATA_C::jsonb -> 'leave_period' ->> 'end'        AS leave_end,
    r.RTE_FORMDATA_C::jsonb ->> 'deputy'                       AS deputy
FROM T_ROUTE r
JOIN T_DOCUMENT d ON d.DOC_ID_C = r.RTE_IDDOCUMENT_C AND d.DOC_DELETEDATE_D IS NULL
LEFT JOIN T_AUDIT_LOG al ON al.LOG_IDENTITY_C = r.RTE_ID_C AND al.LOG_CLASSENTITY_C = 'Route' AND al.LOG_TYPE_C = 'CREATE'
LEFT JOIN T_USER u ON u.USE_ID_C = al.LOG_IDUSER_C
WHERE r.RTE_DELETEDATE_D IS NULL
  AND r.RTE_IDROUTEMODEL_C = 'default-leave-request'
  AND r.RTE_FORMDATA_C::jsonb ->> 'leave_type' = 'Annual Leave'
  AND (r.RTE_FORMDATA_C::jsonb -> 'leave_period' ->> 'start') >= '2026-12-01T00:00'
ORDER BY r.RTE_CREATEDATE_D DESC;
```

#### (C) MariaDB / MySQL：拆解請假類型、起訖時間與代理人並篩選
```sql
SELECT
    r.RTE_CREATEDATE_D                                                    AS create_date,
    u.USE_USERNAME_C                                                      AS applicant,
    d.DOC_TITLE_C                                                         AS subject,
    JSON_UNQUOTE(JSON_EXTRACT(r.RTE_FORMDATA_C, '$.leave_type'))          AS leave_type,
    JSON_UNQUOTE(JSON_EXTRACT(r.RTE_FORMDATA_C, '$.leave_period.start'))  AS leave_start,
    JSON_UNQUOTE(JSON_EXTRACT(r.RTE_FORMDATA_C, '$.leave_period.end'))    AS leave_end,
    JSON_UNQUOTE(JSON_EXTRACT(r.RTE_FORMDATA_C, '$.deputy'))              AS deputy
FROM T_ROUTE r
JOIN T_DOCUMENT d ON d.DOC_ID_C = r.RTE_IDDOCUMENT_C AND d.DOC_DELETEDATE_D IS NULL
LEFT JOIN T_AUDIT_LOG al ON al.LOG_IDENTITY_C = r.RTE_ID_C AND al.LOG_CLASSENTITY_C = 'Route' AND al.LOG_TYPE_C = 'CREATE'
LEFT JOIN T_USER u ON u.USE_ID_C = al.LOG_IDUSER_C
WHERE r.RTE_DELETEDATE_D IS NULL
  AND r.RTE_IDROUTEMODEL_C = 'default-leave-request'
  AND JSON_UNQUOTE(JSON_EXTRACT(r.RTE_FORMDATA_C, '$.leave_type')) = 'Annual Leave'
ORDER BY r.RTE_CREATEDATE_D DESC;
```

#### (D) 查詢某張請假單的「主管核准」與「人資確認」關卡明細
```sql
SELECT
    rs.RTP_ORDER_N       AS step_order,
    rs.RTP_NAME_C        AS step_name,
    rs.RTP_TRANSITION_C  AS result,
    uv.USE_USERNAME_C    AS reviewer_username,
    rs.RTP_ENDDATE_D     AS reviewed_at,
    rs.RTP_COMMENT_C     AS comment,
    rs.RTP_FORMDATA_C    AS step_form_data_json
FROM T_ROUTE_STEP rs
LEFT JOIN T_USER uv ON uv.USE_ID_C = rs.RTP_IDVALIDATORUSER_C
WHERE rs.RTP_IDROUTE_C = '<route_id>'
  AND rs.RTP_DELETEDATE_D IS NULL
ORDER BY rs.RTP_ORDER_N ASC;
```


---

## 部門主管動態簽核、待指派機制與同人自動略過（DB v56+）

- **部門群組屬性**：透過 `PUT/POST /api/group` 設定 `is_department=true` 與 `manager_username`（不強制主管為該群組成員）。`GET /api/user` 會於 `departments: [{id, name}]` 回傳目前登入者直接所屬之啟用部門清單。
- **一人多部門選擇（`departmentGroupId`）**：呼叫 `POST /api/route/start` 或 `POST /api/route/quick_start` 發起含 `DEPARTMENT_MANAGER` 關卡之流程時：
  - 所屬部門數 `N = 0`：照樣放行發起，該關卡標記為 `UNASSIGNED`（待指派）。
  - 所屬部門數 `N = 1`：自動帶入唯一部門並快照於 `T_ROUTE.RTE_DEPTNAME_C`。
  - 所屬部門數 `N >= 2`：須傳入 `departmentGroupId`（限本人直接所屬部門，未傳回 `400 DepartmentRequired`）。
- **往上層部門尋找與待指派巡檢**：`DEPARTMENT_MANAGER` 沿 `T_GROUP.GRP_IDPARENT_C` 往上尋找最近一個啟用中且非發起人本人之部門主管；若找不到（或 `DIRECT_MANAGER` 未設定／停用），皆設為 `UNASSIGNED`。管理者與工作流程管理群組可透過 `GET /api/route/summary`（`unassigned_count`）與 `GET /api/route/list?scope=all&unassignedOnly=true` 巡檢並使用 `POST /api/route/step/{stepId}/reassign` 指派簽核人。
- **同人自動略過（`skip_if_same_as_previous`）**：非第 1 關勾選此項時，若前一關通過之實際簽核人與本關目標使用者相同，系統即自動將本關標記為 `SKIPPED` 並推進至下一關。


---

## 工作流程模型權限與發起條件說明

| 權限／設定項目 | 實際效果說明 |
|---|---|
| **流程模型上的 `common` 群組唯讀（`READ`）** | 代表**全體啟用使用者**皆可看見並發起此工作流程（內建 `Leave Request` 與 `Document review` 預設授與 `common` 群組 `READ`；系統已永久停用 `guest` 登入）。若僅限特定部門使用，移除 `common` 並改授與指定群組或帳號 `READ` 即可。 |
| **流程模型上的唯讀（`READ`）** | 允許使用者於選擇器中看見此流程模型並發起簽核。 |
| **流程模型上的修改（`WRITE`）** | **不會**開放一般群組或使用者進入「設定 → 工作流程」設計或修改該流程模型。流程模型的新增、修改、刪除與權限管理統一由 **`ADMIN`** 及系統組態指定之 **「工作流程管理群組」** 控管。 |
| **工作流程中心「+ 發起工作流程」** | 僅需對**流程模型具 `READ` 權限**即可發起（系統會自動為發起人建立專屬的表單容器）。 |
| **於既有文件「工作流程」分頁發起** | 必須**同時**具備**流程模型 `READ`** 與**該份文件 `WRITE`** 權限（一般帳號開啟唯讀文件如系統手冊時不可於該文件上發起流程）。 |

---

## 關卡駁回退回、簽核人轉派、必含檔案與嚴格取消稽核（DB v57）

- **發起必含檔案（`require_files`）**：`PUT/POST /api/routemodel` 支援 `require_files=true`（內建 `Document review` 預設開啟，含 `ISO9001`/`ISO13485` 類型與 `DCC` 文件管制中心部門核准，同時保留 `HR` 部門與請假單範例）。若以 0 檔案發起回傳 `400 RouteFilesRequired`。
- **關卡 `allow_reject` 與動態退回指定關卡（`POST /api/route/validate`）**：
  - 僅 `APPROVE` 關卡可啟用 `allow_reject`（`VALIDATE` 固定關閉）；對未開放駁回關卡送出 `REJECTED` 回傳 `400 RejectNotAllowed`。
  - 駁回時 `comment`（駁回原因）為**必填**（空白回傳 `400 ValidationError`）。
  - 可選填 `returnToStepId` 指定退回當前輪次前面已走過的關卡，完整保留歷次簽核／駁回紀錄（重簽核准後正確結案為 `COMPLETED`）。若目標關卡為 `USER` 且對象為目前簽核人本人則阻擋（`400 ReturnToSelfNotAllowed`）；若目標為 `GROUP` 群組關卡則允許退回。
- **簽核人自行轉派（`allow_reassign` ＋ `POST /api/route/step/{stepId}/reassign`）**：當目前待簽關卡啟用 `allow_reassign=true`，該關卡待簽核人（個人或目標群組成員）可填寫必填 `reason` 轉派給其他啟用中的 `USER` 或 `GROUP`（支援連續轉派；`ADMIN` 與工作流程管理群組不受限制）。
- **嚴格取消權限與必填原因（`DELETE /api/route?documentId=...&comment=...`）**：僅限**發起人本人**、`ADMIN` 與工作流程管理群組可執行（其餘具文件 `WRITE` 權限者回 `403 ForbiddenError`），且 `comment`（取消原因）為**必填**（空白回 `400 ValidationError`）並留存於 `RTE_CANCELREASON_C` / `RTE_CANCELUSER_C`。

---

## 多層級組織架構、個人職稱職等與群組多語系名稱（DB v58）

- **群組組織層級（`org_level: 0..4`）**：
  - `0` = 功能／角色群組（用於系統功能權限與文件／流程 ACL，無父子層級限制）。
  - `1` = 課／組、`2` = 部／部門、`3` = 處／事業部、`4` = 公司／總部。既有 `is_department=true` 群組（如 `HR`）自動升級為 `org_level=2`（`is_department` 持續與 `org_level > 0` 同步），而內建 `DCC` 群組預設為 `org_level=0`（功能／角色群組），避免跨部門兼任文管人員被誤判為多部門。
  - 嚴格階層防呆（`400 InvalidOrgHierarchy`）：層級 `1..4` 之 `L4` 不可設定父群組、父群組層級須嚴格高於子群組，且不得將層級調降至 `<= 子群組層級`。
- **群組多語系顯示名稱（`display_names`）**：儲存於 `T_GROUP.GRP_DISPLAYNAMES_C` 的選填 JSON 物件（`{"zh_TW":"...","en":"..."}`）；`GRP_NAME_C` 維持為穩定不變之系統代碼，介面與匯出 PDF 依語系自動顯示對應名稱（無設定則顯示代碼），`/api/acl/target/search` 支援跨語系搜尋。內建 `HR`、`DCC`、`common` 已預填 16 國語系名稱。
- **使用者職稱與 1～10 職等（`job_title`、`job_rank`）**：於 `PUT /api/user` 與 `POST /api/user/{username}` 選填（`job_rank` 限 `1..10`，越界回 `400 ValidationError`），於 `/api/user`、`/api/user/{username}`、`/api/user/list`、`/api/acl/target/search`、人員選擇器與匯出 PDF 顯示。
- **自訂多語系層級與職等標籤（`GET/POST /api/app/config_org_labels`）**：管理者可逐語系覆寫 L1～L4 與 1～10 職等顯示名稱（透過 `GET /api/app` 回傳 `org_levels` / `job_ranks`），不破壞任何既有工作流程綁定。
- **進階動態簽核對象（`PUT/POST /api/routemodel`）**：
  - `ORG_MANAGER`（`name: "1"|"2"|"3"|"4"`）：從申請人最底層組織單位沿父節點向上找第一個 `org_level >= K` 且具啟用中非本人主管者；既有 `DEPARTMENT_MANAGER` 無縫對應 `ORG_MANAGER (2)`。
  - `RANK_MANAGER`（`name: "1".."10"`）：從申請人最底層組織單位沿父節點向上找第一位 `job_rank >= R` 且啟用中非本人主管者。
  - `GROUP_MANAGER`（`name: "<groupCode>"`）：派送給指定群組之單位主管（未設／停用／本人則沿其上層群組尋找），並保護該群組不可被刪除或改名（`400 GroupUsedInRouteModel`）。
  - **智慧底層單位去重**：若申請人同時直接加入子單位（如 `L1` 課）與上層單位（如 `L2` 部），`GET /api/user`（`departments`）與發起流程時自動扣除上層重複單位、僅保留最底層單位，僅跨 2 個以上無上下游關係單位時才要求選擇。
  - **查無符合條件主管時自動略過（`skip_if_unassigned`）**：動態主管關卡（`DIRECT_MANAGER`、`ORG_MANAGER`、`RANK_MANAGER`、`GROUP_MANAGER`）可選填此開關；開啟且查無符合主管時（例如某分支最高僅到 `L2` 部、未設 `L3` 處），自動標記該關為 `SKIPPED`（`AUTO_SKIPPED_NO_TARGET`）並推進下一關（防呆：若全流程所有關卡皆會被略過，系統強制保留最後一關為 `UNASSIGNED` 待管理者指派）。


---

## 五、外部程式發起工作流程 API、獨立 API Key 與獨立 Java 21 工具

### 1. 獨立 API Key 管理（`Authorization: Bearer fbv_...`）

建議外部系統（ERP、HR、MES 或排程腳本）使用專屬 **API Key** 認證，無需存放使用者密碼：
- **個人管理**：所有啟用帳號皆可於 **「設定 → 安全性」** 自行建立（每人上限 20 把、可選填到期天數）與撤銷 API Key（`GET/POST /api/apikey`、`DELETE /api/apikey/{id}`）。明文金鑰（`fbv_<48-hex>`）僅於建立當下顯示一次，資料庫僅儲存 SHA-256 雜湊。
- **管理員強制撤銷**：`ADMIN` 可於 **「設定 → 使用者 → 編輯帳號」** 檢視並強制撤銷任一帳號之 API Key（`GET /api/apikey?username=<帳號>`）。
- **安全隔離**：以 API Key 認證時，系統自動封鎖修改密碼、啟停 2FA、管理者變身與建立／撤銷 API Key（回傳 `403 ApiKeyActionForbidden`）。

### 2. 開啟外部 API 觸發與設定穩定代碼（`api_slug`）

於 **「工作流程 → 工作流程管理」** 編輯任一工作流程：
1. 勾選 **「允許外部程式透過 API 發起此工作流程」**（`api_enabled`，預設關閉；內建 3 支示範流程預設亦為關閉，可一鍵開啟）。
2. 選填穩定小寫 **API 識別代碼**（如 `leave-request`、`iso-doc-review`；2–64 字元 `[a-z0-9][a-z0-9-_]`）。
3. 點擊 **儲存** —— 外部觸發端點與動態表單規格**免重啟立即更新**。
4. 點擊設計器右上角 **「API 整合」** 按鈕，即可檢視最新欄位表、切換「本人發起／管理者代發起」與「JSON／Multipart 附檔」、一鍵複製 `cURL`／`Java`／`Python`／`JS` 範例與下載 OpenAPI 3.0 JSON。

### 3. 查詢可發起流程清單與動態參數規格

```bash
# 查詢此 API Key 可發起且已開啟外部 API 的流程清單（管理者可加 ?initiator=<帳號>）
curl -H "Authorization: Bearer fbv_YOUR_API_KEY" \
  "https://<your-host>/api/routemodel?apiOnly=true"

# 查詢最新儲存的動態表單規格與範例 Payload（支援 api_slug 或流程 UUID）
curl -H "Authorization: Bearer fbv_YOUR_API_KEY" \
  "https://<your-host>/api/routemodel/leave-request/api-spec"

# 下載 OpenAPI 3.0.3 JSON 規格
curl -H "Authorization: Bearer fbv_YOUR_API_KEY" \
  "https://<your-host>/api/routemodel/leave-request/api-spec?format=openapi"
```

### 4. 發起工作流程（`POST /api/route/trigger/{idOrSlug}`）

同一支 URL 同時支援 **`application/json`**（純 JSON 或帶預先上傳之 `file_ids`）與 **`multipart/form-data`**（單次請求帶 `payload` JSON ＋ 1～N 個實體檔案 `files`；系統會先完成全數欄位與目標帳號空間配額檢核後才建檔與落盤，確保失敗零孤兒檔）。

#### A. 純 JSON 發起（本人發起或管理者／流程管理員指定 `initiator_username` 代發起）
```bash
curl -X POST "https://<your-host>/api/route/trigger/leave-request" \
  -H "Authorization: Bearer fbv_YOUR_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{
    "title": "Annual Leave - ERP Sync",
    "initiator_username": "alice_chang",
    "department": "QA_Dept",
    "form_data": {
      "leave_type": "Annual Leave",
      "leave_period": { "start": "2026-12-21T09:00", "end": "2026-12-23T18:00" },
      "deputy": "bob_tsai"
    }
  }'
```

#### B. 單次請求 Multipart 附檔發起
```bash
curl -X POST "https://<your-host>/api/route/trigger/iso-doc-review" \
  -H "Authorization: Bearer fbv_YOUR_API_KEY" \
  -F 'payload={"title":"SOP-001 Rev 2.0","initiator_username":"alice_chang","form_data":{"doc_type":"ISO13485"}}' \
  -F "files=@./SOP-001.pdf"
```

#### C. ERP 主從明細表（`GRID` 欄位型別）
流程設計器支援建立固定子欄位的 `GRID` 明細表格（1–20 欄，支援 `TEXT`、`TEXTAREA`、`NUMBER`、`DATE`、`SELECT`、`CHECKBOX`；`max_rows` 預設 `200`、上限 `500`）。透過 API 發起時於 `form_data` 傳入物件陣列即可：
```json
{
  "title": "PO-2026-0099",
  "form_data": {
    "vendor": "ACME Corp",
    "items": [
      { "sku": "MAT-001", "name": "Steel Plate", "qty": 10, "due_date": "2026-12-30", "urgent": true },
      { "sku": "MAT-002", "name": "Hex Bolt M8", "qty": 500, "due_date": "2026-12-31", "urgent": false }
    ]
  }
}
```
- ERP 額外多傳且未定義於 `columns` 的鍵值將由後端靜默過濾；`form_data` 上限擴充至 1,000,000 字元（資料庫 `CLOB`/`TEXT`）。
- 網頁唯讀檢視提供水平／垂直捲軸、凍結表頭與一鍵 **匯出 CSV**（UTF-8 BOM ＋ Excel 公式注入防呆）。
- PDF 匯出在任一 `GRID` 欄位超過 **6 欄** 時，自動切換為 **A4 橫式** 並跨頁重複表頭。

#### 常見錯誤碼對照
| HTTP | `type` | 說明 |
|---|---|---|
| `403` | `RouteApiDisabled` | 該工作流程尚未開啟「允許外部 API 發起」 |
| `403` | `ApiKeyActionForbidden` | 嘗試以 API Key 執行敏感操作（改密碼、2FA、變身、簽發／撤銷 Key） |
| `403` | `ForbiddenError` | 無該流程發起權限，或非管理者／流程管理員嘗試指定他人 `initiator_username` |
| `400` | `ValidationError` | 缺少必填表單欄位、格式錯誤或 `api_slug` 重複／不合法 |
| `400` | `RouteFilesRequired` | 該流程設定為必含檔案但未附任何檔案 |
| `400` | `DepartmentRequired` | 發起人隸屬 2 個以上部門且未傳入 `department`（接受部門 ID 或群組代碼） |
| `400` | `QuotaReached` | 目標發起人空間配額不足 |

### 5. 獨立 Java 21 範例與驗證工具（`tools/workflow-api-client/`）

純 JDK 21 零第三方相依，可直接單檔執行（亦可直接 `import VBearWorkflowClient` 嵌入外部 Java 專案）：

```bash
# 查詢可發起流程清單
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 --api-key fbv_YOUR_API_KEY --list-workflows

# 查詢指定流程最新參數（流程一儲存立即反映）
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 --api-key fbv_YOUR_API_KEY --inspect leave-request

# 附檔代發起流程
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 --api-key fbv_ADMIN_API_KEY \
  --trigger iso-doc-review --initiator alice_chang \
  --title "SOP-001 Rev 2.0" --form-json '{"doc_type":"ISO13485"}' \
  --file ./SOP-001.pdf

# 自動化端對端正向＋反向驗證
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 --api-key fbv_ADMIN_API_KEY \
  --verify --workflow leave-request
```


---

## 9. 工作流程 Webhook 主動回呼（結案／簽核進度推播）

管理員或工作流程管理員可於 **工作流程管理 → 編輯流程** 設定獨立的 **Webhook URL**、選填 **HMAC-SHA256 簽章密鑰**、訂閱事件（預設 `ROUTE_COMPLETED`、`ROUTE_REJECTED`、`ROUTE_CANCELLED`，可加選 `STEP_PROGRESS`）與 **僅限外部 API 發起才回呼** 開關。

### 簽章驗證（HMAC-SHA256）
設定密鑰後，每次推播皆附帶以下標頭：
- `X-VBear-Event`：事件類型
- `X-VBear-Delivery`：投遞紀錄 UUID
- `X-VBear-Timestamp`：Unix 秒級時間戳
- `X-VBear-Signature`：`sha256=<hex(HMAC_SHA256(secret, timestamp + "." + rawBody))>`

### 投遞紀錄監控、測試與手動重送端點（管理員／流程管理員）
- `POST /api/routemodel/{id}/webhook/test`：立即發送一筆 `WEBHOOK_TEST` 並回傳實測 HTTP 狀態與錯誤。
- `GET /api/webhook/deliveries?status=&event=&category=&routeModelId=&q=&offset=0&limit=20`：後端真分頁查詢全部投遞紀錄。
- `POST /api/webhook/deliveries/{id}/retry`：對指定紀錄立即手動重送。
- `POST /api/app/config_webhook`（`allow_loopback=true|false`，僅管理員）：控制是否允許本機 Loopback Webhook；雲端 Metadata（`169.254.169.254`）與 HTTP 重導向永遠封鎖。

### 本機端對端測試流程 & 正式實戰重要提醒（`--webhook-receiver`）

```mermaid
sequenceDiagram
    autonumber
    participant T1 as 終端機 1 - 本機 9090 測試接收器
    participant UI as VBear 網頁介面
    participant API as VBear 伺服器 8080
    participant T2 as 終端機 2 - WorkflowClient CLI

    Note over UI,API: Step 1 - 設定 -> 系統組態，開啟允許本機 Loopback Webhook
    Note over T1: Step 2 - 啟動 --webhook-receiver --port 9090 --secret whsec_xxx
    UI->>API: Step 3 - 流程設計器開啟 API、填 http://127.0.0.1:9090/webhook 與 Secret、測試並儲存
    API->>T1: POST WEBHOOK_TEST 附 HMAC-SHA256 簽章
    T1-->>API: HTTP 200 並印出 Signature VALID

    T2->>API: Step 4 - --trigger leave-request --external-ref ERP-001 --form-file ...
    API-->>T2: HTTP 200 回傳 route_id 與 document_id
    UI->>API: 簽核人於網頁完成核准結案
    API->>T1: 非同步 POST ROUTE_COMPLETED 含 external_ref、表單與簽核歷程
    T1-->>API: HTTP 200 測試接收器僅列印驗證
```

開發者不需另外架設外部 ERP 測試機，即可依以下 4 步驟完成本機全流程驗證：
1. **Step 1（系統組態）**：至 **設定 → 系統組態** 勾選 **「允許本機（Loopback）工作流程 Webhook」**（僅供本機測試，正式上線請關閉）。
2. **Step 2（終端機 1 — 啟動 `9090` 接收器）**：執行以下指令於 `http://127.0.0.1:9090/webhook` 監聽：
   ```bash
   java tools/workflow-api-client/VBearWorkflowClient.java --webhook-receiver --port 9090 --secret whsec_YOUR_SECRET
   ```
3. **Step 3（設定工作流程）**：至 **工作流程管理 → 編輯流程** 開啟外部 API、填妥 `api_slug`，於 Webhook 欄位填入 `http://127.0.0.1:9090/webhook` 與同一組 Secret，按 **「測試發送」** 確認出現 `SUCCESS (HTTP 200)` 後按 **「儲存」**。
4. **Step 4（終端機 2 — 發起並簽核驗證）**：另開終端機以 `VBearWorkflowClient.java --trigger ... --external-ref ERP-001 --form-file ...` 發起流程（Windows CMD 強烈建議用 `--form-file` 避開引號跳脫問題），在網頁簽核結案後即可於終端機 1 即時看到 `ROUTE_COMPLETED` 與 `Signature: VALID`。

> **正式實戰重要提醒（Production Notice）**：
> 本工具內建的 `9090`（`--webhook-receiver`）**僅為開發與驗證用的範例接收器**，它只負責驗證 HMAC-SHA256 簽章、把 JSON 印在終端機並回傳 `HTTP 200`，**不會執行任何商務邏輯**。
> 若要投入正式實戰，技術人員**必須在自家系統（ERP / HR / MES / Spring Boot / Node.js / Python / .NET）重寫正式的 Webhook 接收 API**（驗證 `X-VBear-Signature` → 依 `external_ref` 對應原單號 → 寫回資料庫狀態、扣減假別或下載結案 PDF 歸檔），並將流程設計器的 Webhook URL 改為正式系統網址後關閉本機 Loopback 開關。
