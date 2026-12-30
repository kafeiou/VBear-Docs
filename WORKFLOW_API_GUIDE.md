[ English ](WORKFLOW_API_GUIDE.md) | [ 繁體中文 ](WORKFLOW_API_GUIDE.zh-TW.md) | **Design-Time JSON Spec:** [Workflow JSON Guide](WORKFLOW_JSON_GUIDE.md)

# Workflow Data Access Guide (REST API & Database SQL)

Using the built-in English **`Leave Request` (`default-leave-request`)** workflow as a concrete end-to-end example, this guide explains how external systems, BI/reporting tools, or automation scripts can query workflow submissions, dynamic form values, and approval histories via the **REST API (JSON)** or **direct SQL queries**.

---

## 1. Built-in Example Workflow (`default-leave-request`)

Starting in DB v50, VBear-Docs seeds a ready-to-use **`Leave Request`** workflow model (with default `READ` access for all authenticated users; admins can customize assignees or permissions in **Settings → Workflows**):

- **Model ID (`routeModelId`)**: `default-leave-request`
- **Model Name (`route_name`)**: `Leave Request`
- **Initiation Form Fields (`T_ROUTE.RTE_FORMDATA_C`)**:
  | Field Key (`key`) | Type | Label | Required | Example Value |
  |---|---|---|---|---|
  | `leave_type` | `SELECT` | `Leave Type` | Yes | `"Annual Leave"` (`Annual Leave`, `Sick Leave`, `Personal Leave`, `Official Leave`, `Marriage Leave`, `Bereavement Leave`) |
  | `leave_period` | `DATETIME_RANGE` | `Leave Period` | Yes | `{"start":"2026-12-15T09:00","end":"2026-12-18T17:00"}` |
  | `deputy` | `USER_PICKER` | `Deputy` | Yes | `"bob"` (active system username) |
