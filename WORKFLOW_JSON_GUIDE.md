# VBear-Docs Workflow JSON Authoring Guide (For AI & Administrators)

> **Language**: English | [繁體中文](./WORKFLOW_JSON_GUIDE.zh-TW.md) | **Runtime API / SQL / Webhook:** [Workflow API Guide](./WORKFLOW_API_GUIDE.md)

This reference defines the exact JSON schema, validation rules, all 13 dynamic form components, 9 step target modes, conditional routing rules, transition actions, and Word (`.docx`) template placeholders supported by **VBear-Docs (v4.0.0)**.

Feed this document to any AI assistant to generate ready-to-import workflow JSON files (**Workflow Management → Import JSON**).

---

## 1. Top-Level Import / Export JSON Structure

The importer accepts either the standard export envelope (`schema_version` + `workflow`) or a bare `workflow` object. Always prefer the standard envelope:

```json
{
  "schema_version": 1,
  "workflow": {
    "name": "Equipment Purchase Request",
    "category": "Procurement",
    "header": "ACME Corp — Equipment Purchase Request (QP-PUR-001 Rev.1)",
    "footer": "Confidential — For internal approval & audit retention only",
    "require_files": false,
    "api_slug": "equipment-purchase",
    "form_fields": [],
    "steps": []
  }
}
```

### Top-Level Constraints
| Field | Type | Required | Constraints | Description |
|---|---|---|---|---|
| `schema_version` | number | Optional | Must be `1` | Import schema version |
| `workflow.name` | string | **Required** | `1..50` chars | Workflow display name |
| `workflow.category` | string | Optional | `0..100` chars | Category label (e.g. `HR`, `Procurement`, `DCC`, `IT`) |
| `workflow.header` | string | Optional | `0..500` chars | Repeating page header for forms & PDFs (supports `\n`) |
| `workflow.footer` | string | Optional | `0..500` chars | Repeating page footer for forms & PDFs (supports `\n`) |
| `workflow.require_files` | boolean | Optional | Default `false` | Require at least 1 attached file to start workflow |
| `workflow.api_slug` | string | Optional | `^[a-z0-9][a-z0-9\-_]{1,63}$` | Unique lowercase URL-safe slug for external API triggering |
| `workflow.form_fields` | array | Optional | Serialized length `<= 200,000` chars | Initiation dynamic form fields (Section 2) |
| `workflow.steps` | array | **Required** | `>= 1` step; serialized length `<= 5,000` chars | Approval/validation steps (Section 3) |

> **Import Size & Missing Targets**:
> - Max JSON file size: `1 MB`.
> - If the JSON references static `USER`, `GROUP`, or `GROUP_MANAGER` targets that do not exist in the destination server, **import preview will still load the full draft** into the Workflow Designer and highlight every missing target so an administrator can either remap them or create the missing users/groups and click **Recheck**. Saving without resolving missing static targets returns `400 ValidationError`.

---

## 2. Dynamic Form Components (13 `form_fields` Types)

`form_fields` may be defined at initiation level (`workflow.form_fields`) or per step (`steps[i].form_fields`).

### 2.1 Common Properties
| Property | Type | Required | Rules | Description |
|---|---|---|---|---|
| `key` | string | **Required** | `^[a-zA-Z0-9_\-]{1,64}$` | Unique field identifier within the form (referenced by routing rules & DOCX placeholders) |
| `type` | string | **Required** | One of the 13 uppercase enums below | Component type |
| `label` | string | **Required** | `1..100` chars | Display label |
| `required` | boolean | Optional | Default `false` | Mandatory input (`LABEL` is always `false`) |
| `placeholder` | string | Optional | `<= 200` chars | Input hint text (ignored on `LABEL`) |
| `show_in_summary` | boolean | Optional | Default `false` | Display as summary chip in Workflow Center list (up to 4 fields; ignored on `LABEL`) |
| `editable_by` | string[] | Optional | Main form only | Stage tokens allowed to edit this field (Section 2.3; ignored on `LABEL`) |
| `visible_to` | string[] | Optional | Main form only | Stage tokens allowed to view this field (Section 2.3; supported on `LABEL`) |

### 2.2 All 13 Component Types

