package com.sismics.util.jpa;

import com.sismics.util.ResourceUtil;
import org.junit.Assert;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Verifies that every incremental SQL migration script (dbupdate-000 through latest)
 * translates cleanly for PostgreSQL without leaving H2-only data types (such as {@code clob},
 * {@code longvarchar}, {@code datetime}, or {@code bit}).
 */
public class DialectUtilTest {
    private static final Pattern DISALLOWED_PG_TYPES = Pattern.compile(
            "(?i)\\b(clob|longvarchar|datetime|varchar_ignorecase|tinyint)\\b");
    private static final Pattern DISALLOWED_PG_TABLE_PREFIX = Pattern.compile(
            "(?i)\\b(cached|memory)\\s+table\\b");
    private static final Pattern DISALLOWED_PG_BIT = Pattern.compile(
            "(?i)\\bbit\\b");

    @Test
    public void testTransformToPostgresqlHandlesClobAndCaseInsensitiveTokens() {
        String ddl = "create cached table T_TEST (ID varchar(36) not null, BODY clob not null, BODY2 LONGVARCHAR, "
                + "FLAG bit default 0 not null, CREATED DATETIME not null);";
        String pg = DialectUtil.transformToPostgresql(ddl);
        Assert.assertFalse("clob must be transformed to text: " + pg, pg.toLowerCase().contains("clob"));
        Assert.assertFalse("longvarchar must be transformed to text: " + pg, pg.toLowerCase().contains("longvarchar"));
        Assert.assertFalse("datetime must be transformed to timestamp: " + pg, pg.toLowerCase().contains("datetime"));
        Assert.assertFalse("cached table must be transformed to table: " + pg, pg.toLowerCase().contains("cached table"));
        Assert.assertTrue("expected text type in: " + pg, pg.contains("BODY text not null"));
        Assert.assertTrue("expected text type for LONGVARCHAR in: " + pg, pg.contains("BODY2 text"));
        Assert.assertTrue("expected bool default false in: " + pg, pg.contains("bool default false not null"));
    }

    @Test
    public void testAllDbUpdateScriptsArePostgresqlSafe() throws Exception {
        List<String> scripts = ResourceUtil.list(DbOpenHelper.class, "/db/update/",
                (dir, name) -> name.matches("dbupdate-\\d{3}-\\d+\\.sql"));
        Assert.assertTrue("Expected at least 69 dbupdate scripts, found " + scripts.size(), scripts.size() >= 69);
        Collections.sort(scripts);

        for (String scriptName : scripts) {
            try (InputStream is = DbOpenHelper.class.getResourceAsStream("/db/update/" + scriptName)) {
                Assert.assertNotNull("Missing script resource: " + scriptName, is);
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    int lineNo = 0;
                    while ((line = reader.readLine()) != null) {
                        lineNo++;
                        String trimmed = line.trim();
                        if (trimmed.isEmpty() || trimmed.startsWith("--") || trimmed.startsWith("!H2!")) {
                            continue;
                        }
                        String raw = trimmed.startsWith("!PGSQL!") ? trimmed.substring(7) : trimmed;
                        if (raw.toUpperCase().startsWith("INSERT INTO") || raw.toUpperCase().startsWith("UPDATE ")) {
                            continue;
                        }
                        String pgSql = DialectUtil.transformToPostgresql(raw);
                        Assert.assertFalse(
                                scriptName + ":" + lineNo + " contains disallowed PostgreSQL type after transform: " + pgSql,
                                DISALLOWED_PG_TYPES.matcher(pgSql).find());
                        Assert.assertFalse(
                                scriptName + ":" + lineNo + " contains H2 table keyword after transform: " + pgSql,
                                DISALLOWED_PG_TABLE_PREFIX.matcher(pgSql).find());
                        Assert.assertFalse(
                                scriptName + ":" + lineNo + " contains untransformed BIT type after transform: " + pgSql,
                                DISALLOWED_PG_BIT.matcher(pgSql).find());
                    }
                }
            }
        }
    }
}
