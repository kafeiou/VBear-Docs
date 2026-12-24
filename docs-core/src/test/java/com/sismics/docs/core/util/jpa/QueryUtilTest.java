package com.sismics.docs.core.util.jpa;

import org.junit.Assert;
import org.junit.Test;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Date;

/**
 * Unit tests for {@link QueryUtil} temporal conversions (Hibernate 7 native SQL compatibility).
 */
public class QueryUtilTest {

    @Test
    public void testNullHandling() {
        Assert.assertNull(QueryUtil.toDate(null));
        Assert.assertNull(QueryUtil.toEpochMillis(null));
        Assert.assertEquals(0L, QueryUtil.toEpochMillisOrZero(null));
    }

    @Test
    public void testLegacyDateAndTimestamp() {
        Date now = new Date(1700000000000L);
        Assert.assertSame(now, QueryUtil.toDate(now));
        Assert.assertEquals(Long.valueOf(1700000000000L), QueryUtil.toEpochMillis(now));

        Timestamp ts = new Timestamp(1700000000123L);
        Assert.assertEquals(1700000000123L, QueryUtil.toEpochMillisOrZero(ts));
    }

    @Test
    public void testJavaTimeTypes() {
        LocalDateTime ldt = LocalDateTime.of(2026, 12, 24, 10, 30, 45);
        Assert.assertEquals(Timestamp.valueOf(ldt).getTime(), QueryUtil.toEpochMillisOrZero(ldt));

        Instant inst = Instant.ofEpochMilli(1766543210000L);
        Assert.assertEquals(Long.valueOf(1766543210000L), QueryUtil.toEpochMillis(inst));

        OffsetDateTime odt = OffsetDateTime.of(2026, 12, 24, 2, 30, 0, 0, ZoneOffset.UTC);
        Assert.assertEquals(odt.toInstant().toEpochMilli(), QueryUtil.toEpochMillisOrZero(odt));

        ZonedDateTime zdt = ZonedDateTime.of(2026, 12, 24, 2, 30, 0, 0, ZoneOffset.UTC);
        Assert.assertEquals(zdt.toInstant().toEpochMilli(), QueryUtil.toEpochMillisOrZero(zdt));

        LocalDate ld = LocalDate.of(2026, 12, 24);
        Assert.assertEquals(Timestamp.valueOf(ld.atStartOfDay()).getTime(), QueryUtil.toEpochMillisOrZero(ld));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testUnsupportedTypeThrows() {
        QueryUtil.toDate("2026-12-24");
    }
}