| `type` | Purpose | Type-Specific Properties | Stored `form_data` Format |
|---|---|---|---|
| `TEXT` | Single-line text | — | `"string"` |
| `TEXTAREA` | Multi-line text | — | `"line1\nline2"` |
| `NUMBER` | Number / currency | `unit` (string), `min` (number), `max` (number) | `12500` |
| `DATE` | Single date | — | `"YYYY-MM-DD"` |
| `DATE_RANGE` | Date range (auto inclusive day-count in routing rules) | — | `{ "start": "YYYY-MM-DD", "end": "YYYY-MM-DD" }` |
| `DATETIME_RANGE` | Date-time range (auto day-count in routing rules) | — | `{ "start": "YYYY-MM-DD HH:mm", "end": "YYYY-MM-DD HH:mm" }` |
| `SELECT` | Single-select dropdown | **`options`** (`string[]`, required, non-empty) | `"Option A"` |
| `CHECKBOX_GROUP` | Multi-select checkboxes | **`options`** (`string[]`, required, non-empty) | `["Option A", "Option B"]` |
| `CHECKBOX` | Single boolean toggle | — | `true` / `false` |
| `USER_PICKER` | Single user selector (referenced by `FORM_USER`) | — | `"username"` (auto-formatted to display name in DOCX/PDF) |
| `TARGET_PICKER` | Multi-target user/group selector (referenced by `FORM_TARGETS`) | — | `[{ "type": "USER", "name": "u1" }, { "type": "GROUP", "name": "RD" }]` |
| `GRID` | Dynamic repeating table | **`columns`** (required, `1..20` cols), `max_rows` (`1..500`, default `200`) | `[{ "col1": "...", "col2": 10 }]` |
| `LABEL` | Read-only instruction & safe link block | `content` (`<= 2000` chars, supports `[text](https://...)` & bare URLs), `tone` (`"default"` \| `"info"` \| `"warn"`), `show_in_pdf` (default `true`) | None (not stored in `form_data`) |

#### `GRID` Column Definition (`columns[]`)
Supported column types (6): `TEXT`, `TEXTAREA`, `NUMBER`, `DATE`, `SELECT`, `CHECKBOX`.
```json
{
  "key": "items",
  "type": "GRID",
  "label": "Line Items",
  "required": true,
  "max_rows": 50,
  "columns": [
    { "key": "item_name", "label": "Item", "type": "TEXT", "required": true, "width": 200 },
    { "key": "qty", "label": "Qty", "type": "NUMBER", "required": true, "min": 1, "unit": "pcs" },
    { "key": "need_date", "label": "Need Date", "type": "DATE", "required": false },
    { "key": "category", "label": "Category", "type": "SELECT", "options": ["Hardware", "Software"] },
    { "key": "urgent", "label": "Urgent", "type": "CHECKBOX" }
  ]
}
```

#### `LABEL` Example
```json
{
  "key": "policy_notice",
  "type": "LABEL",
  "label": "Instructions",
  "content": "Please review the [Procurement Policy](https://intranet.example.com/qp-pur-001) before submitting.",
  "tone": "info",
  "show_in_pdf": true
}
```
> Security: Only `https://`, `http://`, and `mailto:` links are rendered; `javascript:` and raw HTML are strictly blocked.

### 2.3 Stage Permissions (`editable_by` / `visible_to`)
Applicable to `workflow.form_fields`:
- Omit or `["ALL"]`: visible to all stages (`editable_by` defaults to initiator only).
- Valid stage tokens: `"INITIATOR"`, `"STEP:1"`, `"STEP:2"`, ... (1-based step index).
- Example: `"editable_by": ["INITIATOR", "STEP:2"]`.

---

## 3. Workflow Steps (`steps[]`)

### 3.1 Allowed Step Properties (Strict Whitelist)
> **Important**: The backend rejects any unknown key inside a step object (`Steps data not valid`).

| Property | Type | Required | Description |
|---|---|---|---|
| `name` | string | **Required** | Step name (`1..200` chars) |
| `type` | string | **Required** | `"VALIDATE"` (review/confirm, no reject) or `"APPROVE"` (approval, may reject) |
| `target` | object | **Required** | Default assignee `{ "type": "...", "name": "..." }` (Section 3.2) |
| `transitions` | array | **Required** | Transition definitions (Section 3.3) |
| `allow_upload` | boolean | Optional | Allow reviewer to upload files at this step (default `false`) |
| `require_upload` | boolean | Optional | Require file upload at this step (**requires `allow_upload: true`**) |
| `skip_if_same_as_previous` | boolean | Optional | Auto-skip if resolved reviewer matches the previous step (default `false`) |
| `skip_if_unassigned` | boolean | Optional | Auto-skip if dynamic org lookup yields no target (default `false`) |
| `allow_reject` | boolean | Optional | **Only valid on `APPROVE` steps**; `VALIDATE` steps cannot enable `allow_reject` |
| `allow_reassign` | boolean | Optional | Allow reviewer to reassign this step to another user/group (default `false`) |
| `multi_mode` | string | Optional | Multi-target (`FORM_TARGETS`) mode: `"PARALLEL"` or `"SEQUENTIAL"` |
| `parallel_mode` | string | Optional | Parallel resolution mode: `"ALL"` (unanimous) or `"ANY"` (first approval wins) |
| `group_expand_mode` | string | Optional | Group target expansion: `"GROUP_MANAGER"` or `"GROUP"` |
| `form_fields` | array | Optional | Step-specific form fields filled by the reviewer at this step |
| `step_condition` | object | Optional | Conditional execution rule; step is auto-skipped if false (Section 4) |
| `target_rules` | array | Optional | Conditional target override rules (`<= 20` rules, Section 4) |

