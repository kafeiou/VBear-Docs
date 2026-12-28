package com.sismics.docs.core.util.indexing;

import com.sismics.docs.BaseTransactionalTest;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.Document;
import org.junit.Assert;
import org.junit.Test;

import java.util.Date;
import java.util.UUID;

/**
 * Verifies that {@link LuceneIndexingHandler} automatically recovers when its
 * {@code IndexWriter} is unexpectedly closed (e.g., following a tragic OOM event).
 */
public class LuceneIndexingHandlerRecoveryTest extends BaseTransactionalTest {

    @Test
    public void testAutoReopenAfterClosedIndexWriter() throws Exception {
        IndexingHandler handler = AppContext.getInstance().getIndexingHandler();
        Assert.assertTrue("Expected LuceneIndexingHandler", handler instanceof LuceneIndexingHandler);
        LuceneIndexingHandler luceneHandler = (LuceneIndexingHandler) handler;

        // Simulate a tragically closed IndexWriter
        luceneHandler.closeIndexWriterForTest();

        // Next write must transparently reopen IndexWriter and succeed without throwing AlreadyClosedException
        Document doc = new Document();
        doc.setId(UUID.randomUUID().toString());
        doc.setTitle("Lucene Recovery Verification Doc");
        doc.setDescription("Recovered after IndexWriter close");
        doc.setCreateDate(new Date());
        doc.setLanguage("eng");

        luceneHandler.createDocument(doc);
        luceneHandler.updateDocument(doc);
        luceneHandler.deleteDocument(doc.getId());
    }
}
