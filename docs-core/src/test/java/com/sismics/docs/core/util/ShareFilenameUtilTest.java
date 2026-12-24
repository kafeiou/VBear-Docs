package com.sismics.docs.core.util;

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/**
 * Unit tests for {@link ShareFilenameUtil}.
 */
public class ShareFilenameUtilTest {

    @Test
    public void testPathTraversalAndIllegalCharsSanitized() {
        String res = ShareFilenameUtil.resolveUniqueFileName("../../etc/passwd:evil*.pdf", null, Collections.emptyList());
        Assert.assertFalse(res.contains(".."));
        Assert.assertFalse(res.contains("/"));
        Assert.assertFalse(res.contains("\\"));
        Assert.assertFalse(res.contains("*"));
        Assert.assertFalse(res.contains(":"));
        Assert.assertTrue(res.endsWith(".pdf"));
    }

    @Test
    public void testUploaderPrefixAndSequentialCollision() {
        String first = ShareFilenameUtil.resolveUniqueFileName("報價單.pdf", "宏達科技", Collections.emptyList());
        Assert.assertEquals("宏達科技_報價單.pdf", first);

        String second = ShareFilenameUtil.resolveUniqueFileName("報價單.pdf", "宏達科技", Collections.singletonList(first));
        Assert.assertEquals("宏達科技_報價單 (2).pdf", second);

        String third = ShareFilenameUtil.resolveUniqueFileName("報價單.pdf", "宏達科技", Arrays.asList(first, second));
        Assert.assertEquals("宏達科技_報價單 (3).pdf", third);
    }

    @Test
    public void testCaseInsensitiveCollisionAndExtensionPreservedOnTruncation() {
        String c = ShareFilenameUtil.resolveUniqueFileName("Proposal.PDF", null, Collections.singletonList("proposal.pdf"));
        Assert.assertEquals("Proposal (2).PDF", c);

        StringBuilder longBase = new StringBuilder();
        for (int i = 0; i < 240; i++) {
            longBase.append('a');
        }
        String longName = ShareFilenameUtil.resolveUniqueFileName(longBase + ".docx", "供應商A", Collections.emptyList());
        Assert.assertTrue(longName.length() <= ShareFilenameUtil.MAX_FILENAME_LENGTH);
        Assert.assertTrue(longName.endsWith(".docx"));
        Assert.assertTrue(longName.startsWith("供應商A_"));

        String longCollision = ShareFilenameUtil.resolveUniqueFileName(longBase + ".docx", "供應商A", Collections.singletonList(longName));
        Assert.assertTrue(longCollision.length() <= ShareFilenameUtil.MAX_FILENAME_LENGTH);
        Assert.assertTrue(longCollision.endsWith(" (2).docx"));
    }

    @Test
    public void testBlankOrControlCharInputsFallbackCleanly() {
        Assert.assertEquals("file", ShareFilenameUtil.resolveUniqueFileName("   ", " \r\n ", Collections.emptyList()));
        Assert.assertEquals("file (2)", ShareFilenameUtil.resolveUniqueFileName("...", null, Collections.singletonList("file")));
    }
}
