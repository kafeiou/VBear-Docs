package com.sismics.docs.core.util;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

/**
 * Unit tests for {@link IntranetCidrUtil}.
 */
public class IntranetCidrUtilTest {

    @Test
    public void testValidIpv4AndIpv6Matching() {
        String allowlist = "127.0.0.1/32, ::1, 10.0.0.0/8, 172.16.0.0/12, 192.168.10.0/24, 2001:db8::/32";
        List<IntranetCidrUtil.CidrEntry> entries = IntranetCidrUtil.parseAllowlist(allowlist);
        Assert.assertEquals(6, entries.size());

        // IPv4 matches
        Assert.assertTrue(IntranetCidrUtil.matches("127.0.0.1", entries));
        Assert.assertTrue(IntranetCidrUtil.matches("10.255.0.1", entries));
        Assert.assertTrue(IntranetCidrUtil.matches("172.16.0.1", entries));
        Assert.assertTrue(IntranetCidrUtil.matches("172.31.255.254", entries));
        Assert.assertTrue(IntranetCidrUtil.matches("192.168.10.42", entries));

        // Dual-stack IPv4-mapped IPv6 matches IPv4 CIDRs seamlessly
        Assert.assertTrue(IntranetCidrUtil.matches("::ffff:192.168.10.42", entries));
        Assert.assertTrue(IntranetCidrUtil.matches("::ffff:127.0.0.1", entries));

        // IPv6 matches (full expanded, compressed, bracketed, scoped)
        Assert.assertTrue(IntranetCidrUtil.matches("::1", entries));
        Assert.assertTrue(IntranetCidrUtil.matches("0:0:0:0:0:0:0:1", entries));
        Assert.assertTrue(IntranetCidrUtil.matches("[::1]", entries));
        Assert.assertTrue(IntranetCidrUtil.matches("2001:db8:abcd::1%eth0", entries));

        // Non-matches
        Assert.assertFalse(IntranetCidrUtil.matches("8.8.8.8", entries));
        Assert.assertFalse(IntranetCidrUtil.matches("172.32.0.1", entries));
        Assert.assertFalse(IntranetCidrUtil.matches("192.168.11.1", entries));
        Assert.assertFalse(IntranetCidrUtil.matches("2001:db9::1", entries));
        Assert.assertFalse(IntranetCidrUtil.matches("", entries));
        Assert.assertFalse(IntranetCidrUtil.matches(null, entries));
        Assert.assertFalse(IntranetCidrUtil.matches("localhost", entries));
    }

    @Test
    public void testNormalizationAndDeduplication() {
        String normalized = IntranetCidrUtil.normalizeAllowlist(
                "192.168.1.99/24\n192.168.1.0/24; 10.1.2.3, ::1");
        Assert.assertEquals("192.168.1.0/24, 10.1.2.3/32, ::1/128", normalized);
        Assert.assertEquals("", IntranetCidrUtil.normalizeAllowlist("  , \n ; "));
    }

    @Test
    public void testRejectWildcardAndInvalidEntries() {
        String[] invalid = {
                "0.0.0.0/0",
                "::/0",
                "192.168.1.0/33",
                "::1/129",
                "192.168.1.0/-1",
                "192.168.1.0/",
                "192.168.1.0/24/16",
                "999.1.1.1/24",
                "010.0.0.1/8",
                "intranet.company.local",
                "a:b.dead",
                "1::2::3",
                "192.168.1.1/abc"
        };
        for (String bad : invalid) {
            try {
                IntranetCidrUtil.parseEntry(bad);
                Assert.fail("Expected IllegalArgumentException for: " + bad);
            } catch (IllegalArgumentException expected) {
                // OK
            }
        }
    }
}