- **Approval Steps (`T_ROUTE_STEP`, 3-step dynamic routing)**:
  1. **Step 1: `Deputy Confirmation`** (`VALIDATE`, dynamic `FORM_USER: deputy` — auto-assigned to the chosen deputy; self-assignment blocked)
  2. **Step 2: `Direct Manager Approval`** (`APPROVE`, dynamic `DIRECT_MANAGER` — auto-assigned to the initiator's direct manager; `allow_upload: true`)
  3. **Step 3: `HR Confirmation`** (`VALIDATE`, `GROUP: administrators`, step form fields: required `hr_verified` checkbox + optional `hr_note` text)

---

## 2. Accessing via REST API (Recommended)

### 2.1 Authentication (`Authorization: Bearer` or `Cookie`)

All workflow APIs require authentication (`guest` login is permanently disabled):
- **Step 1: Sign in to obtain a long-lived token** (`remember=true` issues a 20-year token):
  ```bash
  curl -i -X POST "https://<your-host>/api/user/login" \
    -d "username=<your-account>&password=<your-password>&remember=true"
  ```
  Extract `<TOKEN>` from `Set-Cookie: auth_token=<TOKEN>; ...`.
- **Step 2: Send the token on API calls (either method works)**:
  - **Standard Header (Recommended)**: `Authorization: Bearer <TOKEN>`
  - **Cookie**: `Cookie: auth_token=<TOKEN>`

> **Permissions**: Admins (`ADMIN`) see all workflow records; regular users only see records they initiated, participated in, or have `READ` ACL on the document.

---

### 2.2 Query Leave Requests with Filters: `GET /api/route/records`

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

#### Query Parameters
| Parameter | Required | Description | Example |
|---|---|---|---|
| `routeModelId` | No | Filter by workflow model ID (`default-leave-request` for Leave Request) | `default-leave-request` |
| `category` | No | Filter by workflow model category (use `__uncategorized__` for models without a category) | `HR` |
| `status` | No | Workflow status: `PENDING`, `COMPLETED`, `REJECTED`, `CANCELLED` | `COMPLETED` |
| `dateFrom` / `dateTo` | No | Initiation date (`yyyy-MM-dd`); single date queries that whole day | `2026-12-01` |
| `tz_offset` | No | Client timezone offset in minutes (e.g. `-480` for UTC+8) | `-480` |
| `fieldKey` | No | Form field key (e.g. `leave_type`, `deputy`, `hr_verified`) across initiation & step forms | `deputy` |
| `fieldValue` | No | Case-insensitive substring filter applied to `fieldKey` | `bob` |
| `q` | No | Keyword search across subject, description, initiator, form JSON, and step comments | `Annual` |
| `offset` / `limit` | No | Pagination offset and limit (default `0` / `50`, max `200`) | `0` / `100` |

#### Response JSON Example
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

### 2.3 Query Pending Workflow Count by Username or Email: `GET /api/route/pending_count`

Use this endpoint for external portals, HR/ERP dashboards, notification bots, or the bundled **JDK 21+ Desktop System-Tray Client** ([`tools/workflow-tray-client/README.md`](tools/workflow-tray-client/README.md)) to check how many workflows are currently waiting for a specific user's action—including steps assigned directly to the user, assigned to any of their recursive groups, and deduplicated pending workflows from currently active incoming user delegations.

```bash
# Query by username (case-insensitive, authenticated ADMIN)
curl -G "https://<your-host>/api/route/pending_count" \
  -H "Authorization: Bearer <ADMIN_TOKEN>" \
  --data-urlencode "username=alice"

# Query by email (case-insensitive, authenticated ADMIN)
curl -G "https://<your-host>/api/route/pending_count" \
  -H "Authorization: Bearer <ADMIN_TOKEN>" \
  --data-urlencode "email=alice@example.com"

# Omit both parameters to query the authenticated user's own pending count
curl "https://<your-host>/api/route/pending_count" \
  -H "Authorization: Bearer <USER_TOKEN>"

# Unauthenticated intranet query (only when enabled + TCP source IP matches CIDR allowlist)
curl -G "http://192.168.1.10:8080/api/route/pending_count" \
  --data-urlencode "username=E12345"
```

#### Query Parameters & Permissions
| Parameter | Required | Description |
|---|---|---|
| `username` | Conditional | Target user's username (case-insensitive). Takes precedence if both `username` and `email` are provided. Required (or `email`) for unauthenticated intranet queries. |
| `email` | Conditional | Target user's email address (case-insensitive). |

- **Authenticated Mode**: Any authenticated non-guest user can query their own count. Querying **another user** requires `ADMIN` permission (returns `403 ForbiddenError` otherwise). Returns `404` if the user does not exist or is disabled.
- **Optional Intranet CIDR Allowlist Mode (Disabled by Default)**: Administrators can enable unauthenticated intranet queries in **Settings → Configuration → Desktop Tray Client (Intranet Pending Count Access)** (`GET/POST /api/app/config_pending_count_intranet`) with an IPv4/IPv6 CIDR allowlist (wildcards `0.0.0.0/0` and `::/0` are strictly rejected). Only the real TCP `remoteAddr` is checked (`X-Forwarded-For` is never trusted), and unauthenticated responses omit `email` for data minimization.
- **Delegation Deduplication**: Active incoming delegations (enabled, within start/end window, both accounts active and non-`guest`/non-`ADMIN`) are included in `delegations[]` and `delegated_pending_count`, excluding any `route_id` already counted under the target user's own `pending_count` (shared-group steps are never double-counted).

#### Response JSON Example
```json
{
  "username": "e12345",
  "name": "Alice Wang",
  "email": "alice@example.com",
  "pending_count": 2,
  "delegated_pending_count": 1,
  "total_pending_count": 3,
  "delegations": [
    {
      "username": "m88888",
      "name": "Manager Chen",
      "pending_count": 1
    }
  ]
}
```
*(Note: `email` is omitted on unauthenticated intranet allowlist requests.)*

### 2.4 Related Endpoints (`default-leave-request`)
- **Submit a Leave Request directly via API**:
  ```bash
  curl -X POST "https://<your-host>/api/route/quick_start" \
    -H "Authorization: Bearer <TOKEN>" \
    --data-urlencode "routeModelId=default-leave-request" \
    --data-urlencode "title=December Annual Leave" \
    --data-urlencode 'formData={"leave_type":"Annual Leave","leave_period":{"start":"2026-12-15T09:00","end":"2026-12-18T17:00"},"deputy":"bob"}'
  ```
- **Export Leave Request PDF**:
  `GET /api/route/export?routeId=<routeId>&lang=en&tz_offset=-480`
- **Enable / Disable Public Unauthenticated PDF Link (finished rounds only)**:
  `POST /api/route/{routeId}/share` (`enabled=true|false`) → open `GET /api/route/export?shareToken=<token>&lang=en&tz_offset=-480` directly in a browser without login.

---

## 3. Direct Database Access (SQL)

### 3.1 Core Tables (DB v52)

| Table | Purpose | Key Columns |
|---|---|---|
| `T_ROUTE_MODEL` | Workflow templates | `RTM_ID_C` (`default-leave-request`), `RTM_NAME_C`, `RTM_CATEGORY_C`, `RTM_VERSION_N`, `RTM_FORMFIELDS_C`, `RTM_STEPS_C` |
| `T_ROUTE` | Leave Request instances (1 request = 1 row) | `RTE_ID_C`, `RTE_IDROUTEMODEL_C`, `RTE_IDDOCUMENT_C`, `RTE_NAME_C`, `RTE_VERSION_N`, `RTE_CREATEDATE_D`, `RTE_DESCRIPTION_C`, `RTE_FORMFIELDS_C`, `RTE_FORMDATA_C` |
| `T_ROUTE_STEP` | Per-step approval records | `RTP_ID_C`, `RTP_IDROUTE_C`, `RTP_ORDER_N`, `RTP_NAME_C`, `RTP_TYPE_C`, `RTP_TRANSITION_C`, `RTP_IDVALIDATORUSER_C`, `RTP_ENDDATE_D`, `RTP_COMMENT_C`, `RTP_FORMDATA_C` |
| `T_DOCUMENT` | Document container (holds subject) | `DOC_ID_C`, `DOC_TITLE_C`, `DOC_WORKFLOWONLY_B` |

---

### 3.2 Leave Request SQL Query Examples

#### (A) List All Leave Requests with Computed Status (H2 / PostgreSQL / MariaDB)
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

#### (B) PostgreSQL: Extract `leave_type`, `leave_period`, and `deputy`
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

#### (C) MariaDB / MySQL: Extract `leave_type`, `leave_period`, and `deputy`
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

#### (D) Query Step Approvals (`Manager Approval` & `HR Confirmation`)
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

## Department Manager Routing, Unassigned Steps & Auto-Skip (DB v56+)

- **Department Groups**: Groups marked with `is_department=true` (`PUT/POST /api/group`) may designate an active `manager_username` (who does not need to be a member of the group). `GET /api/user` returns the authenticated user's direct company departments in `departments: [{id, name}]`.
- **Applicant Department Selection (`departmentGroupId`)**: When initiating (`POST /api/route/start` or `POST /api/route/quick_start`) a workflow containing a `DEPARTMENT_MANAGER` step:
  - `N = 0` departments: initiation succeeds and the step enters `UNASSIGNED`.
  - `N = 1` department: automatically selected and snapshotted to `T_ROUTE.RTE_DEPTNAME_C`.
  - `N >= 2` departments: pass `departmentGroupId` (must be one of the initiator's direct departments; otherwise `400 DepartmentRequired`).
- **Escalation & Unassigned Patrol**: `DEPARTMENT_MANAGER` walks up `T_GROUP.GRP_IDPARENT_C` to find the nearest active non-self department manager; if none exists (or if `DIRECT_MANAGER` is not configured/disabled), the step becomes `UNASSIGNED`. Admins and Workflow Manager group members can inspect `GET /api/route/summary` (`unassigned_count`) and query `GET /api/route/list?scope=all&unassignedOnly=true`, then assign a target via `POST /api/route/step/{stepId}/reassign`.
- **Auto-Skip Same Reviewer (`skip_if_same_as_previous`)**: Steps after step 1 with `skip_if_same_as_previous: true` are automatically marked `SKIPPED` when the immediately preceding step is approved/validated by the exact same user.


---

## Workflow Model Permissions & Initiation Rules

| Permission / Setting | Actual Behavior |
|---|---|
| **`common` group + `READ` on a workflow model** | Means **all active users** can see and initiate this workflow model (built-in `Leave Request` and `Document review` grant `READ` to `common`; anonymous `guest` login is permanently disabled). Remove `common` and grant `READ` to specific groups/users to restrict who can initiate it. |
| **`READ` on a workflow model** | Grants permission to view the model in pickers and initiate workflows using it. |
| **`WRITE` on a workflow model** | Does **not** grant non-admin users access to edit/design workflow models in **Settings → Workflows**. Workflow model creation, editing, deletion, and ACL management are strictly controlled by **`ADMIN`** and system-level **Workflow Manager Groups** (`Settings → System Configuration`). |
| **Workflow Center (`+ Start Workflow`)** | Requires **`READ`** on the workflow model only (creates a new personal document container owned by the initiator). |
| **Existing Document (`Workflow` tab)** | Requires **both** **`READ`** on the workflow model **and** **`WRITE`** on the target document (read-only documents such as bundled System Manuals cannot have workflows started on them). |

---

## Step Rejection & Return-to-Step, Reviewer Transfer, Mandatory Files & Strict Cancellation (DB v57)

- **Require Files (`require_files`)**: Models (`PUT/POST /api/routemodel`) support `require_files=true` (enabled by default on built-in `Document review` with `ISO9001`/`ISO13485` types and `DCC` Document Control Center approval, alongside the built-in `HR` department and `Leave Request`). Starting with 0 files returns `400 RouteFilesRequired`.
- **Per-Step `allow_reject` & Dynamic Return-to-Step (`POST /api/route/validate`)**:
  - Only `APPROVE` steps may enable `allow_reject` (`VALIDATE` steps strictly disallow it). Sending `transition=REJECTED` on a step with `allow_reject=false` returns `400 RejectNotAllowed`.
  - A non-empty `comment` (rejection reason) is strictly required on `REJECTED` (`400 ValidationError` if empty).
  - Optionally pass `returnToStepId` referencing an earlier completed step in the current cycle to return the workflow to that step while preserving all previous approval/rejection rows immutably (re-approving to the end completes the round as `COMPLETED`). Returning to a `USER` step targeting oneself is blocked (`400 ReturnToSelfNotAllowed`); returning to a `GROUP` step is allowed.
- **Reviewer Self-Reassign (`allow_reassign` on `POST /api/route/step/{stepId}/reassign`)**: When `allow_reassign=true` on the current pending step, its active assignee (individual user or any member of the assigned group) can transfer the step to another active `USER` or `GROUP` with a mandatory `reason` (chained transfers supported; `ADMIN` and Workflow Manager groups retain unrestricted reassign privileges).
- **Strict Workflow Cancellation (`DELETE /api/route?documentId=...&comment=...`)**: Restricted exclusively to the **workflow initiator**, `ADMIN`, or Workflow Manager group members (`403 ForbiddenError` for other document `WRITE` holders); `comment` (cancellation reason) is strictly required (`400 ValidationError` if blank) and persisted in `RTE_CANCELREASON_C` / `RTE_CANCELUSER_C`.

---

## Multi-Tier Organization Hierarchy, Job Ranks & Multi-Language Group Names (DB v58)

- **Group Organization Levels (`org_level: 0..4`)**:
  - `0` = Functional / Role Group (for permissions & ACLs; no parent level restriction).
  - `1` = Section / Team, `2` = Department, `3` = Division, `4` = Company / HQ. Existing `is_department=true` groups (`HR`) automatically upgrade to `org_level=2` (`is_department` stays synced as `org_level > 0`), while the built-in `DCC` group defaults to `org_level=0` (Functional / Role Group) so cross-department DCC staff do not trigger multi-department prompts.
  - Strict hierarchy guard (`400 InvalidOrgHierarchy`): for levels `1..4`, `L4` cannot have a parent, `parent.org_level` must be strictly greater than `child.org_level`, and lowering a group's level to `<= child.org_level` is blocked.
- **Multi-Language Group Display Names (`display_names`)**: Optional JSON map (`{"zh_TW":"...","en":"..."}`) stored on `T_GROUP.GRP_DISPLAYNAMES_C`. `GRP_NAME_C` remains the stable code for APIs/ACLs/workflows; UI & exported PDFs render the localized name for the active language (falling back to the group code), and `/api/acl/target/search` matches across all languages. Built-in `HR`, `DCC`, and `common` are pre-seeded with 16-language display names.
- **User Job Title & 1–10 Job Rank (`job_title`, `job_rank`)**: Optional fields on `PUT /api/user` and `POST /api/user/{username}` (`job_rank` must be `1..10`, else `400 ValidationError`), returned on `/api/user`, `/api/user/{username}`, `/api/user/list`, and `/api/acl/target/search`, and displayed in pickers & exported PDFs.
- **Customizable Org Level & Job Rank Labels (`GET/POST /api/app/config_org_labels`)**: Admin-only API to override display labels for levels `1..4` and ranks `1..10` per language (exposed on `GET /api/app` as `org_levels` / `job_ranks`) without breaking workflow bindings.
- **Extended Dynamic Workflow Targets (`PUT/POST /api/routemodel`)**:
  - `ORG_MANAGER` (`name: "1"|"2"|"3"|"4"`): walks up from the applicant's leaf org unit to the nearest active non-self manager with `org_level >= K`. Legacy `DEPARTMENT_MANAGER` maps seamlessly to `ORG_MANAGER (2)`.
  - `RANK_MANAGER` (`name: "1".."10"`): walks up from the applicant's leaf org unit to the nearest active non-self manager with `job_rank >= R`.
  - `GROUP_MANAGER` (`name: "<groupCode>"`): routes to the target group's manager (or walks up its parent hierarchy if unset/disabled/self); protects the referenced group from deletion/renaming (`400 GroupUsedInRouteModel`).
  - **Smart Leaf-Unit Deduplication**: `GET /api/user` (`departments`) and workflow initiation automatically prune ancestor org units when an applicant belongs to both a child unit (e.g. `L1`) and its ancestor (e.g. `L2`), prompting for unit selection only when spanning 2+ unrelated branches.
  - **Auto-Skip When No Manager Found (`skip_if_unassigned`)**: Optional boolean on dynamic manager steps (`DIRECT_MANAGER`, `ORG_MANAGER`, `RANK_MANAGER`, `GROUP_MANAGER`); when enabled and no matching manager exists (e.g., an L2-only branch without an L3 Division), the step is automatically recorded as `SKIPPED` (`AUTO_SKIPPED_NO_TARGET`) and the workflow advances to the next step (guardrail: if all steps would be skipped, the last step remains `UNASSIGNED` for admin assignment).


---

## External Workflow Trigger API, API Keys & Standalone Java 21 Client

### 1. Standalone API Keys (`Authorization: Bearer fbv_...`)

External systems should authenticate with a dedicated **API Key** instead of storing user passwords:
- **Personal management**: Any active non-guest user can create (max 20 active keys, optional expiration in days) and revoke keys in **Settings → Security** (`GET/POST /api/apikey`, `DELETE /api/apikey/{id}`). Plaintext keys (`fbv_<48-hex>`) are displayed **once** on creation and stored only as SHA-256 hashes.
- **Admin revocation**: `ADMIN` users can inspect and forcibly revoke any user's API keys in **Settings → Users → Edit User** (`GET /api/apikey?username=<user>`).
- **Security isolation**: API keys cannot be used to change passwords, toggle 2FA, impersonate users, or create/revoke other API keys (`403 ApiKeyActionForbidden`).

### 2. Enable External API & Set an Optional Slug

In **Workflows → Manage Workflows**, edit any workflow model:
1. Check **Allow external API trigger** (`api_enabled`, default `false` — including the 3 built-in demo workflows).
2. Optionally set a stable lowercase **API Slug** (e.g. `leave-request`, `iso-doc-review`; 2–64 chars `[a-z0-9][a-z0-9-_]`).
3. Click **Save** — the API endpoint and dynamic schema update **immediately without restarting**.
4. Click **API Guide** in the top-right corner of the Workflow Designer to view live fields, toggle **Self / On-Behalf-Of** and **JSON / Multipart**, copy `cURL` / `Java` / `Python` / `JS` snippets, or download **OpenAPI 3.0 JSON**.

### 3. Discover Triggerable Workflows & Dynamic Schema

```bash
# List all API-enabled workflows accessible to this API key (optional ?initiator=<username> for managers)
curl -H "Authorization: Bearer fbv_YOUR_API_KEY" \
  "https://<your-host>/api/routemodel?apiOnly=true"

# Inspect live dynamic form fields & sample payload for a workflow (by api_slug or UUID)
curl -H "Authorization: Bearer fbv_YOUR_API_KEY" \
  "https://<your-host>/api/routemodel/leave-request/api-spec"

# Download OpenAPI 3.0.3 JSON specification
curl -H "Authorization: Bearer fbv_YOUR_API_KEY" \
  "https://<your-host>/api/routemodel/leave-request/api-spec?format=openapi"
```

### 4. Trigger a Workflow (`POST /api/route/trigger/{idOrSlug}`)

The same URL supports **both** `application/json` (pure JSON or with pre-uploaded `file_ids`) and `multipart/form-data` (`payload` JSON + 1..N `files` in a single atomic request — all validation and target user quota checks run *before* persisting any document or file).

#### A. Pure JSON (Self or Admin/Workflow Manager On-Behalf-Of)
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

#### B. Single-Request Multipart with File Attachments
```bash
curl -X POST "https://<your-host>/api/route/trigger/iso-doc-review" \
  -H "Authorization: Bearer fbv_YOUR_API_KEY" \
  -F 'payload={"title":"SOP-001 Rev 2.0","initiator_username":"alice_chang","form_data":{"doc_type":"ISO13485"}}' \
  -F "files=@./SOP-001.pdf"
```

#### C. ERP Master-Detail Table (`GRID` Field Type)
Workflows can define `GRID` fields with 1–20 fixed columns (`TEXT`, `TEXTAREA`, `NUMBER`, `DATE`, `SELECT`, `CHECKBOX`) and `max_rows` (default `200`, max `500`). Pass a JSON array of row objects in `form_data`:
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
- Unknown extra keys in row objects are silently stripped; `form_data` supports up to 1,000,000 characters.
- Read-only Web UI provides horizontal/vertical scroll with sticky headers and one-click **Export CSV** (UTF-8 BOM + formula-injection protection).
- PDF export automatically switches to **A4 Landscape** when any `GRID` has **> 6 columns**, with repeating header rows across pages.

#### Key Error Codes
| HTTP | `type` | Meaning |
|---|---|---|
| `403` | `RouteApiDisabled` | Workflow `api_enabled` is `false` |
| `403` | `ApiKeyActionForbidden` | Sensitive account/key operation attempted with an API Key |
| `403` | `ForbiddenError` | Missing workflow `READ` ACL, or non-manager attempted `initiator_username` |
| `400` | `ValidationError` | Missing/invalid required `form_data` field or invalid `api_slug` |
| `400` | `RouteFilesRequired` | Workflow requires at least one attachment |
| `400` | `DepartmentRequired` | Initiator belongs to 2+ departments and `department` was not specified |
| `400` | `QuotaReached` | Target initiator's storage quota would be exceeded |

### 5. Standalone Java 21 CLI & Embeddable SDK (`tools/workflow-api-client/`)

Run directly with JDK 21+ (zero external dependencies):
```bash
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 --api-key fbv_YOUR_API_KEY --list-workflows

java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 --api-key fbv_YOUR_API_KEY --inspect leave-request

java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 --api-key fbv_YOUR_API_KEY \
  --verify --workflow leave-request
```


---

## 9. Workflow Webhook Callbacks (Push Notifications)

Configure a **Webhook Callback URL**, optional **HMAC-SHA256 Secret**, subscribed events (`ROUTE_COMPLETED`, `ROUTE_REJECTED`, `ROUTE_CANCELLED`, optional `STEP_PROGRESS`), and `webhook_api_only` on any workflow model in **Workflow Management → Edit Workflow**.

### Signature Verification
When `webhook_secret` is configured, every POST includes:
- `X-VBear-Event`: Event name
- `X-VBear-Delivery`: Delivery UUID
- `X-VBear-Timestamp`: Epoch seconds
- `X-VBear-Signature`: `sha256=<hex(HMAC_SHA256(secret, timestamp + "." + rawBody))>`

### Delivery Monitoring, Test & Retry Endpoints (Admin / Workflow Manager)
- `POST /api/routemodel/{id}/webhook/test` — Immediately sends a `WEBHOOK_TEST` callback and returns HTTP status & error details.
- `GET /api/webhook/deliveries?status=&event=&category=&routeModelId=&q=&offset=0&limit=20` — Server-side paginated delivery log.
- `POST /api/webhook/deliveries/{id}/retry` — Immediately retries a delivery record.
- `POST /api/app/config_webhook` (`allow_loopback=true|false`, Admin only) — Toggles loopback (`localhost` / `127.0.0.1` / `::1`) permission; cloud metadata (`169.254.169.254` / link-local) and redirects are always blocked.

### Local Testing with Built-in Java 21 Webhook Receiver (`--webhook-receiver`)

```mermaid
sequenceDiagram
    autonumber
    participant T1 as Terminal 1 - Local 9090 Receiver
    participant UI as VBear Web UI
    participant API as VBear Server 8080
    participant T2 as Terminal 2 - WorkflowClient CLI

    Note over UI,API: Step 1 - Enable Allow Loopback Workflow Webhooks in Settings -> Configuration
    Note over T1: Step 2 - Run --webhook-receiver --port 9090 --secret whsec_xxx
    UI->>API: Step 3 - Set Webhook URL + Secret in Workflow Designer, Test & Save
    API->>T1: POST WEBHOOK_TEST with HMAC-SHA256 signature
    T1-->>API: HTTP 200 and prints Signature VALID

    T2->>API: Step 4 - --trigger leave-request --external-ref ERP-001 --form-file ...
    API-->>T2: HTTP 200 with route_id and document_id
    UI->>API: Approver completes workflow in Web UI
    API->>T1: Async POST ROUTE_COMPLETED with external_ref, form_data and steps
    T1-->>API: HTTP 200 - test receiver only logs payload
```

To test the complete end-to-end trigger + webhook callback loop locally without deploying an external ERP server:
1. Enable **Allow Loopback Workflow Webhooks** in **Settings → Configuration** (disable it again when switching to production ERP URLs).
2. In **Terminal 1**, start the zero-dependency built-in receiver (listens on `http://127.0.0.1:9090/webhook`, verifies `X-VBear-Signature`, prints every received event & full JSON snapshot, and replies `HTTP 200`):
   ```bash
   java tools/workflow-api-client/VBearWorkflowClient.java --webhook-receiver --port 9090 --secret whsec_YOUR_SECRET
   ```
3. In **Workflow Management → Edit Workflow**, enable External API, enter `http://127.0.0.1:9090/webhook` and `whsec_YOUR_SECRET`, click **Test Webhook** to confirm `SUCCESS (HTTP 200)`, and click **Save**.
4. In **Terminal 2**, trigger the workflow using `VBearWorkflowClient.java --trigger ... --external-ref ERP-001 --form-file ...` (on Windows CMD, use `--form-file` to avoid quote-escaping issues), then approve it in the Web UI to observe `ROUTE_COMPLETED` + `Signature: VALID` in Terminal 1.

> **Production Notice**: The built-in `:9090` `--webhook-receiver` is **only a testing and verification stub** — it merely verifies signatures and prints payloads. In production, engineers **must build their own Webhook HTTP endpoint** in their ERP/HR/MES backend to verify `X-VBear-Signature`, map `external_ref` back to internal records, and execute actual business logic, then point the workflow's Webhook URL to that production service and disable Loopback Webhooks.
