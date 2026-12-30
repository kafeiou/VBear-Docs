package com.sismics.util.jpa;

import com.sismics.docs.core.util.TransactionUtil;
import com.sismics.util.context.ThreadLocalContext;
import org.junit.Assert;
import org.junit.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Verifies unified HikariCP pool configuration, blocking queue under concurrent load exceeding
 * maxPoolSize, direct JDBC obtain/release via the same pool, and early connection release.
 */
public class HikariPoolTest {

    @Test
    public void testPoolSizeAndLeakThresholdParsing() {
        Assert.assertEquals(30, EMF.parsePoolSize(null));
        Assert.assertEquals(30, EMF.parsePoolSize(""));
        Assert.assertEquals(30, EMF.parsePoolSize("abc"));
        Assert.assertEquals(5, EMF.parsePoolSize("1"));
        Assert.assertEquals(100, EMF.parsePoolSize("500"));
        Assert.assertEquals(42, EMF.parsePoolSize(" 42 "));

        Assert.assertEquals(180_000L, EMF.parseLeakDetectionThresholdMs(null));
        Assert.assertEquals(180_000L, EMF.parseLeakDetectionThresholdMs("invalid"));
        Assert.assertEquals(0L, EMF.parseLeakDetectionThresholdMs("0"));
        Assert.assertEquals(0L, EMF.parseLeakDetectionThresholdMs("-5"));
        Assert.assertEquals(2_000L, EMF.parseLeakDetectionThresholdMs("500"));
        Assert.assertEquals(60_000L, EMF.parseLeakDetectionThresholdMs("60000"));
    }

    @Test
    public void testConcurrentBurstExceedingPoolSizeQueuesCleanlyWithZeroLeaks() throws Exception {
        Assert.assertNotNull("EMF must be initialized", EMF.get());
        EMF.PoolStats initialStats = EMF.getPoolStats();
        Assert.assertNotNull("HikariCP PoolStats must be available", initialStats);
        Assert.assertEquals("HikariCP", initialStats.provider);
        Assert.assertTrue("Pool max size should be >= 5", initialStats.max >= 5);

        // Launch 4x maxPoolSize concurrent workers (e.g., 40 threads on a 10-connection test pool).
        // Under Hibernate's legacy DriverManagerConnectionProvider this immediately throws
        // "The internal connection pool has reached its maximum size"; HikariCP must queue cleanly.
        int workerCount = Math.max(40, initialStats.max * 4);
        ExecutorService executor = Executors.newFixedThreadPool(workerCount);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < workerCount; i++) {
                futures.add(executor.submit((Callable<Boolean>) () -> {
                    startGate.await(10, TimeUnit.SECONDS);
                    AtomicInteger ok = new AtomicInteger(0);
                    TransactionUtil.handle(() -> {
                        Number one = (Number) ThreadLocalContext.get().getEntityManager()
                                .createNativeQuery("SELECT 1")
                                .getSingleResult();
                        Assert.assertEquals(1, one.intValue());
                        try {
                            Thread.sleep(25L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                        ok.set(1);
                    });
                    if (ok.get() == 1) {
                        successCount.incrementAndGet();
                        return true;
                    }
                    return false;
                }));
            }

            startGate.countDown();
            for (Future<Boolean> f : futures) {
                Assert.assertTrue("Every concurrent worker must succeed without pool exhaustion", f.get(30, TimeUnit.SECONDS));
            }
            Assert.assertEquals(workerCount, successCount.get());
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }

        // Verify direct JDBC obtainConnection / releaseConnection uses the unified HikariCP pool cleanly
        Connection conn = EMF.obtainConnection();
        try {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT 1")) {
                Assert.assertTrue(rs.next());
                Assert.assertEquals(1, rs.getInt(1));
            }
        } finally {
            EMF.releaseConnection(conn);
        }

        // Verify TransactionUtil.commitAndCloseEarly releases the EntityManager & JDBC connection immediately
        TransactionUtil.handle(() -> {
            Assert.assertNotNull(ThreadLocalContext.get().getEntityManager());
            ThreadLocalContext.get().getEntityManager().createNativeQuery("SELECT 1").getSingleResult();
            TransactionUtil.commitAndCloseEarly();
            Assert.assertNull("EntityManager must be cleared after commitAndCloseEarly",
                    ThreadLocalContext.get().getEntityManager());
        });

        // Verify zero leaked active connections after burst + direct JDBC + early release
        EMF.PoolStats afterStats = EMF.getPoolStats();
        Assert.assertNotNull(afterStats);
        Assert.assertEquals("All connections must be returned to the pool (0 active)", 0, afterStats.active);
        Assert.assertEquals("No threads should remain awaiting connections", 0, afterStats.waiting);
    }
}
