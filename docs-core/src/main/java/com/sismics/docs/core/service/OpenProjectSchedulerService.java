package com.sismics.docs.core.service;

import com.google.common.util.concurrent.AbstractScheduledService;
import com.sismics.docs.core.dao.PluginDao;
import com.sismics.docs.core.model.jpa.Plugin;
import com.sismics.docs.core.util.TransactionUtil;
import com.sismics.docs.core.util.plugin.PluginHandler;
import com.sismics.docs.core.util.plugin.PluginService;
import com.sismics.docs.core.util.plugin.openproject.OpenProjectPluginHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

/**
 * Background scheduler service for the official {@code openproject-scheduler} plugin.
 * Checks hourly whether the configured daily schedule hour has been reached (with automatic
 * catch-up if the server was offline at the scheduled hour) and pushes current-period tasks.
 */
public class OpenProjectSchedulerService extends AbstractScheduledService {
    private static final Logger log = LoggerFactory.getLogger(OpenProjectSchedulerService.class);

    @Override
    protected void startUp() {
        log.info("OpenProject scheduler service starting up");
    }

    @Override
    protected void shutDown() {
        log.info("OpenProject scheduler service shutting down");
    }

    @Override
    protected void runOneIteration() {
        if (SystemRestoreState.isRestoring() || SystemRestoreState.isBackingUp()) {
            return;
        }
        try {
            TransactionUtil.handle(() -> {
                Plugin plugin = new PluginDao().getById(OpenProjectPluginHandler.PLUGIN_ID);
                if (plugin == null || !plugin.isEnabled()) {
                    return;
                }
                PluginHandler handler = PluginService.getHandler(OpenProjectPluginHandler.PLUGIN_ID);
                if (handler instanceof OpenProjectPluginHandler) {
                    ((OpenProjectPluginHandler) handler).runDailyScheduledSyncIfDue();
                }
            });
        } catch (Throwable t) {
            log.error("Error in OpenProjectSchedulerService iteration", t);
        }
    }

    @Override
    protected Scheduler scheduler() {
        // Initial delay 2 minutes after boot (safe startup), then check every 60 minutes
        return Scheduler.newFixedDelaySchedule(2, 60, TimeUnit.MINUTES);
    }
}
