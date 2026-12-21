# VBear-Docs 工作流程 JSON 設計完整規格書（AI 製作專用）

> **語言**：[English](./WORKFLOW_JSON_GUIDE.md) | 繁體中文 | **執行期 API／SQL／Webhook：**[工作流程資料存取指南](./WORKFLOW_API_GUIDE.zh-TW.md)

本文件整理 **VBear-Docs（v4.0.0）** 工作流程的完整 JSON 結構、13 種動態表單元件、9 種簽核對象模式、條件路由、關卡動作與 Word (`.docx`) 套印佔位符。
將本文件提供給任何 AI，即可直接協助產出**可一鍵匯入本系統（工作流程管理 → 匯入 JSON）**的合法工作流程 JSON 檔。

---

## 1. 頂層 JSON 匯入／匯出結構

系統接受「完整匯出外殼（含 `schema_version`）」或「直接提供 `workflow` 物件」，建議統一採用標準匯出格式：

```json
{
  "schema_version": 1,
  "workflow": {
    "name": "設備請購單",
    "category": "採購",
    "header": "公司名稱 — 設備請購申請表 (QP-PUR-001 Rev.1)",
    "footer": "機密文件・僅供內部核決與稽核留存使用",
    "require_files": false,
    "api_slug": "equipment-purchase",
    "form_fields": [],
    "steps": []
  }
}
```

### 頂層欄位限制
| 欄位 | 型別 | 必填 | 長度／規則 | 說明 |
|---|---|---|---|---|
| `schema_version` | number | 選填 | 固定為 `1` | 匯入格式版本 |
| `workflow.name` | string | **必填** | `1..50` 字元 | 流程名稱（不可空白） |
| `workflow.category` | string | 選填 | `0..100` 字元 | 分類名稱（如 `人資`、`採購`、`文管`、`IT`） |
| `workflow.header` | string | 選填 | `0..500` 字元 | 表單與 PDF 重複頁首（支援多行 `\n`） |
| `workflow.footer` | string | 選填 | `0..500` 字元 | 表單與 PDF 重複頁尾（支援多行 `\n`） |
| `workflow.require_files` | boolean | 選填 | 預設 `false` | `true` 時發起流程必須至少夾帶 1 個附件 |
| `workflow.api_slug` | string | 選填 | `^[a-z0-9][a-z0-9\-_]{1,63}$` | 外部 API 觸發用的唯一英文代稱（小寫英數與 `-`/`_`） |
| `workflow.form_fields` | array | 選填 | JSON 總長 `<= 200,000` 字元 | 發起階段動態表單欄位陣列（見第 2 節） |
| `workflow.steps` | array | **必填** | 至少 1 關；JSON 總長 `<= 5,000` 字元 | 簽核關卡陣列（見第 3 節） |

> **匯入上限與缺失對象處理**：
> - 匯入 JSON 檔案上限為 `1 MB`。
> - 若 JSON 指定的靜態 `USER`、`GROUP` 或 `GROUP_MANAGER` 在目標系統尚不存在，**匯入預覽仍會載入完整草稿**並於設計器頂部與關卡卡片高亮提醒；管理者可直接改選對象，或另開分頁建好帳號／群組後按「重新檢查」。若未修正直接按儲存，後端會回傳 `400 ValidationError` 阻擋。

---

## 2. 動態表單元件（13 種 `form_fields`）

`form_fields` 可放在「發起主表單（`workflow.form_fields`）」或「個別關卡（`steps[i].form_fields`）」。

