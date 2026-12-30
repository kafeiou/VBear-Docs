package com.sismics.docs.core.util;

import com.sismics.util.context.ThreadLocalContext;
import com.sismics.util.jpa.EMF;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityTransaction;

/**
 * Database transaction utils.
 *
 * @author jtremeaux
 */
public class TransactionUtil {
    /**
     * Logger.
     */
    private static final Logger log = LoggerFactory.getLogger(TransactionUtil.class);

    /**
     * Encapsulate a process into a transactional context, guaranteeing EntityManager closure
     * and ThreadLocal cleanup even if {@code tx.begin()}, {@code commit()}, or {@code runnable} fails.
     *
     * @param runnable Runnable
     */
    public static void handle(Runnable runnable) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();

        if (em != null && em.isOpen() && em.getTransaction() != null && em.getTransaction().isActive()) {
            // We are already in an active transactional context, nothing to do
            runnable.run();
            return;
        }
        if (em != null && em.isOpen()) {
            // Clean up any stale non-transactional EntityManager left on a pooled thread
            try {
                em.close();
            } catch (Exception ce) {
                log.error("Error closing stale entity manager", ce);
            }
            ThreadLocalContext.cleanup();
        }

        try {
            em = EMF.get().createEntityManager();
        } catch (Exception e) {
            log.error("Cannot create entity manager", e);
            return;
        }
        ThreadLocalContext context = ThreadLocalContext.get();
        context.setEntityManager(em);

        boolean committed = false;
        try {
            EntityTransaction tx = em.getTransaction();
            tx.begin();

            runnable.run();

            // No error in the current request: commit the transaction
            if (em.isOpen() && em.getTransaction() != null && em.getTransaction().isActive()) {
                em.getTransaction().commit();
                committed = true;
            }
        } catch (Throwable t) {
            log.error("An exception occured, rolling back current transaction", t);

            // If an unprocessed error comes up, rollback the transaction
            if (em.isOpen() && em.getTransaction() != null && em.getTransaction().isActive()) {
                try {
                    em.getTransaction().rollback();
                } catch (Exception re) {
                    log.error("Error rolling back transaction", re);
                }
            }
            if (t instanceof Error) {
                throw (Error) t;
            }
        } finally {
            if (em.isOpen()) {
                try {
                    em.close();
                } catch (Exception ce) {
                    log.error("Error closing entity manager", ce);
                }
            }
            context.setEntityManager(null);

            if (committed) {
                // Fire all pending async events after request transaction commit.
                // This way, all modifications done during this request are available in the listeners.
                try {
                    context.fireAllAsyncEvents();
                } catch (Exception fe) {
                    log.error("Error firing async events", fe);
                }
            }

            ThreadLocalContext.cleanup();
        }
    }

    /**
     * Commits the current transaction, and flushes the changes to the database.
     */
    public static void commit() {
        EntityTransaction tx = ThreadLocalContext.get().getEntityManager().getTransaction();
        tx.commit();
        tx.begin();
    }

    /**
     * Commits any active transaction and closes the current request's {@link EntityManager} early
     * so long-running read-only I/O (e.g., large file streaming or external OnlyOffice PDF conversion)
     * releases its pooled JDBC connection immediately instead of holding it for the entire response.
     */
    public static void commitAndCloseEarly() {
        ThreadLocalContext context = ThreadLocalContext.get();
        EntityManager em = context != null ? context.getEntityManager() : null;
        if (em == null || !em.isOpen()) {
            return;
        }
        try {
            EntityTransaction tx = em.getTransaction();
            if (tx != null && tx.isActive()) {
                if (tx.getRollbackOnly()) {
                    tx.rollback();
                } else {
                    tx.commit();
                }
            }
        } catch (Exception e) {
            log.warn("Failed to commit transaction during early release; rolling back", e);
            try {
                EntityTransaction tx = em.getTransaction();
                if (tx != null && tx.isActive()) {
                    tx.rollback();
                }
            } catch (Exception re) {
                log.warn("Failed to rollback transaction during early release", re);
            }
        } finally {
            if (em.isOpen()) {
                try {
                    em.close();
                } catch (Exception ce) {
                    log.warn("Failed to close EntityManager during early release", ce);
                }
            }
            context.setEntityManager(null);
        }
    }
}
