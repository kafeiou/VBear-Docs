[ English ](README.md) | [ 繁體中文 ](README.zh-TW.md)

# VBear Standalone Workflow API Client (Java 21)

Zero-dependency Java 21 CLI and embeddable SDK (`java.net.http.HttpClient`) for discovering API-enabled workflows, inspecting live dynamic form schemas, triggering workflows (pure JSON or multipart with file attachments, self or on-behalf-of), and running end-to-end API verification.

## Quick Start (Single-File Execution, JDK 21+)

```bash
# 1. List API-enabled workflows
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 \
  --api-key fbv_YOUR_API_KEY \
  --list-workflows

# 2. Inspect live form fields & sample JSON (updates immediately when workflow is saved!)
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 \
  --api-key fbv_YOUR_API_KEY \
  --inspect leave-request

# 3. Trigger a workflow (pure JSON, on behalf of an employee; use --form-file on Windows PowerShell)
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 \
  --api-key fbv_ADMIN_API_KEY \
  --trigger leave-request \
  --initiator alice_chang \
  --title "Annual Leave via ERP" \
  --form-file tools/workflow-api-client/samples/leave-form.json

# 4. Trigger with 1..N file attachments (repeat --file for multiple attachments in one atomic request)
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 \
  --api-key fbv_ADMIN_API_KEY \
  --trigger iso-doc-review \
  --initiator alice_chang \
  --title "SOP-001 Rev 2.0" \
  --form-json '{"doc_type":"ISO13485"}' \
  --file tools/workflow-api-client/samples/SOP-001.pdf \
  --file tools/workflow-api-client/samples/checklist.txt

# 5. Automated E2E verification
java tools/workflow-api-client/VBearWorkflowClient.java \
  --url http://localhost:8080 \
  --api-key fbv_ADMIN_API_KEY \
  --verify --workflow leave-request

# 6. Built-in local Webhook test receiver (no external ERP server needed!)
#    - Listens on http://127.0.0.1:9090/webhook and returns HTTP 200
#    - Prints every pushed event (WEBHOOK_TEST, ROUTE_COMPLETED, ROUTE_REJECTED, ROUTE_CANCELLED, STEP_PROGRESS) + full JSON snapshot
#    - Verifies X-VBear-Signature (HMAC-SHA256) when --secret is provided
#    - Tip: Enable "Allow Loopback Workflow Webhooks" in Settings -> Configuration before testing against 127.0.0.1
java tools/workflow-api-client/VBearWorkflowClient.java \
  --webhook-receiver --port 9090 --secret whsec_YOUR_SECRET
```

> **Windows UTF-8 Tip**: On Windows CMD or PowerShell 5.1, the default console code page (e.g., MS950 / Big5) may turn non-Big5 characters (Simplified Chinese, Japanese kana, Vietnamese diacritics) in `--title` / `--description` CLI arguments into `?`. For multilingual triggers on Windows, use **`--payload-file <path>`** with a **UTF-8 (without BOM)** JSON file containing `title`, `description`, `initiator_username`, `external_ref`, and `form_data` (completely bypassing Windows CLI code page limits), and run `chcp 65001` + `-Dfile.encoding=UTF-8` for clean console output.

## End-to-End Local Webhook Testing Walkthrough & Production Notice

```mermaid
sequenceDiagram
    autonumber
    participant T1 as Terminal 1 - Local 9090 Receiver
    participant UI as VBear Web UI
    participant API as VBear Server 8080
    participant T2 as Terminal 2 - WorkflowClient CLI

    Note over UI,API: Step 1 - Settings -> Configuration -> Enable Allow Loopback Workflow Webhooks
    Note over T1: Step 2 - Start --webhook-receiver --port 9090 --secret whsec_xxx
    UI->>API: Step 3 - Enable External API, set http://127.0.0.1:9090/webhook + Secret, Test & Save
    API->>T1: POST WEBHOOK_TEST with HMAC-SHA256 signature
    T1-->>API: HTTP 200 and prints Signature VALID

    T2->>API: Step 4 - --trigger leave-request --external-ref ERP-001 --form-file ...
    API-->>T2: HTTP 200 with route_id and document_id
    UI->>API: Approvers complete or reject workflow in Web UI
    API->>T1: Async POST ROUTE_COMPLETED with external_ref, form_data and steps
    T1-->>API: HTTP 200 - test receiver only logs payload
```

1. **Step 1 (System Config)**: In VBear **Settings → Configuration**, enable **Allow Loopback Workflow Webhooks** (for local testing only; turn it off in production).
2. **Step 2 (Terminal 1 — Start `:9090` Receiver)**: Run `java tools/workflow-api-client/VBearWorkflowClient.java --webhook-receiver --port 9090 --secret whsec_YOUR_SECRET`.
3. **Step 3 (Configure Workflow)**: In **Workflow Management → Edit Workflow**, enable External API, set `api_slug`, set Webhook URL to `http://127.0.0.1:9090/webhook` and the same Secret, click **Test Webhook** (`SUCCESS (HTTP 200)`), then click **Save**.
4. **Step 4 (Terminal 2 — Trigger & Approve)**: Run `--trigger ... --external-ref ERP-001 --form-file ...` (on Windows CMD, prefer `--form-file` to avoid quote-escaping issues), complete approval in the Web UI, and observe `ROUTE_COMPLETED` + `Signature: VALID` in Terminal 1.

> **IMPORTANT — Production Notice**: The built-in `--webhook-receiver` on port `9090` is **strictly a local development & verification tool**. It only verifies the HMAC-SHA256 signature, prints the received JSON to stdout, and returns `HTTP 200` — it performs **no business logic**. For real production use, engineers **must implement a dedicated Webhook receiver endpoint in their own backend** (ERP / HR / MES / Spring Boot / Node.js / Python / .NET) to verify `X-VBear-Signature`, match `external_ref`, update your database, or trigger downstream actions, then update the workflow's Webhook URL to your production endpoint and disable Loopback Webhooks.

See [WORKFLOW_API_GUIDE.md](../../WORKFLOW_API_GUIDE.md) / [WORKFLOW_API_GUIDE.zh-TW.md](../../WORKFLOW_API_GUIDE.zh-TW.md) for the complete REST API reference.

> **Building a UI or production Webhook receiver with AI?** Provide [AI_INTEGRATION_SPEC.md](AI_INTEGRATION_SPEC.md) directly to your AI assistant (ChatGPT, Claude, Gemini, Cursor) — it contains the full `/api-spec` schema, all 11 form field JSON formats, complete incoming Webhook JSON payload examples, HMAC-SHA256 verification rules, Java SDK signatures, and ready-to-paste AI prompt templates (including Prompt C for generating a production Webhook receiver).
