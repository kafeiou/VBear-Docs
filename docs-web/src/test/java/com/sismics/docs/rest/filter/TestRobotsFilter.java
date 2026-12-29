package com.sismics.docs.rest.filter;

import org.junit.Assert;
import org.junit.Test;

/**
 * Unit tests for {@link RobotsFilter} SPA entry no-cache matching and robots.txt generation.
 */
public class TestRobotsFilter {

    @Test
    public void testNoCacheEntryPaths() {
        Assert.assertTrue(RobotsFilter.isNoCacheEntryPath(""));
        Assert.assertTrue(RobotsFilter.isNoCacheEntryPath("/"));
        Assert.assertTrue(RobotsFilter.isNoCacheEntryPath("/index.html"));
        Assert.assertTrue(RobotsFilter.isNoCacheEntryPath("/share.html"));

        // Content-hashed static assets and API routes must NOT be flagged as HTML entry paths
        Assert.assertFalse(RobotsFilter.isNoCacheEntryPath("/assets/index-DdRcXPnK.js"));
        Assert.assertFalse(RobotsFilter.isNoCacheEntryPath("/assets/AppLayout-Bs0qtguk.css"));
        Assert.assertFalse(RobotsFilter.isNoCacheEntryPath("/api/app"));
        Assert.assertFalse(RobotsFilter.isNoCacheEntryPath("/robots.txt"));
    }

    @Test
    public void testBuildRobotsTxt() {
        Assert.assertEquals(RobotsFilter.ROBOTS_PRIVATE, RobotsFilter.buildRobotsTxt(false));
        Assert.assertEquals(RobotsFilter.ROBOTS_PUBLIC, RobotsFilter.buildRobotsTxt(true));
    }
}