### 3.2 9 Step Target Modes (`target`)
`target` **must contain exactly two keys**: `type` and `name`.

| `target.type` | `target.name` Value | Description |
|---|---|---|
| `USER` | Username (e.g. `"admin"`) | Static user |
| `GROUP` | Group name (e.g. `"DCC"`, `"HR"`) | Static group pool |
| `DIRECT_MANAGER` | `"DIRECT_MANAGER"` | Initiator's direct manager |
| `DEPARTMENT_MANAGER` | `"DEPARTMENT_MANAGER"` | Initiator's department manager |
| `ORG_MANAGER` | `"1"`, `"2"`, `"3"`, or `"4"` | Organization hierarchy level manager (1 = top level .. 4 = leaf) |
| `RANK_MANAGER` | `"1"` .. `"10"` | First manager in chain meeting minimum approval rank |
| `GROUP_MANAGER` | Group name (e.g. `"FINANCE"`) | Designated manager of a specific group |
| `FORM_USER` | Key of a prior `USER_PICKER` field | Dynamic user selected in the form |
| `FORM_TARGETS` | Key of a prior `TARGET_PICKER` field | Dynamic multi-user/group targets (use with `multi_mode`, `parallel_mode`, `group_expand_mode`) |

### 3.3 `transitions` & `actions` Rules
- `step.type == "VALIDATE"`:
  - `transitions` **must have length 1** with `name: "VALIDATED"`.
  - `allow_reject` must be `false` or omitted.
- `step.type == "APPROVE"`:
  - If `allow_reject` is `true` or omitted: `transitions` **must have length 2** (`"APPROVED"` and `"REJECTED"`).
  - If `allow_reject` is `false`: `transitions` may have 1 (`"APPROVED"`) or 2 entries.
- Each transition object **must have exactly 2 keys**: `name` and `actions`.
- Supported `actions` (may be empty `[]`):
  ```json
  { "type": "ADD_TAG", "tag": "Approved" }
  { "type": "REMOVE_TAG", "tag": "Draft" }
  ```

---

## 4. Conditional Routing (`step_condition` & `target_rules`)

### 4.1 Condition Group Format
```json
{
  "logic": "AND",
  "clauses": [
    { "field": "amount", "operator": "GTE", "value": "50000" },
    { "field": "req_type", "operator": "EQ", "value": "Hardware" }
  ]
}
```
- `logic`: `"AND"` or `"OR"`.
- `clauses`: `1..20` clauses (`field`, `operator`, `value`).
- 10 valid `operator` values:
  - `EQ`, `NEQ`
  - `GT`, `GTE`, `LT`, `LTE` — supports `BigDecimal` numeric comparisons AND **automatic inclusive day-count calculation for `DATE_RANGE` / `DATETIME_RANGE`** (e.g. leave `>= 3` days triggers director approval)
  - `CONTAINS`, `NOT_CONTAINS` — works on strings and `CHECKBOX_GROUP` arrays
  - `IS_EMPTY`, `IS_NOT_EMPTY` (`value` may be `""`)

### 4.2 `target_rules` Example
First matching rule overrides the step's default `target` (max 20 rules):
```json
"target_rules": [
  {
    "condition": {
      "logic": "AND",
      "clauses": [{ "field": "req_type", "operator": "EQ", "value": "Software" }]
    },
    "target": { "type": "GROUP", "name": "IT" }
  }
]
```

---

## 5. Word (`.docx`) Blank Form Template Placeholders

When pairing a workflow with a `.docx` blank form template (up to 100 MB), placeholders work in body paragraphs, tables, nested tables, headers, and footers:

