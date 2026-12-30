package com.sismics.docs.core.util.indexing;

import com.sismics.docs.BaseTransactionalTest;
import com.sismics.docs.core.dao.criteria.DocumentCriteria;
import com.sismics.docs.core.dao.dto.DocumentDto;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.util.jpa.PaginatedList;
import com.sismics.docs.core.util.jpa.PaginatedLists;
import com.sismics.docs.core.util.jpa.SortCriteria;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Verifies that {@link LuceneIndexingHandler} automatically recovers when its
 * {@code IndexWriter} is unexpectedly closed (e.g., following a tragic OOM event),
 * and supports thread-safe concurrent reader refreshes with idempotent progressive file upserts.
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

    @Test
    public void testProgressiveFileUpsertAndConcurrentSearchSafety() throws Exception {
        IndexingHandler handler = AppContext.getInstance().getIndexingHandler();
        Assert.assertTrue("Expected LuceneIndexingHandler", handler instanceof LuceneIndexingHandler);
        LuceneIndexingHandler luceneHandler = (LuceneIndexingHandler) handler;

        String docId = UUID.randomUUID().toString();
        String fileId = UUID.randomUUID().toString();

        File file = new File();
        file.setId(fileId);
        file.setDocumentId(docId);
        file.setName("progressive_contract_alpha.pdf");
        file.setContent(null);

        // Pre-index metadata before OCR -> filename must already be searchable immediately
        luceneHandler.updateFile(file);
        Assert.assertTrue("Filename should be searchable before OCR completes",
                luceneHandler.search(null, "progressive_contract_alpha").containsKey(docId));

        // Progressive page 1 OCR upsert -> page 1 content searchable immediately
        file.setContent("PageOneUniqueToken991");
        luceneHandler.updateFile(file);
        Assert.assertTrue("Page 1 token should be searchable immediately after progressive flush",
                luceneHandler.search(null, "PageOneUniqueToken991").containsKey(docId));

        // Final upsert via createFile -> must replace idempotently without duplicate entries
        file.setContent("PageOneUniqueToken991 PageTwoUniqueToken992");
        luceneHandler.createFile(file);
        Assert.assertTrue("Page 2 token should be searchable immediately",
                luceneHandler.search(null, "PageTwoUniqueToken992").containsKey(docId));

        // Run concurrent writes and reference-counted reader searches across multiple threads
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                final int iter = i;
                tasks.add(() -> {
                    if (iter % 3 == 0) {
                        File updated = new File();
                        updated.setId(fileId);
                        updated.setDocumentId(docId);
                        updated.setName("progressive_contract_alpha.pdf");
                        updated.setContent("PageOneUniqueToken991 PageTwoUniqueToken992 IterToken" + iter);
                        luceneHandler.updateFile(updated);
                    } else {
                        Assert.assertTrue("Concurrent search must see indexed document without AlreadyClosedException",
                                luceneHandler.search(null, "PageTwoUniqueToken992").containsKey(docId));
                    }
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(tasks)) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
            luceneHandler.deleteDocument(fileId);
        }
    }
}