### 2.1 通用屬性
| 屬性 | 型別 | 必填 | 規則 | 說明 |
|---|---|---|---|---|
| `key` | string | **必填** | `^[a-zA-Z0-9_\-]{1,64}$` | 欄位代碼（同一表單內不可重複；也是條件路由與 DOCX 佔位符依據） |
| `type` | string | **必填** | 見下表 13 種大寫 Enum | 元件類型 |
| `label` | string | **必填** | `1..100` 字元 | 欄位顯示名稱 |
| `required` | boolean | 選填 | 預設 `false` | 是否必填（`LABEL` 固定為 `false`） |
| `placeholder` | string | 選填 | `<= 200` 字元 | 輸入提示字（`LABEL` 不適用） |
| `show_in_summary` | boolean | 選填 | 預設 `false` | 是否顯示於工作流程中心列表摘要膠囊（最多 4 欄；`LABEL` 固定為 `false`） |
| `editable_by` | string[] | 選填 | 僅主表單適用 | 可編輯階段陣列（見 2.3 節；`LABEL` 不適用） |
| `visible_to` | string[] | 選填 | 僅主表單適用 | 可見階段陣列（見 2.3 節；支援 `LABEL`） |

### 2.2 全部 13 種元件對照表

| `type` | 用途 | 專屬屬性 | 儲存值 (`form_data`) 格式 |
|---|---|---|---|
| `TEXT` | 單行文字 | — | `"字串"` |
| `TEXTAREA` | 多行文字 | — | `"多行\n字串"` |
| `NUMBER` | 數字／金額 | `unit` (string, 如 `"元"`), `min` (number), `max` (number) | `12500` |
| `DATE` | 單一日期 | — | `"YYYY-MM-DD"` |
| `DATE_RANGE` | 日期區間（條件路由會自動計算含頭尾天數） | — | `{ "start": "YYYY-MM-DD", "end": "YYYY-MM-DD" }` |
| `DATETIME_RANGE` | 日期時間區間（條件路由會自動計算天數） | — | `{ "start": "YYYY-MM-DD HH:mm", "end": "YYYY-MM-DD HH:mm" }` |
| `SELECT` | 下拉單選 | **`options`** (`string[]`, 必填且至少 1 項) | `"選項值"` |
| `CHECKBOX_GROUP` | 多選核取方塊群組 | **`options`** (`string[]`, 必填且至少 1 項) | `["選項A", "選項B"]` |
| `CHECKBOX` | 單一勾選開關（是／否） | — | `true` / `false` |
| `USER_PICKER` | 單一使用者選擇器（可供後續關卡 `FORM_USER` 引用） | — | `"username"`（套印時自動轉顯示姓名） |
| `TARGET_PICKER` | 多對象（人／群組）選擇器（可供後續關卡 `FORM_TARGETS` 引用） | — | `[{ "type": "USER", "name": "u1" }, { "type": "GROUP", "name": "RD" }]` |
| `GRID` | 動態明細表格（可增減列） | **`columns`** (必填, `1..20` 欄), `max_rows` (`1..500`, 預設 `200`) | `[{ "col1": "...", "col2": 10 }]` |
| `LABEL` | 純顯示文字與安全連結區塊（不收資料） | `content` (`<= 2000` 字, 支援 `[文字](https://...)` 與純網址), `tone` (`"default"` \| `"info"` \| `"warn"`), `show_in_pdf` (預設 `true`) | 無（不寫入 `form_data`） |

#### `GRID` 欄位定義（`columns[]`）
每個子欄支援 6 種型別：`TEXT`、`TEXTAREA`、`NUMBER`、`DATE`、`SELECT`、`CHECKBOX`。
```json
{
  "key": "items",
  "type": "GRID",
  "label": "採購明細",
  "required": true,
  "max_rows": 50,
  "columns": [
    { "key": "item_name", "label": "品名", "type": "TEXT", "required": true, "width": 200 },
    { "key": "qty", "label": "數量", "type": "NUMBER", "required": true, "min": 1, "unit": "台" },
    { "key": "need_date", "label": "需求日", "type": "DATE", "required": false },
    { "key": "category", "label": "類別", "type": "SELECT", "options": ["硬體", "軟體"] },
    { "key": "urgent", "label": "急件", "type": "CHECKBOX" }
  ]
}
```

