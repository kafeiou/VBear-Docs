package com.sismics.docs.core.util;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;
import java.util.Set;

/**
 * Unit tests for File Version Diff configuration parsing and formatting in {@link ConfigUtil}.
 */
public class FileDiffConfigTest {

    @Test
    public void testParseDefaultsAndCanonicalOrder() {
        // Unconfigured (null) defaults to all 4 categories in canonical order
        Set<String> def = ConfigUtil.parseFileDiffTypes(null);
        Assert.assertEquals(List.of("word", "excel", "text", "pdf"), List.copyOf(def));

        // Out-of-order + unknown tokens are normalized and filtered
        Set<String> partial = ConfigUtil.parseFileDiffTypes("PDF, unknown, Word, EXCEL");
        Assert.assertEquals(List.of("word", "excel", "pdf"), List.copyOf(partial));
    }

    @Test
    public void testEmptyAndNonePersistence() {
        Assert.assertTrue(ConfigUtil.parseFileDiffTypes("").isEmpty());
        Assert.assertTrue(ConfigUtil.parseFileDiffTypes("   ").isEmpty());
        Assert.assertTrue(ConfigUtil.parseFileDiffTypes("NONE").isEmpty());
        Assert.assertTrue(ConfigUtil.parseFileDiffTypes("none").isEmpty());

        Assert.assertEquals("NONE", ConfigUtil.formatFileDiffTypesForStorage(List.of()));
        Assert.assertEquals("NONE", ConfigUtil.formatFileDiffTypesForStorage(null));
        Assert.assertEquals("word,pdf", ConfigUtil.formatFileDiffTypesForStorage(List.of("pdf", "word", "bogus")));
    }

    @Test
    public void testFileDiffConfigAllowedChecks() {
        ConfigUtil.FileDiffConfig disabled = new ConfigUtil.FileDiffConfig(false, Set.of("word", "pdf"));
        Assert.assertFalse(disabled.isEnabled());
        Assert.assertFalse(disabled.isTypeAllowed("word"));

        ConfigUtil.FileDiffConfig enabled = new ConfigUtil.FileDiffConfig(true, Set.of("excel", "text"));
        Assert.assertTrue(enabled.isEnabled());
        Assert.assertTrue(enabled.isTypeAllowed("excel"));
        Assert.assertTrue(enabled.isTypeAllowed("TEXT"));
        Assert.assertFalse(enabled.isTypeAllowed("word"));
        Assert.assertFalse(enabled.isTypeAllowed("pdf"));
        Assert.assertFalse(enabled.isTypeAllowed(null));
    }
}
