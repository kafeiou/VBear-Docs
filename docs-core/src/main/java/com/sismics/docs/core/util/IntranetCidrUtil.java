package com.sismics.docs.core.util;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure IPv4/IPv6 literal &amp; CIDR allowlist parser and matcher for intranet-only endpoints.
 * <p>
 * Security guardrails:
 * <ul>
 *   <li>Never resolves hostnames via DNS; strictly accepts numeric IPv4/IPv6 literals only.</li>
 *   <li>Rejects wildcard catch-all CIDRs ({@code 0.0.0.0/0} and {@code ::/0}, i.e., prefix length 0).</li>
 *   <li>Normalizes IPv4-mapped IPv6 addresses ({@code ::ffff:w.x.y.z}) to 4-byte IPv4 so IPv4 CIDRs match cleanly on dual-stack JVMs.</li>
 * </ul>
 */
public final class IntranetCidrUtil {

    public static final String DEFAULT_SUGGESTED_CIDRS =
            "127.0.0.1/32, ::1/128, 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16";

    public static final int MAX_ALLOWLIST_ENTRIES = 200;

    private static final Pattern IPV4_PATTERN = Pattern.compile(
            "^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");

    private static final Pattern IPV6_ALLOWED_CHARS = Pattern.compile("^[0-9a-fA-F:.]+$");

    private IntranetCidrUtil() {
    }

    /**
     * Immutable parsed CIDR entry.
     */
    public static final class CidrEntry {
        private final byte[] networkBytes;
        private final int prefixLength;
        private final String canonical;

        private CidrEntry(byte[] networkBytes, int prefixLength, String canonical) {
            this.networkBytes = networkBytes;
            this.prefixLength = prefixLength;
            this.canonical = canonical;
        }

        public int getPrefixLength() {
            return prefixLength;
        }

        public String getCanonical() {
            return canonical;
        }

