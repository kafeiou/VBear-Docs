package com.sismics.util.jpa;

import com.sismics.docs.core.util.ConfigUtil;
import org.hibernate.engine.jdbc.connections.spi.JdbcConnectionAccess;
import org.hibernate.engine.jdbc.internal.FormatStyle;
import org.junit.Assert;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Regression test for PostgreSQL JDBC strict autoCommit checks during schema migration.
 * Unlike H2, PostgreSQL's PgConnection throws "Cannot commit when autoCommit is enabled"
 * (and similarly on rollback) whenever commit/rollback is invoked while autoCommit == true.
 */
public class DbOpenHelperAutoCommitTest {

    @Test
    public void testBootstrapMigrationPropertiesDisableAutoCommit() {
        Properties base = new Properties();
        base.put("hibernate.connection.driver_class", "org.postgresql.Driver");
        base.put("hibernate.connection.url", "jdbc:postgresql://localhost:5432/docs");

        Properties bootstrap = EMF.buildBootstrapMigrationProperties(base);
        Assert.assertEquals("false", bootstrap.getProperty("hibernate.hikari.autoCommit"));
        Assert.assertEquals("false", bootstrap.getProperty("hibernate.connection.autocommit"));
        Assert.assertEquals("1", bootstrap.getProperty("hibernate.hikari.maximumPoolSize"));
        Assert.assertEquals("VBear-BootstrapPool", bootstrap.getProperty("hibernate.hikari.poolName"));
    }

    @Test
    public void testUpgradeSucceedsWhenConnectionStartsWithAutoCommitEnabled() {
        int currentVersion = Integer.parseInt(ConfigUtil.getConfigBundle().getString("db.version"));
        int initialDbVersion = Math.max(1, currentVersion - 1);

        StrictPostgresConnectionHarness harness = new StrictPostgresConnectionHarness(String.valueOf(initialDbVersion), false);
        List<String> upgrades = new ArrayList<>();
        AtomicBoolean createCalled = new AtomicBoolean(false);

        DbOpenHelper helper = new DbOpenHelper(harness.asJdbcConnectionAccess(), FormatStyle.NONE.getFormatter()) {
            @Override
            public void onCreate() {
                createCalled.set(true);
            }

            @Override
            public void onUpgrade(int oldVersion, int newVersion) {
                upgrades.add(oldVersion + "->" + newVersion);
            }
        };

        helper.open();

        Assert.assertTrue("DbOpenHelper must record zero exceptions on strict PostgreSQL connection: " + helper.getExceptions(),
                helper.getExceptions().isEmpty());
        Assert.assertFalse("onCreate must not run on existing database", createCalled.get());
        Assert.assertEquals(List.of(initialDbVersion + "->" + currentVersion), upgrades);
        Assert.assertFalse("Connection must have been switched to autoCommit=false", harness.autoCommit.get());
        Assert.assertTrue("Migration must commit cleanly at least twice (probe + upgrade)", harness.commitCount.get() >= 2);
        Assert.assertEquals("No rollback expected on clean upgrade", 0, harness.rollbackCount.get());
        Assert.assertTrue("Connection must be released in finally", harness.released.get());
    }

    @Test
    public void testFreshDatabaseCreateSucceedsWhenProbeThrowsMissingTable() {
        int currentVersion = Integer.parseInt(ConfigUtil.getConfigBundle().getString("db.version"));

        StrictPostgresConnectionHarness harness = new StrictPostgresConnectionHarness(null, true);
        List<String> upgrades = new ArrayList<>();
        AtomicBoolean createCalled = new AtomicBoolean(false);

        DbOpenHelper helper = new DbOpenHelper(harness.asJdbcConnectionAccess(), FormatStyle.NONE.getFormatter()) {
            @Override
            public void onCreate() {
                createCalled.set(true);
            }

            @Override
            public void onUpgrade(int oldVersion, int newVersion) {
                upgrades.add(oldVersion + "->" + newVersion);
            }
        };

        helper.open();

        Assert.assertTrue("Fresh DB initialization must record zero exceptions: " + helper.getExceptions(),
                helper.getExceptions().isEmpty());
        Assert.assertTrue("onCreate must execute when T_CONFIG does not exist", createCalled.get());
        Assert.assertEquals(List.of("0->" + currentVersion), upgrades);
        Assert.assertEquals("Failed T_CONFIG probe must rollback once to clear PostgreSQL aborted tx", 1, harness.rollbackCount.get());
        Assert.assertTrue("Fresh create + upgrade must commit cleanly", harness.commitCount.get() >= 2);
        Assert.assertTrue("Connection must be released in finally", harness.released.get());
    }

