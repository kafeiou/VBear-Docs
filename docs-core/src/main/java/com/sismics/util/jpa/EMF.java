package com.sismics.util.jpa;

import com.google.common.base.Strings;
import com.sismics.docs.core.util.DirectoryUtil;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.engine.jdbc.connections.spi.ConnectionProvider;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.internal.util.config.ConfigurationHelper;
import org.hibernate.service.ServiceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Persistence;
import javax.sql.DataSource;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;

/**
 * Entity manager factory backed by a single unified HikariCP connection pool.
 *
 * @author jtremeaux
 */
public final class EMF {
    private static final Logger log = LoggerFactory.getLogger(EMF.class);

    public static final int DEFAULT_POOL_SIZE = 30;
    public static final int MIN_POOL_SIZE = 5;
    public static final int MAX_POOL_SIZE = 100;

    public static final long DEFAULT_CONNECTION_TIMEOUT_MS = 30_000L;
    public static final long DEFAULT_IDLE_TIMEOUT_MS = 600_000L;
    public static final long DEFAULT_MAX_LIFETIME_MS = 1_800_000L;
    public static final long DEFAULT_LEAK_DETECTION_MS = 180_000L;
    private static final long MIN_HIKARI_LEAK_DETECTION_MS = 2_000L;

    private static Properties properties;

    private static EntityManagerFactory emfInstance;

    /**
     * Snapshot of live database connection pool metrics for admin monitoring.
     */
    public static final class PoolStats {
        public final String provider;
        public final String poolName;
        public final int active;
        public final int idle;
        public final int total;
        public final int waiting;
        public final int max;

        public PoolStats(String provider, String poolName, int active, int idle, int total, int waiting, int max) {
            this.provider = provider;
            this.poolName = poolName;
            this.active = active;
            this.idle = idle;
            this.total = total;
            this.waiting = waiting;
            this.max = max;
        }
    }

    static {
        try {
            Properties baseProps = loadBaseProperties();
            properties = buildHikariRuntimeProperties(baseProps);

            // Use a lightweight single-connection bootstrap registry strictly for schema migration,
            // then destroy it immediately so only ONE HikariCP pool runs in the JVM.
            Properties bootstrapProps = buildBootstrapMigrationProperties(baseProps);
            ConfigurationHelper.resolvePlaceHolders(bootstrapProps);
            ServiceRegistry initReg = new StandardServiceRegistryBuilder().applySettings(bootstrapProps).build();
            try {
                DbOpenHelper openHelper = new DbOpenHelper(initReg) {
                    @Override
                    public void onCreate() throws Exception {
                        executeAllScript(0);
                    }

                    @Override
                    public void onUpgrade(int oldVersion, int newVersion) throws Exception {
                        for (int version = oldVersion + 1; version <= newVersion; version++) {
                            executeAllScript(version);
                        }
                    }
                };
                openHelper.open();
            } finally {
                StandardServiceRegistryBuilder.destroy(initReg);
            }

            Properties runtimeProps = new Properties();
            runtimeProps.putAll(properties);
            emfInstance = Persistence.createEntityManagerFactory("transactions-optional", runtimeProps);
            log.info("Initialized EntityManagerFactory with HikariCP (maxPoolSize={}, connectionTimeoutMs={}, leakDetectionMs={})",
                    properties.getProperty("hibernate.hikari.maximumPoolSize"),
                    properties.getProperty("hibernate.hikari.connectionTimeout"),
                    properties.getProperty("hibernate.hikari.leakDetectionThreshold"));
        } catch (Throwable t) {
            log.error("Error creating EMF", t);
        }
    }

    /**
     * Parses and clamps {@code DATABASE_POOL_SIZE} to [{@value #MIN_POOL_SIZE}, {@value #MAX_POOL_SIZE}],
     * defaulting to {@value #DEFAULT_POOL_SIZE}.
     */
    public static int parsePoolSize(String raw) {
        if (Strings.isNullOrEmpty(raw)) {
            return DEFAULT_POOL_SIZE;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.max(MIN_POOL_SIZE, Math.min(MAX_POOL_SIZE, parsed));
        } catch (NumberFormatException e) {
            String safeRaw = raw.replace('\r', ' ').replace('\n', ' ');
            log.warn("Invalid DATABASE_POOL_SIZE '{}', falling back to default {}", safeRaw, DEFAULT_POOL_SIZE);
            return DEFAULT_POOL_SIZE;
        }
    }

