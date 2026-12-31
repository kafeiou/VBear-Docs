package com.sismics.docs.rest.resource;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.Set;

import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;

import org.apache.commons.lang3.StringUtils;
import org.apache.log4j.Appender;
import org.apache.log4j.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.dao.ConfigDao;
import com.sismics.docs.core.dao.DocumentDao;
import com.sismics.docs.core.dao.FileDao;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.LdapConfigDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.event.RebuildIndexAsyncEvent;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.Config;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.model.jpa.LdapConfig;
import com.sismics.docs.core.service.InboxService;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.docs.core.util.authentication.LdapAuthenticationHandler;
import com.sismics.docs.core.util.jpa.PaginatedList;
import com.sismics.docs.core.util.jpa.PaginatedLists;
import com.sismics.docs.rest.constant.BaseFunction;
import com.sismics.rest.exception.ClientException;
import com.sismics.rest.exception.ForbiddenClientException;
import com.sismics.rest.exception.ServerException;
import com.sismics.rest.util.ValidationUtil;
import com.sismics.util.EmailUtil;
import com.sismics.util.JsonUtil;
import com.sismics.util.context.ThreadLocalContext;
import com.sismics.util.log4j.LogCriteria;
import com.sismics.util.log4j.LogEntry;
import com.sismics.util.log4j.MemoryAppender;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Response;

/**
 * General app REST resource.
 *
 * @author jtremeaux
 */
@Path("/app")
public class AppResource extends BaseResource {
    /**
     * Logger.
     */
    private static final Logger log = LoggerFactory.getLogger(AppResource.class);

    /**
     * Returns information about the application.
     *
     * @api {get} /app Get application information
     * @apiName GetApp
     * @apiGroup App
     * @apiSuccess {String} current_version API current version
     * @apiSuccess {String} min_version API minimum version
     * @apiSuccess {Boolean} guest_login True if guest login is enabled
     * @apiSuccess {String} default_language Default platform language
     * @apiSuccess {Number} queued_tasks Number of queued tasks waiting to be processed
     * @apiSuccess {String} total_memory Allocated JVM memory (in bytes)
     * @apiSuccess {String} free_memory Free JVM memory (in bytes)
     * @apiSuccess {String} document_count Number of documents
     * @apiSuccess {String} active_user_count Number of active users
     * @apiSuccess {String} global_storage_current Global storage currently used (in bytes)
     * @apiSuccess {String} global_storage_quota Maximum global storage (in bytes)
     * @apiPermission none
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @GET
    public Response info() {
        ResourceBundle configBundle = ConfigUtil.getConfigBundle();
        String currentVersion = "2.03";
        try {
            currentVersion = configBundle.getString("api.current_version");
        } catch (Exception e) {
            log.warn("Missing api.current_version in config bundle, fallback to default: " + e.getMessage());
        }
        String minVersion = "1.0";
        try {
            minVersion = configBundle.getString("api.min_version");
        } catch (Exception e) {
            log.warn("Missing api.min_version in config bundle, fallback to default: " + e.getMessage());
        }
        Boolean guestLogin = Boolean.FALSE;
        Boolean ocrEnabled = ConfigUtil.getConfigBooleanValue(ConfigType.OCR_ENABLED, false);
        ConfigUtil.OcrConfig ocrConfig = ConfigUtil.getOcrConfig();
        ConfigUtil.OnlyOfficeConfig onlyOfficeConfig = ConfigUtil.getOnlyOfficeConfig();
        ConfigUtil.FileDiffConfig fileDiffConfig = ConfigUtil.getFileDiffConfig();
        String defaultLanguage = ConfigUtil.getConfigStringValue(ConfigType.DEFAULT_LANGUAGE);
        UserDao userDao = new UserDao();
        DocumentDao documentDao = new DocumentDao();
        String globalQuotaStr = System.getenv(Constants.GLOBAL_QUOTA_ENV);
        long globalQuota = 0;
        if (!Strings.isNullOrEmpty(globalQuotaStr)) {
            globalQuota = Long.valueOf(globalQuotaStr);
        }

        boolean isAuthenticated = authenticate();
        boolean isDirectAdmin = isAuthenticated
                && hasBaseFunction(BaseFunction.ADMIN)
                && !isApiKeyAuth()
                && !isCurrentRequestImpersonating();
        boolean maintenanceAvailable = isDirectAdmin && ConfigUtil.isMaintenanceModeEnabled();
        JsonArrayBuilder onlyOfficeEditableTypesArr = Json.createArrayBuilder();
        if (onlyOfficeConfig.isOperational()) {
            for (String dt : onlyOfficeConfig.getEditableTypes()) {
                onlyOfficeEditableTypesArr.add(dt);
            }
        }
        JsonArrayBuilder fileDiffTypesArr = Json.createArrayBuilder();
        if (fileDiffConfig.isEnabled()) {
            for (String ft : fileDiffConfig.getTypes()) {
                fileDiffTypesArr.add(ft);
            }
        }
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("current_version", currentVersion)
                .add("min_version", minVersion)
                .add("guest_login", guestLogin)
                .add("ocr_enabled", ocrEnabled)
                .add("ocr_engine", ocrConfig.getEngine())
                .add("onlyoffice_enabled", onlyOfficeConfig.isOperational())
                .add("onlyoffice_public_url", onlyOfficeConfig.isOperational() ? onlyOfficeConfig.getPublicUrl() : "")
                .add("onlyoffice_editable_types", onlyOfficeEditableTypesArr)
                .add("file_diff_enabled", fileDiffConfig.isEnabled())
                .add("file_diff_types", fileDiffTypesArr)
                .add("default_language", defaultLanguage)
                .add("base_url", ConfigUtil.getBaseUrl())
                .add("file_delete", ConfigUtil.isFileDelete())
                .add("file_duplicate", ConfigUtil.canFileDuplicate())
                .add("file_download", ConfigUtil.canFileDownload())
                .add("file_encrypt", ConfigUtil.isFileEncrypt())
                .add("file_encrypt_locked", ConfigUtil.isFileEncryptLocked())
                .add("initial_setup_required", !ConfigUtil.isFileEncryptLocked())
                .add("file_swap", maintenanceAvailable)
                .add("group_view_all", ConfigUtil.canGroupViewAll())
                .add("user_delegation_self_manage", ConfigUtil.canUserSelfManageDelegation())
                .add("personal_tag_space_enabled", ConfigUtil.isPersonalTagSpaceEnabled())
                .add("robots_indexing_enabled", ConfigUtil.isRobotsIndexingEnabled())
                .add("restoring", com.sismics.docs.core.service.SystemRestoreState.isRestoring())
                .add("backing_up", com.sismics.docs.core.service.SystemRestoreState.isBackingUp())
                .add("reindexing", com.sismics.docs.core.util.indexing.ReindexProgress.toPublicJson())
                .add("preview_watermark_enabled", ConfigUtil.isPreviewWatermarkEnabled())
                .add("preview_watermark_date_format", ConfigUtil.getPreviewWatermarkDateFormat())
                .add("storage_path", DirectoryUtil.getBaseDataDirectory().toAbsolutePath().toString())
                .add("queued_tasks", AppContext.getInstance().getQueuedTaskCount())
                .add("total_memory", Runtime.getRuntime().totalMemory())
                .add("free_memory", Runtime.getRuntime().freeMemory())
                .add("document_count", documentDao.getDocumentCount())
                .add("active_user_count", userDao.getActiveUserCount())
                .add("global_storage_current", userDao.getGlobalStorageCurrent())
                .add("org_levels", parseConfigJsonObject(getOptionalConfigString(ConfigType.ORG_LEVELS)))
                .add("job_ranks", parseConfigJsonObject(getOptionalConfigString(ConfigType.JOB_RANKS)))
                .add("job_rank_titles", parseConfigJsonObject(getOptionalConfigString(ConfigType.JOB_RANK_TITLES)))
                .add("webhook_allow_loopback", ConfigUtil.getConfigBooleanValue(ConfigType.WEBHOOK_ALLOW_LOOPBACK, false))
                .add("pending_count_intranet_enabled", ConfigUtil.isPendingCountIntranetEnabled());
        if (globalQuota > 0) {
            response.add("global_storage_quota", globalQuota);
        }
        if (isAuthenticated && hasBaseFunction(BaseFunction.ADMIN)) {
            com.sismics.util.jpa.EMF.PoolStats poolStats = com.sismics.util.jpa.EMF.getPoolStats();
            if (poolStats != null) {
                response.add("db_pool", Json.createObjectBuilder()
                        .add("provider", poolStats.provider)
                        .add("pool_name", poolStats.poolName)
                        .add("active", poolStats.active)
                        .add("idle", poolStats.idle)
                        .add("total", poolStats.total)
                        .add("waiting", poolStats.waiting)
                        .add("max", poolStats.max));
            }
        }
        if (!ConfigUtil.isFileEncryptLocked() && isDirectAdmin) {
            com.sismics.docs.core.service.ResticBackupService.MigrationDetectionSummary mig =
                    new com.sismics.docs.core.service.ResticBackupService().getMigrationDetectionSummary();
            response.add("restic_migration", Json.createObjectBuilder()
                    .add("restic_installed", mig.resticInstalled)
                    .add("restic_version", mig.resticVersion != null ? mig.resticVersion : "")
                    .add("restic_semver", mig.resticSemver != null ? mig.resticSemver : "")
                    .add("restic_binary", mig.resticBinary != null ? mig.resticBinary : "")
                    .add("restic_source", mig.resticSource != null ? mig.resticSource : "none")
                    .add("restic_binary_warning", mig.resticBinaryWarning != null ? mig.resticBinaryWarning : "")
                    .add("default_repository", mig.defaultRepository != null ? mig.defaultRepository : "")
                    .add("repo_detected", mig.repoDetected));
        }

        return Response.ok().entity(response.build()).build();
    }

    /**
     * Enable/disable guest login.
     *
     * @api {post} /app/guest_login Enable/disable guest login
     * @apiName PostAppGuestLogin
     * @apiGroup App
     * @apiParam {Boolean} enabled If true, enable guest login
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param enabled If true, enable guest login
     * @return Response
     */
    @POST
    @Path("guest_login")
    public Response guestLogin(@FormParam("enabled") Boolean enabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        throw new ForbiddenClientException();
    }

    /**
     * Get OCR configuration.
     *
     * @return Response
     */
    @GET
    @Path("ocr")
    public Response getOcr() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigUtil.OcrConfig ocrConfig = ConfigUtil.getOcrConfig();
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("enabled", ConfigUtil.getConfigBooleanValue(ConfigType.OCR_ENABLED, false))
                .add("engine", ocrConfig.getEngine())
                .add("fallback_tesseract", ocrConfig.isFallbackTesseract())
                .add("ai_base_url", ocrConfig.getAiBaseUrl())
                .add("ai_api_key_set", !Strings.isNullOrEmpty(ocrConfig.getAiApiKey()))
                .add("ai_model", ocrConfig.getAiModel())
                .add("ai_timeout_seconds", ocrConfig.getAiTimeoutSeconds())
                .add("ai_prompt", ocrConfig.getAiPrompt())
                .add("pdf_force_ai", ocrConfig.isPdfForceAi())
                .add("tesseract_path", ocrConfig.getTesseractPath());
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Enable/disable OCR.
     *
     * @api {post} /app/ocr Enable/disable OCR
     * @apiName PostAppOcr
     * @apiGroup App
     * @apiParam {Boolean} enabled If true, enable OCR
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param enabled If true, enable OCR
     * @return Response
     */
    @POST
    @Path("ocr")
    public Response ocr(@FormParam("enabled") Boolean enabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.OCR_ENABLED, enabled.toString());
        ConfigUtil.resetCache();