    /**
     * Minimal JDBC proxy mimicking PostgreSQL PgConnection: starts with autoCommit=true
     * (matching HikariCP default) and throws SQLException if commit()/rollback() is called
     * while autoCommit is still enabled.
     */
    private static final class StrictPostgresConnectionHarness {
        final AtomicBoolean autoCommit = new AtomicBoolean(true);
        final AtomicInteger commitCount = new AtomicInteger(0);
        final AtomicInteger rollbackCount = new AtomicInteger(0);
        final AtomicBoolean released = new AtomicBoolean(false);
        private final String dbVersionValue;
        private final boolean throwTableNotFound;

        StrictPostgresConnectionHarness(String dbVersionValue, boolean throwTableNotFound) {
            this.dbVersionValue = dbVersionValue;
            this.throwTableNotFound = throwTableNotFound;
        }

        JdbcConnectionAccess asJdbcConnectionAccess() {
            Connection connProxy = createConnectionProxy();
            return new JdbcConnectionAccess() {
                @Override
                public Connection obtainConnection() {
                    return connProxy;
                }

                @Override
                public void releaseConnection(Connection connection) {
                    released.set(true);
                }

                @Override
                public boolean supportsAggressiveRelease() {
                    return false;
                }
            };
        }

        private Connection createConnectionProxy() {
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getAutoCommit":
                                return autoCommit.get();
                            case "setAutoCommit":
                                autoCommit.set((Boolean) args[0]);
                                return null;
                            case "commit":
                                if (autoCommit.get()) {
                                    throw new SQLException("Cannot commit when autoCommit is enabled.");
                                }
                                commitCount.incrementAndGet();
                                return null;
                            case "rollback":
                                if (autoCommit.get()) {
                                    throw new SQLException("Cannot rollback when autoCommit is enabled.");
                                }
                                rollbackCount.incrementAndGet();
                                return null;
                            case "createStatement":
                                return createStatementProxy((Connection) proxy);
                            case "isClosed":
                                return false;
                            case "close":
                                return null;
                            default:
                                return defaultValue(method.getReturnType());
                        }
                    });
        }

        private Statement createStatementProxy(Connection owner) {
            return (Statement) Proxy.newProxyInstance(
                    Statement.class.getClassLoader(),
                    new Class<?>[]{Statement.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "executeQuery":
                                if (throwTableNotFound) {
                                    throw new SQLException("ERROR: relation \"t_config\" does not exist");
                                }
                                return createResultSetProxy();
                            case "getConnection":
                                return owner;
                            case "close":
                                return null;
                            default:
                                return defaultValue(method.getReturnType());
                        }
                    });
        }

        private ResultSet createResultSetProxy() {
            AtomicBoolean consumed = new AtomicBoolean(false);
            return (ResultSet) Proxy.newProxyInstance(
                    ResultSet.class.getClassLoader(),
                    new Class<?>[]{ResultSet.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "next":
                                if (dbVersionValue != null && consumed.compareAndSet(false, true)) {
                                    return true;
                                }
                                return false;
                            case "getString":
                                return dbVersionValue;
                            case "close":
                                return null;
                            default:
                                return defaultValue(method.getReturnType());
                        }
                    });
        }

        private static Object defaultValue(Class<?> returnType) {
            if (!returnType.isPrimitive()) {
                return null;
            }
            if (returnType == boolean.class) {
                return false;
            }
            if (returnType == int.class) {
                return 0;
            }
            if (returnType == long.class) {
                return 0L;
            }
            return 0;
        }
    }
}