| Category | Placeholder Syntax | Output Behavior |
|---|---|---|
| **System / Case** | `{{sys.doc_title}}`, `{{sys.route_name}}`, `{{sys.case_id}}`, `{{sys.initiator_name}}`, `{{sys.initiator_username}}`, `{{sys.initiator_dept}}`, `{{sys.initiator_title}}`, `{{sys.start_date}}`, `{{sys.start_datetime}}`, `{{sys.end_date}}`, `{{sys.status}}`, `{{sys.header}}`, `{{sys.footer}}` | Case & initiator metadata (continuous `x / y` page numbers are auto-stamped on every exported template PDF page) |
| **Form Field** | `{{form.<key>}}` | Formatted field value (`USER_PICKER` / `TARGET_PICKER` resolve to display names) |
| **Option Check** | `{{form.<key>.check:<option>}}` | Renders **`■`** when selected, **`□`** when unselected (100% supported by bundled CJK font) |
| **GRID Dynamic Rows** | `{{#form.<gridKey>}}` ... `{{index}}` / `{{colKey}}` ... `{{/form.<gridKey>}}` | Placed in a Word table row; auto-clones row per submitted item |
| **GRID Fixed Row** | `{{form.<gridKey>.1.<colKey>}}`, `{{form.<gridKey>.2.<colKey>}}` | Fixed 1-based row indexing without adding rows |
| **Step Slot** | `{{step.<N>.name}}`, `{{step.<N>.signer}}`, `{{step.<N>.signer_title}}`, `{{step.<N>.action}}`, `{{step.<N>.date}}`, `{{step.<N>.datetime}}`, `{{step.<N>.comment}}` | Latest valid approval for step N; blank if pending or reset after return; `(Skipped)` if auto-skipped |
| **All Steps Loop** | `{{#steps}}` ... `{{step_name}}` / `{{signer}}` / `{{action}}` / `{{datetime}}` / `{{comment}}` ... `{{/steps}}` | Dynamic full approval history table |

---

## 6. AI Pre-Flight Validation Checklist

1. `workflow.name` <= 50 chars; serialized `steps` JSON <= 5,000 chars.
2. Every `form_fields[i].key` is unique and matches `^[a-zA-Z0-9_\-]{1,64}$`.
3. `SELECT` and `CHECKBOX_GROUP` **must** have non-empty `options`; `GRID` **must** have non-empty `columns`.
4. `LABEL` must NOT set `required: true`, `show_in_summary: true`, or `editable_by`.
5. `VALIDATE` steps: `allow_reject` must be `false` (or omitted); `transitions` must contain exactly 1 `VALIDATED`.
6. `APPROVE` steps: if `allow_reject` is `true` (or omitted), `transitions` must contain both `APPROVED` and `REJECTED`.
7. `require_upload: true` requires `allow_upload: true`.
8. `FORM_USER` / `FORM_TARGETS` `target.name` must reference a `USER_PICKER` / `TARGET_PICKER` key defined in `workflow.form_fields` or an earlier step.
9. Never add undocumented keys to `steps[i]` (such as `id`, `order`, `description`).
10. Prefer dynamic targets (`DIRECT_MANAGER`, `DEPARTMENT_MANAGER`, `ORG_MANAGER`, `RANK_MANAGER`, `FORM_USER`, `FORM_TARGETS`) for maximum portability across servers.

---

## 7. Complete Gold-Standard Importable Example

```json
{
  "schema_version": 1,
  "workflow": {
    "name": "CapEx Purchase Request",
    "category": "Procurement",
    "header": "ACME Corp — Capital Expenditure Request (QP-PUR-002 Rev.1)",
    "footer": "Confidential — Internal approval and audit record",
    "require_files": false,
    "api_slug": "capex-purchase",
    "form_fields": [
      {
        "key": "guide_notice",
        "type": "LABEL",
        "label": "Guidelines",
        "content": "Requests >= $50,000 require Director approval. See [Procurement Policy](https://example.com/policy/purchase).",
        "tone": "info",
        "show_in_pdf": true
      },
      {
        "key": "req_type",
        "type": "SELECT",
        "label": "Request Type",
        "required": true,
        "show_in_summary": true,
        "options": ["IT Hardware", "Software License", "Office Furniture", "Lab Equipment"]
      },
      {
        "key": "amount",
        "type": "NUMBER",
        "label": "Estimated Total",
        "required": true,
        "show_in_summary": true,
        "unit": "USD",
        "min": 1
      },
      {
        "key": "expected_period",
        "type": "DATE_RANGE",
        "label": "Expected Delivery Window",
        "required": true
      },
      {
        "key": "acceptor",
        "type": "USER_PICKER",
        "label": "Acceptance Owner",
        "required": true
      },
      {
        "key": "countersign_targets",
        "type": "TARGET_PICKER",
        "label": "Countersign Reviewers",
        "required": false
      },
      {
        "key": "items",
        "type": "GRID",
        "label": "Itemized Breakdown",
        "required": true,
        "max_rows": 100,
        "columns": [
          { "key": "item_name", "label": "Item & Spec", "type": "TEXT", "required": true },
          { "key": "qty", "label": "Qty", "type": "NUMBER", "required": true, "min": 1 },
          { "key": "unit_price", "label": "Unit Price", "type": "NUMBER", "required": true, "min": 0 },
          { "key": "remark", "label": "Remark", "type": "TEXT", "required": false }
        ]
      }
    ],
    "steps": [
      {
        "type": "VALIDATE",
        "name": "Acceptance Owner Spec Check",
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
        "name": "Direct Manager Approval",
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
        "name": "Director Approval (>= 50k)",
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
        "name": "Countersign Review",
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
