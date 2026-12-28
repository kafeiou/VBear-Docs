package com.sismics.docs.core.service;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Unit tests for {@link ResticBackupService} snapshot ID validation and batch guardrails.
 */
public class ResticBackupServiceTest {

    @Test
    public void testParseAndValidateSnapshotIdsNormalizesAndDeduplicates() {
        List<String> parsed = ResticBackupService.parseAndValidateSnapshotIds(
                Arrays.asList("abcdef12, 12345678  abcdef12", "  99aabbccdd ", ""));
        Assert.assertEquals(Arrays.asList("abcdef12", "12345678", "99aabbccdd"), parsed);
    }

    @Test
    public void testParseAndValidateSnapshotIdsRejectsEmpty() {
        try {
            ResticBackupService.parseAndValidateSnapshotIds(Collections.emptyList());
            Assert.fail("Expected IllegalArgumentException for empty list");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().toLowerCase().contains("required"));
        }

        try {
            ResticBackupService.parseAndValidateSnapshotIds(Arrays.asList("   ", " , "));
            Assert.fail("Expected IllegalArgumentException for blank entries");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().toLowerCase().contains("required"));
        }
    }

    @Test
    public void testParseAndValidateSnapshotIdsRejectsInjectionAndMalformedIds() {
        String[] invalidSamples = {
                "--prune",
                "-r",
                "abc12",             // too short (< 6)
                "../bad;rm -rf /",
                "zzzzzzzz",          // non-hex
                "a".repeat(65)       // too long (> 64)
        };
        for (String sample : invalidSamples) {
            try {
                ResticBackupService.parseAndValidateSnapshotIds(Collections.singletonList(sample));
                Assert.fail("Expected IllegalArgumentException for malformed ID: " + sample);
            } catch (IllegalArgumentException expected) {
                Assert.assertTrue(expected.getMessage().contains("Invalid snapshot ID"));
            }
        }
    }

    @Test
    public void testParseAndValidateSnapshotIdsRejectsOverBatchLimit() {
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < ResticBackupService.MAX_DELETE_SNAPSHOT_BATCH + 1; i++) {
            tooMany.add(String.format("%08x", i + 1));
        }
        try {
            ResticBackupService.parseAndValidateSnapshotIds(tooMany);
            Assert.fail("Expected IllegalArgumentException when batch exceeds limit");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains(String.valueOf(ResticBackupService.MAX_DELETE_SNAPSHOT_BATCH)));
        }
    }
}
