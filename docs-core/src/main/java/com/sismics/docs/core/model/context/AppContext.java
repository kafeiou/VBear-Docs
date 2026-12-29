package com.sismics.docs.core.model.context;

import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.google.common.eventbus.AsyncEventBus;
import com.google.common.eventbus.EventBus;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.listener.async.*;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.service.FileService;
import com.sismics.docs.core.service.FileSizeService;
import com.sismics.docs.core.service.InboxService;
import com.sismics.docs.core.service.NotificationCleanupService;
import com.sismics.docs.core.service.OpenProjectSchedulerService;
import com.sismics.docs.core.service.WebhookDeliveryService;
import com.sismics.docs.core.util.PdfUtil;
import com.sismics.docs.core.util.indexing.IndexingHandler;
import com.sismics.util.ClasspathScanner;
import com.sismics.util.EnvironmentUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Global application context.
 *
 * @author jtremeaux
 */
public class AppContext {
    /**
     * Logger.
     */
    private static final Logger log = LoggerFactory.getLogger(AppContext.class);

    /**
     * Singleton instance.
     */
    private static AppContext instance;

    /**
     * Environment variable to configure concurrent heavy file processing / OCR workers.
     */
    public static final String FILE_PROCESSING_CONCURRENCY_ENV = "DOCS_FILE_PROCESSING_CONCURRENCY";

    /**
     * System property fallback to configure concurrent heavy file processing / OCR workers.
     */
    public static final String FILE_PROCESSING_CONCURRENCY_PROP = "docs.file.processing.concurrency";

    private static final int DEFAULT_FILE_PROCESSING_CONCURRENCY = 2;
    private static final int MIN_FILE_PROCESSING_CONCURRENCY = 1;
    private static final int MAX_FILE_PROCESSING_CONCURRENCY = 8;

    /**
     * Generic asynchronous event bus.
     */
    private EventBus asyncEventBus;

    /**
     * Dedicated bounded asynchronous event bus for heavy file thumbnail / text / OCR processing.
     */
    private EventBus fileProcessingEventBus;

    /**
     * Asynchronous bus for email sending.
     */
    private EventBus mailEventBus;

    /**
     * Indexing handler.
     */
    private IndexingHandler indexingHandler;

    /**
     * Inbox scanning service.
     */
    private InboxService inboxService;

    /**
     * File service.
     */
    private FileService fileService;

    /**
     * File size service.
     */
    private FileSizeService fileSizeService;

    /**
     * OpenProject daily scheduler service.
     */
    private OpenProjectSchedulerService openProjectSchedulerService;

    /**
     * Workflow webhook delivery and retry service.
     */
    private WebhookDeliveryService webhookDeliveryService;

    /**
     * Periodic cleanup service for expired read personal notifications.
     */
    private NotificationCleanupService notificationCleanupService;

    /**
     * Asynchronous executors.
     */
    private List<ThreadPoolExecutor> asyncExecutorList;

