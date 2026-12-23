package com.sismics.docs.core.service;

import com.google.common.base.Strings;
import com.google.common.util.concurrent.AbstractScheduledService;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.dao.RouteDao;
import com.sismics.docs.core.dao.RouteModelDao;
import com.sismics.docs.core.dao.RouteStepDao;
import com.sismics.docs.core.dao.WebhookDeliveryDao;
import com.sismics.docs.core.dao.criteria.RouteStepCriteria;
import com.sismics.docs.core.dao.dto.RouteStepDto;
import com.sismics.docs.core.model.jpa.RouteModel;
import com.sismics.docs.core.model.jpa.WebhookDelivery;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.TransactionUtil;
import com.sismics.docs.core.util.WebhookUrlValidator;
import com.sismics.docs.core.util.WorkflowFormUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObjectBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Asynchronous workflow webhook delivery & exponential-backoff retry service.
 */
public class WebhookDeliveryService extends AbstractScheduledService {
    private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryService.class);

    public static final String EVENT_ROUTE_COMPLETED = "ROUTE_COMPLETED";
    public static final String EVENT_ROUTE_REJECTED = "ROUTE_REJECTED";
    public static final String EVENT_ROUTE_CANCELLED = "ROUTE_CANCELLED";
    public static final String EVENT_STEP_PROGRESS = "STEP_PROGRESS";
    public static final String EVENT_WEBHOOK_TEST = "WEBHOOK_TEST";

    public static final String DEFAULT_EVENTS = EVENT_ROUTE_COMPLETED + "," + EVENT_ROUTE_REJECTED + "," + EVENT_ROUTE_CANCELLED;
    public static final Set<String> VALID_EVENTS = Set.of(
            EVENT_ROUTE_COMPLETED, EVENT_ROUTE_REJECTED, EVENT_ROUTE_CANCELLED, EVENT_STEP_PROGRESS
    );

    private static final int MAX_ATTEMPTS = 3;
    private static final long[] RETRY_DELAYS_MS = { 10_000L, 60_000L, 300_000L };
    private static final int MAX_RESPONSE_BYTES = 2048;
    private static final int MAX_ERROR_CHARS = 1000;

    private final HttpClient httpClient;
    private final ExecutorService dispatchPool;

    public WebhookDeliveryService() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.dispatchPool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "webhook-dispatcher");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    protected void startUp() {
        log.info("Webhook delivery service starting up");
    }

    @Override
    protected void shutDown() {
        log.info("Webhook delivery service shutting down");
        dispatchPool.shutdown();
        try {
            dispatchPool.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    protected void runOneIteration() {
        if (SystemRestoreState.isRestoring() || SystemRestoreState.isBackingUp()) {
            return;
        }
        try {
            List<String> dueIds = new ArrayList<>();
            TransactionUtil.handle(() -> {
                dueIds.addAll(new WebhookDeliveryDao().findDuePendingIds(new Date(), 20));
            });
            for (String id : dueIds) {
                attemptDeliveryInNewTx(id, null);
            }
        } catch (Exception e) {
            log.warn("Error in webhook retry sweep", e);
        }
    }

    @Override
    protected Scheduler scheduler() {
        return Scheduler.newFixedDelaySchedule(10, 10, TimeUnit.SECONDS);
    }

    /**
     * Asynchronously checks subscription, records a WebhookDelivery row, and attempts immediate delivery.
     * Safe to call right before returning from a JAX-RS resource method; runs after caller transaction commits.
     */
    public void dispatchRouteEventAsync(String routeId, String event) {
        if (Strings.isNullOrEmpty(routeId) || Strings.isNullOrEmpty(event)) {
            return;
        }
        try {
            dispatchPool.submit(() -> {
                try {
                    // Brief pause so the caller's request transaction commits before we read fresh route state
                    Thread.sleep(150);
                    String[] deliveryIdHolder = new String[1];
                    TransactionUtil.handle(() -> {
                        deliveryIdHolder[0] = createDeliveryForRouteEvent(routeId, event);
                    });
                    if (deliveryIdHolder[0] != null) {
                        attemptDeliveryInNewTx(deliveryIdHolder[0], null);
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    log.warn("Failed to enqueue/dispatch webhook for route {} event {}", routeId, event, e);
                }
            });
        } catch (Exception e) {
            log.warn("Failed to submit async webhook dispatch for route {}", routeId, e);
        }
    }

    /**
     * Synchronously creates and dispatches a WEBHOOK_TEST delivery (called from REST test endpoint).
     * Must be called inside an active transaction or will persist in the current EntityManager.
     */
    public WebhookDelivery sendTestNow(RouteModel model, String overrideUrl, String overrideSecret) {
        String configuredUrl = Strings.nullToEmpty(model.getWebhookUrl()).trim();
        if (!Strings.isNullOrEmpty(overrideUrl)) {
            throw new IllegalArgumentException("webhook_url override is not allowed; configure webhook URL on the route model");
        }
        String targetUrl = configuredUrl;
        String secret = overrideSecret != null ? overrideSecret.trim() : Strings.nullToEmpty(model.getWebhookSecret()).trim();
        boolean allowLoopback = ConfigUtil.getConfigBooleanValue(ConfigType.WEBHOOK_ALLOW_LOOPBACK, false);
        // Validate URL upfront so invalid / SSRF URLs fail fast with a clear message
        WebhookUrlValidator.validate(targetUrl, allowLoopback);

        String deliveryId = UUID.randomUUID().toString();
        long nowMs = System.currentTimeMillis();
        String payload = Json.createObjectBuilder()
                .add("event", EVENT_WEBHOOK_TEST)
                .add("delivery_id", deliveryId)
                .add("timestamp", nowMs)
                .add("route_model_id", model.getId())
                .add("route_name", Strings.nullToEmpty(model.getName()))
                .add("api_slug", Strings.nullToEmpty(model.getApiSlug()))
                .add("message", "VBear Webhook connectivity and signature test")
                .build().toString();

        WebhookDelivery delivery = new WebhookDelivery()
                .setId(deliveryId)
                .setRouteModelId(model.getId())
                .setRouteId(null)
                .setEvent(EVENT_WEBHOOK_TEST)
                .setTargetUrl(targetUrl)
                .setPayload(payload)
                .setStatus(WebhookDelivery.STATUS_PENDING)
                .setAttemptCount(0)
                .setCreateDate(new Date(nowMs));
        new WebhookDeliveryDao().create(delivery);

        executeHttpAttempt(delivery, secret, allowLoopback, false);
        new WebhookDeliveryDao().update(delivery);
        return delivery;
    }

    /**
     * Synchronously retries an existing WebhookDelivery inside the caller's active transaction.
     */
    public WebhookDelivery retryInCurrentTx(WebhookDelivery delivery) {
        RouteModel model = new RouteModelDao().getActiveById(delivery.getRouteModelId());
        String secret = model == null ? "" : Strings.nullToEmpty(model.getWebhookSecret()).trim();
        boolean allowLoopback = ConfigUtil.getConfigBooleanValue(ConfigType.WEBHOOK_ALLOW_LOOPBACK, false);
        executeHttpAttempt(delivery, secret, allowLoopback, false);
        new WebhookDeliveryDao().update(delivery);
        return delivery;
    }

    private String createDeliveryForRouteEvent(String routeId, String event) {
        RouteDao routeDao = new RouteDao();
        Map<String, Object> header = routeDao.findRouteHeaderById(routeId);
        if (header == null) {
            return null;
        }
        String routeModelId = String.valueOf(header.get("route_model_id"));
        if (Strings.isNullOrEmpty(routeModelId)) {
            return null;
        }
        RouteModel model = new RouteModelDao().getActiveById(routeModelId);
        if (model == null || Strings.isNullOrEmpty(model.getWebhookUrl())) {
            return null;
        }
        String triggerSource = String.valueOf(header.get("trigger_source"));
        if (model.isWebhookApiOnly() && !"API".equalsIgnoreCase(triggerSource)) {
            return null;
        }
        if (!isEventSubscribed(model.getWebhookEvents(), event)) {
            return null;
        }

        List<RouteStepDto> stepList = new RouteStepDao().findByCriteria(
                new RouteStepCriteria().setRouteId(routeId), new SortCriteria(6, true));
        String status = computeStatus(stepList);
        String documentId = String.valueOf(header.get("document_id"));
        String deliveryId = UUID.randomUUID().toString();
        long nowMs = System.currentTimeMillis();

        JsonArrayBuilder stepsArr = Json.createArrayBuilder();
        for (RouteStepDto step : stepList) {
            stepsArr.add(step.toJson());
        }

        JsonObjectBuilder payload = Json.createObjectBuilder()
                .add("event", event)
                .add("delivery_id", deliveryId)
                .add("timestamp", nowMs)
                .add("route_id", routeId)
                .add("route_model_id", routeModelId)
                .add("route_name", Strings.nullToEmpty(model.getName()))
                .add("route_category", Strings.nullToEmpty(model.getCategory()))
                .add("api_slug", Strings.nullToEmpty(model.getApiSlug()))
                .add("document_id", documentId)
                .add("title", String.valueOf(header.get("document_title")))
                .add("external_ref", String.valueOf(header.get("external_ref")))
                .add("trigger_source", triggerSource)
                .add("status", status)
                .add("description", String.valueOf(header.get("description")))
                .add("department_name", String.valueOf(header.get("department_name")))
                .add("creator_username", String.valueOf(header.get("creator_username")))
                .add("creator_name", String.valueOf(header.get("creator_name")))
                .add("cancel_reason", String.valueOf(header.get("cancel_reason")))
                .add("cancel_username", String.valueOf(header.get("cancel_username")))
                .add("create_date", ((Number) header.get("create_date")).longValue())
                .add("form_data", WorkflowFormUtil.parseObjectOrEmpty((String) header.get("form_data")))
                .add("steps", stepsArr)
                .add("pdf_export_path", "/api/route/export?routeId=" + routeId)
                .add("web_url", "/#/document/view/" + documentId);

        WebhookDelivery delivery = new WebhookDelivery()
                .setId(deliveryId)
                .setRouteModelId(routeModelId)
                .setRouteId(routeId)
                .setEvent(event)
                .setTargetUrl(model.getWebhookUrl().trim())
                .setPayload(payload.build().toString())
                .setStatus(WebhookDelivery.STATUS_PENDING)
                .setAttemptCount(0)
                .setCreateDate(new Date(nowMs));
        new WebhookDeliveryDao().create(delivery);
        return deliveryId;
    }

    private void attemptDeliveryInNewTx(String deliveryId, String overrideSecret) {
        // Load delivery & config in Tx 1, perform HTTP outside DB lock, save result in Tx 2
        WebhookDelivery[] holder = new WebhookDelivery[1];
        String[] secretHolder = new String[1];
        boolean[] allowLoopbackHolder = new boolean[1];

        TransactionUtil.handle(() -> {
            WebhookDelivery d = new WebhookDeliveryDao().getById(deliveryId);
            if (d == null || !WebhookDelivery.STATUS_PENDING.equals(d.getStatus())) {
                return;
            }
            holder[0] = d;
            if (overrideSecret != null) {
                secretHolder[0] = overrideSecret;
            } else {
                RouteModel m = new RouteModelDao().getActiveById(d.getRouteModelId());
                secretHolder[0] = m == null ? "" : Strings.nullToEmpty(m.getWebhookSecret()).trim();
            }
            allowLoopbackHolder[0] = ConfigUtil.getConfigBooleanValue(ConfigType.WEBHOOK_ALLOW_LOOPBACK, false);
        });

        if (holder[0] == null) {
            return;
        }

        executeHttpAttempt(holder[0], secretHolder[0], allowLoopbackHolder[0], true);

        TransactionUtil.handle(() -> {
            WebhookDeliveryDao dao = new WebhookDeliveryDao();
            WebhookDelivery fresh = dao.getById(deliveryId);
            if (fresh != null) {
                fresh.setStatus(holder[0].getStatus());
                fresh.setHttpStatus(holder[0].getHttpStatus());
                fresh.setAttemptCount(holder[0].getAttemptCount());
                fresh.setLastError(holder[0].getLastError());
                fresh.setLastAttemptDate(holder[0].getLastAttemptDate());
                fresh.setNextRetryDate(holder[0].getNextRetryDate());
                dao.update(fresh);
            }
        });
    }

    private void executeHttpAttempt(WebhookDelivery delivery, String secret, boolean allowLoopback, boolean scheduleRetryOnFail) {
        Date attemptTime = new Date();
        delivery.setAttemptCount(delivery.getAttemptCount() + 1);
        delivery.setLastAttemptDate(attemptTime);

        URI uri;
        try {
            uri = WebhookUrlValidator.validate(delivery.getTargetUrl(), allowLoopback);
        } catch (IllegalArgumentException e) {
            // SSRF / invalid URL is permanent — do not retry
            delivery.setStatus(WebhookDelivery.STATUS_FAILED);
            delivery.setHttpStatus(null);
            delivery.setNextRetryDate(null);
            delivery.setLastError(truncate("Blocked by SSRF policy: " + e.getMessage(), MAX_ERROR_CHARS));
            return;
        }

        try {
            String timestampSec = String.valueOf(attemptTime.getTime() / 1000L);
            String body = Strings.nullToEmpty(delivery.getPayload());
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("User-Agent", "VBear-Webhook/1.0")
                    .header("X-VBear-Event", delivery.getEvent())
                    .header("X-VBear-Delivery", delivery.getId())
                    .header("X-VBear-Timestamp", timestampSec)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (!Strings.isNullOrEmpty(secret)) {
                reqBuilder.header("X-VBear-Signature", computeSignature(secret, timestampSec, body));
            }

            HttpResponse<InputStream> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofInputStream());
            int code = resp.statusCode();
            String snippet = readBoundedSnippet(resp.body(), MAX_RESPONSE_BYTES);
            delivery.setHttpStatus(code);

            if (code >= 200 && code < 300) {
                delivery.setStatus(WebhookDelivery.STATUS_SUCCESS);
                delivery.setLastError(null);
                delivery.setNextRetryDate(null);
            } else {
                String err = "HTTP " + code + (snippet.isEmpty() ? "" : ": " + snippet);
                markFailure(delivery, err, scheduleRetryOnFail);
            }
        } catch (Exception e) {
            delivery.setHttpStatus(null);
            String msg = e.getClass().getSimpleName() + (e.getMessage() != null ? ": " + e.getMessage() : "");
            markFailure(delivery, msg, scheduleRetryOnFail);
        }
    }

    private void markFailure(WebhookDelivery delivery, String errorMsg, boolean scheduleRetry) {
        delivery.setLastError(truncate(errorMsg, MAX_ERROR_CHARS));
        if (scheduleRetry && delivery.getAttemptCount() < MAX_ATTEMPTS) {
            int idx = Math.min(delivery.getAttemptCount() - 1, RETRY_DELAYS_MS.length - 1);
            delivery.setStatus(WebhookDelivery.STATUS_PENDING);
            delivery.setNextRetryDate(new Date(System.currentTimeMillis() + RETRY_DELAYS_MS[idx]));
        } else {
            delivery.setStatus(WebhookDelivery.STATUS_FAILED);
            delivery.setNextRetryDate(null);
        }
    }

    public static String computeSignature(String secret, String timestampSec, String rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestampSec + "." + rawBody).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder("sha256=");
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", e);
        }
    }

    public static boolean isEventSubscribed(String configuredEvents, String event) {
        String raw = Strings.isNullOrEmpty(configuredEvents) ? DEFAULT_EVENTS : configuredEvents;
        for (String part : raw.split(",")) {
            if (event.equalsIgnoreCase(part.trim())) {
                return true;
            }
        }
        return false;
    }

    public static String normalizeEvents(String rawEvents) {
        if (Strings.isNullOrEmpty(rawEvents)) {
            return DEFAULT_EVENTS;
        }
        Set<String> selected = new LinkedHashSet<>();
        for (String part : rawEvents.split(",")) {
            String upper = part.trim().toUpperCase(Locale.ROOT);
            if (VALID_EVENTS.contains(upper)) {
                selected.add(upper);
            }
        }
        return selected.isEmpty() ? DEFAULT_EVENTS : String.join(",", selected);
    }

    private static String computeStatus(List<RouteStepDto> steps) {
        if (steps == null || steps.isEmpty()) {
            return "COMPLETED";
        }
        boolean hasPending = false;
        boolean hasRejected = false;
        boolean hasCancelled = false;
        for (RouteStepDto s : steps) {
            if (s.getEndDateTimestamp() == null) {
                hasPending = true;
            } else if ("REJECTED".equals(s.getTransition())) {
                hasRejected = true;
            } else if ("CANCELLED".equals(s.getTransition())) {
                hasCancelled = true;
            }
        }
        if (hasPending) return "PENDING";
        if (hasRejected) return "REJECTED";
        if (hasCancelled) return "CANCELLED";
        return "COMPLETED";
    }

    private static String readBoundedSnippet(InputStream in, int maxBytes) {
        if (in == null) {
            return "";
        }
        try (InputStream is = in) {
            byte[] buf = new byte[maxBytes];
            int total = 0;
            while (total < maxBytes) {
                int r = is.read(buf, total, maxBytes - total);
                if (r < 0) break;
                total += r;
            }
            return new String(buf, 0, total, StandardCharsets.UTF_8).replaceAll("\\s+", " ").trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