#### `LABEL` 元件範例
```json
{
  "key": "policy_notice",
  "type": "LABEL",
  "label": "填寫說明",
  "content": "請先閱讀 [採購作業規範](https://intranet.example.com/qp-pur-001) 後再送單。",
  "tone": "info",
  "show_in_pdf": true
}
```
> 安全限制：URL 僅允許 `https://`、`http://`、`mailto:`，自動阻擋 `javascript:` 與 Raw HTML。

### 2.3 階段欄位權限（`editable_by` / `visible_to`）
僅用於主表單 `workflow.form_fields`：
- 省略或 `["ALL"]`：所有階段皆可見（`editable_by` 預設僅發起人可填）。
- 合法 Token：`"INITIATOR"`（發起人）、`"STEP:1"`、`"STEP:2"` …（1-based 第 N 關簽核人）。
- 範例：`"editable_by": ["INITIATOR", "STEP:2"]`。

---

## 3. 工作流程關卡（`steps[]`）

### 3.1 關卡物件所有合法屬性（嚴格白名單）
> **注意**：後端會拒絕任何未列於下表的未知 key（回傳 `Steps data not valid`）。

| 屬性 | 型別 | 必填 | 說明 |
|---|---|---|---|
| `name` | string | **必填** | 關卡名稱（`1..200` 字元） |
| `type` | string | **必填** | `"VALIDATE"`（確認／審閱，無駁回）或 `"APPROVE"`（核准，可駁回） |
| `target` | object | **必填** | 預設簽核對象 `{ "type": "...", "name": "..." }`（見 3.2 節） |
| `transitions` | array | **必填** | 簽核動作清單（見 3.3 節） |
| `allow_upload` | boolean | 選填 | 允許此關卡簽核人上傳附件（預設 `false`） |
| `require_upload` | boolean | 選填 | 強制此關卡必須上傳附件（**必須同時設 `allow_upload: true`**） |
| `skip_if_same_as_previous` | boolean | 選填 | 若此關卡簽核人與上一關相同，自動略過（預設 `false`） |
| `skip_if_unassigned` | boolean | 選填 | 若動態組織找不到對應主管，自動略過（預設 `false`） |
| `allow_reject` | boolean | 選填 | **僅 `APPROVE` 關卡可設為 `true`**；`VALIDATE` 關卡不可設 `true` |
| `allow_reassign` | boolean | 選填 | 允許此關卡簽核人自行改派他人（預設 `false`） |
| `multi_mode` | string | 選填 | 多對象（`FORM_TARGETS`）展開模式：`"PARALLEL"`（並簽）或 `"SEQUENTIAL"`（串簽） |
| `parallel_mode` | string | 選填 | 並簽決議規則：`"ALL"`（會簽全體同意）或 `"ANY"`（或簽任一人同意） |
| `group_expand_mode` | string | 選填 | 群組展開方式：`"GROUP_MANAGER"`（展開為群組主管）或 `"GROUP"`（維持群組池） |
| `form_fields` | array | 選填 | 此關卡簽核時才填寫的專屬表單欄位（格式同第 2 節） |
| `step_condition` | object | 選填 | 條件符合才執行此關卡，否則自動略過（見第 4 節） |
| `target_rules` | array | 選填 | 動態對象覆寫規則（最多 20 條，見第 4 節） |

### 3.2 9 種簽核對象（`target`）完整對照
`target` 物件**必須剛好只有 `type` 與 `name` 兩個屬性**：