    /**
     * Start the application context.
     */
    private void startUp() {
        resetEventBus();

        // Start indexing handler
        try {
            List<Class<? extends IndexingHandler>> indexingHandlerList = Lists.newArrayList(
                    new ClasspathScanner<IndexingHandler>().findClasses(IndexingHandler.class, "com.sismics.docs.core.util.indexing"));
            for (Class<? extends IndexingHandler> handlerClass : indexingHandlerList) {
                IndexingHandler handler = handlerClass.getDeclaredConstructor().newInstance();
                if (handler.accept()) {
                    indexingHandler = handler;
                    break;
                }
            }
            indexingHandler.startUp();
        } catch (Exception e) {
            log.error("Error starting the indexing handler", e);
        }

        // Start file service
        fileService = new FileService();
        fileService.startAsync();
        fileService.awaitRunning();

        // Start inbox service
        inboxService = new InboxService();
        inboxService.startAsync();
        inboxService.awaitRunning();

        // Start file size service
        fileSizeService = new FileSizeService();
        fileSizeService.startAsync();
        fileSizeService.awaitRunning();

        // Start OpenProject daily scheduler service
        openProjectSchedulerService = new OpenProjectSchedulerService();
        openProjectSchedulerService.startAsync();
        openProjectSchedulerService.awaitRunning();

        // Start workflow webhook delivery service
        webhookDeliveryService = new WebhookDeliveryService();
        webhookDeliveryService.startAsync();
        webhookDeliveryService.awaitRunning();

        // Start notification cleanup service
        notificationCleanupService = new NotificationCleanupService();
        notificationCleanupService.startAsync();
        notificationCleanupService.awaitRunning();

        // Ensure external server.properties exists with safe defaults
        com.sismics.docs.core.util.ConfigUtil.ensureServerPropertiesFile();

        // Register fonts
        PdfUtil.registerFonts();

        // Change the admin password if needed
        String envAdminPassword = System.getenv(Constants.ADMIN_PASSWORD_INIT_ENV);
        if (!Strings.isNullOrEmpty(envAdminPassword)) {
            UserDao userDao = new UserDao();
            User adminUser = userDao.getById("admin");
            if (Constants.DEFAULT_ADMIN_PASSWORD.equals(adminUser.getPassword())) {
                adminUser.setPassword(envAdminPassword);
                userDao.updateHashedPassword(adminUser);
            }
        }

        // Initialize tag orders if needed
        new com.sismics.docs.core.dao.TagDao().initializeTagOrdersIfNeeded();

        // Ensure default common group exists for all users
        com.sismics.docs.core.util.ManualSeedService.ensureCommonGroup();

        // Seed bundled plugins into admin-only plugins document if needed
        com.sismics.docs.core.util.plugin.PluginSeedService.seedBundledPlugins();

        // Seed bundled user manuals into common-readable manuals document if needed
        if (!EnvironmentUtil.isUnitTest()) {
            com.sismics.docs.core.util.ManualSeedService.seedBundledManuals();
        }

        // Change the admin email if needed
        String envAdminEmail = System.getenv(Constants.ADMIN_EMAIL_INIT_ENV);
        if (!Strings.isNullOrEmpty(envAdminEmail)) {
            UserDao userDao = new UserDao();
            User adminUser = userDao.getById("admin");
            if (Constants.DEFAULT_ADMIN_EMAIL.equals(adminUser.getEmail())) {
                adminUser.setEmail(envAdminEmail);
                userDao.update(adminUser, "admin");
            }
        }
    }

    /**
     * (Re)-initializes the event buses.
     */
    private void resetEventBus() {
        asyncExecutorList = new ArrayList<>();

        asyncEventBus = newAsyncEventBus();
        asyncEventBus.register(new FileDeletedAsyncListener());
        asyncEventBus.register(new DocumentCreatedAsyncListener());
        asyncEventBus.register(new DocumentUpdatedAsyncListener());
        asyncEventBus.register(new DocumentDeletedAsyncListener());
        asyncEventBus.register(new RebuildIndexAsyncListener());
        asyncEventBus.register(new AclCreatedAsyncListener());
        asyncEventBus.register(new AclDeletedAsyncListener());
        asyncEventBus.register(new WebhookAsyncListener());

        fileProcessingEventBus = newFileProcessingEventBus();
        fileProcessingEventBus.register(new FileProcessingAsyncListener());

        mailEventBus = newAsyncEventBus();
        mailEventBus.register(new PasswordLostAsyncListener());
        mailEventBus.register(new RouteStepValidateAsyncListener());
    }

    /**
     * Returns a single instance of the application context.
     *
     * @return Application context
     */
    public static synchronized AppContext getInstance() {
        if (instance == null) {
            instance = new AppContext();
            try {
                instance.startUp();
            } catch (RuntimeException | Error e) {
                instance = null;
                throw e;
            }
        }
        return instance;
    }

    /**
     * Creates a new asynchronous event bus.
     *
     * @return Async event bus
     */
    private EventBus newAsyncEventBus() {
        if (EnvironmentUtil.isUnitTest()) {
            return new EventBus();
        } else {
            int threadCount = Math.max(Runtime.getRuntime().availableProcessors() / 2, 2);
            ThreadPoolExecutor executor = new ThreadPoolExecutor(threadCount, threadCount,
                    1L, TimeUnit.MINUTES,
                    new LinkedBlockingQueue<>());
            asyncExecutorList.add(executor);
            return new AsyncEventBus(executor);
        }
    }