        return Response.ok().build();
    }

    /**
     * Update OCR provider settings (Tesseract / Ollama / OpenAI-compatible).
     */
    @POST
    @Path("ocr/config")
    public Response updateOcrConfig(
            @FormParam("engine") String engine,
            @FormParam("fallback_tesseract") Boolean fallbackTesseract,
            @FormParam("ai_base_url") String aiBaseUrl,
            @FormParam("ai_api_key") String aiApiKey,
            @FormParam("clear_api_key") Boolean clearApiKey,
            @FormParam("ai_model") String aiModel,
            @FormParam("ai_timeout_seconds") Integer aiTimeoutSeconds,
            @FormParam("ai_prompt") String aiPrompt,
            @FormParam("pdf_force_ai") Boolean pdfForceAi,
            @FormParam("tesseract_path") String tesseractPath) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        String normalizedEngine = Strings.isNullOrEmpty(engine) ? ConfigUtil.DEFAULT_OCR_ENGINE : engine.trim().toLowerCase();
        if (!"tesseract".equals(normalizedEngine) && !"ollama".equals(normalizedEngine) && !"openai".equals(normalizedEngine)) {
            throw new ClientException("ValidationError", "Invalid OCR engine: " + normalizedEngine);
        }

        String normalizedBaseUrl = Strings.isNullOrEmpty(aiBaseUrl) ? ConfigUtil.DEFAULT_OCR_AI_BASE_URL : aiBaseUrl.trim();
        if (!"tesseract".equals(normalizedEngine)) {
            try {
                normalizedBaseUrl = com.sismics.docs.core.util.ocr.AbstractHttpVisionOcrProvider.normalizeBaseUrl(normalizedBaseUrl);
            } catch (IllegalArgumentException e) {
                throw new ClientException("ValidationError", e.getMessage());
            }
        }

        int timeout = aiTimeoutSeconds == null
                ? ConfigUtil.DEFAULT_OCR_AI_TIMEOUT_SECONDS
                : Math.max(10, Math.min(600, aiTimeoutSeconds));

        aiPrompt = ValidationUtil.validateLength(aiPrompt, "ai_prompt", 0, 2000, true);
        String normalizedPrompt = Strings.isNullOrEmpty(aiPrompt)
                ? ConfigUtil.DEFAULT_OCR_AI_PROMPT
                : aiPrompt.trim();

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.OCR_ENGINE, normalizedEngine);
        configDao.update(ConfigType.OCR_FALLBACK_TESSERACT, Boolean.toString(fallbackTesseract == null || fallbackTesseract));
        configDao.update(ConfigType.OCR_AI_BASE_URL, normalizedBaseUrl);
        if (Boolean.TRUE.equals(clearApiKey)) {
            configDao.update(ConfigType.OCR_AI_API_KEY, "");
        } else if (!Strings.isNullOrEmpty(aiApiKey)) {
            configDao.update(ConfigType.OCR_AI_API_KEY, aiApiKey.trim());
        }
        configDao.update(ConfigType.OCR_AI_MODEL, Strings.nullToEmpty(aiModel).trim());
        configDao.update(ConfigType.OCR_AI_TIMEOUT_SECONDS, Integer.toString(timeout));
        configDao.update(ConfigType.OCR_AI_PROMPT, normalizedPrompt);
        configDao.update(ConfigType.OCR_PDF_FORCE_AI, Boolean.toString(Boolean.TRUE.equals(pdfForceAi)));
        configDao.update(ConfigType.OCR_TESSERACT_PATH, Strings.nullToEmpty(tesseractPath).trim());
        ConfigUtil.resetCache();

        return Response.ok().entity(Json.createObjectBuilder().add("status", "ok").build()).build();
    }

    /**
     * Test AI OCR connectivity and list available models.
     */
    @POST
    @Path("ocr/test")
    public Response testOcrConnection(
            @FormParam("engine") String engine,
            @FormParam("ai_base_url") String aiBaseUrl,
            @FormParam("ai_api_key") String aiApiKey,
            @FormParam("clear_api_key") Boolean clearApiKey,
            @FormParam("ai_model") String aiModel,
            @FormParam("ai_timeout_seconds") Integer aiTimeoutSeconds) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigUtil.OcrConfig current = ConfigUtil.getOcrConfig();
        String normalizedEngine = Strings.isNullOrEmpty(engine) ? current.getEngine() : engine.trim().toLowerCase();
        String effectiveKey = Boolean.TRUE.equals(clearApiKey)
                ? ""
                : (!Strings.isNullOrEmpty(aiApiKey) ? aiApiKey.trim() : current.getAiApiKey());
        String effectiveUrl = Strings.isNullOrEmpty(aiBaseUrl) ? current.getAiBaseUrl() : aiBaseUrl.trim();
        String effectiveModel = Strings.nullToEmpty(aiModel).trim();
        int timeout = aiTimeoutSeconds == null ? current.getAiTimeoutSeconds() : Math.max(10, Math.min(600, aiTimeoutSeconds));

        ConfigUtil.OcrConfig testConfig = new ConfigUtil.OcrConfig(
                true,
                normalizedEngine,
                false,
                effectiveUrl,
                effectiveKey,
                effectiveModel,
                timeout,
                current.getAiPrompt(),
                false,
                current.getTesseractPath()
        );

        JsonObjectBuilder response = Json.createObjectBuilder();
        try {
            List<String> models = com.sismics.docs.core.util.ocr.OcrService.listModels(testConfig);
            JsonArrayBuilder modelsArray = Json.createArrayBuilder();
            boolean modelFound = Strings.isNullOrEmpty(effectiveModel);
            for (String m : models) {
                modelsArray.add(m);
                if (!Strings.isNullOrEmpty(effectiveModel) && m.equalsIgnoreCase(effectiveModel)) {
                    modelFound = true;
                }
            }
            response.add("ok", true)
                    .add("models", modelsArray)
                    .add("model_found", modelFound);
        } catch (Exception e) {
            response.add("ok", false)
                    .add("models", Json.createArrayBuilder())
                    .add("model_found", false)
                    .add("error", Strings.nullToEmpty(e.getMessage()));
        }
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Test local Tesseract CLI executable availability, version, and installed languages.
     */
    @POST
    @Path("ocr/test-tesseract")
    public Response testTesseract(@FormParam("tesseract_path") String tesseractPath) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        String pathToCheck = tesseractPath != null ? tesseractPath : ConfigUtil.getOcrConfig().getTesseractPath();
        com.sismics.docs.core.util.ocr.TesseractOcrProvider.TesseractCheckResult result =
                com.sismics.docs.core.util.ocr.TesseractOcrProvider.checkAvailability(pathToCheck);

        JsonArrayBuilder langsArray = Json.createArrayBuilder();
        for (String lang : result.getLanguages()) {
            langsArray.add(lang);
        }
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("ok", result.isOk())
                .add("resolved_path", result.getResolvedPath())
                .add("version", result.getVersion())
                .add("languages", langsArray)
                .add("error", result.getError());
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Get OnlyOffice Document Server configuration (admin only; never returns plaintext JWT secret).
     */
    @GET
    @Path("onlyoffice")
    public Response getOnlyOfficeConfig() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigUtil.OnlyOfficeConfig cfg = ConfigUtil.getOnlyOfficeConfig();
        JsonArrayBuilder editableTypesArr = Json.createArrayBuilder();
        for (String dt : cfg.getEditableTypes()) {
            editableTypesArr.add(dt);
        }
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("enabled", cfg.isEnabled())
                .add("public_url", cfg.getPublicUrl())
                .add("internal_url", cfg.getInternalUrl())
                .add("callback_url", cfg.getCallbackUrl())
                .add("jwt_secret_set", cfg.isJwtSecretSet())
                .add("trust_self_signed", cfg.isTrustSelfSigned())
                .add("editable_types", editableTypesArr);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Get File Version Diff configuration (Admin only).
     */
    @GET
    @Path("file_diff")
    public Response getFileDiffConfig() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigUtil.FileDiffConfig cfg = ConfigUtil.getFileDiffConfig();
        JsonArrayBuilder typesArr = Json.createArrayBuilder();
        for (String ft : cfg.getTypes()) {
            typesArr.add(ft);
        }
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("enabled", cfg.isEnabled())
                .add("types", typesArr);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Update File Version Diff master toggle and allowed format categories (Admin only).
     */
    @POST
    @Path("file_diff")
    public Response updateFileDiffConfig(
            @FormParam("enabled") Boolean enabled,
            @FormParam("types") String typesCsv) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigUtil.FileDiffConfig current = ConfigUtil.getFileDiffConfig();
        boolean targetEnabled = enabled != null ? enabled : current.isEnabled();
        java.util.Set<String> targetTypes = typesCsv != null
                ? ConfigUtil.parseFileDiffTypes(typesCsv)
                : current.getTypes();

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.FILE_DIFF_ENABLED, Boolean.toString(targetEnabled));
        configDao.update(ConfigType.FILE_DIFF_TYPES, ConfigUtil.formatFileDiffTypesForStorage(targetTypes));
        ConfigUtil.resetCache();

        JsonArrayBuilder typesArr = Json.createArrayBuilder();
        for (String ft : targetTypes) {
            typesArr.add(ft);
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("enabled", targetEnabled)
                .add("types", typesArr)
                .build()).build();
    }

    /**
     * Test connectivity, SSL (respecting trust_self_signed), and HS256 JWT secret match against OnlyOffice Document Server.
     */
    @POST
    @Path("onlyoffice/test")
    public Response testOnlyOfficeConnection(
            @FormParam("public_url") String publicUrl,
            @FormParam("internal_url") String internalUrl,
            @FormParam("jwt_secret") String jwtSecret,
            @FormParam("clear_jwt_secret") Boolean clearJwtSecret,
            @FormParam("trust_self_signed") Boolean trustSelfSigned) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigUtil.OnlyOfficeConfig current = ConfigUtil.getOnlyOfficeConfig();
        String effectivePublicUrl = publicUrl != null ? publicUrl.trim() : current.getPublicUrl();
        String effectiveInternalUrl = internalUrl != null ? internalUrl.trim() : current.getInternalUrl();
        String effectiveSecret = Boolean.TRUE.equals(clearJwtSecret)
                ? ""
                : (!Strings.isNullOrEmpty(jwtSecret) ? jwtSecret.trim() : current.getJwtSecret());
        boolean effectiveTrust = trustSelfSigned != null ? trustSelfSigned : current.isTrustSelfSigned();

        com.sismics.docs.core.service.OnlyOfficeService.TestResult result =
                com.sismics.docs.core.service.OnlyOfficeService.testConnection(
                        effectivePublicUrl, effectiveInternalUrl, effectiveSecret, effectiveTrust);

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("ok", result.isOk())
                .add("version", result.getVersion())
                .add("error", result.getError());
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Save OnlyOffice Document Server configuration.
     * When enabled=true, enforces live healthcheck + HS256 JWT verification before persisting.
     */
    @POST
    @Path("onlyoffice")
    public Response updateOnlyOfficeConfig(
            @FormParam("enabled") Boolean enabled,
            @FormParam("public_url") String publicUrl,
            @FormParam("internal_url") String internalUrl,
            @FormParam("callback_url") String callbackUrl,
            @FormParam("jwt_secret") String jwtSecret,
            @FormParam("clear_jwt_secret") Boolean clearJwtSecret,
            @FormParam("trust_self_signed") Boolean trustSelfSigned,
            @FormParam("editable_types") String editableTypesCsv) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        boolean targetEnabled = Boolean.TRUE.equals(enabled);
        ConfigUtil.OnlyOfficeConfig current = ConfigUtil.getOnlyOfficeConfig();

        String normalizedPublic;
        String normalizedInternal;
        String normalizedCallback;
        try {
            normalizedPublic = com.sismics.docs.core.service.OnlyOfficeService.validateAndNormalizeUrl(
                    publicUrl != null ? publicUrl : current.getPublicUrl(), "public_url", targetEnabled);
            normalizedInternal = com.sismics.docs.core.service.OnlyOfficeService.validateAndNormalizeUrl(
                    internalUrl != null ? internalUrl : current.getInternalUrl(), "internal_url", false);
            normalizedCallback = com.sismics.docs.core.service.OnlyOfficeService.validateAndNormalizeUrl(
                    callbackUrl != null ? callbackUrl : current.getCallbackUrl(), "callback_url", false);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        }

        String effectiveSecret;
        if (Boolean.TRUE.equals(clearJwtSecret)) {
            effectiveSecret = "";
        } else if (!Strings.isNullOrEmpty(jwtSecret)) {
            try {
                effectiveSecret = com.sismics.docs.core.service.OnlyOfficeService.validateJwtSecret(jwtSecret);
            } catch (IllegalArgumentException e) {
                throw new ClientException("ValidationError", e.getMessage());
            }
        } else {
            effectiveSecret = current.getJwtSecret();
        }
        boolean effectiveTrust = trustSelfSigned != null ? trustSelfSigned : current.isTrustSelfSigned();

        String verifiedVersion = "";
        if (targetEnabled) {
            if (effectiveSecret.isEmpty()) {
                throw new ClientException("ValidationError", "JWT secret is required when enabling OnlyOffice");
            }
            com.sismics.docs.core.service.OnlyOfficeService.TestResult testResult =
                    com.sismics.docs.core.service.OnlyOfficeService.testConnection(
                            normalizedPublic, normalizedInternal, effectiveSecret, effectiveTrust);
            if (!testResult.isOk()) {
                throw new ClientException("OnlyOfficeTestFailed", testResult.getError());
            }
            verifiedVersion = testResult.getVersion();
        }

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.ONLYOFFICE_ENABLED, Boolean.toString(targetEnabled));
        configDao.update(ConfigType.ONLYOFFICE_PUBLIC_URL, normalizedPublic);
        configDao.update(ConfigType.ONLYOFFICE_INTERNAL_URL, normalizedInternal);
        configDao.update(ConfigType.ONLYOFFICE_CALLBACK_URL, normalizedCallback);
        if (Boolean.TRUE.equals(clearJwtSecret)) {
            configDao.update(ConfigType.ONLYOFFICE_JWT_SECRET, "");
        } else if (!Strings.isNullOrEmpty(jwtSecret)) {
            configDao.update(ConfigType.ONLYOFFICE_JWT_SECRET, ConfigUtil.encryptOnlyOfficeSecret(effectiveSecret));
        }
        configDao.update(ConfigType.ONLYOFFICE_TRUST_SELF_SIGNED, Boolean.toString(effectiveTrust));
        java.util.Set<String> effectiveEditableTypes = editableTypesCsv != null
                ? ConfigUtil.parseOnlyOfficeEditableTypes(editableTypesCsv)
                : current.getEditableTypes();
        if (editableTypesCsv != null) {
            configDao.update(ConfigType.ONLYOFFICE_EDITABLE_TYPES,
                    ConfigUtil.formatOnlyOfficeEditableTypesForStorage(effectiveEditableTypes));
        }
        ConfigUtil.resetCache();

        JsonArrayBuilder editableTypesOut = Json.createArrayBuilder();
        for (String dt : effectiveEditableTypes) {
            editableTypesOut.add(dt);
        }
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("enabled", targetEnabled)
                .add("version", verifiedVersion)
                .add("editable_types", editableTypesOut);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Enable/disable search engine indexing (public/private crawler visibility via /robots.txt and X-Robots-Tag).
     */
    @POST
    @Path("config_robots")
    public Response configRobots(@FormParam("enabled") Boolean enabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        boolean allowIndexing = Boolean.TRUE.equals(enabled);
        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.ROBOTS_INDEXING_ENABLED, Boolean.toString(allowIndexing));
        ConfigUtil.setCachedRobotsIndexingEnabled(allowIndexing);

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("robots_indexing_enabled", allowIndexing);
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Enable/disable permanent file deletion on disk.
     */
    @POST
    @Path("file_delete")
    public Response fileDelete(@FormParam("enabled") Boolean enabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(enabled, "enabled");

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.FILE_DELETE, enabled.toString());

        return Response.ok().build();
    }

    /**
     * Enable/disable duplicate filenames.
     */
    @POST
    @Path("file_duplicate")
    public Response fileDuplicate(@FormParam("enabled") Boolean enabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(enabled, "enabled");

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.FILE_DUPLICATE, enabled.toString());

        return Response.ok().build();
    }

    /**
     * Enable/disable file download.
     */
    @POST
    @Path("file_download")
    public Response fileDownload(@FormParam("enabled") Boolean enabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(enabled, "enabled");

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.FILE_DOWNLOAD, enabled.toString());

        return Response.ok().build();
    }

    /**
     * Enable/disable viewing non-member groups for regular users (default disabled).
     */
    @POST
    @Path("group_view_all")
    public Response groupViewAll(@FormParam("enabled") Boolean enabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(enabled, "enabled");

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.GROUP_VIEW_ALL, enabled.toString());

        return Response.ok().build();
    }

    /**
     * Enables or disables self-management of user delegations by standard (non-admin) users.
     */
    @POST
    @Path("user_delegation_self_manage")
    public Response userDelegationSelfManage(@FormParam("enabled") Boolean enabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(enabled, "enabled");

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.USER_DELEGATION_SELF_MANAGE, enabled.toString());

        return Response.ok().build();
    }

    /**
     * Enables or disables personal private tag space auto-provisioning and subtag creation globally.
     */
    @POST
    @Path("personal_tag_space")
    public Response personalTagSpace(@FormParam("enabled") Boolean enabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(enabled, "enabled");

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.PERSONAL_TAG_SPACE_ENABLED, enabled.toString());

        return Response.ok().build();
    }

    /**
     * One-time lockable configuration for file encryption mode.
     */
    @POST
    @Path("file_encrypt")
    public Response fileEncrypt(@FormParam("enabled") Boolean enabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(enabled, "enabled");

        if (ConfigUtil.isFileEncryptLocked()) {
            throw new ClientException("FileEncryptLocked", "File encryption mode has already been locked and cannot be modified.");
        }

        ConfigUtil.lockFileEncrypt(enabled);
        com.sismics.docs.core.util.plugin.PluginSeedService.seedBundledPlugins();
        com.sismics.docs.core.util.ManualSeedService.seedBundledManuals();
        return Response.ok().build();
    }

    /**
     * One-time mandatory initial setup wizard: locks file encryption mode, sets the default document
     * language (mapped from the chosen UI locale), seeds bundled plugins/manuals, and imports the
     * 3 built-in example workflows in the selected locale.
     */
    @POST
    @Path("initial_setup")
    public Response initialSetup(
            @FormParam("file_encrypt") Boolean fileEncrypt,
            @FormParam("locale") String locale) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(fileEncrypt, "file_encrypt");
        ValidationUtil.validateRequired(locale, "locale");

        if (!com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.isSupportedLocale(locale)) {
            throw new ClientException("ValidationError", "Unsupported locale");
        }
        if (ConfigUtil.isFileEncryptLocked()) {
            throw new ClientException("FileEncryptLocked", "Initial setup has already been completed and cannot be modified.");
        }

        String normLocale = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.normalizeLocale(locale);
        String docLang = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.toDocumentLanguage(normLocale);
        String resolvedSiteName = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.toDefaultSiteName(normLocale);

        ConfigUtil.lockFileEncrypt(fileEncrypt);
        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.DEFAULT_LANGUAGE, docLang);
        updateThemeSiteName(configDao, resolvedSiteName);
        updateDefaultSmtpFromName(configDao, resolvedSiteName);

        com.sismics.docs.core.util.plugin.PluginSeedService.seedBundledPlugins();
        com.sismics.docs.core.util.ManualSeedService.seedBundledManuals();

        int imported = com.sismics.docs.core.util.BuiltInWorkflowTemplateLoader.applyBuiltInTemplatesInTx(
                com.sismics.util.context.ThreadLocalContext.get().getEntityManager(),
                normLocale,
                principal.getId());

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok")
                .add("file_encrypt", fileEncrypt)
                .add("file_encrypt_locked", true)
                .add("initial_setup_required", false)
                .add("locale", normLocale)
                .add("default_language", docLang)
                .add("site_name", resolvedSiteName)
                .add("imported_workflows", imported);
        return Response.ok().entity(response.build()).build();
    }

    private void updateThemeSiteName(ConfigDao configDao, String siteName) {
        JsonObjectBuilder themeJson = Json.createObjectBuilder();
        Config existingTheme = configDao.getById(ConfigType.THEME);
        if (existingTheme != null && !Strings.isNullOrEmpty(existingTheme.getValue())) {
            try (JsonReader reader = Json.createReader(new StringReader(existingTheme.getValue()))) {
                JsonObject current = reader.readObject();
                for (Map.Entry<String, JsonValue> entry : current.entrySet()) {
                    if (!"name".equals(entry.getKey())) {
                        themeJson.add(entry.getKey(), entry.getValue());
                    }
                }
            } catch (Exception e) {
                log.warn("Error reading existing theme config during initial setup, resetting JSON object", e);
            }
        }
        themeJson.add("name", siteName);
        configDao.update(ConfigType.THEME, themeJson.build().toString());
    }

    private void updateDefaultSmtpFromName(ConfigDao configDao, String siteName) {
        Config existingFromName = configDao.getById(ConfigType.SMTP_FROM_NAME);
        String current = existingFromName == null || existingFromName.getValue() == null
                ? ""
                : existingFromName.getValue().trim();
        if (current.isEmpty()
                || "VBear".equals(current)
                || "Teedy".equals(current)
                || "FormosaBear".equals(current)
                || "FormosaBearV".equals(current)) {
            configDao.update(ConfigType.SMTP_FROM_NAME, siteName);
        }
    }

    /**
     * General application configuration.
     *
     * @api {post} /app/config General application configuration
     * @apiName PostAppConfig
     * @apiGroup App
     * @apiParam {String} default_language Default language
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param defaultLanguage Default language
     * @return Response
     */
    @POST
    @Path("config")
    public Response config(@FormParam("default_language") String defaultLanguage,
                           @FormParam("base_url") String baseUrl) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(defaultLanguage, "default_language");
        if (!Constants.SUPPORTED_LANGUAGES.contains(defaultLanguage)) {
            throw new ClientException("ValidationError", MessageFormat.format("{0} is not a supported language", defaultLanguage));
        }

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.DEFAULT_LANGUAGE, defaultLanguage);

        if (!Strings.isNullOrEmpty(baseUrl)) {
            configDao.update(ConfigType.BASE_URL, ConfigUtil.normalizeBaseUrl(baseUrl));
        }

        return Response.ok().build();
    }

    /**
     * Configure document preview watermark settings.
     *
     * @param enabled If true, enable preview watermark
     * @param dateFormat English date format pattern
     * @return Response
     */
    @POST
    @Path("config_watermark")
    public Response configWatermark(@FormParam("enabled") Boolean enabled,
                                    @FormParam("date_format") String dateFormat) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(enabled, "enabled");

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.PREVIEW_WATERMARK_ENABLED, enabled.toString());

        String normalizedFormat = (dateFormat == null || dateFormat.trim().isEmpty())
                ? ConfigUtil.DEFAULT_PREVIEW_WATERMARK_DATE_FORMAT
                : dateFormat.trim();
        ValidationUtil.validateLength(normalizedFormat, "date_format", 1, 100, false);
        configDao.update(ConfigType.PREVIEW_WATERMARK_DATE_FORMAT, normalizedFormat);

        return Response.ok().build();
    }

    @GET
    @Path("config_workflow_managers")
    public Response getConfigWorkflowManagers() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigDao configDao = new ConfigDao();
        Config cfg = configDao.getById(ConfigType.WORKFLOW_MANAGER_GROUPS);
        JsonArrayBuilder groupIds = Json.createArrayBuilder();
        if (cfg != null && !Strings.isNullOrEmpty(cfg.getValue())) {
            for (String gid : cfg.getValue().split(",")) {
                String trimmed = gid.trim();
                if (!trimmed.isEmpty()) {
                    groupIds.add(trimmed);
                }
            }
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("group_ids", groupIds)
                .build()).build();
    }

    @POST
    @Path("config_workflow_managers")
    public Response postConfigWorkflowManagers(@FormParam("group_ids") String groupIdsCsv) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        List<String> validIds = new ArrayList<>();
        if (!Strings.isNullOrEmpty(groupIdsCsv)) {
            GroupDao groupDao = new GroupDao();
            for (String raw : groupIdsCsv.split(",")) {
                String gid = raw.trim();
                if (gid.isEmpty() || validIds.contains(gid)) {
                    continue;
                }
                if (groupDao.getActiveById(gid) != null) {
                    validIds.add(gid);
                }
            }
        }
        String stored = String.join(",", validIds);
        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.WORKFLOW_MANAGER_GROUPS, stored);

        JsonArrayBuilder arr = Json.createArrayBuilder();
        for (String id : validIds) {
            arr.add(id);
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("group_ids", arr)
                .build()).build();
    }

    @GET
    @Path("config_org_labels")
    public Response getConfigOrgLabels() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        return Response.ok().entity(Json.createObjectBuilder()
                .add("org_levels", parseConfigJsonObject(getOptionalConfigString(ConfigType.ORG_LEVELS)))
                .add("job_ranks", parseConfigJsonObject(getOptionalConfigString(ConfigType.JOB_RANKS)))
                .add("job_rank_titles", parseConfigJsonObject(getOptionalConfigString(ConfigType.JOB_RANK_TITLES)))
                .build()).build();
    }

    @POST
    @Path("config_org_labels")
    public Response postConfigOrgLabels(
            @FormParam("org_levels") String orgLevelsJson,
            @FormParam("job_ranks") String jobRanksJson,
            @FormParam("job_rank_titles") String jobRankTitlesJson) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigDao configDao = new ConfigDao();
        jakarta.json.JsonObject validatedOrgLevels = null;
        jakarta.json.JsonObject validatedJobRanks = null;
        jakarta.json.JsonObject validatedJobRankTitles = null;

        if (orgLevelsJson != null) {
            validatedOrgLevels = validateAndNormalizeLabelMap(orgLevelsJson, 1, 4, "org_levels");
            configDao.update(ConfigType.ORG_LEVELS, validatedOrgLevels.toString());
        } else {
            validatedOrgLevels = parseConfigJsonObject(getOptionalConfigString(ConfigType.ORG_LEVELS));
        }

        if (jobRanksJson != null) {
            validatedJobRanks = validateAndNormalizeLabelMap(jobRanksJson, 1, 10, "job_ranks");
            configDao.update(ConfigType.JOB_RANKS, validatedJobRanks.toString());
        } else {
            validatedJobRanks = parseConfigJsonObject(getOptionalConfigString(ConfigType.JOB_RANKS));
        }

        if (jobRankTitlesJson != null) {
            validatedJobRankTitles = validateAndNormalizeLabelMap(jobRankTitlesJson, 1, 10, "job_rank_titles");
            configDao.update(ConfigType.JOB_RANK_TITLES, validatedJobRankTitles.toString());
        } else {
            validatedJobRankTitles = parseConfigJsonObject(getOptionalConfigString(ConfigType.JOB_RANK_TITLES));
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("org_levels", validatedOrgLevels)
                .add("job_ranks", validatedJobRanks)
                .add("job_rank_titles", validatedJobRankTitles)
                .build()).build();
    }

    private String getOptionalConfigString(ConfigType configType) {
        com.sismics.docs.core.model.jpa.Config cfg = new ConfigDao().getById(configType);
        return cfg != null ? cfg.getValue() : null;
    }

    private jakarta.json.JsonObject parseConfigJsonObject(String raw) {
        if (Strings.isNullOrEmpty(raw)) {
            return Json.createObjectBuilder().build();
        }
        try (jakarta.json.JsonReader reader = Json.createReader(new java.io.StringReader(raw))) {
            return reader.readObject();
        } catch (Exception e) {
            return Json.createObjectBuilder().build();
        }
    }

    private jakarta.json.JsonObject validateAndNormalizeLabelMap(String rawJson, int minId, int maxId, String paramName) {
        if (Strings.isNullOrEmpty(rawJson) || rawJson.trim().isEmpty()) {
            return Json.createObjectBuilder().build();
        }
        jakarta.json.JsonObject parsed;
        try (jakarta.json.JsonReader reader = Json.createReader(new java.io.StringReader(rawJson.trim()))) {
            parsed = reader.readObject();
        } catch (Exception e) {
            throw new ClientException("ValidationError", paramName + " must be a valid JSON object");
        }

        JsonObjectBuilder normalized = Json.createObjectBuilder();
        for (java.util.Map.Entry<String, jakarta.json.JsonValue> entry : parsed.entrySet()) {
            String key = entry.getKey() != null ? entry.getKey().trim() : "";
            int id;
            try {
                id = Integer.parseInt(key);
            } catch (NumberFormatException e) {
                throw new ClientException("ValidationError", "Invalid key '" + key + "' in " + paramName);
            }
            if (id < minId || id > maxId) {
                throw new ClientException("ValidationError", "Key '" + key + "' out of range (" + minId + ".." + maxId + ") in " + paramName);
            }
            if (entry.getValue().getValueType() != jakarta.json.JsonValue.ValueType.OBJECT) {
                throw new ClientException("ValidationError", "Value for key '" + key + "' in " + paramName + " must be a language map object");
            }
            jakarta.json.JsonObject langObj = entry.getValue().asJsonObject();
            JsonObjectBuilder cleanLangs = Json.createObjectBuilder();
            boolean hasAny = false;
            for (java.util.Map.Entry<String, jakarta.json.JsonValue> langEntry : langObj.entrySet()) {
                String lang = langEntry.getKey() != null ? langEntry.getKey().trim() : "";
                if (lang.isEmpty() || lang.length() > 16 || !lang.matches("[a-zA-Z0-9_-]+")) {
                    throw new ClientException("ValidationError", "Invalid language code '" + lang + "' in " + paramName);
                }
                if (langEntry.getValue().getValueType() == jakarta.json.JsonValue.ValueType.STRING) {
                    String val = ((jakarta.json.JsonString) langEntry.getValue()).getString().trim();
                    if (val.length() > 100) {
                        throw new ClientException("ValidationError", "Label for '" + key + "." + lang + "' exceeds 100 characters");
                    }
                    if (!val.isEmpty()) {
                        cleanLangs.add(lang, val);
                        hasAny = true;
                    }
                }
            }
            if (hasAny) {
                normalized.add(String.valueOf(id), cleanLangs);
            }
        }
        return normalized.build();
    }

    /**
     * Get the SMTP server configuration.
     *
     * @api {get} /app/config_smtp Get the SMTP server configuration
     * @apiName GetAppConfigSmtp
     * @apiGroup App
     * @apiSuccess {String} hostname SMTP hostname
     * @apiSuccess {String} port SMTP port
     * @apiSuccess {String} username SMTP username
     * @apiSuccess {String} password SMTP password
     * @apiSuccess {String} from From address
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @GET
    @Path("config_smtp")
    public Response getConfigSmtp() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigDao configDao = new ConfigDao();
        Config hostnameConfig = configDao.getById(ConfigType.SMTP_HOSTNAME);
        Config portConfig = configDao.getById(ConfigType.SMTP_PORT);
        Config usernameConfig = configDao.getById(ConfigType.SMTP_USERNAME);
        Config passwordConfig = configDao.getById(ConfigType.SMTP_PASSWORD);
        Config fromConfig = configDao.getById(ConfigType.SMTP_FROM);
        JsonObjectBuilder response = Json.createObjectBuilder();
        if (Strings.isNullOrEmpty(System.getenv(Constants.SMTP_HOSTNAME_ENV))) {
            if (hostnameConfig == null) {
                response.addNull("hostname");
            } else {
                response.add("hostname", hostnameConfig.getValue());
            }
        }
        if (Strings.isNullOrEmpty(System.getenv(Constants.SMTP_PORT_ENV))) {
            if (portConfig == null) {
                response.addNull("port");
            } else {
                response.add("port", Integer.valueOf(portConfig.getValue()));
            }
        }
        if (Strings.isNullOrEmpty(System.getenv(Constants.SMTP_USERNAME_ENV))) {
            if (usernameConfig == null) {
                response.addNull("username");
            } else {
                response.add("username", usernameConfig.getValue());
            }
        }
        if (Strings.isNullOrEmpty(System.getenv(Constants.SMTP_PASSWORD_ENV))) {
            if (passwordConfig == null) {
                response.addNull("password");
            } else {
                response.add("password", passwordConfig.getValue());
            }
        }
        if (fromConfig == null) {
            response.addNull("from");
        } else {
            response.add("from", fromConfig.getValue());
        }

        Config fromNameConfig = configDao.getById(ConfigType.SMTP_FROM_NAME);
        if (fromNameConfig == null || Strings.isNullOrEmpty(fromNameConfig.getValue())) {
            response.add("from_name", ConfigUtil.getMailAppName());
        } else {
            response.add("from_name", fromNameConfig.getValue());
        }

        Config securityConfig = configDao.getById(ConfigType.SMTP_SECURITY);
        if (securityConfig == null || Strings.isNullOrEmpty(securityConfig.getValue())) {
            response.add("security", "AUTO");
        } else {
            response.add("security", securityConfig.getValue());
        }
        Config wfEmailConfig = configDao.getById(ConfigType.WORKFLOW_EMAIL_ENABLED);
        response.add("workflow_email_enabled", wfEmailConfig != null && "true".equalsIgnoreCase(wfEmailConfig.getValue()));

        return Response.ok().entity(response.build()).build();
    }

    /**
     * Configure the SMTP server.
     *
     * @api {post} /app/config_smtp Configure the SMTP server
     * @apiName PostAppConfigSmtp
     * @apiGroup App
     * @apiParam {String} hostname SMTP hostname
     * @apiParam {Integer} port SMTP port
     * @apiParam {String} username SMTP username
     * @apiParam {String} password SMTP password
     * @apiParam {String} from From address
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param hostname SMTP hostname
     * @param portStr SMTP port
     * @param username SMTP username
     * @param password SMTP password
     * @param from From address
     * @return Response
     */
    @POST
    @Path("config_smtp")
    public Response configSmtp(@FormParam("hostname") String hostname,
                               @FormParam("port") String portStr,
                               @FormParam("username") String username,
                               @FormParam("password") String password,
                               @FormParam("from") String from,
                               @FormParam("from_name") String fromName,
                               @FormParam("security") String security,
                               @FormParam("workflow_email_enabled") Boolean workflowEmailEnabled) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        if (!Strings.isNullOrEmpty(portStr)) {
            ValidationUtil.validateInteger(portStr, "port");
        }

        // Just update the changed configuration
        ConfigDao configDao = new ConfigDao();
        if (!Strings.isNullOrEmpty(hostname)) {
            configDao.update(ConfigType.SMTP_HOSTNAME, hostname);
        }
        if (!Strings.isNullOrEmpty(portStr)) {
            configDao.update(ConfigType.SMTP_PORT, portStr);
        }
        if (username != null) {
            if (username.trim().isEmpty()) {
                configDao.delete(ConfigType.SMTP_USERNAME);
            } else {
                configDao.update(ConfigType.SMTP_USERNAME, username.trim());
            }
        }
        if (password != null) {
            if (password.trim().isEmpty()) {
                configDao.delete(ConfigType.SMTP_PASSWORD);
            } else {
                configDao.update(ConfigType.SMTP_PASSWORD, password.trim());
            }
        }
        if (!Strings.isNullOrEmpty(from)) {
            configDao.update(ConfigType.SMTP_FROM, from);
        }
        if (fromName != null) {
            configDao.update(ConfigType.SMTP_FROM_NAME, fromName.trim());
        }
        if (!Strings.isNullOrEmpty(security)) {
            configDao.update(ConfigType.SMTP_SECURITY, security.trim().toUpperCase());
        }
        if (workflowEmailEnabled != null) {
            configDao.update(ConfigType.WORKFLOW_EMAIL_ENABLED, String.valueOf(workflowEmailEnabled));
        }

        return Response.ok().build();
    }

    /**
     * Returns centralized notification and email policy configuration (Admin only).
     */
    @GET
    @Path("config_notification")
    public Response getConfigNotification() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        boolean wfEmail = ConfigUtil.getConfigBooleanValue(ConfigType.WORKFLOW_EMAIL_ENABLED, false);
        boolean itemEmail = ConfigUtil.getConfigBooleanValue(ConfigType.ITEM_NOTIFY_EMAIL_ENABLED, false);
        int retentionDays = com.sismics.docs.core.service.NotificationCleanupService.getConfiguredRetentionDays();

        return Response.ok().entity(Json.createObjectBuilder()
                .add("workflow_email_enabled", wfEmail)
                .add("item_notify_email_enabled", itemEmail)
                .add("notification_retention_days", retentionDays)
                .add("smtp_configured", EmailUtil.isSmtpConfigured())
                .build()).build();
    }

    /**
     * Updates centralized notification and email policy configuration (Admin only).
     */
    @POST
    @Path("config_notification")
    public Response saveConfigNotification(
            @FormParam("workflow_email_enabled") Boolean workflowEmailEnabled,
            @FormParam("item_notify_email_enabled") Boolean itemNotifyEmailEnabled,
            @FormParam("notification_retention_days") String retentionDaysStr) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        checkNotApiKeyForSensitiveAction();

        ConfigDao configDao = new ConfigDao();
        if (workflowEmailEnabled != null) {
            configDao.update(ConfigType.WORKFLOW_EMAIL_ENABLED, String.valueOf(workflowEmailEnabled));
        }
        if (itemNotifyEmailEnabled != null) {
            configDao.update(ConfigType.ITEM_NOTIFY_EMAIL_ENABLED, String.valueOf(itemNotifyEmailEnabled));
        }
        if (retentionDaysStr != null && !retentionDaysStr.trim().isEmpty()) {
            int days;
            try {
                days = Integer.parseInt(retentionDaysStr.trim());
            } catch (NumberFormatException e) {
                throw new ClientException("ValidationError", "notification_retention_days must be an integer");
            }
            if (days < 0 || days > com.sismics.docs.core.service.NotificationCleanupService.MAX_RETENTION_DAYS) {
                throw new ClientException("ValidationError",
                        "notification_retention_days must be between 0 and "
                                + com.sismics.docs.core.service.NotificationCleanupService.MAX_RETENTION_DAYS);
            }
            configDao.update(ConfigType.NOTIFICATION_RETENTION_DAYS, String.valueOf(days));
        }

        return getConfigNotification();
    }

    /**
     * Configure global workflow webhook security policy (Admin only).
     */
    @POST
    @Path("config_webhook")
    public Response configWebhook(@FormParam("allow_loopback") Boolean allowLoopback) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        if (allowLoopback != null) {
            new ConfigDao().update(ConfigType.WEBHOOK_ALLOW_LOOPBACK, String.valueOf(allowLoopback));
        }
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("webhook_allow_loopback", ConfigUtil.getConfigBooleanValue(ConfigType.WEBHOOK_ALLOW_LOOPBACK, false))
                .build()).build();
    }

    /**
     * Returns configuration for unauthenticated intranet pending_count access (Admin only).
     */
    @GET
    @Path("config_pending_count_intranet")
    public Response getConfigPendingCountIntranet() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        return Response.ok().entity(Json.createObjectBuilder()
                .add("enabled", ConfigUtil.isPendingCountIntranetEnabled())
                .add("cidrs", ConfigUtil.getPendingCountIntranetCidrs())
                .add("suggested_cidrs", com.sismics.docs.core.util.IntranetCidrUtil.DEFAULT_SUGGESTED_CIDRS)
                .build()).build();
    }

    /**
     * Updates configuration for unauthenticated intranet pending_count access (Admin only).
     */
    @POST
    @Path("config_pending_count_intranet")
    public Response updateConfigPendingCountIntranet(
            @FormParam("enabled") Boolean enabled,
            @FormParam("cidrs") String cidrs) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        String normalizedCidrs;
        try {
            normalizedCidrs = com.sismics.docs.core.util.IntranetCidrUtil.normalizeAllowlist(cidrs);
        } catch (IllegalArgumentException e) {
            throw new ClientException("ValidationError", e.getMessage());
        }

        boolean nextEnabled = Boolean.TRUE.equals(enabled);
        if (nextEnabled && normalizedCidrs.isEmpty()) {
            throw new ClientException("ValidationError",
                    "CIDR allowlist is required when intranet pending_count access is enabled");
        }

        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.PENDING_COUNT_INTRANET_ENABLED, String.valueOf(nextEnabled));
        configDao.update(ConfigType.PENDING_COUNT_INTRANET_CIDRS, normalizedCidrs);
        ConfigUtil.resetCache();

        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("enabled", nextEnabled)
                .add("cidrs", normalizedCidrs)
                .add("suggested_cidrs", com.sismics.docs.core.util.IntranetCidrUtil.DEFAULT_SUGGESTED_CIDRS)
                .build()).build();
    }

    /**
     * Send a test email to verify SMTP configuration.
     *
     * @param to Target email address
     * @param hostname Hostname (optional override)
     * @param portStr Port (optional override)
     * @param security Security mode (optional override)
     * @param username Username (optional override)
     * @param password Password (optional override)
     * @param from From address (optional override)
     * @param fromName From name (optional override)
     * @return Response
     */
    @POST
    @Path("test_smtp")
    public Response testSmtp(@FormParam("to") String to,
                             @FormParam("hostname") String hostname,
                             @FormParam("port") String portStr,
                             @FormParam("security") String security,
                             @FormParam("username") String username,
                             @FormParam("password") String password,
                             @FormParam("from") String from,
                             @FormParam("from_name") String fromName) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ValidationUtil.validateEmail(to, "to");
        Integer port = null;
        if (!Strings.isNullOrEmpty(portStr)) {
            port = ValidationUtil.validateInteger(portStr, "port");
        }

        try {
            EmailUtil.sendTestEmail(to, hostname, port, security, username, password, from, fromName);
            return Response.ok().entity(Json.createObjectBuilder().add("status", "ok").build()).build();
        } catch (Exception e) {
            String errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            if (e.getCause() != null && e.getCause().getMessage() != null && !errorMsg.contains(e.getCause().getMessage())) {
                errorMsg += " (" + e.getCause().getMessage() + ")";
            }
            JsonObjectBuilder resp = Json.createObjectBuilder();
            resp.add("status", "error");
            resp.add("message", errorMsg);
            return Response.status(Response.Status.BAD_REQUEST).entity(resp.build()).build();
        }
    }

    /**
     * Get the inbox configuration.
     *
     * @api {get} /app/config_inbox Get the inbox scanning configuration
     * @apiName GetAppConfigInbox
     * @apiGroup App
     * @apiSuccess {Boolean} enabled True if the inbox scanning is enabled
     * @apiSuccess {String} hostname IMAP hostname
     * @apiSuccess {String} port IMAP port
     * @apiSuccess {String} username IMAP username
     * @apiSuccess {String} password IMAP password
     * @apiSuccess {String} folder IMAP folder
     * @apiSuccess {String} tag Tag for created documents
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @GET
    @Path("config_inbox")
    public Response getConfigInbox() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigDao configDao = new ConfigDao();
        Boolean enabled = ConfigUtil.getConfigBooleanValue(ConfigType.INBOX_ENABLED);
        Boolean autoTags = ConfigUtil.getConfigBooleanValue(ConfigType.INBOX_AUTOMATIC_TAGS);
        Boolean deleteImported = ConfigUtil.getConfigBooleanValue(ConfigType.INBOX_DELETE_IMPORTED);
        Config hostnameConfig = configDao.getById(ConfigType.INBOX_HOSTNAME);
        Config portConfig = configDao.getById(ConfigType.INBOX_PORT);
        Boolean starttls = ConfigUtil.getConfigBooleanValue(ConfigType.INBOX_STARTTLS);
        Config usernameConfig = configDao.getById(ConfigType.INBOX_USERNAME);
        Config passwordConfig = configDao.getById(ConfigType.INBOX_PASSWORD);
        Config folderConfig = configDao.getById(ConfigType.INBOX_FOLDER);
        Config tagConfig = configDao.getById(ConfigType.INBOX_TAG);
        JsonObjectBuilder response = Json.createObjectBuilder();

        response.add("enabled", enabled);
        response.add("autoTagsEnabled", autoTags);
        response.add("deleteImported", deleteImported);
        if (hostnameConfig == null) {
            response.addNull("hostname");
        } else {
            response.add("hostname", hostnameConfig.getValue());
        }
        if (portConfig == null) {
            response.addNull("port");
        } else {
            response.add("port", Integer.valueOf(portConfig.getValue()));
        }
        response.add("starttls", starttls);
        if (usernameConfig == null) {
            response.addNull("username");
        } else {
            response.add("username", usernameConfig.getValue());
        }
        if (passwordConfig == null) {
            response.addNull("password");
        } else {
            response.add("password", passwordConfig.getValue());
        }
        if (folderConfig == null) {
            response.addNull("folder");
        } else {
            response.add("folder", folderConfig.getValue());
        }
        if (tagConfig == null) {
            response.addNull("tag");
        } else {
            response.add("tag", tagConfig.getValue());
        }

        // Informations about the last synchronization
        InboxService inboxService = AppContext.getInstance().getInboxService();
        JsonObjectBuilder lastSync = Json.createObjectBuilder();
        if (inboxService.getLastSyncDate() == null) {
            lastSync.addNull("date");
        } else {
            lastSync.add("date", inboxService.getLastSyncDate().getTime());
        }
        lastSync.add("error", JsonUtil.nullable(inboxService.getLastSyncError()));
        lastSync.add("count", inboxService.getLastSyncMessageCount());
        response.add("last_sync", lastSync);

        return Response.ok().entity(response.build()).build();
    }

    /**
     * Configure the inbox.
     *
     * @api {post} /app/config_inbox Configure the inbox scanning
     * @apiName PostAppConfigInbox
     * @apiGroup App
     * @apiParam {Boolean} enabled True if the inbox scanning is enabled
     * @apiParam {Boolean} autoTagsEnabled If true automatically add tags to document (prefixed by #)
     * @apiParam {Boolean} deleteImported If true delete message from mailbox after import
     * @apiParam {String} hostname IMAP hostname
     * @apiParam {Integer} port IMAP port
     * @apiParam {String} username IMAP username
     * @apiParam {String} password IMAP password
     * @apiParam {String} folder IMAP folder
     * @apiParam {String} tag Tag for created documents
     * @apiError (client) ForbiddenError Access denied
     * @apiError (client) ValidationError Validation error
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param enabled True if the inbox scanning is enabled
     * @param hostname IMAP hostname
     * @param portStr IMAP port
     * @param username IMAP username
     * @param password IMAP password
     * @param folder IMAP folder
     * @param tag Tag for created documents
     * @return Response
     */
    @POST
    @Path("config_inbox")
    public Response configInbox(@FormParam("enabled") Boolean enabled,
                                @FormParam("autoTagsEnabled") Boolean autoTagsEnabled,
                                @FormParam("deleteImported") Boolean deleteImported,
                                @FormParam("hostname") String hostname,
                                @FormParam("port") String portStr,
                                @FormParam("starttls") Boolean starttls,
                                @FormParam("username") String username,
                                @FormParam("password") String password,
                                @FormParam("folder") String folder,
                                @FormParam("tag") String tag) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        ValidationUtil.validateRequired(enabled, "enabled");
        ValidationUtil.validateRequired(autoTagsEnabled, "autoTagsEnabled");
        ValidationUtil.validateRequired(deleteImported, "deleteImported");
        if (!Strings.isNullOrEmpty(portStr)) {
            ValidationUtil.validateInteger(portStr, "port");
        }
        ValidationUtil.validateRequired(starttls, "starttls");

        // Just update the changed configuration
        ConfigDao configDao = new ConfigDao();
        configDao.update(ConfigType.INBOX_ENABLED, enabled.toString());
        configDao.update(ConfigType.INBOX_AUTOMATIC_TAGS, autoTagsEnabled.toString());
        configDao.update(ConfigType.INBOX_DELETE_IMPORTED, deleteImported.toString());
        if (!Strings.isNullOrEmpty(hostname)) {
            configDao.update(ConfigType.INBOX_HOSTNAME, hostname);
        }
        if (!Strings.isNullOrEmpty(portStr)) {
            configDao.update(ConfigType.INBOX_PORT, portStr);
        }
        configDao.update(ConfigType.INBOX_STARTTLS, starttls.toString());
        if (!Strings.isNullOrEmpty(username)) {
            configDao.update(ConfigType.INBOX_USERNAME, username);
        }
        if (!Strings.isNullOrEmpty(password)) {
            configDao.update(ConfigType.INBOX_PASSWORD, password);
        }
        if (!Strings.isNullOrEmpty(folder)) {
            configDao.update(ConfigType.INBOX_FOLDER, folder);
        }
        if (!Strings.isNullOrEmpty(tag)) {
            configDao.update(ConfigType.INBOX_TAG, tag);
        }

        return Response.ok().build();
    }

    /**
     * Test the inbox.
     *
     * @api {post} /app/test_inbox Test the inbox scanning
     * @apiName PostAppTestInbox
     * @apiGroup App
     * @apiSuccess {Number} Number of unread emails in the inbox
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @POST
    @Path("test_inbox")
    public Response testInbox() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        return Response.ok().entity(Json.createObjectBuilder()
                .add("count", AppContext.getInstance().getInboxService().testInbox())
                .build()).build();
    }

    /**
     * Retrieve the application logs.
     *
     * @api {get} /app/log Get application logs
     * @apiName GetAppLog
     * @apiGroup App
     * @apiParam {String="FATAL","ERROR","WARN","INFO","DEBUG"} level Minimum log level
     * @apiParam {String} tag Filter on this logger tag
     * @apiParam {String} message Filter on this message
     * @apiParam {Number} limit Total number of logs to return
     * @apiParam {Number} offset Start at this index
     * @apiSuccess {String} total Total number of logs
     * @apiSuccess {Object[]} logs List of logs
     * @apiSuccess {String} logs.date Date
     * @apiSuccess {String} logs.level Level
     * @apiSuccess {String} logs.tag Tag
     * @apiSuccess {String} logs.message Message
     * @apiError (client) ForbiddenError Access denied
     * @apiError (server) ServerError MEMORY appender not configured
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @param minLevel Filter on logging level
     * @param tag Filter on logger name / tag
     * @param message Filter on message
     * @param limit Page limit
     * @param offset Page offset
     * @return Response
     */
    @GET
    @Path("log")
    public Response log(
            @QueryParam("level") String minLevel,
            @QueryParam("tag") String tag,
            @QueryParam("message") String message,
            @QueryParam("limit") Integer limit,
            @QueryParam("offset") Integer offset) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        // Get the memory appender
        org.apache.log4j.Logger logger = org.apache.log4j.Logger.getRootLogger();
        Appender appender = logger.getAppender("MEMORY");
        if (!(appender instanceof MemoryAppender)) {
            throw new ServerException("ServerError", "MEMORY appender not configured");
        }
        MemoryAppender memoryAppender = (MemoryAppender) appender;

        // Find the logs
        LogCriteria logCriteria = new LogCriteria()
                .setMinLevel(Level.toLevel(StringUtils.stripToNull(minLevel)))
                .setTag(StringUtils.stripToNull(tag))
                .setMessage(StringUtils.stripToNull(message));

        PaginatedList<LogEntry> paginatedList = PaginatedLists.create(limit, offset);
        memoryAppender.find(logCriteria, paginatedList);
        JsonArrayBuilder logs = Json.createArrayBuilder();
        for (LogEntry logEntry : paginatedList.getResultList()) {
            logs.add(Json.createObjectBuilder()
                    .add("date", logEntry.getTimestamp())
                    .add("level", logEntry.getLevel().toString())
                    .add("tag", logEntry.getTag())
                    .add("message", logEntry.getMessage()));
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("total", paginatedList.getResultCount())
                .add("logs", logs);

        return Response.ok().entity(response.build()).build();
    }

    /**
     * Destroy and rebuild the search index.
     *
     * @api {post} /app/batch/reindex Rebuild the search index
     * @apiName PostAppBatchReindex
     * @apiGroup App
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (server) IndexingError Error rebuilding the index
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @POST
    @Path("batch/reindex")
    public Response batchReindex(@FormParam("ocr_mode") String ocrModeStr) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        RebuildIndexAsyncEvent.OcrMode ocrMode = RebuildIndexAsyncEvent.OcrMode.fromString(ocrModeStr);
        boolean started = com.sismics.docs.core.util.indexing.ReindexProgress.tryQueue(ocrMode);
        if (started) {
            RebuildIndexAsyncEvent rebuildIndexAsyncEvent = new RebuildIndexAsyncEvent(ocrMode);
            ThreadLocalContext.get().addAsyncEvent(rebuildIndexAsyncEvent);
        }

        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", started ? "ok" : "already_running")
                .add("progress", com.sismics.docs.core.util.indexing.ReindexProgress.toJson());
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Triggers batch regeneration of _web and _thumb preview images for selected file types.
     */
    @POST
    @Path("batch/rebuild_previews")
    public Response batchRebuildPreviews(@FormParam("types") String typesCsv) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        java.util.Set<String> types = com.sismics.docs.core.util.indexing.PreviewRebuildService.normalizeTypes(typesCsv);
        ConfigUtil.OnlyOfficeConfig ooCfg = ConfigUtil.getOnlyOfficeConfig();
        String ooCallbackBase = resolveOnlyOfficeCallbackBaseUrl(ooCfg);
        boolean started = com.sismics.docs.core.util.indexing.PreviewRebuildService.tryStart(types, ooCallbackBase);
        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", started ? "ok" : "already_running")
                .add("progress", com.sismics.docs.core.util.indexing.PreviewRebuildService.toJson())
                .build()).build();
    }

    /**
     * Returns progress of batch preview/thumbnail regeneration.
     */
    @GET
    @Path("batch/rebuild_previews/status")
    public Response batchRebuildPreviewsStatus() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);
        return Response.ok().entity(com.sismics.docs.core.util.indexing.PreviewRebuildService.toJson()).build();
    }

    /**
     * Returns the current status and progress of search index rebuilding.
     *
     * @api {get} /app/batch/reindex/status Get index rebuild progress
     * @apiName GetAppBatchReindexStatus
     * @apiGroup App
     * @apiPermission admin
     *
     * @return Response
     */
    @GET
    @Path("batch/reindex/status")
    public Response batchReindexStatus() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        return Response.ok().entity(com.sismics.docs.core.util.indexing.ReindexProgress.toJson()).build();
    }

    /**
     * Returns the runtime Software Bill of Materials (SBOM).
     *
     * @api {get} /app/sbom Get runtime SBOM
     * @apiName GetAppSbom
     * @apiGroup App
     * @apiPermission admin
     *
     * @return Response
     */
    @GET
    @Path("sbom")
    public Response sbom(@QueryParam("refresh") boolean refresh) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        jakarta.servlet.ServletContext servletContext = request != null ? request.getServletContext() : null;
        return Response.ok().entity(com.sismics.docs.rest.util.SbomService.getSbomJson(servletContext, refresh)).build();
    }

    /**
     * Exports the runtime SBOM as CycloneDX 1.5 JSON or CSV.
     *
     * @api {get} /app/sbom/export Export runtime SBOM
     * @apiName GetAppSbomExport
     * @apiGroup App
     * @apiParam {String="cyclonedx","csv"} [format="cyclonedx"] Export format
     * @apiPermission admin
     *
     * @param format Export format
     * @return Response
     */
    @GET
    @Path("sbom/export")
    public Response exportSbom(@QueryParam("format") String format) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        jakarta.servlet.ServletContext servletContext = request != null ? request.getServletContext() : null;
        if ("csv".equalsIgnoreCase(format)) {
            String csv = com.sismics.docs.rest.util.SbomService.exportCsv(servletContext);
            return Response.ok(csv, "text/csv; charset=UTF-8")
                    .header("Content-Disposition", "attachment; filename=\"sbom.csv\"")
                    .build();
        }
        String cdx = com.sismics.docs.rest.util.SbomService.exportCycloneDxJson(servletContext);
        return Response.ok(cdx, "application/vnd.cyclonedx+json; charset=UTF-8")
                .header("Content-Disposition", "attachment; filename=\"sbom-cyclonedx.json\"")
                .build();
    }

    /**
     * Scans for DB/storage integrity mismatches (orphaned historical versions, missing physical files,
     * and orphaned disk files under storage/). Read-only, ADMIN only.
     */
    @GET
    @Path("integrity/scan")
    public Response integrityScan() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        com.sismics.docs.core.service.StorageIntegrityService service = new com.sismics.docs.core.service.StorageIntegrityService();
        com.sismics.docs.core.service.StorageIntegrityService.ScanResult scan = service.scan();

        JsonArrayBuilder orphanedVersionsArr = Json.createArrayBuilder();
        for (com.sismics.docs.core.service.StorageIntegrityService.DbFileIssue item : scan.orphanedVersions) {
            orphanedVersionsArr.add(buildDbFileIssueJson(item));
        }

        JsonArrayBuilder missingFilesArr = Json.createArrayBuilder();
        for (com.sismics.docs.core.service.StorageIntegrityService.DbFileIssue item : scan.missingFiles) {
            missingFilesArr.add(buildDbFileIssueJson(item));
        }

        JsonArrayBuilder orphanedDiskArr = Json.createArrayBuilder();
        for (com.sismics.docs.core.service.StorageIntegrityService.DiskOrphanIssue item : scan.orphanedDiskFiles) {
            orphanedDiskArr.add(Json.createObjectBuilder()
                    .add("relative_path", item.relativePath)
                    .add("size", item.size)
                    .add("last_modified", item.lastModified));
        }

        return Response.ok().entity(Json.createObjectBuilder()
                .add("scanned_at", scan.scannedAt)
                .add("total_db_files", scan.totalDbFiles)
                .add("orphaned_versions", orphanedVersionsArr)
                .add("missing_files", missingFilesArr)
                .add("orphaned_disk_files", orphanedDiskArr)
                .add("orphaned_disk_bytes", scan.orphanedDiskBytes)
                .build()).build();
    }

    /**
     * Permanently cleans explicitly selected mismatched DB file records and/or orphaned disk files.
     * ADMIN only.
     */
    @POST
    @Path("integrity/clean")
    public Response integrityClean(
            @FormParam("file_ids") List<String> fileIds,
            @FormParam("disk_paths") List<String> diskPaths) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        com.sismics.docs.core.service.StorageIntegrityService service = new com.sismics.docs.core.service.StorageIntegrityService();
        com.sismics.docs.core.service.StorageIntegrityService.CleanResult result = service.clean(fileIds, diskPaths, principal.getId());

        return Response.ok().entity(Json.createObjectBuilder()
                .add("status", "ok")
                .add("cleaned_db_files", result.cleanedDbFiles)
                .add("cleaned_disk_files", result.cleanedDiskFiles)
                .add("reclaimed_bytes", result.reclaimedBytes)
                .add("skipped", result.skipped)
                .build()).build();
    }

    private JsonObjectBuilder buildDbFileIssueJson(com.sismics.docs.core.service.StorageIntegrityService.DbFileIssue item) {
        JsonObjectBuilder obj = Json.createObjectBuilder()
                .add("file_id", item.fileId)
                .add("file_name", JsonUtil.nullable(item.fileName))
                .add("user_id", JsonUtil.nullable(item.userId))
                .add("username", JsonUtil.nullable(item.username))
                .add("latest_version", item.latestVersion)
                .add("size", item.size)
                .add("create_date", item.createDate)
                .add("disk_exists", item.diskExists)
                .add("expected_path", JsonUtil.nullable(item.expectedPath));
        if (item.documentId != null) {
            obj.add("document_id", item.documentId);
        }
        if (item.documentTitle != null) {
            obj.add("document_title", item.documentTitle);
        }
        if (item.version != null) {
            obj.add("version", item.version);
        }
        if (item.versionLabel != null) {
            obj.add("version_label", item.versionLabel);
        }
        return obj;
    }

    /**
     * Clean storage.
     *
     * @api {post} /app/batch/clean_storage Clean the file and DB storage
     * @apiName PostAppBatchCleanStorage
     * @apiGroup App
     * @apiSuccess {String} status Status OK
     * @apiError (client) ForbiddenError Access denied
     * @apiError (server) FileError Error deleting orphan files
     * @apiPermission admin
     * @apiVersion 1.5.0
     *
     * @return Response
     */
    @POST
    @Path("batch/clean_storage")
    public Response batchCleanStorage() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        // Get all files
        FileDao fileDao = new FileDao();
        List<File> fileList = fileDao.findAll(0, Integer.MAX_VALUE);
        Map<String, File> fileMap = new HashMap<>();
        for (File file : fileList) {
            fileMap.put(file.getId(), file);
            try (DirectoryStream<java.nio.file.Path> storedFileList = Files.newDirectoryStream(DirectoryUtil.getStorageDirectory(file))) {
                for (java.nio.file.Path storedFile : storedFileList) {
                    String fileName = storedFile.getFileName().toString();
                    String[] fileNameArray = fileName.split("_");
                    if (!fileMap.containsKey(fileNameArray[0])) {
                        log.info("Deleting orphan files at this location: {}", storedFile);
                        Files.delete(storedFile);
                    }
                }
            } catch (IOException e) {
                throw new ServerException("FileError", "Error deleting orphan files", e);
            }
    
        }
        log.info("Checking {} files", fileMap.size());

        // Check if each stored file is valid

        // Hard delete orphan audit logs
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder sb = new StringBuilder("delete from T_AUDIT_LOG al where al.LOG_ID_C in (select al.LOG_ID_C from T_AUDIT_LOG al ");
        sb.append(" left join T_DOCUMENT d on d.DOC_ID_C = al.LOG_IDENTITY_C and d.DOC_DELETEDATE_D is null ");
        sb.append(" left join T_ACL a on a.ACL_ID_C = al.LOG_IDENTITY_C and a.ACL_DELETEDATE_D is null ");
        sb.append(" left join T_COMMENT c on c.COM_ID_C = al.LOG_IDENTITY_C and c.COM_DELETEDATE_D is null ");
        sb.append(" left join T_FILE f on f.FIL_ID_C = al.LOG_IDENTITY_C and f.FIL_DELETEDATE_D is null ");
        sb.append(" left join T_TAG t on t.TAG_ID_C = al.LOG_IDENTITY_C and t.TAG_DELETEDATE_D is null ");
        sb.append(" left join T_USER u on u.USE_ID_C = al.LOG_IDENTITY_C and u.USE_DELETEDATE_D is null ");
        sb.append(" left join T_GROUP g on g.GRP_ID_C = al.LOG_IDENTITY_C and g.GRP_DELETEDATE_D is null ");
        sb.append(" where d.DOC_ID_C is null and a.ACL_ID_C is null and c.COM_ID_C is null and f.FIL_ID_C is null and t.TAG_ID_C is null and u.USE_ID_C is null and g.GRP_ID_C is null)");
        Query q = em.createNativeQuery(sb.toString());
        log.info("Deleting {} orphan audit logs", q.executeUpdate());

        // Soft delete orphan ACLs
        sb = new StringBuilder("update T_ACL a set ACL_DELETEDATE_D = :dateNow where a.ACL_ID_C in (select a.ACL_ID_C from T_ACL a ");
        sb.append(" left join T_SHARE s on s.SHA_ID_C = a.ACL_TARGETID_C ");
        sb.append(" left join T_USER u on u.USE_ID_C = a.ACL_TARGETID_C ");
        sb.append(" left join T_GROUP g on g.GRP_ID_C = a.ACL_TARGETID_C ");
        sb.append(" left join T_DOCUMENT d on d.DOC_ID_C = a.ACL_SOURCEID_C ");
        sb.append(" left join T_TAG t on t.TAG_ID_C = a.ACL_SOURCEID_C ");
        sb.append(" where s.SHA_ID_C is null and u.USE_ID_C is null and g.GRP_ID_C is null or d.DOC_ID_C is null and t.TAG_ID_C is null)");
        q = em.createNativeQuery(sb.toString());
        q.setParameter("dateNow", new Date());
        log.info("Deleting {} orphan ACLs", q.executeUpdate());

        // Soft delete orphan comments
        q = em.createNativeQuery("update T_COMMENT set COM_DELETEDATE_D = :dateNow where COM_ID_C in (select c.COM_ID_C from T_COMMENT c left join T_DOCUMENT d on d.DOC_ID_C = c.COM_IDDOC_C and d.DOC_DELETEDATE_D is null where d.DOC_ID_C is null)");
        q.setParameter("dateNow", new Date());
        log.info("Deleting {} orphan comments", q.executeUpdate());

        // Soft delete orphan document tag links
        q = em.createNativeQuery("update T_DOCUMENT_TAG set DOT_DELETEDATE_D = :dateNow where DOT_ID_C in (select dt.DOT_ID_C from T_DOCUMENT_TAG dt left join T_DOCUMENT d on dt.DOT_IDDOCUMENT_C = d.DOC_ID_C and d.DOC_DELETEDATE_D is null left join T_TAG t on t.TAG_ID_C = dt.DOT_IDTAG_C and t.TAG_DELETEDATE_D is null where d.DOC_ID_C is null or t.TAG_ID_C is null)");
        q.setParameter("dateNow", new Date());
        log.info("Deleting {} orphan document tag links", q.executeUpdate());

        // Soft delete orphan shares
        q = em.createNativeQuery("update T_SHARE set SHA_DELETEDATE_D = :dateNow where SHA_ID_C in (select s.SHA_ID_C from T_SHARE s left join T_ACL a on a.ACL_TARGETID_C = s.SHA_ID_C and a.ACL_DELETEDATE_D is null where a.ACL_ID_C is null)");
        q.setParameter("dateNow", new Date());
        log.info("Deleting {} orphan shares", q.executeUpdate());

        // Soft delete orphan tags
        q = em.createNativeQuery("update T_TAG set TAG_DELETEDATE_D = :dateNow where TAG_ID_C in (select t.TAG_ID_C from T_TAG t left join T_USER u on u.USE_ID_C = t.TAG_IDUSER_C and u.USE_DELETEDATE_D is null where u.USE_ID_C is null)");
        q.setParameter("dateNow", new Date());
        log.info("Deleting {} orphan tags", q.executeUpdate());

        // Soft delete orphan documents
        q = em.createNativeQuery("update T_DOCUMENT set DOC_DELETEDATE_D = :dateNow where DOC_ID_C in (select d.DOC_ID_C from T_DOCUMENT d left join T_USER u on u.USE_ID_C = d.DOC_IDUSER_C and u.USE_DELETEDATE_D is null where u.USE_ID_C is null)");
        q.setParameter("dateNow", new Date());
        log.info("Deleting {} orphan documents", q.executeUpdate());

        // Soft delete orphan files
        q = em.createNativeQuery("update T_FILE set FIL_DELETEDATE_D = :dateNow where FIL_ID_C in (select f.FIL_ID_C from T_FILE f left join T_USER u on u.USE_ID_C = f.FIL_IDUSER_C and u.USE_DELETEDATE_D is null where u.USE_ID_C is null)");
        q.setParameter("dateNow", new Date());
        log.info("Deleting {} orphan files", q.executeUpdate());

        // Hard delete softly deleted data (preserve soft-deleted Trash items when file.delete is false)
        if (ConfigUtil.isFileDelete()) {
            log.info("Deleting {} soft deleted document tag links", em.createQuery("delete DocumentTag where deleteDate is not null").executeUpdate());
            log.info("Deleting {} soft deleted ACLs", em.createQuery("delete Acl where deleteDate is not null").executeUpdate());
            log.info("Deleting {} soft deleted shares", em.createQuery("delete Share where deleteDate is not null").executeUpdate());
            log.info("Deleting {} soft deleted tags", em.createQuery("delete Tag where deleteDate is not null").executeUpdate());
            log.info("Deleting {} soft deleted comments", em.createQuery("delete Comment where deleteDate is not null").executeUpdate());
            log.info("Deleting {} soft deleted files", em.createQuery("delete File where deleteDate is not null").executeUpdate());
            log.info("Deleting {} soft deleted documents", em.createQuery("delete Document where deleteDate is not null").executeUpdate());
        } else {
            Date epochZero = new Date(0L);
            log.info("Deleting {} purged document tag links", em.createQuery("delete DocumentTag where deleteDate is not null and deleteDate <= :epochZero").setParameter("epochZero", epochZero).executeUpdate());
            log.info("Deleting {} purged ACLs", em.createQuery("delete Acl where deleteDate is not null and deleteDate <= :epochZero").setParameter("epochZero", epochZero).executeUpdate());
            log.info("Deleting {} soft deleted shares", em.createQuery("delete Share where deleteDate is not null").executeUpdate());
            log.info("Deleting {} soft deleted tags", em.createQuery("delete Tag where deleteDate is not null").executeUpdate());
            log.info("Deleting {} purged comments", em.createQuery("delete Comment where deleteDate is not null and deleteDate <= :epochZero").setParameter("epochZero", epochZero).executeUpdate());
            log.info("Deleting {} purged files", em.createQuery("delete File where deleteDate is not null and deleteDate <= :epochZero").setParameter("epochZero", epochZero).executeUpdate());
            log.info("Deleting {} purged documents", em.createQuery("delete Document where deleteDate is not null and deleteDate <= :epochZero").setParameter("epochZero", epochZero).executeUpdate());
        }
        log.info("Deleting {} soft deleted users", em.createQuery("delete User where deleteDate is not null").executeUpdate());
        log.info("Deleting {} soft deleted groups", em.createQuery("delete Group where deleteDate is not null").executeUpdate());

        // Always return OK
        JsonObjectBuilder response = Json.createObjectBuilder()
                .add("status", "ok");
        return Response.ok().entity(response.build()).build();
    }

    /**
     * Get the LDAP authentication configuration.
     *
     * @api {get} /app/config_ldap Get the LDAP authentication configuration
     * @apiName GetAppConfigLdap
     * @apiGroup App
     * @apiSuccess {Boolean} enabled LDAP authentication enabled
     * @apiSuccess {String} host LDAP server host
     * @apiSuccess {Integer} port LDAP server port
     * @apiSuccess {String} admin_dn Admin DN
     * @apiSuccess {String} admin_password Admin password
     * @apiSuccess {String} base_dn Base DN
     * @apiSuccess {String} filter LDAP filter
     * @apiSuccess {String} default_email LDAP default email
     * @apiSuccess {Integer} default_storage LDAP default storage
     * @apiError (client) ForbiddenError Access denied
     * @apiPermission admin
     * @apiVersion 1.9.0
     *
     * @return Response
     */
    @GET
    @Path("config_ldap")
    public Response getConfigLdap() {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        LdapConfigDao ldapConfigDao = new LdapConfigDao();
        List<LdapConfig> serverList = ldapConfigDao.findAll();
        GroupDao groupDao = new GroupDao();
        JsonArrayBuilder serversJson = Json.createArrayBuilder();

        for (LdapConfig cfg : serverList) {
            String sGroupId = Strings.nullToEmpty(cfg.getDefaultGroup());
            if (!sGroupId.isEmpty() && groupDao.getActiveById(sGroupId) == null) {
                sGroupId = "";
            }
            serversJson.add(Json.createObjectBuilder()
                    .add("id", cfg.getId())
                    .add("name", Strings.nullToEmpty(cfg.getName()))
                    .add("order", cfg.getOrder() != null ? cfg.getOrder() : 0)
                    .add("enabled", cfg.isEnabled())
                    .add("host", Strings.nullToEmpty(cfg.getHost()))
                    .add("port", cfg.getPort() != null ? cfg.getPort() : 389)
                    .add("usessl", cfg.isUseSsl())
                    .add("usestarttls", cfg.isUseStartTls())
                    .add("trust_self_signed", cfg.isTrustSelfSigned())
                    .add("admin_dn", Strings.nullToEmpty(cfg.getAdminDn()))
                    .add("admin_password", Strings.nullToEmpty(cfg.getAdminPassword()))
                    .add("base_dn", Strings.nullToEmpty(cfg.getBaseDn()))
                    .add("filter", Strings.nullToEmpty(cfg.getFilter()))
                    .add("default_email", Strings.nullToEmpty(cfg.getDefaultEmail()))
                    .add("default_storage", cfg.getDefaultStorage() != null ? cfg.getDefaultStorage() : 100000000L)
                    .add("default_groupmembership", Strings.nullToEmpty(cfg.getDefaultGroupMembership()))
                    .add("group_sync_mode", Strings.isNullOrEmpty(cfg.getGroupSyncMode()) ? "FIRST_LOGIN" : cfg.getGroupSyncMode())
                    .add("default_name_attribute", Strings.isNullOrEmpty(cfg.getDefaultNameAttribute()) ? "cn" : cfg.getDefaultNameAttribute())
                    .add("default_group", sGroupId));
        }

        JsonObjectBuilder response = Json.createObjectBuilder();
        if (!serverList.isEmpty()) {
            LdapConfig primary = serverList.stream()
                    .filter(LdapConfig::isEnabled)
                    .findFirst()
                    .orElse(serverList.get(0));
            boolean anyEnabled = serverList.stream().anyMatch(LdapConfig::isEnabled);
            String sGroupId = Strings.nullToEmpty(primary.getDefaultGroup());
            if (!sGroupId.isEmpty() && groupDao.getActiveById(sGroupId) == null) {
                sGroupId = "";
            }
            response.add("enabled", anyEnabled)
                    .add("host", Strings.nullToEmpty(primary.getHost()))
                    .add("port", primary.getPort() != null ? primary.getPort() : 389)
                    .add("usessl", primary.isUseSsl())
                    .add("usestarttls", primary.isUseStartTls())
                    .add("trust_self_signed", primary.isTrustSelfSigned())
                    .add("admin_dn", Strings.nullToEmpty(primary.getAdminDn()))
                    .add("admin_password", Strings.nullToEmpty(primary.getAdminPassword()))
                    .add("base_dn", Strings.nullToEmpty(primary.getBaseDn()))
                    .add("filter", Strings.nullToEmpty(primary.getFilter()))
                    .add("default_email", Strings.nullToEmpty(primary.getDefaultEmail()))
                    .add("default_storage", primary.getDefaultStorage() != null ? primary.getDefaultStorage() : 100000000L)
                    .add("default_groupmembership", Strings.nullToEmpty(primary.getDefaultGroupMembership()))
                    .add("group_sync_mode", Strings.isNullOrEmpty(primary.getGroupSyncMode()) ? "FIRST_LOGIN" : primary.getGroupSyncMode())
                    .add("default_name_attribute", Strings.isNullOrEmpty(primary.getDefaultNameAttribute()) ? "cn" : primary.getDefaultNameAttribute())
                    .add("default_group", sGroupId);
        } else {
            ConfigDao configDao = new ConfigDao();
            Config enabled = configDao.getById(ConfigType.LDAP_ENABLED);
            if (enabled != null && Boolean.parseBoolean(enabled.getValue())) {
                String sGroupID = ConfigUtil.getConfigStringValue(ConfigType.LDAP_DEFAULT_GROUP);
                com.sismics.docs.core.model.jpa.Group aGroup = groupDao.getActiveById(sGroupID);
                if (aGroup == null) {
                    sGroupID = "";
                }
                Config nameAttrCfg = configDao.getById(ConfigType.LDAP_DEFAULT_NAMEATTRIBUTE);
                String nameAttr = (nameAttrCfg != null && !Strings.isNullOrEmpty(nameAttrCfg.getValue())) ? nameAttrCfg.getValue() : "cn";
                response.add("enabled", true)
                        .add("host", ConfigUtil.getConfigStringValue(ConfigType.LDAP_HOST))
                        .add("port", ConfigUtil.getConfigIntegerValue(ConfigType.LDAP_PORT))
                        .add("usessl", ConfigUtil.getConfigBooleanValue(ConfigType.LDAP_USESSL))
                        .add("usestarttls", ConfigUtil.getConfigBooleanValue(ConfigType.LDAP_USESTARTTLS, false))
                        .add("trust_self_signed", ConfigUtil.getConfigBooleanValue(ConfigType.LDAP_TRUST_SELF_SIGNED, true))
                        .add("admin_dn", ConfigUtil.getConfigStringValue(ConfigType.LDAP_ADMIN_DN))
                        .add("admin_password", ConfigUtil.getConfigStringValue(ConfigType.LDAP_ADMIN_PASSWORD))
                        .add("base_dn", ConfigUtil.getConfigStringValue(ConfigType.LDAP_BASE_DN))
                        .add("filter", ConfigUtil.getConfigStringValue(ConfigType.LDAP_FILTER))
                        .add("default_email", ConfigUtil.getConfigStringValue(ConfigType.LDAP_DEFAULT_EMAIL))
                        .add("default_storage", ConfigUtil.getConfigLongValue(ConfigType.LDAP_DEFAULT_STORAGE))
                        .add("default_groupmembership", ConfigUtil.getConfigStringValue(ConfigType.LDAP_DEFAULT_GROUPMEMBERSHIP))
                        .add("group_sync_mode", Strings.isNullOrEmpty(ConfigUtil.getConfigStringValue(ConfigType.LDAP_GROUP_SYNC_MODE))
                                ? "FIRST_LOGIN" : ConfigUtil.getConfigStringValue(ConfigType.LDAP_GROUP_SYNC_MODE))
                        .add("default_name_attribute", nameAttr)
                        .add("default_group", sGroupID);
            } else {
                response.add("enabled", false);
            }
        }
        response.add("servers", serversJson);

        return Response.ok().entity(response.build()).build();
    }

    /**
     * Configure the LDAP authentication (supports multiple LDAP servers via servers_json or single legacy form params).
     */
    @POST
    @Path("config_ldap")
    public Response configLdap(@FormParam("servers_json") String serversJsonStr,
                               @FormParam("enabled") Boolean enabled,
                               @FormParam("name") String name,
                               @FormParam("host") String host,
                               @FormParam("port") String portStr,
                               @FormParam("usessl") Boolean usessl,
                               @FormParam("usestarttls") Boolean usestarttls,
                               @FormParam("trust_self_signed") Boolean trustSelfSigned,
                               @FormParam("admin_dn") String adminDn,
                               @FormParam("admin_password") String adminPassword,
                               @FormParam("base_dn") String baseDn,
                               @FormParam("filter") String filter,
                               @FormParam("default_email") String defaultEmail,
                               @FormParam("default_storage") String defaultStorageStr,
                               @FormParam("default_groupmembership") String defaultGroupMemberShipStr,
                               @FormParam("group_sync_mode") String groupSyncModeStr,
                               @FormParam("default_name_attribute") String defaultNameAttrStr,
                               @FormParam("default_group") String defaultGroupStr) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ConfigDao configDao = new ConfigDao();
        LdapConfigDao ldapConfigDao = new LdapConfigDao();

        if (!Strings.isNullOrEmpty(serversJsonStr)) {
            JsonArray jsonArray;
            try (JsonReader reader = Json.createReader(new StringReader(serversJsonStr))) {
                jsonArray = reader.readArray();
            } catch (Exception e) {
                throw new ClientException("ValidationError", "Invalid servers_json format");
            }

            Set<String> keptIds = new HashSet<>();
            LdapConfig firstEnabled = null;
            LdapConfig firstServer = null;

            for (int i = 0; i < jsonArray.size(); i++) {
                JsonValue val = jsonArray.get(i);
                if (val.getValueType() != JsonValue.ValueType.OBJECT) {
                    continue;
                }
                JsonObject obj = val.asJsonObject();
                String id = obj.containsKey("id") && !obj.isNull("id") ? obj.getString("id") : null;
                boolean srvEnabled = obj.containsKey("enabled") && !obj.isNull("enabled") && obj.getBoolean("enabled");
                String srvName = obj.containsKey("name") && !obj.isNull("name") ? obj.getString("name").trim() : "";
                if (srvName.isEmpty()) {
                    srvName = "LDAP #" + (i + 1);
                }
                String srvHost = obj.containsKey("host") && !obj.isNull("host") ? obj.getString("host").trim() : "";
                String srvPortStr = obj.containsKey("port") && !obj.isNull("port") ? obj.get("port").toString().replace("\"", "") : "389";
                boolean srvSsl = obj.containsKey("usessl") && !obj.isNull("usessl") && obj.getBoolean("usessl");
                boolean srvStartTls = !srvSsl && obj.containsKey("usestarttls") && !obj.isNull("usestarttls") && obj.getBoolean("usestarttls");
                boolean srvTrustSelfSigned = !obj.containsKey("trust_self_signed") || obj.isNull("trust_self_signed") || obj.getBoolean("trust_self_signed");
                String srvAdminDn = obj.containsKey("admin_dn") && !obj.isNull("admin_dn") ? obj.getString("admin_dn").trim() : "";
                String srvAdminPass = obj.containsKey("admin_password") && !obj.isNull("admin_password") ? obj.getString("admin_password") : "";
                String srvBaseDn = obj.containsKey("base_dn") && !obj.isNull("base_dn") ? obj.getString("base_dn").trim() : "";
                String srvFilter = obj.containsKey("filter") && !obj.isNull("filter") ? obj.getString("filter").trim() : "";
                String srvEmail = obj.containsKey("default_email") && !obj.isNull("default_email") ? obj.getString("default_email").trim() : "";
                String srvStorageStr = obj.containsKey("default_storage") && !obj.isNull("default_storage") ? obj.get("default_storage").toString().replace("\"", "") : "100000000";
                String srvGroupAttr = obj.containsKey("default_groupmembership") && !obj.isNull("default_groupmembership") ? obj.getString("default_groupmembership").trim() : "";
                String srvGroupSyncMode = obj.containsKey("group_sync_mode") && !obj.isNull("group_sync_mode") ? obj.getString("group_sync_mode").trim().toUpperCase() : "FIRST_LOGIN";
                if (!"FIRST_LOGIN".equals(srvGroupSyncMode) && !"ADD_ONLY".equals(srvGroupSyncMode) && !"FULL_SYNC".equals(srvGroupSyncMode)) {
                    srvGroupSyncMode = "FIRST_LOGIN";
                }
                String srvNameAttr = obj.containsKey("default_name_attribute") && !obj.isNull("default_name_attribute") ? obj.getString("default_name_attribute").trim() : "";
                String srvGroup = obj.containsKey("default_group") && !obj.isNull("default_group") ? obj.getString("default_group").trim() : "";

                if (srvEnabled) {
                    ValidationUtil.validateLength(srvHost, "host", 1, 250);
                    ValidationUtil.validateInteger(srvPortStr, "port");
                    ValidationUtil.validateLength(srvAdminDn, "admin_dn", 1, 250);
                    ValidationUtil.validateLength(srvAdminPass, "admin_password", 1, 250);
                    ValidationUtil.validateLength(srvBaseDn, "base_dn", 1, 250);
                    ValidationUtil.validateLength(srvFilter, "filter", 1, 250);
                    if (!srvFilter.contains("USERNAME")) {
                        throw new ClientException("ValidationError", "'filter' must contains 'USERNAME'");
                    }
                    ValidationUtil.validateLength(srvEmail, "default_email", 0, 250, true);
                    ValidationUtil.validateLength(srvNameAttr, "default_name_attribute", 1, 250);
                    ValidationUtil.validateLong(srvStorageStr, "default_storage");
                } else if (srvNameAttr.isEmpty()) {
                    srvNameAttr = "cn";
                }

                int parsedPort = 389;
                try {
                    parsedPort = Integer.parseInt(srvPortStr);
                } catch (Exception ignored) {
                }
                long parsedStorage = 100000000L;
                try {
                    parsedStorage = Long.parseLong(srvStorageStr);
                } catch (Exception ignored) {
                }

                LdapConfig cfg = new LdapConfig()
                        .setId(id)
                        .setName(srvName)
                        .setOrder(i)
                        .setEnabled(srvEnabled)
                        .setHost(srvHost)
                        .setPort(parsedPort)
                        .setUseSsl(srvSsl)
                        .setUseStartTls(srvStartTls)
                        .setTrustSelfSigned(srvTrustSelfSigned)
                        .setAdminDn(srvAdminDn)
                        .setAdminPassword(srvAdminPass)
                        .setBaseDn(srvBaseDn)
                        .setFilter(srvFilter)
                        .setDefaultEmail(srvEmail)
                        .setDefaultStorage(parsedStorage)
                        .setDefaultGroupMembership(srvGroupAttr)
                        .setGroupSyncMode(srvGroupSyncMode)
                        .setDefaultNameAttribute(srvNameAttr)
                        .setDefaultGroup(srvGroup);

                if (!Strings.isNullOrEmpty(id) && ldapConfigDao.getActiveById(id) != null) {
                    ldapConfigDao.update(cfg);
                    keptIds.add(id);
                } else {
                    String newId = ldapConfigDao.create(cfg);
                    keptIds.add(newId);
                }

                if (firstServer == null) {
                    firstServer = cfg;
                }
                if (srvEnabled && firstEnabled == null) {
                    firstEnabled = cfg;
                }
            }

            // Soft-delete removed servers
            for (LdapConfig existing : ldapConfigDao.findAll()) {
                if (!keptIds.contains(existing.getId())) {
                    ldapConfigDao.delete(existing.getId());
                }
            }

            // Mirror primary server to T_CONFIG for backward compatibility
            LdapConfig mirror = firstEnabled != null ? firstEnabled : firstServer;
            if (mirror != null && firstEnabled != null) {
                configDao.update(ConfigType.LDAP_ENABLED, Boolean.TRUE.toString());
                configDao.update(ConfigType.LDAP_HOST, mirror.getHost());
                configDao.update(ConfigType.LDAP_PORT, String.valueOf(mirror.getPort()));
                configDao.update(ConfigType.LDAP_USESSL, String.valueOf(mirror.isUseSsl()));
                configDao.update(ConfigType.LDAP_USESTARTTLS, String.valueOf(mirror.isUseStartTls()));
                configDao.update(ConfigType.LDAP_TRUST_SELF_SIGNED, String.valueOf(mirror.isTrustSelfSigned()));
                configDao.update(ConfigType.LDAP_ADMIN_DN, mirror.getAdminDn());
                configDao.update(ConfigType.LDAP_ADMIN_PASSWORD, mirror.getAdminPassword());
                configDao.update(ConfigType.LDAP_BASE_DN, mirror.getBaseDn());
                configDao.update(ConfigType.LDAP_FILTER, mirror.getFilter());
                configDao.update(ConfigType.LDAP_DEFAULT_EMAIL, mirror.getDefaultEmail());
                configDao.update(ConfigType.LDAP_DEFAULT_STORAGE, String.valueOf(mirror.getDefaultStorage()));
                configDao.update(ConfigType.LDAP_DEFAULT_GROUPMEMBERSHIP, Strings.nullToEmpty(mirror.getDefaultGroupMembership()));
                configDao.update(ConfigType.LDAP_GROUP_SYNC_MODE, Strings.isNullOrEmpty(mirror.getGroupSyncMode()) ? "FIRST_LOGIN" : mirror.getGroupSyncMode());
                configDao.update(ConfigType.LDAP_DEFAULT_NAMEATTRIBUTE, Strings.isNullOrEmpty(mirror.getDefaultNameAttribute()) ? "cn" : mirror.getDefaultNameAttribute());
                configDao.update(ConfigType.LDAP_DEFAULT_GROUP, Strings.nullToEmpty(mirror.getDefaultGroup()));
            } else {
                configDao.update(ConfigType.LDAP_ENABLED, Boolean.FALSE.toString());
            }

            return Response.ok().build();
        }

        if (enabled != null && enabled) {
            // LDAP enabled, validate everything
            int port = ValidationUtil.validateInteger(portStr, "port");
            ValidationUtil.validateLength(host, "host", 1, 250);
            ValidationUtil.validateLength(adminDn, "admin_dn", 1, 250);
            ValidationUtil.validateLength(adminPassword, "admin_password", 1, 250);
            ValidationUtil.validateLength(baseDn, "base_dn", 1, 250);
            ValidationUtil.validateLength(filter, "filter", 1, 250);
            if (!filter.contains("USERNAME")) {
                throw new ClientException("ValidationError", "'filter' must contains 'USERNAME'");
            }
            defaultEmail = defaultEmail == null ? "" : defaultEmail.trim();
            ValidationUtil.validateLength(defaultEmail, "default_email", 0, 250, true);
            defaultNameAttrStr = defaultNameAttrStr == null ? "" : defaultNameAttrStr.trim();
            ValidationUtil.validateLength(defaultNameAttrStr, "default_name_attribute", 1, 250);
            long defaultStorage = ValidationUtil.validateLong(defaultStorageStr, "default_storage");
            configDao.update(ConfigType.LDAP_ENABLED, Boolean.TRUE.toString());
            configDao.update(ConfigType.LDAP_HOST, host);
            configDao.update(ConfigType.LDAP_PORT, portStr);
            if (usessl == null) usessl = false;
            if (usestarttls == null || usessl) usestarttls = false;
            if (trustSelfSigned == null) trustSelfSigned = true;
            configDao.update(ConfigType.LDAP_USESSL, usessl.toString());
            configDao.update(ConfigType.LDAP_USESTARTTLS, usestarttls.toString());
            configDao.update(ConfigType.LDAP_TRUST_SELF_SIGNED, trustSelfSigned.toString());
            configDao.update(ConfigType.LDAP_ADMIN_DN, adminDn);
            configDao.update(ConfigType.LDAP_ADMIN_PASSWORD, adminPassword);
            configDao.update(ConfigType.LDAP_BASE_DN, baseDn);
            configDao.update(ConfigType.LDAP_FILTER, filter);
            configDao.update(ConfigType.LDAP_DEFAULT_EMAIL, defaultEmail);
            configDao.update(ConfigType.LDAP_DEFAULT_STORAGE, defaultStorageStr);
            if (defaultGroupMemberShipStr == null) defaultGroupMemberShipStr = "";
            configDao.update(ConfigType.LDAP_DEFAULT_GROUPMEMBERSHIP, defaultGroupMemberShipStr);
            String normalizedSyncMode = groupSyncModeStr == null ? "FIRST_LOGIN" : groupSyncModeStr.trim().toUpperCase();
            if (!"FIRST_LOGIN".equals(normalizedSyncMode) && !"ADD_ONLY".equals(normalizedSyncMode) && !"FULL_SYNC".equals(normalizedSyncMode)) {
                normalizedSyncMode = "FIRST_LOGIN";
            }
            configDao.update(ConfigType.LDAP_GROUP_SYNC_MODE, normalizedSyncMode);
            configDao.update(ConfigType.LDAP_DEFAULT_NAMEATTRIBUTE, defaultNameAttrStr);
            if (defaultGroupStr == null) defaultGroupStr = "";
            configDao.update(ConfigType.LDAP_DEFAULT_GROUP, defaultGroupStr);

            List<LdapConfig> existingList = ldapConfigDao.findAll();
            String srvName = !Strings.isNullOrEmpty(name) ? name.trim() : "Primary LDAP";
            if (existingList.isEmpty()) {
                ldapConfigDao.create(new LdapConfig()
                        .setName(srvName)
                        .setOrder(0)
                        .setEnabled(true)
                        .setHost(host)
                        .setPort(port)
                        .setUseSsl(usessl)
                        .setUseStartTls(usestarttls)
                        .setTrustSelfSigned(trustSelfSigned)
                        .setAdminDn(adminDn)
                        .setAdminPassword(adminPassword)
                        .setBaseDn(baseDn)
                        .setFilter(filter)
                        .setDefaultEmail(defaultEmail)
                        .setDefaultStorage(defaultStorage)
                        .setDefaultGroupMembership(defaultGroupMemberShipStr)
                        .setGroupSyncMode(normalizedSyncMode)
                        .setDefaultNameAttribute(defaultNameAttrStr)
                        .setDefaultGroup(defaultGroupStr));
            } else {
                LdapConfig primary = existingList.get(0);
                primary.setName(srvName)
                        .setEnabled(true)
                        .setHost(host)
                        .setPort(port)
                        .setUseSsl(usessl)
                        .setUseStartTls(usestarttls)
                        .setTrustSelfSigned(trustSelfSigned)
                        .setAdminDn(adminDn)
                        .setAdminPassword(adminPassword)
                        .setBaseDn(baseDn)
                        .setFilter(filter)
                        .setDefaultEmail(defaultEmail)
                        .setDefaultStorage(defaultStorage)
                        .setDefaultGroupMembership(defaultGroupMemberShipStr)
                        .setGroupSyncMode(normalizedSyncMode)
                        .setDefaultNameAttribute(defaultNameAttrStr)
                        .setDefaultGroup(defaultGroupStr);
                ldapConfigDao.update(primary);
            }
        } else {
            // LDAP disabled
            configDao.update(ConfigType.LDAP_ENABLED, Boolean.FALSE.toString());
            for (LdapConfig existing : ldapConfigDao.findAll()) {
                existing.setEnabled(false);
                ldapConfigDao.update(existing);
            }
        }

        return Response.ok().build();
    }

    /**
     * Test connection to an LDAP server.
     *
     * @param host LDAP hostname
     * @param portStr LDAP port
     * @param usessl Use LDAPS (SSL)
     * @param usestarttls Use STARTTLS
     * @param adminDn Admin bind DN
     * @param adminPassword Admin bind password
     * @param baseDn Optional base DN to verify
     * @return Response
     */
    @POST
    @Path("test_ldap")
    public Response testLdap(@FormParam("host") String host,
                             @FormParam("port") String portStr,
                             @FormParam("usessl") Boolean usessl,
                             @FormParam("usestarttls") Boolean usestarttls,
                             @FormParam("trust_self_signed") Boolean trustSelfSigned,
                             @FormParam("admin_dn") String adminDn,
                             @FormParam("admin_password") String adminPassword,
                             @FormParam("base_dn") String baseDn) {
        if (!authenticate()) {
            throw new ForbiddenClientException();
        }
        checkBaseFunction(BaseFunction.ADMIN);

        ValidationUtil.validateLength(host, "host", 1, 250);
        int port = ValidationUtil.validateInteger(portStr, "port");
        ValidationUtil.validateLength(adminDn, "admin_dn", 1, 250);
        ValidationUtil.validateLength(adminPassword, "admin_password", 1, 250);

        boolean ssl = usessl != null && usessl;
        boolean startTls = !ssl && usestarttls != null && usestarttls;
        boolean skipCertVerify = trustSelfSigned == null || trustSelfSigned;

        String normalizedBaseDn = "";
        if (baseDn != null) {
            String trimmedBaseDn = baseDn.trim();
            if (!trimmedBaseDn.isEmpty()) {
                try {
                    normalizedBaseDn = new LdapName(trimmedBaseDn).toString();
                } catch (InvalidNameException e) {
                    throw new ClientException("ValidationError", "Base DN is not a valid distinguished name", e);
                }
            }
        }

        LdapConfig testCfg = new LdapConfig()
                .setHost(host.trim())
                .setPort(port)
                .setUseSsl(ssl)
                .setUseStartTls(startTls)
                .setTrustSelfSigned(skipCertVerify)
                .setAdminDn(adminDn.trim())
                .setAdminPassword(adminPassword)
                .setBaseDn(normalizedBaseDn);

        try {
            LdapAuthenticationHandler.testConnection(testCfg);
            return Response.ok().entity(Json.createObjectBuilder().add("status", "ok").build()).build();
        } catch (Exception e) {
            String errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            if (e.getCause() != null && e.getCause().getMessage() != null && !errorMsg.contains(e.getCause().getMessage())) {
                errorMsg += " (" + e.getCause().getMessage() + ")";
            }
            JsonObjectBuilder resp = Json.createObjectBuilder()
                    .add("status", "error")
                    .add("message", errorMsg);
            return Response.status(Response.Status.BAD_REQUEST).entity(resp.build()).build();
        }
    }
}