| `target.type` | `target.name` 填法 | 說明 |
|---|---|---|
| `USER` | 使用者帳號（如 `"admin"`） | 指定固定個人 |
| `GROUP` | 群組名稱（如 `"DCC"`、`"HR"`） | 指定固定群組（群組內任一人可簽） |
| `DIRECT_MANAGER` | `"DIRECT_MANAGER"` | 發起人的直屬主管（依組織樹自動解析） |
| `DEPARTMENT_MANAGER` | `"DEPARTMENT_MANAGER"` | 發起人的部門主管（依組織樹自動解析） |
| `ORG_MANAGER` | `"1"` / `"2"` / `"3"` / `"4"` | 指定組織層級主管（1=最上層～4=底層） |
| `RANK_MANAGER` | `"1"` ～ `"10"` | 依核決職等往上找首位達指定職等以上的主管 |
| `GROUP_MANAGER` | 群組名稱（如 `"FINANCE"`） | 指定某群組設定的群組主管 |
| `FORM_USER` | 前面已定義的 `USER_PICKER` 欄位 `key`（如 `"deputy"`） | 動態指向表單所選的使用者 |
| `FORM_TARGETS` | 前面已定義的 `TARGET_PICKER` 欄位 `key`（如 `"recipients"`） | 動態指向表單所選的多位人／群組（搭配 `multi_mode`、`parallel_mode`、`group_expand_mode`） |

### 3.3 `transitions` 與 `actions` 嚴格規則
- 若 `step.type == "VALIDATE"`：
  - `transitions` **必須剛好 1 筆**，且 `name` 為 `"VALIDATED"`。
  - `allow_reject` 必須為 `false` 或省略。
- 若 `step.type == "APPROVE"`：
  - 當 `allow_reject` 為 `true` 或省略時：`transitions` **必須剛好 2 筆**（`"APPROVED"` 與 `"REJECTED"`）。
  - 當 `allow_reject` 為 `false` 時：`transitions` 可為 1 筆（`"APPROVED"`）或 2 筆。
- 每個 transition 物件**必須剛好有 `name` 與 `actions` 兩個屬性**。
- `actions` 陣列支援的標籤動作（可為空陣列 `[]`）：
  ```json
  { "type": "ADD_TAG", "tag": "已核准" }
  { "type": "REMOVE_TAG", "tag": "待審核" }
  ```

---

## 4. 條件路由（`step_condition` 與 `target_rules`）

### 4.1 條件群組格式
```json
{
  "logic": "AND",
  "clauses": [
    { "field": "amount", "operator": "GTE", "value": "50000" },
    { "field": "req_type", "operator": "EQ", "value": "設備採購" }
  ]
}
```
- `logic`：`"AND"`（全部符合）或 `"OR"`（任一符合）。
- `clauses`：`1..20` 條規則；每條含 `field`（欄位 `key`）、`operator`、`value`（`IS_EMPTY` / `IS_NOT_EMPTY` 可為 `""`）。
- 10 種合法 `operator`：
  - `EQ`（等於）、`NEQ`（不等於）
  - `GT`（大於）、`GTE`（大於等於）、`LT`（小於）、`LTE`（小於等於）— 支援高精度數值比對，且對 **`DATE_RANGE` / `DATETIME_RANGE` 會自動換算成含頭尾天數**
  - `CONTAINS`（包含）、`NOT_CONTAINS`（不包含）— 適用文字與 `CHECKBOX_GROUP` 多選陣列
  - `IS_EMPTY`（為空）、`IS_NOT_EMPTY`（不為空）

### 4.2 `target_rules` 動態覆寫簽核對象
最多 20 條，由上而下命中第一條即套用，皆未命中則走該關預設 `target`：
```json
"target_rules": [
  {
    "condition": {
      "logic": "AND",
      "clauses": [{ "field": "req_type", "operator": "EQ", "value": "軟體授權" }]
    },
    "target": { "type": "GROUP", "name": "IT" }
  }
]
```

---

## 5. Word (`.docx`) 空白表單套印佔位符對照表

若同時要製作搭配的 `.docx` 空白表單範本（上限 100 MB），支援正文、表格、巢狀表格與頁首／頁尾：