    /**
     * Creates a bounded asynchronous event bus dedicated to heavy file thumbnail and OCR extraction
     * so large batches do not exhaust JVM heap or starve lightweight document/deletion events.
     *
     * @return File processing event bus
     */
    private EventBus newFileProcessingEventBus() {
        if (EnvironmentUtil.isUnitTest()) {
            return new EventBus();
        } else {
            int concurrency = resolveFileProcessingConcurrency();
            log.info("Initializing file processing event bus with concurrency={}", concurrency);
            ThreadPoolExecutor executor = new ThreadPoolExecutor(concurrency, concurrency,
                    1L, TimeUnit.MINUTES,
                    new LinkedBlockingQueue<>());
            asyncExecutorList.add(executor);
            return new AsyncEventBus(executor);
        }
    }

    /**
     * Resolves file processing worker concurrency from {@code DOCS_FILE_PROCESSING_CONCURRENCY}
     * (or system property {@code docs.file.processing.concurrency}), clamped to [1, 8].
     *
     * @return Concurrency limit
     */
    public static int resolveFileProcessingConcurrency() {
        String raw = System.getenv(FILE_PROCESSING_CONCURRENCY_ENV);
        if (Strings.isNullOrEmpty(raw)) {
            raw = System.getProperty(FILE_PROCESSING_CONCURRENCY_PROP);
        }
        return parseFileProcessingConcurrency(raw);
    }

    /**
     * Parses and clamps a file processing concurrency string value to [1, 8], defaulting to 2.
     */
    public static int parseFileProcessingConcurrency(String raw) {
        if (Strings.isNullOrEmpty(raw)) {
            return DEFAULT_FILE_PROCESSING_CONCURRENCY;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.max(MIN_FILE_PROCESSING_CONCURRENCY, Math.min(MAX_FILE_PROCESSING_CONCURRENCY, parsed));
        } catch (NumberFormatException e) {
            return DEFAULT_FILE_PROCESSING_CONCURRENCY;
        }
    }

    /**
     * Return the current number of queued tasks waiting to be processed.
     *
     * @return Number of queued tasks
     */
    public int getQueuedTaskCount() {
        int queueSize = 0;
        for (ThreadPoolExecutor executor : asyncExecutorList) {
            queueSize += executor.getTaskCount() - executor.getCompletedTaskCount();
        }
        return queueSize;
    }

    public EventBus getAsyncEventBus() {
        return asyncEventBus;
    }

    public EventBus getFileProcessingEventBus() {
        return fileProcessingEventBus;
    }

    public EventBus getMailEventBus() {
        return mailEventBus;
    }

    public IndexingHandler getIndexingHandler() {
        return indexingHandler;
    }

    public InboxService getInboxService() {
        return inboxService;
    }

    public FileService getFileService() {
        return fileService;
    }

    public WebhookDeliveryService getWebhookDeliveryService() {
        return webhookDeliveryService;
    }

    public void shutDown() {
        for (ExecutorService executor : asyncExecutorList) {
            // Shutdown executor, don't accept any more tasks (can cause error with nested events)
            try {
                executor.shutdown();
                executor.awaitTermination(1, TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                // NOP
            }
        }

        if (indexingHandler != null) {
            indexingHandler.shutDown();
        }

        if (inboxService != null) {
            inboxService.stopAsync();
            inboxService.awaitTerminated();
        }

        if (fileService != null) {
            fileService.stopAsync();
        }

        if (fileSizeService != null) {
            fileSizeService.stopAsync();
        }

        if (openProjectSchedulerService != null) {
            openProjectSchedulerService.stopAsync();
        }

        if (webhookDeliveryService != null) {
            webhookDeliveryService.stopAsync();
            try {
                webhookDeliveryService.awaitTerminated();
            } catch (Exception e) {
                log.warn("Error awaiting webhook delivery service termination", e);
            }
        }

        if (notificationCleanupService != null) {
            notificationCleanupService.stopAsync();
        }

        instance = null;
    }
}