    /**
     * Parses {@code DATABASE_LEAK_DETECTION_MS}. Returns {@code 0} (disabled) or a value clamped to
     * [{@value #MIN_HIKARI_LEAK_DETECTION_MS}, 3600000], defaulting to {@value #DEFAULT_LEAK_DETECTION_MS}.
     */
    public static long parseLeakDetectionThresholdMs(String raw) {
        if (Strings.isNullOrEmpty(raw)) {
            return DEFAULT_LEAK_DETECTION_MS;
        }
        try {
            long parsed = Long.parseLong(raw.trim());
            if (parsed <= 0L) {
                return 0L;
            }
            return Math.max(MIN_HIKARI_LEAK_DETECTION_MS, Math.min(3_600_000L, parsed));
        } catch (NumberFormatException e) {
            String safeRaw = raw.replace('\r', ' ').replace('\n', ' ');
            log.warn("Invalid DATABASE_LEAK_DETECTION_MS '{}', falling back to default {}", safeRaw, DEFAULT_LEAK_DETECTION_MS);
            return DEFAULT_LEAK_DETECTION_MS;
        }
    }

    private static Properties loadBaseProperties() {
        // Use properties file if exists (e.g. unit tests / dev profile)
        try {
            URL hibernatePropertiesUrl = EMF.class.getResource("/hibernate.properties");
            if (hibernatePropertiesUrl != null) {
                log.info("Configuring EntityManager from hibernate.properties");
                try (InputStream is = hibernatePropertiesUrl.openStream()) {
                    Properties props = new Properties();
                    props.load(is);
                    return props;
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            log.error("Error reading hibernate.properties", e);
        }

        // Use environment parameters
        String databaseUrl = System.getenv("DATABASE_URL");
        String databaseUsername = System.getenv("DATABASE_USER");
        String databasePassword = System.getenv("DATABASE_PASSWORD");
        String databasePoolSize = System.getenv("DATABASE_POOL_SIZE");

        log.info("Configuring EntityManager from environment parameters");
        Properties props = new Properties();
        Path dbDirectory = DirectoryUtil.getDbDirectory();
        String dbFile = dbDirectory.resolve("docs").toAbsolutePath().toString();
        if (Strings.isNullOrEmpty(databaseUrl)) {
            log.warn("Using an embedded H2 database. Only suitable for testing purpose, not for production!");
            props.put("hibernate.connection.driver_class", "org.h2.Driver");
            props.put("hibernate.dialect", "org.hibernate.dialect.H2Dialect");
            props.put("hibernate.connection.url", "jdbc:h2:file:" + dbFile + ";CACHE_SIZE=65536;LOCK_TIMEOUT=10000;MODE=LEGACY;NON_KEYWORDS=VALUE,USER");
            props.put("hibernate.connection.username", "sa");
        } else {
            props.put("hibernate.connection.driver_class", "org.postgresql.Driver");
            props.put("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect");
            props.put("hibernate.connection.url", databaseUrl);
            if (databaseUsername != null) {
                props.put("hibernate.connection.username", databaseUsername);
            }
            if (databasePassword != null) {
                props.put("hibernate.connection.password", databasePassword);
            }
        }
        props.put("hibernate.hbm2ddl.auto", "");
        props.put("hibernate.show_sql", "false");
        props.put("hibernate.format_sql", "false");
        props.put("hibernate.max_fetch_depth", "5");
        props.put("hibernate.cache.use_second_level_cache", "false");
        if (!Strings.isNullOrEmpty(databasePoolSize)) {
            props.put("hibernate.connection.pool_size", databasePoolSize);
        }
        return props;
    }

    static Properties buildBootstrapMigrationProperties(Properties baseProps) {
        Properties props = new Properties();
        props.putAll(baseProps);
        props.remove("hibernate.connection.provider_class");
        props.put("hibernate.connection.initial_pool_size", "1");
        props.put("hibernate.connection.pool_size", "1");
        props.put("hibernate.connection.pool_validation_interval", "5");
        props.put("hibernate.connection.autocommit", "false");
        props.put("hibernate.hikari.poolName", "VBear-BootstrapPool");
        props.put("hibernate.hikari.maximumPoolSize", "1");
        props.put("hibernate.hikari.minimumIdle", "1");
        props.put("hibernate.hikari.autoCommit", "false");
        return props;
    }

    private static Properties buildHikariRuntimeProperties(Properties baseProps) {
        Properties props = new Properties();
        props.putAll(baseProps);

        String rawPoolSize = System.getenv("DATABASE_POOL_SIZE");
        if (Strings.isNullOrEmpty(rawPoolSize)) {
            rawPoolSize = props.getProperty("hibernate.connection.pool_size");
        }
        int maxPoolSize = parsePoolSize(rawPoolSize);
        int minIdle = Math.min(5, maxPoolSize);
        long leakThresholdMs = parseLeakDetectionThresholdMs(System.getenv("DATABASE_LEAK_DETECTION_MS"));

        // Remove Hibernate built-in DriverManagerConnectionProvider settings to prevent conflicts
        props.remove("hibernate.connection.initial_pool_size");
        props.remove("hibernate.connection.pool_size");
        props.remove("hibernate.connection.pool_validation_interval");

        props.put("hibernate.connection.provider_class", "org.hibernate.hikaricp.internal.HikariCPConnectionProvider");
        props.put("hibernate.hikari.poolName", "VBear-HikariPool");
        props.put("hibernate.hikari.maximumPoolSize", String.valueOf(maxPoolSize));
        props.put("hibernate.hikari.minimumIdle", String.valueOf(minIdle));
        props.put("hibernate.hikari.connectionTimeout", String.valueOf(DEFAULT_CONNECTION_TIMEOUT_MS));
        props.put("hibernate.hikari.idleTimeout", String.valueOf(DEFAULT_IDLE_TIMEOUT_MS));
        props.put("hibernate.hikari.maxLifetime", String.valueOf(DEFAULT_MAX_LIFETIME_MS));
        if (leakThresholdMs > 0L) {
            props.put("hibernate.hikari.leakDetectionThreshold", String.valueOf(leakThresholdMs));
        }
        return props;
    }

    /**
     * Private constructor.
     */
    private EMF() {
    }

    /**
     * Returns an instance of EMF.
     *
     * @return Instance of EMF
     */
    public static EntityManagerFactory get() {
        return emfInstance;
    }

    public static boolean isDriverH2() {
        String driver = getDriver();
        return driver != null && driver.contains("h2");
    }

    public static boolean isDriverPostgresql() {
        String driver = getDriver();
        return driver != null && driver.contains("postgresql");
    }

    public static String getDriver() {
        return properties != null ? (String) properties.get("hibernate.connection.driver_class") : null;
    }

    private static ConnectionProvider getConnectionProvider() {
        if (emfInstance == null) {
            throw new IllegalStateException("EntityManagerFactory is not initialized");
        }
        SessionFactoryImplementor sf = emfInstance.unwrap(SessionFactoryImplementor.class);
        return sf.getServiceRegistry().getService(ConnectionProvider.class);
    }

    public static Connection obtainConnection() throws SQLException {
        return getConnectionProvider().getConnection();
    }

    public static void releaseConnection(Connection connection) throws SQLException {
        if (connection != null && emfInstance != null) {
            getConnectionProvider().closeConnection(connection);
        }
    }

    /**
     * Returns live HikariCP connection pool metrics, or {@code null} if unavailable.
     */
    public static PoolStats getPoolStats() {
        if (emfInstance == null) {
            return null;
        }
        try {
            ConnectionProvider cp = getConnectionProvider();
            if (cp == null) {
                return null;
            }
            DataSource ds = cp.unwrap(DataSource.class);
            if (ds instanceof HikariDataSource) {
                HikariDataSource hds = (HikariDataSource) ds;
                HikariPoolMXBean mx = hds.getHikariPoolMXBean();
                int max = hds.getMaximumPoolSize();
                String name = hds.getPoolName() != null ? hds.getPoolName() : "VBear-HikariPool";
                if (mx == null) {
                    return new PoolStats("HikariCP", name, 0, 0, 0, 0, max);
                }
                return new PoolStats(
                        "HikariCP",
                        name,
                        mx.getActiveConnections(),
                        mx.getIdleConnections(),
                        mx.getTotalConnections(),
                        mx.getThreadsAwaitingConnection(),
                        max);
            }
        } catch (Exception e) {
            log.debug("Unable to inspect HikariCP pool stats: {}", e.getMessage());
        }
        return null;
    }

    public static Properties getProperties() {
        return properties;
    }
}