| 分類 | 佔位符寫法 | 輸出說明 |
|---|---|---|
| **系統／案件** | `{{sys.doc_title}}`, `{{sys.route_name}}`, `{{sys.case_id}}`, `{{sys.initiator_name}}`, `{{sys.initiator_username}}`, `{{sys.initiator_dept}}`, `{{sys.initiator_title}}`, `{{sys.start_date}}`, `{{sys.start_datetime}}`, `{{sys.end_date}}`, `{{sys.status}}`, `{{sys.header}}`, `{{sys.footer}}` | 案件與發起人資訊（套版 PDF 每頁頁尾自動印製連續頁碼 `x / y`） |
| **一般表單欄位** | `{{form.<key>}}` | 對應欄位值（`USER_PICKER`／`TARGET_PICKER` 自動轉顯示名稱） |
| **單／多選打勾** | `{{form.<key>.check:<選項名稱>}}` | 命中印 **`■`**、未命中印 **`□`**（內建 CJK 字型 100% 支援） |
| **明細表動態列** | `{{#form.<gridKey>}}` ... `{{index}}` / `{{colKey}}` ... `{{/form.<gridKey>}}` | 放在 Word 表格資料列，依實際筆數自動複製列 |
| **明細表固定格** | `{{form.<gridKey>.1.<colKey>}}`, `{{form.<gridKey>.2.<colKey>}}` | 固定第 N 列（1-based）不增行 |
| **指定關卡簽核** | `{{step.<N>.name}}`, `{{step.<N>.signer}}`, `{{step.<N>.signer_title}}`, `{{step.<N>.action}}`, `{{step.<N>.date}}`, `{{step.<N>.datetime}}`, `{{step.<N>.comment}}` | 取第 N 關最新有效簽核；未簽或退回重設印空白；略過印 `(略過)` |
| **完整歷程表** | `{{#steps}}` ... `{{step_name}}` / `{{signer}}` / `{{action}}` / `{{datetime}}` / `{{comment}}` ... `{{/steps}}` | 動態展開全部簽核歷程列 |

---

## 6. AI 產生 JSON 前的防呆檢查清單

1. `workflow.name` 不可超過 50 字元；`steps` JSON 序列化總長不可超過 5,000 字元。
2. `form_fields` 內每個 `key` 必須唯一且只含 `[a-zA-Z0-9_-]`。
3. `SELECT` 與 `CHECKBOX_GROUP` **必須**有非空 `options`；`GRID` **必須**有非空 `columns`。
4. `LABEL` 元件不可設 `required: true`、`show_in_summary: true` 或 `editable_by`。
5. `VALIDATE` 關卡：`allow_reject` 必為 `false`，`transitions` 只能有 1 個 `VALIDATED`。
6. `APPROVE` 關卡：若 `allow_reject` 為 `true`（或未寫），`transitions` 必須同時有 `APPROVED` 與 `REJECTED`。
7. `require_upload: true` 時必須同時設定 `allow_upload: true`。
8. `FORM_USER` / `FORM_TARGETS` 的 `target.name` 必須精確對應前面已定義的 `USER_PICKER` / `TARGET_PICKER` `key`。
9. `step` 物件內**嚴禁加入規格表以外的自訂屬性**（如 `description`、`id`、`order`）。
10. 為提高跨伺服器可攜性，優先使用動態簽核對象（`DIRECT_MANAGER`、`DEPARTMENT_MANAGER`、`ORG_MANAGER`、`RANK_MANAGER`、`FORM_USER`、`FORM_TARGETS`）。

---

## 7. 完整黃金範例 JSON（可直接匯入）

