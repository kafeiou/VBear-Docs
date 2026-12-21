# VBear External Workflow API — AI-Ready Specification & UI Generation Guide

> **Audience**: AI coding assistants (ChatGPT, Claude, Gemini, Cursor, Copilot) and external developers building custom Web UIs (HTML/JS, React, Vue), Desktop UIs (Java Swing/JavaFX, Python), or ERP/HR connectors that dynamically render and trigger VBear workflows.

---

## 1. Golden Rule for AI Code Generation

VBear workflows are **metadata-driven**. Whenever an admin edits form fields or steps and clicks **Save**, the API schema updates immediately without restarting the server.

When asked to build a UI or client for a specific workflow (`<idOrSlug>`, e.g. `leave-request`):
1. **Never hardcode field keys or dropdown options blindly** — fetch `GET /api/routemodel/<idOrSlug>/api-spec` (or run `java VBearWorkflowClient.java --inspect <idOrSlug>`) and render the form dynamically from `form_fields` (or generate typed UI code directly from the returned JSON).
2. **Always authenticate with `Authorization: Bearer <API_KEY>`** (`fbv_...` key minted in **Settings → Security**). Do NOT store user passwords in client code.
3. **Send `application/json` when there are no local files**, and **`multipart/form-data`** (`payload` JSON string + `files` binary parts) when the user attaches 1 or more files.

---

## 2. Authentication & Security Boundaries

```http
Authorization: Bearer fbv_<48-hex-chars>
```

- Every endpoint below requires `Authorization: Bearer <API_KEY>`.
- **Self-Initiation**: Any active non-guest user's API key can trigger workflows where `api_enabled = true` and the user has `READ` permission on the workflow model.
- **On-Behalf-Of Initiation (`initiator_username`)**: Only API keys belonging to `ADMIN` or configured Workflow Manager group members can set `"initiator_username": "<username>"` to submit a workflow on behalf of another active non-guest user.
  - Dynamic routing (`DIRECT_MANAGER`, `DEPARTMENT_MANAGER`, `ORG_MANAGER`, `RANK_MANAGER`), file storage quota, and "Started by Me" all resolve against `initiator_username`.
