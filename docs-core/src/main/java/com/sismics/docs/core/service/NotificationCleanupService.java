package com.sismics.docs.core.service;

import com.google.common.util.concurrent.AbstractScheduledService;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.dao.ConfigDao;
import com.sismics.docs.core.dao.NotificationDao;
import com.sismics.docs.core.model.jpa.Config;
import com.sismics.docs.core.util.TransactionUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Date;
import java.util.concurrent.TimeUnit;

/**
 * Periodic cleanup service that purges old READ personal in-app notifications beyond
 * {@link ConfigType#NOTIFICATION_RETENTION_DAYS} (default 90 days; 0 = never purge).
 * Unread notifications and system announcements are never automatically removed.
 * Skips execution safely while restore or backup maintenance mode is active.
 */
public class NotificationCleanupService extends AbstractScheduledService {
    private static final Logger log = LoggerFactory.getLogger(NotificationCleanupService.class);

    public static final int DEFAULT_RETENTION_DAYS = 90;
    public static final int MAX_RETENTION_DAYS = 3650;

    @Override
    protected void startUp() {
        log.info("Notification cleanup service starting up");
    }

    @Override
    protected void shutDown() {
        log.info("Notification cleanup service shutting down");
    }

    @Override
    protected void runOneIteration() {
        try {
            if (SystemRestoreState.isRestoring() || SystemRestoreState.isBackingUp()) {
                log.debug("Skipping notification cleanup tick while backup/restore maintenance mode is active");
                return;
            }
            TransactionUtil.handle(() -> {
                int purged = runCleanupInCurrentTransaction();
                if (purged > 0) {
                    log.info("Purged {} expired read personal notifications", purged);
                }
            });
        } catch (Throwable t) {
            log.error("Error in NotificationCleanupService iteration", t);
        }
    }

    /**
     * Executes cleanup inside the caller's active JPA transaction (exposed for direct unit testing).
     *
     * @return Number of purged notification records.
     */
    public int runCleanupInCurrentTransaction() {
        if (SystemRestoreState.isRestoring() || SystemRestoreState.isBackingUp()) {
            return 0;
        }
        int retentionDays = getConfiguredRetentionDays();
        if (retentionDays <= 0) {
            return 0;
        }
        long cutoffMillis = System.currentTimeMillis() - (retentionDays * 86_400_000L);
        return new NotificationDao().purgeOldReadNotifications(new Date(cutoffMillis));
    }

    public static int getConfiguredRetentionDays() {
        Config cfg = new ConfigDao().getById(ConfigType.NOTIFICATION_RETENTION_DAYS);
        if (cfg == null || cfg.getValue() == null || cfg.getValue().trim().isEmpty()) {
            return DEFAULT_RETENTION_DAYS;
        }
        try {
            int val = Integer.parseInt(cfg.getValue().trim());
            return Math.max(0, Math.min(MAX_RETENTION_DAYS, val));
        } catch (NumberFormatException e) {
            return DEFAULT_RETENTION_DAYS;
        }
    }

    @Override
    protected Scheduler scheduler() {
        // Delay 10 minutes after boot, then run every 24 hours
        return Scheduler.newFixedDelaySchedule(10, 24 * 60, TimeUnit.MINUTES);
    }
}