```json
{
  "schema_version": 1,
  "workflow": {
    "name": "資本支出請購申請單",
    "category": "採購",
    "header": "FormosaBearV 股份有限公司 — 資本支出請購申請單 (QP-PUR-002 Rev.1)",
    "footer": "機密文件・僅供內部核決與稽核留存使用",
    "require_files": false,
    "api_slug": "capex-purchase",
    "form_fields": [
      {
        "key": "guide_notice",
        "type": "LABEL",
        "label": "申請須知",
        "content": "單筆金額達 NT$50,000 以上需加簽處長核決，請先參閱 [採購管理辦法](https://example.com/policy/purchase)。",
        "tone": "info",
        "show_in_pdf": true
      },
      {
        "key": "req_type",
        "type": "SELECT",
        "label": "採購類型",
        "required": true,
        "show_in_summary": true,
        "options": ["資訊設備", "軟體授權", "辦公家具", "儀器設備"]
      },
      {
        "key": "amount",
        "type": "NUMBER",
        "label": "預估總金額",
        "required": true,
        "show_in_summary": true,
        "unit": "元",
        "min": 1
      },
      {
        "key": "expected_period",
        "type": "DATE_RANGE",
        "label": "預計交貨期間",
        "required": true
      },
      {
        "key": "acceptor",
        "type": "USER_PICKER",
        "label": "驗收負責人",
        "required": true
      },
      {
        "key": "countersign_targets",
        "type": "TARGET_PICKER",
        "label": "會簽單位／人員",
        "required": false
      },
      {
        "key": "items",
        "type": "GRID",
        "label": "請購明細表",
        "required": true,
        "max_rows": 100,
        "columns": [
          { "key": "item_name", "label": "品名規格", "type": "TEXT", "required": true },
          { "key": "qty", "label": "數量", "type": "NUMBER", "required": true, "min": 1 },
          { "key": "unit_price", "label": "單價", "type": "NUMBER", "required": true, "min": 0 },
          { "key": "remark", "label": "備註", "type": "TEXT", "required": false }
        ]
      }
    ],
    "steps": [
      {
        "type": "VALIDATE",
        "name": "驗收人確認規格",
        "target": { "type": "FORM_USER", "name": "acceptor" },
        "allow_upload": false,
        "require_upload": false,
        "skip_if_same_as_previous": false,
        "form_fields": [],
        "transitions": [
          { "name": "VALIDATED", "actions": [] }
        ]
      },
      {
        "type": "APPROVE",
        "name": "直屬主管審核",
        "target": { "type": "DIRECT_MANAGER", "name": "DIRECT_MANAGER" },
        "allow_upload": true,
        "require_upload": false,
        "skip_if_same_as_previous": true,
        "allow_reject": true,
        "allow_reassign": true,
        "form_fields": [],
        "transitions": [
          { "name": "APPROVED", "actions": [] },
          { "name": "REJECTED", "actions": [] }
        ]
      },
      {
        "type": "APPROVE",
        "name": "處級主管核決（滿五萬加簽）",
        "target": { "type": "ORG_MANAGER", "name": "2" },
        "allow_upload": true,
        "require_upload": false,
        "skip_if_same_as_previous": true,
        "skip_if_unassigned": true,
        "allow_reject": true,
        "allow_reassign": true,
        "step_condition": {
          "logic": "AND",
          "clauses": [
            { "field": "amount", "operator": "GTE", "value": "50000" }
          ]
        },
        "form_fields": [],
        "transitions": [
          { "name": "APPROVED", "actions": [] },
          { "name": "REJECTED", "actions": [] }
        ]
      },
      {
        "type": "APPROVE",
        "name": "會簽單位審查",
        "target": { "type": "FORM_TARGETS", "name": "countersign_targets" },
        "multi_mode": "PARALLEL",
        "parallel_mode": "ALL",
        "group_expand_mode": "GROUP_MANAGER",
        "allow_upload": true,
        "require_upload": false,
        "allow_reject": true,
        "allow_reassign": true,
        "step_condition": {
          "logic": "AND",
          "clauses": [
            { "field": "countersign_targets", "operator": "IS_NOT_EMPTY", "value": "" }
          ]
        },
        "form_fields": [],
        "transitions": [
          { "name": "APPROVED", "actions": [] },
          { "name": "REJECTED", "actions": [] }
        ]
      }
    ]
  }
}
```