        public boolean matchesBytes(byte[] addrBytes) {
            if (addrBytes == null || addrBytes.length != networkBytes.length) {
                return false;
            }
            int fullBytes = prefixLength / 8;
            int remBits = prefixLength % 8;
            for (int i = 0; i < fullBytes; i++) {
                if (addrBytes[i] != networkBytes[i]) {
                    return false;
                }
            }
            if (remBits > 0) {
                int mask = (0xFF << (8 - remBits)) & 0xFF;
                if ((addrBytes[fullBytes] & mask) != (networkBytes[fullBytes] & mask)) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * Parses and validates a single IP literal or CIDR entry.
     *
     * @param rawEntry IPv4/IPv6 literal with optional {@code /prefix}
     * @return Parsed CIDR entry
     * @throws IllegalArgumentException if invalid syntax, hostname, out-of-range prefix, or wildcard {@code /0}
     */
    public static CidrEntry parseEntry(String rawEntry) {
        if (rawEntry == null || rawEntry.trim().isEmpty()) {
            throw new IllegalArgumentException("Empty CIDR entry");
        }
        String trimmed = rawEntry.trim();
        String ipPart;
        String prefixPart = null;
        int slashIdx = trimmed.indexOf('/');
        if (slashIdx >= 0) {
            if (trimmed.indexOf('/', slashIdx + 1) >= 0) {
                throw new IllegalArgumentException("Invalid CIDR entry: " + trimmed);
            }
            ipPart = trimmed.substring(0, slashIdx).trim();
            prefixPart = trimmed.substring(slashIdx + 1).trim();
            if (prefixPart.isEmpty()) {
                throw new IllegalArgumentException("Missing CIDR prefix length: " + trimmed);
            }
        } else {
            ipPart = trimmed;
        }

        byte[] rawBytes = parseIpLiteralBytes(ipPart);
        if (rawBytes == null) {
            throw new IllegalArgumentException("Invalid IP address literal: " + ipPart);
        }

        int maxBits = rawBytes.length * 8;
        int prefixLength;
        if (prefixPart == null) {
            prefixLength = maxBits;
        } else {
            if (!prefixPart.matches("^\\d{1,3}$")) {
                throw new IllegalArgumentException("Invalid CIDR prefix length: " + trimmed);
            }
            try {
                prefixLength = Integer.parseInt(prefixPart);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid CIDR prefix length: " + trimmed, e);
            }
            if (prefixLength == 0) {
                throw new IllegalArgumentException("Wildcard CIDR /0 is not allowed: " + trimmed);
            }
            if (prefixLength < 1 || prefixLength > maxBits) {
                throw new IllegalArgumentException(
                        "CIDR prefix length out of range (1-" + maxBits + "): " + trimmed);
            }
        }

        byte[] masked = maskBytes(rawBytes, prefixLength);
        String canonicalHost;
        try {
            canonicalHost = InetAddress.getByAddress(masked).getHostAddress();
            if ("0:0:0:0:0:0:0:1".equals(canonicalHost)) {
                canonicalHost = "::1";
            }
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("Failed to format IP address: " + trimmed, e);
        }
        return new CidrEntry(masked, prefixLength, canonicalHost + "/" + prefixLength);
    }

    /**
     * Parses a comma/semicolon/whitespace/newline-separated allowlist string.
     *
     * @param raw Allowlist string (nullable/empty returns empty list)
     * @return Immutable list of validated CIDR entries
     * @throws IllegalArgumentException if any token is invalid or entry count exceeds {@link #MAX_ALLOWLIST_ENTRIES}
     */
    public static List<CidrEntry> parseAllowlist(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String[] tokens = raw.split("[,;\\r\\n]+");
        List<CidrEntry> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String token : tokens) {
            String t = token.trim();
            if (t.isEmpty()) {
                continue;
            }
            if (result.size() >= MAX_ALLOWLIST_ENTRIES) {
                throw new IllegalArgumentException(
                        "Too many CIDR entries (max " + MAX_ALLOWLIST_ENTRIES + ")");
            }
            CidrEntry entry = parseEntry(t);
            if (seen.add(entry.getCanonical())) {
                result.add(entry);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * Validates and normalizes an allowlist into a canonical comma-separated string.
     *
     * @param raw Allowlist string
     * @return Canonical comma-separated CIDR string (empty if blank)
     * @throws IllegalArgumentException if any entry is invalid
     */
    public static String normalizeAllowlist(String raw) {
        List<CidrEntry> entries = parseAllowlist(raw);
        if (entries.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(entries.get(i).getCanonical());
        }
        return sb.toString();
    }

    /**
     * Checks whether a TCP remote address matches any entry in the raw allowlist string.
     * Returns {@code false} cleanly if remoteAddr or allowlist is null/blank/invalid.
     */
    public static boolean matches(String remoteAddr, String rawAllowlist) {
        if (remoteAddr == null || remoteAddr.trim().isEmpty()
                || rawAllowlist == null || rawAllowlist.trim().isEmpty()) {
            return false;
        }
        byte[] addrBytes = parseIpLiteralBytes(remoteAddr);
        if (addrBytes == null) {
            return false;
        }
        try {
            List<CidrEntry> entries = parseAllowlist(rawAllowlist);
            return matches(addrBytes, entries);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Checks whether a TCP remote address matches any parsed CIDR entry.
     */
    public static boolean matches(String remoteAddr, List<CidrEntry> entries) {
        if (remoteAddr == null || entries == null || entries.isEmpty()) {
            return false;
        }
        byte[] addrBytes = parseIpLiteralBytes(remoteAddr);
        return addrBytes != null && matches(addrBytes, entries);
    }

    private static boolean matches(byte[] addrBytes, List<CidrEntry> entries) {
        for (CidrEntry entry : entries) {
            if (entry.matchesBytes(addrBytes)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Parses a strict numeric IPv4 or IPv6 literal into 4-byte (IPv4) or 16-byte (IPv6) array without DNS lookup.
     * Normalizes IPv4-mapped IPv6 addresses ({@code ::ffff:w.x.y.z}) to 4-byte IPv4.
     */
    static byte[] parseIpLiteralBytes(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        // Strip optional brackets [::1]
        if (s.startsWith("[") && s.endsWith("]") && s.length() > 2) {
            s = s.substring(1, s.length() - 1).trim();
        }
        // Strip optional IPv6 scope/zone ID (e.g. fe80::1%eth0)
        int zoneIdx = s.indexOf('%');
        if (zoneIdx >= 0) {
            s = s.substring(0, zoneIdx);
        }
        if (s.isEmpty()) {
            return null;
        }

        // Strict IPv4 check (zero DNS lookup)
        Matcher ipv4Matcher = IPV4_PATTERN.matcher(s);
        if (ipv4Matcher.matches()) {
            byte[] out = new byte[4];
            for (int i = 0; i < 4; i++) {
                String oct = ipv4Matcher.group(i + 1);
                // Reject ambiguous leading zeros like 010
                if (oct.length() > 1 && oct.startsWith("0")) {
                    return null;
                }
                int val = Integer.parseInt(oct);
                if (val < 0 || val > 255) {
                    return null;
                }
                out[i] = (byte) val;
            }
            return out;
        }

        // Strict IPv6 literal check (pure numeric RFC 4291 parser, ZERO DNS lookup)
        if (s.indexOf(':') < 0 || !IPV6_ALLOWED_CHARS.matcher(s).matches()) {
            return null;
        }
        byte[] ipv6 = parseIpv6LiteralBytes(s);
        if (ipv6 == null) {
            return null;
        }
        // Unwrap IPv4-mapped IPv6 (::ffff:a.b.c.d) to 4-byte IPv4 for dual-stack matching
        if (isIpv4MappedIpv6(ipv6)) {
            return new byte[] { ipv6[12], ipv6[13], ipv6[14], ipv6[15] };
        }
        return ipv6;
    }

    /**
     * Pure-Java RFC 4291 IPv6 literal parser (supports {@code ::} compression and trailing embedded IPv4).
     * Never performs any DNS lookup.
     */
    private static byte[] parseIpv6LiteralBytes(String s) {
        String addr = s;
        // Handle optional embedded IPv4 tail (e.g. ::ffff:192.168.1.1)
        int lastColon = addr.lastIndexOf(':');
        if (addr.indexOf('.') >= 0) {
            if (lastColon < 0) {
                return null;
            }
            String ipv4Tail = addr.substring(lastColon + 1);
            Matcher m = IPV4_PATTERN.matcher(ipv4Tail);
            if (!m.matches()) {
                return null;
            }
            int[] oct = new int[4];
            for (int i = 0; i < 4; i++) {
                String g = m.group(i + 1);
                if (g.length() > 1 && g.startsWith("0")) {
                    return null;
                }
                oct[i] = Integer.parseInt(g);
                if (oct[i] < 0 || oct[i] > 255) {
                    return null;
                }
            }
            int hi = (oct[0] << 8) | oct[1];
            int lo = (oct[2] << 8) | oct[3];
            addr = addr.substring(0, lastColon + 1)
                    + Integer.toHexString(hi) + ":" + Integer.toHexString(lo);
        }

        int dblIdx = addr.indexOf("::");
        if (dblIdx >= 0 && addr.indexOf("::", dblIdx + 2) >= 0) {
            return null; // Only one "::" allowed
        }

        List<Integer> head = new ArrayList<>();
        List<Integer> tail = new ArrayList<>();
        if (dblIdx >= 0) {
            String left = addr.substring(0, dblIdx);
            String right = addr.substring(dblIdx + 2);
            if (!left.isEmpty() && !parseHextets(left, head)) {
                return null;
            }
            if (!right.isEmpty() && !parseHextets(right, tail)) {
                return null;
            }
            if (head.size() + tail.size() >= 8) {
                return null; // "::" must compress at least one 16-bit group
            }
        } else {
            if (!parseHextets(addr, head) || head.size() != 8) {
                return null;
            }
        }

        byte[] out = new byte[16];
        int pos = 0;
        for (int v : head) {
            out[pos++] = (byte) ((v >>> 8) & 0xFF);
            out[pos++] = (byte) (v & 0xFF);
        }
        int zeroGroups = 8 - head.size() - tail.size();
        pos += zeroGroups * 2;
        for (int v : tail) {
            out[pos++] = (byte) ((v >>> 8) & 0xFF);
            out[pos++] = (byte) (v & 0xFF);
        }
        return out;
    }

    private static boolean parseHextets(String part, List<Integer> dest) {
        String[] groups = part.split(":", -1);
        for (String g : groups) {
            if (g.isEmpty() || g.length() > 4) {
                return false;
            }
            int val = 0;
            for (int i = 0; i < g.length(); i++) {
                int digit = Character.digit(g.charAt(i), 16);
                if (digit < 0) {
                    return false;
                }
                val = (val << 4) | digit;
            }
            dest.add(val);
        }
        return true;
    }

    private static boolean isIpv4MappedIpv6(byte[] b) {
        if (b.length != 16) {
            return false;
        }
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return (b[10] == (byte) 0xFF) && (b[11] == (byte) 0xFF);
    }

    private static byte[] maskBytes(byte[] raw, int prefixLength) {
        byte[] out = new byte[raw.length];
        int fullBytes = prefixLength / 8;
        int remBits = prefixLength % 8;
        for (int i = 0; i < fullBytes; i++) {
            out[i] = raw[i];
        }
        if (remBits > 0) {
            int mask = (0xFF << (8 - remBits)) & 0xFF;
            out[fullBytes] = (byte) (raw[fullBytes] & mask);
        }
        return out;
    }
}
