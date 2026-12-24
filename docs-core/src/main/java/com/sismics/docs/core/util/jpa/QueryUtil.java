package com.sismics.docs.core.util.jpa;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.Map.Entry;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;

import com.sismics.util.context.ThreadLocalContext;

/**
 * Query utilities.
 *
 * @author jtremeaux 
 */
public class QueryUtil {

    /**
     * Converts a native SQL temporal column value into a {@link Date}.
     * Hibernate 7 maps native SQL {@code TIMESTAMP} columns to {@link LocalDateTime}
     * (or {@link Instant}/{@link OffsetDateTime}/{@link ZonedDateTime}/{@link LocalDate})
     * rather than {@link Timestamp}.
     *
     * @param value Raw column value from native query
     * @return Equivalent {@link Date}, or {@code null} if {@code value} is {@code null}
     */
    public static Date toDate(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Date) {
            return (Date) value;
        }
        if (value instanceof LocalDateTime) {
            return Timestamp.valueOf((LocalDateTime) value);
        }
        if (value instanceof Instant) {
            return Date.from((Instant) value);
        }
        if (value instanceof OffsetDateTime) {
            return Date.from(((OffsetDateTime) value).toInstant());
        }
        if (value instanceof ZonedDateTime) {
            return Date.from(((ZonedDateTime) value).toInstant());
        }
        if (value instanceof LocalDate) {
            return Timestamp.valueOf(((LocalDate) value).atStartOfDay());
        }
        throw new IllegalArgumentException("Unsupported temporal value type: " + value.getClass().getName());
    }

    /**
     * Converts a native SQL temporal column value to epoch milliseconds, or {@code null} if absent.
     *
     * @param value Raw column value from native query
     * @return Epoch milliseconds, or {@code null}
     */
    public static Long toEpochMillis(Object value) {
        Date d = toDate(value);
        return d == null ? null : d.getTime();
    }

    /**
     * Converts a native SQL temporal column value to epoch milliseconds, returning {@code 0L} if absent.
     *
     * @param value Raw column value from native query
     * @return Epoch milliseconds, or {@code 0L}
     */
    public static long toEpochMillisOrZero(Object value) {
        Date d = toDate(value);
        return d == null ? 0L : d.getTime();
    }

    /**
     * Creates a native query from the query parameters.
     * 
     * @param queryParam Query parameters
     * @return Native query
     */
    public static Query getNativeQuery(QueryParam queryParam) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query query = em.createNativeQuery(queryParam.getQueryString());
        for (Entry<String, Object> entry : queryParam.getParameterMap().entrySet()) {
            query.setParameter(entry.getKey(), entry.getValue());
        }
        return query;
    }
    
    /**
     * Returns sorted query parameters.
     * 
     * @param queryParam Query parameters
     * @param sortCriteria Sort criteria
     * @return Sorted query parameters
     */
    public static QueryParam getSortedQueryParam(QueryParam queryParam, SortCriteria sortCriteria) {
        StringBuilder sb = new StringBuilder(queryParam.getQueryString());
        if (sortCriteria != null) {
            sb.append(" order by c");
            sb.append(sortCriteria.getColumn());
            sb.append(sortCriteria.isAsc() ? " asc" : " desc");
            if (sortCriteria.getColumn() == 9) {
                sb.append(", c1 asc");
            }
        }
        
        return new QueryParam(sb.toString(), queryParam.getParameterMap());
    }
}