- **Blocked with API Keys (`403 ApiKeyActionForbidden`)**: Changing password, toggling 2FA, admin impersonation, and creating/revoking API keys.
- **CORS & Deployment Architecture (CRITICAL for Web UIs)**:
  - Production/Portable builds of VBear do **NOT** send cross-origin CORS headers (`Access-Control-Allow-Origin` is enabled in dev mode only).
  - **Web UIs (HTML/JS, React, Vue)** MUST call VBear through a same-origin reverse proxy (e.g. Nginx) or a lightweight backend/BFF proxy (Node.js, Spring Boot, Python FastAPI) rather than calling `fetch()` directly from a different browser origin. This also keeps the `fbv_...` API key secret on the server instead of exposing it in browser DevTools.
  - **Desktop / Server / CLI Apps** (Java Swing/JavaFX, Python, C#, ERP jobs) are unaffected by browser CORS and can call VBear directly.

---

## 3. Discovery Endpoints

### 3.1 List Triggerable Workflows
```http
GET /api/routemodel?apiOnly=true[&initiator=<username>]
Authorization: Bearer <API_KEY>
```
**Response (`200 OK`)**:
```json
{
  "routemodels": [
    {
      "id": "default-leave-request",
      "name": "Leave Request",
      "category": "HR",
      "version": 2,
      "require_files": false,
      "uses_department_manager": true,
      "api_enabled": true,
      "api_slug": "leave-request",
      "form_fields": [ ... ]
    }
  ]
}
```

### 3.2 Inspect Live Dynamic Workflow Schema
```http
GET /api/routemodel/{idOrSlug}/api-spec
Authorization: Bearer <API_KEY>
```
*(Append `?format=openapi` to retrieve a full OpenAPI 3.0.3 JSON document.)*

**Response (`200 OK`)**:
```json
{
  "id": "default-leave-request",
  "name": "Leave Request",
  "category": "HR",
  "version": 2,
  "api_enabled": true,
  "api_slug": "leave-request",
  "trigger_path": "/api/route/trigger/leave-request",
  "require_files": false,
  "description_required": false,
  "uses_department_manager": true,
  "can_trigger_on_behalf": true,
  "form_fields": [
    {
      "key": "leave_type",
      "type": "SELECT",
      "label": "Leave Type",
      "required": true,
      "show_in_summary": true,
      "options": ["Annual Leave", "Sick Leave", "Personal Leave", "Official Leave", "Marriage Leave", "Bereavement Leave"]
    },
    {
      "key": "leave_period",
      "type": "DATETIME_RANGE",
      "label": "Leave Period",
      "required": true,
      "show_in_summary": true
    },
    {
      "key": "deputy",
      "type": "USER_PICKER",
      "label": "Deputy",
      "required": true
    }
  ],
  "sample_form_data": {
    "leave_type": "Annual Leave",
    "leave_period": { "start": "2026-12-20T09:00", "end": "2026-12-22T18:00" },
    "deputy": "bob_tsai"
  },
  "sample_payload": {
    "title": "Leave Request - API Request",
    "description": "",
    "form_data": { ... },
    "department": ""
  },
  "steps": [
    { "index": 1, "name": "Deputy Confirmation", "type": "VALIDATE", "target_type": "FORM_USER", "target_name": "deputy" }
  ]
}
```

**UI Rendering Rules from `/api-spec`**:
- Show a **Title** input (`required`, 1–100 chars).
- Show a **Description** textarea: **required** if `description_required === true`, otherwise optional (max 4000 chars).
- Show a **File Upload** picker: **required** (at least 1 file) if `require_files === true`, otherwise optional.
- Show an optional **Initiator Username** input ONLY if `can_trigger_on_behalf === true` and the UI is for admin/ERP submission.
- Show an optional **Department** input (accepts department group ID or group code name like `"QA_Dept"`) if `uses_department_manager === true` (only required by backend when the initiator belongs to 2+ departments).
- If `api_enabled === false`, disable submission and warn the user to enable External API in VBear Workflow Management.

---

## 4. Complete Reference of All 12 Form Field Types (`form_fields` → `form_data`)

When building a dynamic or workflow-specific UI, map each `field.type` in `form_fields` to the exact UI control and JSON value format below:

| `field.type` | Recommended UI Widget | Exact `form_data[field.key]` JSON Value Format | Optional Schema Properties |
|---|---|---|---|
| `TEXT` | Single-line `<input type="text">` | `"string"` | `placeholder`, `required` |
| `TEXTAREA` | Multi-line `<textarea>` | `"multi-line string"` | `placeholder`, `required` |
| `NUMBER` | `<input type="number">` | `1200` (JSON number) | `min`, `max`, `unit`, `required` |
| `DATE` | `<input type="date">` | `"YYYY-MM-DD"` (e.g. `"2026-12-20"`) | `required` |
| `DATE_RANGE` | Two `<input type="date">` (start & end) | `{"start": "2026-12-20", "end": "2026-12-22"}` (`end >= start`) | `required` |
| `DATETIME_RANGE` | Two `<input type="datetime-local">` (start & end) | `{"start": "2026-12-20T09:00", "end": "2026-12-22T18:00"}` (`YYYY-MM-DDTHH:mm`, no seconds/timezone, `end >= start`) | `required` |
| `SELECT` | `<select>` dropdown | `"Exact Option String"` (must match one item in `field.options`) | `options` (`string[]`), `required` |
| `CHECKBOX_GROUP` | Multiple checkboxes | `["Option A", "Option B"]` (array of strings from `field.options`) | `options` (`string[]`), `required` |
| `CHECKBOX` | Single boolean checkbox | `true` or `false` (JSON boolean) | `required` (must be `true` if required) |
| `USER_PICKER` | Searchable user autocomplete | `"username"` (exact active username, e.g. `"bob_tsai"`) | `required` |
| `TARGET_PICKER` | Multi-select user & group picker | `[{"type": "USER", "name": "alice_chang"}, {"type": "GROUP", "name": "QA_Dept"}]` | `required` (max 30 targets) |
| `GRID` | Scrollable multi-row detail table (Add/Edit/Delete rows, sticky header) | `[{"sku": "MAT-001", "qty": 10, "urgent": true}]` (array of row objects matching `field.columns`; unknown extra keys are silently stripped by backend) | `columns` (1–20 column defs with `type` in `TEXT`/`TEXTAREA`/`NUMBER`/`DATE`/`SELECT`/`CHECKBOX`, `key`, `label`, `required`, `options`), `max_rows` (default `200`, max `500`), `required` |

> **ERP Master-Detail (`GRID`) Notes**:
> - Any extra/unknown properties sent inside a `GRID` row by an ERP system (e.g. internal ERP `row_guid` or audit columns not defined in `field.columns`) are **silently stripped** during validation so ERP payload evolution never breaks existing workflows.
> - `form_data` supports up to **1,000,000 characters** (DB `CLOB`/`TEXT`), comfortably accommodating hundreds of ERP line items.
> - PDF approval sheets automatically switch to **A4 Landscape** whenever any `GRID` field in the workflow has **more than 6 columns**, with auto-wrapping and repeating table headers across pages.

---

## 5. UI Helper Endpoints (Autocomplete & Status Tracking)

### 5.1 Search Active Users & Groups (for `USER_PICKER`, `TARGET_PICKER`, `initiator_username`)
```http
GET /api/acl/target/search?search=<keyword>
Authorization: Bearer <API_KEY>
```
**Response (`200 OK`)**:
```json
{
  "users": [
    {
      "name": "alice_chang",
      "display_name": "Alice Chang",
      "email": "alice@demo.local",
      "job_title": "QA Engineer",
      "job_rank": 3,
      "disabled": false,
      "groups": ["QA_Dept"]
    }
  ],
  "groups": [
    {
      "name": "QA_Dept",
      "org_level": 2,
      "description": "Quality Assurance Department",
      "display_names": { "en": "Quality Assurance Dept", "zh_TW": "品保部" }
    }
  ]
}
```
> **Important UI Filtering Notes**:
> - When called with an **ADMIN** API key, `users` may include disabled accounts (`"disabled": true`). Always filter out `user.disabled === true` in `USER_PICKER` and `initiator_username` selectors so submissions never fail with `400 UserNotFound`.
> - Use `user.groups` and `groups[].org_level` to populate the optional `department` selector when `uses_department_manager === true`.

### 5.2 Query Submitted Workflow Records & Status
```http
GET /api/route/records?routeModelId=<id>&status=<PENDING|COMPLETED|REJECTED|CANCELLED>&limit=20&offset=0
Authorization: Bearer <API_KEY>
```
**Response (`200 OK`)**:
```json
{
  "total": 1,
  "records": [
    {
      "route_id": "8e8641a2-1fc7-4499-ac3e-4b16dd3d27be",
      "route_model_id": "default-leave-request",
      "route_name": "Leave Request",
      "route_category": "HR",
      "route_version": 2,
      "status": "PENDING",
      "document_id": "d2e08593-c68b-4701-92f0-8558eaeb46b9",
      "subject": "Annual Leave - Alice Chang",
      "description": "Family trip",
      "creator_username": "alice_chang",
      "creator_name": "Alice Chang",
      "create_date": 1765728000000,
      "form_fields": [ ... ],
      "form_data": { ... },
      "steps": [ ... ]
    }
  ]
}
```
*(Note: the workflow title field in `/api/route/records` is named `subject`, and `create_date` is epoch milliseconds.)*

### 5.3 Poll Single Workflow Instance Status & Approval Progress (`route_id`)
Use the `route_id` returned by `POST /api/route/trigger/{idOrSlug}` to check whether a specific workflow is still in progress or has finished (`COMPLETED`, `REJECTED`, or `CANCELLED`), including every approval step's outcome, approver, timestamp, and comment:
```http
GET /api/route/{routeId}/detail
Authorization: Bearer <API_KEY>
```
**Response (`200 OK`)**:
```json
{
  "route_id": "8e8641a2-1fc7-4499-ac3e-4b16dd3d27be",
  "route_model_id": "default-leave-request",
  "document_id": "d2e08593-c68b-4701-92f0-8558eaeb46b9",
  "document_title": "Annual Leave - Alice Chang",
  "route_name": "Leave Request",
  "route_version": 2,
  "status": "COMPLETED",
  "description": "Family trip",
  "department_name": "QA_Dept",
  "creator_username": "alice_chang",
  "creator_name": "Alice Chang",
  "create_date": 1765728000000,
  "cancel_reason": "",
  "cancel_username": "",
  "form_fields": [ ... ],
  "form_data": { ... },
  "steps": [
    {
      "id": "...",
      "name": "Deputy Confirmation",
      "type": "VALIDATE",
      "transition": "VALIDATED",
      "comment": "Covered during your leave",
      "validator_username": "bob_tsai",
      "validator_name": "Bob Tsai",
      "end_date": 1765731600000,
      "target": { "id": "bob_tsai", "name": "bob_tsai", "type": "USER" }
    }
  ]
}
```
- **Terminal states**: Stop polling once `status` is `"COMPLETED"`, `"REJECTED"`, or `"CANCELLED"` (active workflows return `"PENDING"`).
- **PDF Download**: Once completed (or anytime with read permission), download the approval sheet PDF via `GET /api/route/export?routeId={routeId}&lang=en` (or `zh_TW`, `zh_CN`, `ja`, `vi`).

---

## 6. Trigger Endpoint Contract (`POST /api/route/trigger/{idOrSlug}`)

### 6.1 Mode A — Pure JSON (`Content-Type: application/json`)
Use when submitting without files (or when referencing pre-uploaded `file_ids` from `PUT /api/file`):
```json
{
  "title": "Annual Leave - Alice Chang",
  "description": "Optional note (required only if description_required=true)",
  "external_ref": "HR-2026-0088",
  "initiator_username": "alice_chang",
  "department": "QA_Dept",
  "file_ids": [],
  "tags": [],
  "form_data": {
    "leave_type": "Annual Leave",
    "leave_period": { "start": "2026-12-21T09:00", "end": "2026-12-23T18:00" },
    "deputy": "bob_tsai"
  }
}
```

### 6.2 Mode B — Single-Request Multipart with Files (`Content-Type: multipart/form-data`)
Use when attaching 1 or more binary files. All validation and target user storage quota checks run **before** any document or file is persisted (zero orphan files on error):
- Part `payload` (`text/plain` or `application/json`): the exact same JSON string as Mode A.
- Part `files` (repeatable binary file part): one or more uploaded files with `filename="..."`.

### 6.3 Success Response (`200 OK`)
```json
{
  "status": "ok",
  "route_id": "8e8641a2-1fc7-4499-ac3e-4b16dd3d27be",
  "document_id": "d2e08593-c68b-4701-92f0-8558eaeb46b9",
  "route_model_id": "default-leave-request",
  "api_slug": "leave-request",
  "initiator_username": "alice_api",
  "triggered_by": "admin",
  "file_count": 1,
  "route_step": {
    "id": "...",
    "name": "Deputy Confirmation",
    "type": "VALIDATE",
    "target": { "id": "admin", "name": "admin", "type": "USER" }
  }
}
```
- **Direct Link to View in VBear Web UI**: `{baseUrl}/#/document/view/{document_id}` (or `{baseUrl}/#/workflow` for the Workflow Center).

### 6.4 Error Responses (Display `message` cleanly in UI)
All client errors return JSON `{"type": "<ErrorType>", "message": "<Human-readable detail>"}`:

| HTTP | `type` | Recommended UI Handling |
|---|---|---|
| `400` | `ValidationError` | Highlight invalid/missing form field and display `message` |
| `400` | `RouteFilesRequired` | Prompt user to attach at least one file |
| `400` | `DepartmentRequired` | Prompt user to specify `department` (initiator is in 2+ departments) |
| `400` | `QuotaReached` | Show storage quota exceeded alert for the initiator |
| `400` | `UserNotFound` | Show invalid/disabled `initiator_username` error |
| `403` | `RouteApiDisabled` | Inform user that External API is disabled for this workflow |
| `403` | `ForbiddenError` | Inform user they lack launch permission or cannot use `initiator_username` |
| `403` | `ApiKeyActionForbidden` | Inform user this operation cannot be performed with an API key |
| `404` | `NotFound` | Workflow `idOrSlug` does not exist |

---

## 7. Embeddable Java 21 SDK (`VBearWorkflowClient.java`)

`VBearWorkflowClient` uses only `java.net.http.HttpClient` (JDK 21+, zero third-party dependencies) and resides in the **default package** (no `package` declaration; you may add your own `package` when copying it into a project).

**Return Type (`ApiResult`)**:
```java
public record ApiResult(int status, String body) {
    public boolean isOk() { return status >= 200 && status < 300; }
}
```

**Public Methods**:
```java
VBearWorkflowClient client = new VBearWorkflowClient("https://your-host", "fbv_YOUR_API_KEY");

// 1. Discover API-enabled workflows
VBearWorkflowClient.ApiResult list = client.listWorkflows(null);

// 2. Inspect live dynamic schema (openApi = false for structured spec, true for OpenAPI 3.0.3)
VBearWorkflowClient.ApiResult spec = client.getApiSpec("leave-request", false);
if (spec.isOk()) {
    String json = spec.body(); // status code via spec.status()
}

// 3. Generic authenticated GET (e.g. user/group autocomplete)
VBearWorkflowClient.ApiResult targets = client.get("/api/acl/target/search?search=alice");

// 4. Trigger with pure JSON
VBearWorkflowClient.ApiResult r1 = client.triggerJson("leave-request", payloadJson);

// 5. Trigger with 1..N files (single atomic multipart request)
VBearWorkflowClient.ApiResult r2 = client.triggerMultipart("iso-doc-review", payloadJson, List.of(Path.of("SOP.pdf")));

// 6. Query submitted records or poll a single route's status
VBearWorkflowClient.ApiResult recs = client.queryRecords("default-leave-request", "PENDING", 20);
VBearWorkflowClient.ApiResult detail = client.get("/api/route/" + routeId + "/detail");
```

---

## 7.5 Webhook Callbacks (Push Notifications & How to Build a Production Receiver)

Instead of polling `/api/route/{routeId}/detail`, configure a **Webhook URL** and optional **HMAC-SHA256 Secret** on any workflow in **Workflow Management → Edit Workflow**.

### 7.5.1 Subscribed Events & HTTP Headers
- **Subscribed Events**:
  - `ROUTE_COMPLETED` (default on) — all approval steps passed
  - `ROUTE_REJECTED` (default on) — terminated by rejection
  - `ROUTE_CANCELLED` (default on) — cancelled by initiator/admin
  - `STEP_PROGRESS` (optional) — emitted on intermediate step approval, return, or reassignment
  - `WEBHOOK_TEST` — emitted by clicking **Test Webhook** (`POST /api/routemodel/{id}/webhook/test`)
- **HTTP Request**: `POST <webhook_url>` with `Content-Type: application/json; charset=UTF-8`
- **HTTP Headers**:
  - `X-VBear-Event`: Event name (e.g. `ROUTE_COMPLETED`)
  - `X-VBear-Delivery`: Unique delivery UUID (use as **idempotency key** to ignore duplicate retries)
  - `X-VBear-Timestamp`: Unix epoch seconds (string, e.g. `"1797290850"`)
  - `X-VBear-Signature`: `sha256=<lowercase-hex>` (present when `webhook_secret` is configured)

### 7.5.2 Exact Incoming JSON Payloads

**A. Workflow Event Payload (`ROUTE_COMPLETED`, `ROUTE_REJECTED`, `ROUTE_CANCELLED`, `STEP_PROGRESS`)**:
```json
{
  "event": "ROUTE_COMPLETED",
  "delivery_id": "a280bbb7-5b83-431d-a711-8cd3e9a69701",
  "timestamp": 1797290850512,
  "route_id": "6d214c50-9f6d-4590-8700-84d8101dcd84",
  "route_model_id": "default-leave-request",
  "route_name": "Leave Request",
  "route_category": "HR",
  "api_slug": "leave-request",
  "document_id": "b103f1b3-3537-4724-bed9-83e26a15b82f",
  "title": "Annual Leave - Alice Chang",
  "external_ref": "ERP-LV-2026-001",
  "trigger_source": "API",
  "status": "COMPLETED",
  "description": "",
  "department_name": "QA_Dept",
  "creator_username": "alice_chang",
  "creator_name": "Alice Chang",
  "cancel_reason": "",
  "cancel_username": "",
  "create_date": 1797290800000,
  "form_data": {
    "leave_type": "Annual Leave",
    "leave_period": { "start": "2026-12-21T09:00", "end": "2026-12-23T18:00" },
    "deputy": "bob_tsai"
  },
  "steps": [
    {
      "id": "71d7fead-9f84-48c2-af29-0087b45153a4",
      "name": "Deputy Confirmation",
      "type": "VALIDATE",
      "transition": "VALIDATED",
      "comment": "Covered during your leave",
      "validator_username": "bob_tsai",
      "validator_name": "Bob Tsai",
      "end_date": 1797290820000,
      "order": 0,
      "form_data": {},
      "target": { "id": "bob_tsai", "name": "bob_tsai", "type": "USER" }
    }
  ],
  "pdf_export_path": "/api/route/export?routeId=6d214c50-9f6d-4590-8700-84d8101dcd84",
  "web_url": "/#/document/view/b103f1b3-3537-4724-bed9-83e26a15b82f"
}
```
*(Note: For `ROUTE_CANCELLED`, `cancel_reason` and `cancel_username` are populated. For `ROUTE_REJECTED`, the rejected step in `steps[]` has `"transition": "REJECTED"` and its `comment` holds the rejection reason.)*

**B. Test Connectivity Payload (`WEBHOOK_TEST`)**:
```json
{
  "event": "WEBHOOK_TEST",
  "delivery_id": "fb664507-e2b5-4cdf-bbb8-d9c242135c5a",
  "timestamp": 1797290855100,
  "route_model_id": "default-leave-request",
  "route_name": "Leave Request",
  "api_slug": "leave-request",
  "message": "VBear Webhook connectivity and signature test"
}
```

### 7.5.3 Production Receiver Implementation Rules (for AI Assistants)
When implementing a production Webhook receiver (replacing the local `:9090` `--webhook-receiver` test stub in `VBearWorkflowClient.java`):
1. **Verify HMAC-SHA256 over the exact raw UTF-8 request body** (BEFORE JSON parsing/re-serialization):
   - Signed string = `X-VBear-Timestamp + "." + rawBody`
   - Expected header = `"sha256=" + lowercaseHex(HMAC_SHA256(secret, signedString))`
   - Always use constant-time comparison (`MessageDigest.isEqual` in Java, `crypto.timingSafeEqual` in Node.js, `hmac.compare_digest` in Python). Reject mismatches with `HTTP 401`.
   - Optionally reject timestamps older than ±5 minutes (`300s`) to prevent replay attacks.
2. **Enforce Idempotency via `X-VBear-Delivery`**:
   - VBear retries failed deliveries up to 3 times (`10s → 60s → 300s`), and admins can manually click **Retry** in **Workflow Center → Webhook Deliveries**. Store processed `delivery_id` values so duplicate deliveries safely return `HTTP 200` without double-updating your ERP/HR database.
3. **Respond `HTTP 200` fast (within 10 seconds)**:
   - VBear uses a 10-second read timeout. Acknowledge `HTTP 200` immediately and offload heavy work (ERP writes, downloading `GET {baseUrl}{pdf_export_path}` with your `fbv_...` API key, sending notifications) to a background worker/queue.
4. **Handle `WEBHOOK_TEST` cleanly**:
   - When `event === "WEBHOOK_TEST"`, verify the signature and return `HTTP 200` without touching business tables.
5. **Local Testing vs. Production**:
   - Local testing stub: `java tools/workflow-api-client/VBearWorkflowClient.java --webhook-receiver --port 9090 --secret <whsec_...>` (enable **Allow Loopback Workflow Webhooks** in **Settings → Configuration** during local testing, then disable it in production).
   - **Production Notice for AI Assistants**: Never deploy the CLI `--webhook-receiver` stub to production — always generate a real HTTP endpoint in the user's target stack (Java Spring Boot, Node.js/Express, Python FastAPI, C# ASP.NET Core, etc.).

---

## 8. Copy-Paste Prompt Templates for AI Assistants

### Prompt A — Build a Dynamic Web UI (with Thin Backend Proxy to Avoid CORS & Protect API Key)
```text
Please read `AI_INTEGRATION_SPEC.md` carefully.
Build a clean Web UI (e.g. Node/Express or Python FastAPI backend proxy + HTML/Bootstrap/JS frontend, so the API key stays server-side and CORS is avoided) for VBear that:
1. Calls `GET /api/routemodel/{slug}/api-spec` for workflow `<leave-request>` (or lets the user pick from `GET /api/routemodel?apiOnly=true`).
2. Dynamically renders all `form_fields` using the exact JSON formats in Section 4 (including `GET /api/acl/target/search` autocomplete for `USER_PICKER`/`TARGET_PICKER`, filtering out `disabled === true` users).
3. Supports optional `initiator_username` when `can_trigger_on_behalf=true`, optional/required file attachments (automatically switching between `application/json` and `multipart/form-data`), and clear error handling for all error types in Section 6.4.
4. Displays the returned `route_id`, `document_id`, first `route_step`, and a direct link `{baseUrl}/#/document/view/{document_id}` on success.
```

### Prompt B — Build a Java 21 Desktop UI (Swing) using `VBearWorkflowClient`
```text
Please read `AI_INTEGRATION_SPEC.md` and `VBearWorkflowClient.java`.
Write a zero-dependency Java 21 Swing desktop form that uses `VBearWorkflowClient` to:
1. Call `getApiSpec("leave-request", false)` on startup to inspect the latest workflow fields.
2. Render the form inputs, file chooser (supporting multiple attachments), and optional `initiator_username`.
3. Submit via `triggerJson(...)` or `triggerMultipart(...)` on a background SwingWorker thread and show the result or API error message in a dialog.
```

### Prompt C — Build a Production Webhook Receiver Server (Replacing `--webhook-receiver`)
```text
Please read Section 7.5 of `AI_INTEGRATION_SPEC.md` (and optionally `runWebhookReceiver()` in `VBearWorkflowClient.java`).
Build a production-ready Webhook receiver endpoint in <Java Spring Boot / Node.js Express / Python FastAPI / C# ASP.NET Core> that:
1. Exposes `POST /webhooks/vbear` reading the raw UTF-8 body bytes BEFORE JSON parsing.
2. Verifies `X-VBear-Signature` (`sha256=` + HMAC-SHA256 of `X-VBear-Timestamp + "." + rawBody`) using constant-time comparison and rejects invalid signatures with HTTP 401.
3. Handles `WEBHOOK_TEST` cleanly with HTTP 200, deduplicates retries using `X-VBear-Delivery`, and returns HTTP 200 immediately while dispatching business logic asynchronously.
4. For `ROUTE_COMPLETED`, `ROUTE_REJECTED`, `ROUTE_CANCELLED`, and `STEP_PROGRESS`, parses `external_ref`, `status`, `creator_username`, `form_data`, `steps`, and `pdf_export_path`, then <describe your ERP/HR database update or PDF archival logic here>.
```
