package com.sismics.docs.core.util.format;

import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.FileUtil;
import org.junit.Assert;
import org.junit.Test;

/**
 * Unit tests for PDF memory/DPI guardrails, file processing concurrency parsing,
 * and reference-counted file processing state tracking.
 */
public class PdfFormatHandlerMemoryTest {

    @Test
    public void testPdfBoxMemoryLimitAndOcrDpi() {
        Assert.assertEquals(16L * 1024L * 1024L, PdfFormatHandler.MAX_MAIN_MEMORY_BYTES);

        Assert.assertEquals(300f, PdfFormatHandler.resolveOcrRenderDpi(null), 0.01f);

        ConfigUtil.OcrConfig tesseractCfg = new ConfigUtil.OcrConfig(
                true, "tesseract", true, null, null, null, 60, null, false, null);
        Assert.assertEquals(300f, PdfFormatHandler.resolveOcrRenderDpi(tesseractCfg), 0.01f);

        ConfigUtil.OcrConfig ollamaCfg = new ConfigUtil.OcrConfig(
                true, "ollama", true, "http://localhost:11434", null, "qwen2.5vl", 60, null, false, null);
        Assert.assertEquals(200f, PdfFormatHandler.resolveOcrRenderDpi(ollamaCfg), 0.01f);

        ConfigUtil.OcrConfig openaiCfg = new ConfigUtil.OcrConfig(
                true, "openai", false, "http://localhost:8000/v1", "sk-test", "vision", 60, null, true, null);
        Assert.assertEquals(200f, PdfFormatHandler.resolveOcrRenderDpi(openaiCfg), 0.01f);
    }

    @Test
    public void testFileProcessingConcurrencyParsing() {
        Assert.assertEquals(2, AppContext.parseFileProcessingConcurrency(null));
        Assert.assertEquals(2, AppContext.parseFileProcessingConcurrency(""));
        Assert.assertEquals(2, AppContext.parseFileProcessingConcurrency("not-a-number"));
        Assert.assertEquals(1, AppContext.parseFileProcessingConcurrency("0"));
        Assert.assertEquals(1, AppContext.parseFileProcessingConcurrency("-5"));
        Assert.assertEquals(1, AppContext.parseFileProcessingConcurrency("1"));
        Assert.assertEquals(4, AppContext.parseFileProcessingConcurrency(" 4 "));
        Assert.assertEquals(8, AppContext.parseFileProcessingConcurrency("8"));
        Assert.assertEquals(8, AppContext.parseFileProcessingConcurrency("64"));
    }

    @Test
    public void testProcessingFileReferenceCounting() {
        String fid = "refcount-test-file-id";
        Assert.assertFalse(FileUtil.isProcessingFile(fid));

        FileUtil.startProcessingFile(fid);
        FileUtil.startProcessingFile(fid);
        Assert.assertTrue(FileUtil.isProcessingFile(fid));

        // First completion must not prematurely clear processing status while second event is pending
        FileUtil.endProcessingFile(fid);
        Assert.assertTrue(FileUtil.isProcessingFile(fid));

        // Second completion clears status cleanly
        FileUtil.endProcessingFile(fid);
        Assert.assertFalse(FileUtil.isProcessingFile(fid));

        // Extra end calls are safe no-ops
        FileUtil.endProcessingFile(fid);
        Assert.assertFalse(FileUtil.isProcessingFile(fid));
    }
}
