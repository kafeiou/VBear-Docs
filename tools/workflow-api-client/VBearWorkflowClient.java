import com.sun.net.httpserver.HttpServer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Standalone Java 25 CLI & embeddable SDK for VBear External Workflow Trigger API.
 * Zero external dependencies — run directly with:
 *   java tools/workflow-api-client/VBearWorkflowClient.java --help
 *
 * Capabilities:
 *  - --list-workflows [--initiator <user>]  : List API-enabled workflows (GET /api/routemodel?apiOnly=true)
 *  - --inspect <idOrSlug> [--openapi]       : Inspect live dynamic form fields & sample payload
 *  - --trigger <idOrSlug> [options]         : Trigger via pure JSON or single-request multipart with files
 *  - --records [filters]                    : Query workflow records (GET /api/route/records)
 *  - --verify [--workflow <idOrSlug>]       : Automated E2E verification (positive + negative guardrails)
 */
public class VBearWorkflowClient {
    private final String baseUrl;
    private final String bearerToken;
    private final HttpClient http;

    public VBearWorkflowClient(String baseUrl, String bearerToken) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.bearerToken = bearerToken;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    public record ApiResult(int status, String body) {
        public boolean isOk() {
            return status >= 200 && status < 300;
        }
    }

    public ApiResult get(String pathAndQuery) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + pathAndQuery))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new ApiResult(resp.statusCode(), resp.body());
    }

    public ApiResult listWorkflows(String initiator) throws IOException, InterruptedException {
        String q = "/api/routemodel?apiOnly=true";
        if (initiator != null && !initiator.isBlank()) {
            q += "&initiator=" + enc(initiator);
        }
        return get(q);
    }

    public ApiResult getApiSpec(String idOrSlug, boolean openApi) throws IOException, InterruptedException {
        String q = "/api/routemodel/" + enc(idOrSlug) + "/api-spec" + (openApi ? "?format=openapi" : "");
        return get(q);
    }

    public ApiResult queryRecords(String routeModelId, String status, int limit) throws IOException, InterruptedException {
        StringBuilder sb = new StringBuilder("/api/route/records?limit=").append(limit);
        if (routeModelId != null && !routeModelId.isBlank()) {
            sb.append("&routeModelId=").append(enc(routeModelId));
        }
        if (status != null && !status.isBlank()) {
            sb.append("&status=").append(enc(status));
        }
        return get(sb.toString());
    }

    public ApiResult triggerJson(String idOrSlug, String payloadJson) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/route/trigger/" + enc(idOrSlug)))
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(payloadJson, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new ApiResult(resp.statusCode(), resp.body());
    }

    public ApiResult triggerMultipart(String idOrSlug, String payloadJson, List<Path> files) throws IOException, InterruptedException {
        String boundary = "----VBearClient" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        writeStr(baos, "--" + boundary + "\r\n");
        writeStr(baos, "Content-Disposition: form-data; name=\"payload\"\r\n");
        writeStr(baos, "Content-Type: application/json; charset=UTF-8\r\n\r\n");
        writeStr(baos, payloadJson + "\r\n");

        for (Path file : files) {
            String filename = file.getFileName().toString();
            String mime = Files.probeContentType(file);
            if (mime == null || mime.isBlank()) {
                mime = "application/octet-stream";
            }
            writeStr(baos, "--" + boundary + "\r\n");
            writeStr(baos, "Content-Disposition: form-data; name=\"files\"; filename=\"" + filename.replace("\"", "_") + "\"\r\n");
            writeStr(baos, "Content-Type: " + mime + "\r\n\r\n");
            baos.write(Files.readAllBytes(file));
            writeStr(baos, "\r\n");
        }
        writeStr(baos, "--" + boundary + "--\r\n");

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/api/route/trigger/" + enc(idOrSlug)))
                .timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new ApiResult(resp.statusCode(), resp.body());
    }

    private static void writeStr(ByteArrayOutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r", "\\r")
                .replace("\n", "\\n")
                .replace("\t", "\\t");
    }

    private static String buildPayloadJson(String title, String description, String initiator,
                                           String department, String externalRef, String formDataJson) {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"title\":\"").append(escapeJson(title)).append("\"");
        if (description != null) {
            sb.append(",\"description\":\"").append(escapeJson(description)).append("\"");
        }
        if (initiator != null && !initiator.isBlank()) {
            sb.append(",\"initiator_username\":\"").append(escapeJson(initiator)).append("\"");
        }
        if (department != null && !department.isBlank()) {
            sb.append(",\"department\":\"").append(escapeJson(department)).append("\"");
        }
        if (externalRef != null && !externalRef.isBlank()) {
            sb.append(",\"external_ref\":\"").append(escapeJson(externalRef)).append("\"");
        }
        if (formDataJson != null && !formDataJson.isBlank()) {
            sb.append(",\"form_data\":").append(formDataJson.trim());
        }
        sb.append("}");
        return sb.toString();
    }

    public static String computeWebhookSignature(String secret, String timestampSec, String rawBody) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal((timestampSec + "." + rawBody).getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder("sha256=");
        for (byte b : digest) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    private static void runWebhookReceiver(int port, String secret) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/webhook", exchange -> {
            byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
            String rawBody = new String(bodyBytes, StandardCharsets.UTF_8);
            String event = exchange.getRequestHeaders().getFirst("X-VBear-Event");
            String delivery = exchange.getRequestHeaders().getFirst("X-VBear-Delivery");
            String ts = exchange.getRequestHeaders().getFirst("X-VBear-Timestamp");
            String sig = exchange.getRequestHeaders().getFirst("X-VBear-Signature");

            String sigStatus = "(no secret configured)";
            if (secret != null && !secret.isBlank()) {
                try {
                    String expected = computeWebhookSignature(secret, ts == null ? "" : ts, rawBody);
                    sigStatus = expected.equals(sig) ? "VALID" : "INVALID (expected " + expected + ", got " + sig + ")";
                } catch (Exception e) {
                    sigStatus = "ERROR: " + e.getMessage();
                }
            }
            System.out.println("\n=== Webhook Received ===");
            System.out.println("Event:     " + event);
            System.out.println("Delivery:  " + delivery);
            System.out.println("Timestamp: " + ts);
            System.out.println("Signature: " + sigStatus);
            System.out.println("Payload:\n" + rawBody);

            byte[] resp = "{\"status\":\"received\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        System.out.println("VBear Webhook Receiver listening on http://127.0.0.1:" + port + "/webhook");
        System.out.println("Press Ctrl+C to stop.");
        Thread.currentThread().join();
    }

    private static int runVerify(VBearWorkflowClient client, String workflowSlug, String initiator) throws Exception {
        int pass = 0, fail = 0;
        System.out.println("=== VBear Workflow Trigger API Verification ===");

        // 1. Verify Bearer auth on GET /api/user
        ApiResult who = client.get("/api/user");
        if (who.isOk() && !who.body().contains("\"anonymous\":true")) {
            System.out.println("[PASS] 1. Auth verified via GET /api/user (HTTP " + who.status() + ")");
            pass++;
        } else {
            System.out.println("[FAIL] 1. Auth failed (HTTP " + who.status() + "): " + who.body());
            return 1;
        }

        // 2. If using fbv_ API key, verify sensitive action guardrail (POST /api/apikey -> 403 ApiKeyActionForbidden)
        if (client.bearerToken.startsWith("fbv_")) {
            HttpRequest mintReq = HttpRequest.newBuilder()
                    .uri(URI.create(client.baseUrl + "/api/apikey"))
                    .header("Authorization", "Bearer " + client.bearerToken)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("name=BlockedNestedKey"))
                    .build();
            HttpResponse<String> mintResp = client.http.send(mintReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (mintResp.statusCode() == 403 && mintResp.body().contains("ApiKeyActionForbidden")) {
                System.out.println("[PASS] 2. API Key sensitive-action guardrail enforced (403 ApiKeyActionForbidden)");
                pass++;
            } else {
                System.out.println("[FAIL] 2. Expected 403 ApiKeyActionForbidden, got HTTP " + mintResp.statusCode() + ": " + mintResp.body());
                fail++;
            }
        }

        // 3. List API-enabled workflows
        ApiResult listRes = client.listWorkflows(initiator);
        if (listRes.isOk() && listRes.body().contains("\"routemodels\"")) {
            System.out.println("[PASS] 3. Listed API-enabled workflows (HTTP 200)");
            pass++;
        } else {
            System.out.println("[FAIL] 3. Failed to list API-enabled workflows (HTTP " + listRes.status() + "): " + listRes.body());
            fail++;
        }

        // 4. Optional workflow-specific inspect & OpenAPI check
        if (workflowSlug != null && !workflowSlug.isBlank()) {
            ApiResult specRes = client.getApiSpec(workflowSlug, false);
            if (specRes.isOk() && specRes.body().contains("\"trigger_path\"")) {
                System.out.println("[PASS] 4. Dynamic /api-spec retrieved for '" + workflowSlug + "'");
                pass++;
            } else {
                System.out.println("[FAIL] 4. Failed /api-spec for '" + workflowSlug + "' (HTTP " + specRes.status() + "): " + specRes.body());
                fail++;
            }

            ApiResult oaRes = client.getApiSpec(workflowSlug, true);
            if (oaRes.isOk() && oaRes.body().contains("\"openapi\"")) {
                System.out.println("[PASS] 5. OpenAPI 3.0.3 spec retrieved for '" + workflowSlug + "'");
                pass++;
            } else {
                System.out.println("[FAIL] 5. Failed OpenAPI spec (HTTP " + oaRes.status() + "): " + oaRes.body());
                fail++;
            }
        }

        System.out.println("=== Verification Summary: " + pass + " PASS, " + fail + " FAIL ===");
        return fail == 0 ? 0 : 1;
    }

    private static void printHelp() {
        System.out.println("""
                VBear Standalone Workflow API Client (Java 25, Zero Dependencies)

                Usage:
                  java VBearWorkflowClient.java --url <baseUrl> --api-key <fbv_...> <command> [options]

                Commands:
                  --list-workflows [--initiator <user>]       List all API-enabled workflows you can trigger
                  --inspect <idOrSlug> [--openapi]            Print live dynamic field schema (or OpenAPI 3.0 JSON)
                  --trigger <idOrSlug>                        Trigger a workflow (JSON or Multipart when --file is set)
                      --payload-file <path>                   Read full trigger payload JSON from a UTF-8 file (recommended on Windows for multilingual titles)
                      --title <title>                         Workflow subject / title (required unless --payload-file is set)
                      --description <text>                    Description (required if workflow has no custom fields)
                      --initiator <username>                  ADMIN/Workflow Manager only: initiate on behalf of user
                      --department <idOrName>                 Optional department ID or group code (e.g. QA_Dept)
                      --external-ref <ref>                    Optional external order/ticket ID echoed in webhooks
                      --form-json '<json>'                    JSON object for form_data (e.g. '{"leave_type":"Annual Leave"}')
                      --form-file <path>                      Read form_data JSON from a UTF-8 file
                      --file <path>                           Attach a file (repeatable; switches request to multipart)
                  --records [--workflow <id>] [--status <S>]  Query workflow records
                  --verify [--workflow <idOrSlug>]            Run automated API & guardrail verification
                  --webhook-receiver [--port 9090] [--secret <whsec_...>]  Start local Webhook receiver & verify HMAC-SHA256
                """);
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            printHelp();
            return;
        }
        Map<String, String> opts = new LinkedHashMap<>();
        List<Path> files = new ArrayList<>();
        boolean flagList = false, flagOpenApi = false, flagRecords = false, flagVerify = false, flagReceiver = false;

        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "-h", "--help" -> { printHelp(); return; }
                case "--list-workflows" -> flagList = true;
                case "--openapi" -> flagOpenApi = true;
                case "--records" -> flagRecords = true;
                case "--verify" -> flagVerify = true;
                case "--webhook-receiver" -> flagReceiver = true;
                case "--file" -> {
                    if (i + 1 < args.length) files.add(Path.of(args[++i]));
                }
                default -> {
                    if (a.startsWith("--") && i + 1 < args.length) {
                        opts.put(a.substring(2), args[++i]);
                    }
                }
            }
        }

        if (flagReceiver) {
            int port = Integer.parseInt(opts.getOrDefault("port", "9090"));
            runWebhookReceiver(port, opts.get("secret"));
            return;
        }

        String url = opts.getOrDefault("url", System.getenv().getOrDefault("VBEAR_URL", ""));
        String apiKey = opts.getOrDefault("api-key", System.getenv().getOrDefault("VBEAR_API_KEY", ""));
        if (url.isBlank() || apiKey.isBlank()) {
            System.err.println("Error: --url and --api-key (or VBEAR_URL / VBEAR_API_KEY env vars) are required.");
            System.exit(2);
        }

        VBearWorkflowClient client = new VBearWorkflowClient(url, apiKey);

        if (flagVerify) {
            System.exit(runVerify(client, opts.get("workflow"), opts.get("initiator")));
        }

        ApiResult res;
        if (flagList) {
            res = client.listWorkflows(opts.get("initiator"));
        } else if (opts.containsKey("inspect")) {
            res = client.getApiSpec(opts.get("inspect"), flagOpenApi);
        } else if (opts.containsKey("trigger")) {
            String idOrSlug = opts.get("trigger");
            String payload;
            if (opts.containsKey("payload-file")) {
                payload = Files.readString(Path.of(opts.get("payload-file")), StandardCharsets.UTF_8);
                if (payload.startsWith("\uFEFF")) {
                    payload = payload.substring(1);
                }
            } else {
                String title = opts.get("title");
                if (title == null || title.isBlank()) {
                    System.err.println("Error: --title (or --payload-file) is required for --trigger");
                    System.exit(2);
                }
                String formJson = opts.get("form-json");
                if (opts.containsKey("form-file")) {
                    formJson = Files.readString(Path.of(opts.get("form-file")), StandardCharsets.UTF_8);
                    if (formJson.startsWith("\uFEFF")) {
                        formJson = formJson.substring(1);
                    }
                }
                payload = buildPayloadJson(title, opts.get("description"), opts.get("initiator"),
                        opts.get("department"), opts.get("external-ref"), formJson);
            }
            res = files.isEmpty()
                    ? client.triggerJson(idOrSlug, payload)
                    : client.triggerMultipart(idOrSlug, payload, files);
        } else if (flagRecords) {
            int limit = Integer.parseInt(opts.getOrDefault("limit", "20"));
            res = client.queryRecords(opts.get("workflow"), opts.get("status"), limit);
        } else {
            printHelp();
            return;
        }

        System.out.println("HTTP " + res.status());
        System.out.println(res.body());
        if (!res.isOk()) {
            System.exit(1);
        }
    }
}
