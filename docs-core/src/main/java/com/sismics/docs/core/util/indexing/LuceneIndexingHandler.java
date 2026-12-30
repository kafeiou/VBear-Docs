package com.sismics.docs.core.util.indexing;

import com.google.common.base.Joiner;
import com.google.common.base.Strings;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.ConfigDao;
import com.sismics.docs.core.dao.TagDao;
import com.sismics.docs.core.dao.criteria.DocumentCriteria;
import com.sismics.docs.core.dao.dto.DocumentDto;
import com.sismics.docs.core.event.RebuildIndexAsyncEvent;
import com.sismics.docs.core.model.context.AppContext;
import com.sismics.docs.core.model.jpa.Config;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.util.DirectoryUtil;
import com.sismics.docs.core.util.SecurityUtil;
import com.sismics.docs.core.util.jpa.PaginatedList;
import com.sismics.docs.core.util.jpa.PaginatedLists;
import com.sismics.docs.core.util.jpa.QueryParam;
import com.sismics.docs.core.util.jpa.QueryUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.util.ClasspathScanner;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.CheckIndex;
import org.apache.lucene.index.ConcurrentMergeScheduler;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.queryparser.simple.SimpleQueryParser;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.WildcardQuery;
import org.apache.lucene.search.highlight.Highlighter;
import org.apache.lucene.search.highlight.QueryScorer;
import org.apache.lucene.search.highlight.SimpleHTMLEncoder;
import org.apache.lucene.search.highlight.SimpleHTMLFormatter;
import org.apache.lucene.search.spell.LuceneDictionary;
import org.apache.lucene.search.suggest.Lookup;
import org.apache.lucene.search.suggest.analyzing.FuzzySuggester;
import org.apache.lucene.store.AlreadyClosedException;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.NIOFSDirectory;
import org.apache.lucene.store.NoLockFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Lucene indexing handler.
 * Documents and files are indexed in Lucene, but only used for fulltext search.
 * Other search criteria are still using the database.
 *
 * @author bgamard
 */
@ClasspathScanner.Priority(100)
public class LuceneIndexingHandler implements IndexingHandler {
    /**
     * Logger.
     */
    private static final Logger log = LoggerFactory.getLogger(LuceneIndexingHandler.class);

    /**
     * Lucene directory.
     */
    private Directory directory;

    /**
     * Directory reader.
     */
    private DirectoryReader directoryReader;

    /**
     * Guard lock for DirectoryReader lifecycle & reference-counted reopen.
     */
    private final Object directoryReaderLock = new Object();

    /**
     * Index writer.
     */
    private volatile IndexWriter indexWriter;

    /**
     * Guard lock for IndexWriter lifecycle & recovery reopen.
     */
    private final Object indexWriterLock = new Object();

    /**
     * Set to true during application shutdown to avoid reopening a closed IndexWriter.
     */
    private volatile boolean shuttingDown = false;

    @Override
    public boolean accept() {
        // Embedded Lucene can always start
        return true;
    }

    @Override
    public void startUp() throws Exception {
        try {
            initLucene();
            if (directory instanceof ByteBuffersDirectory && !com.sismics.util.EnvironmentUtil.isUnitTest()) {
                // RAM directory starts empty after each server restart; rebuild index in background without OCR
                if (ReindexProgress.tryQueue(RebuildIndexAsyncEvent.OcrMode.NONE, false)) {
                    log.info("Scheduling automatic RAM Lucene index rebuild on startup");
                    AppContext.getInstance().getAsyncEventBus().post(
                            new RebuildIndexAsyncEvent(RebuildIndexAsyncEvent.OcrMode.NONE, false));
                }
            }
        } catch (Exception e) {
            // An error occurred initializing Lucene, the index is out of date or broken, delete everything
            log.info("Unable to initialize Lucene, cleaning up the index: " + e.getMessage());
            shutDown();
            indexWriter = null;
            directoryReader = null;
            directory = null;

            Path luceneDirectory = DirectoryUtil.getLuceneDirectory();
            if (Files.exists(luceneDirectory)) {
                Files.walk(luceneDirectory)
                        .sorted(Comparator.reverseOrder())
                        .map(Path::toFile)
                        .forEach(java.io.File::delete);
            }
            Files.createDirectories(luceneDirectory);

            // Re-initialize and schedule a full reindex under startup maintenance lock
            initLucene();
            ReindexProgress.tryQueue(RebuildIndexAsyncEvent.OcrMode.NONE, true);
            RebuildIndexAsyncEvent rebuildIndexAsyncEvent = new RebuildIndexAsyncEvent(RebuildIndexAsyncEvent.OcrMode.NONE, true);
            AppContext.getInstance().getAsyncEventBus().post(rebuildIndexAsyncEvent);
        }
    }

    private void initLucene() throws Exception {
        shuttingDown = false;
        ConfigDao configDao = new ConfigDao();
        Config luceneStorageConfig = configDao.getById(ConfigType.LUCENE_DIRECTORY_STORAGE);
        String luceneStorage = luceneStorageConfig == null ? null : luceneStorageConfig.getValue();

        // RAM directory storage by default
        if (luceneStorage == null || luceneStorage.equals("RAM")) {
            directory = new ByteBuffersDirectory();
            log.info("Using RAM Lucene storage");
        } else if (luceneStorage.equals("FILE")) {
            Path luceneDirectory = DirectoryUtil.getLuceneDirectory();
            log.info("Using file Lucene storage: {}", luceneDirectory);
            directory = new NIOFSDirectory(luceneDirectory, NoLockFactory.INSTANCE);
        }

        // Create an index writer
        synchronized (indexWriterLock) {
            indexWriter = createIndexWriter(directory);
        }

        // Check index version and rebuild it if necessary
        if (DirectoryReader.indexExists(directory)) {
            log.info("Checking index health and version");
            try (CheckIndex checkIndex = new CheckIndex(directory)) {
                CheckIndex.Status status = checkIndex.checkIndex();
                if (!status.clean) {
                    throw new Exception("Index is dirty");
                }
            }
        }
    }

    @Override
    public void shutDown() {
        shuttingDown = true;
        synchronized (indexWriterLock) {
            synchronized (directoryReaderLock) {
                if (directoryReader != null) {
                    try {
                        directoryReader.decRef();
                    } catch (IOException e) {
                        log.error("Error closing the index reader", e);
                    }
                    directoryReader = null;
                }
            }
            if (indexWriter != null) {
                try {
                    indexWriter.close();
                } catch (IOException e) {
                    log.error("Error closing the index writer, index may be corrupt", e);
                }
            }
            if (directory != null) {
                try {
                    directory.close();
                } catch (IOException e) {
                    log.error("Error closing Lucene index", e);
                }
            }
        }
    }

    private IndexWriter createIndexWriter(Directory targetDirectory) throws IOException {
        IndexWriterConfig config = new IndexWriterConfig(new StandardAnalyzer());
        config.setCommitOnClose(true);
        config.setMergeScheduler(new ConcurrentMergeScheduler());
        return new IndexWriter(targetDirectory, config);
    }

    private IndexWriter ensureOpenIndexWriter() throws IOException {
        IndexWriter writer = this.indexWriter;
        if (writer != null && writer.isOpen()) {
            return writer;
        }
        synchronized (indexWriterLock) {
            if (shuttingDown || directory == null) {
                return this.indexWriter;
            }
            if (this.indexWriter != null && this.indexWriter.isOpen()) {
                return this.indexWriter;
            }
            log.warn("Lucene IndexWriter was closed; automatically reopening IndexWriter (consider running a manual index rebuild if documents were written during an OOM)");
            this.indexWriter = createIndexWriter(directory);
            return this.indexWriter;
        }
    }

    /**
     * Package-private test hook to simulate a tragically closed IndexWriter.
     */
    void closeIndexWriterForTest() throws IOException {
        synchronized (indexWriterLock) {
            if (indexWriter != null && indexWriter.isOpen()) {
                indexWriter.close();
            }
        }
    }

    @Override
    public void clearIndex() {
        handle(IndexWriter::deleteAll);
    }

    @Override
    public void createDocuments(List<Document> documentList) {
        handle(indexWriter -> {
            for (Document document : documentList) {
                org.apache.lucene.document.Document luceneDocument = getDocumentFromDocument(document);
                indexWriter.addDocument(luceneDocument);
            }
        });
    }

    @Override
    public void createFiles(List<File> fileList) {
        handle(indexWriter -> {
            for (File file : fileList) {
                org.apache.lucene.document.Document luceneDocument = getDocumentFromFile(file);
                indexWriter.addDocument(luceneDocument);
            }
        });
    }

    @Override
    public void createDocument(final Document document) {
        handle(indexWriter -> {
            org.apache.lucene.document.Document luceneDocument = getDocumentFromDocument(document);
            indexWriter.addDocument(luceneDocument);
        });
    }

    @Override
    public void createFile(final File file) {
        handle(indexWriter -> {
            org.apache.lucene.document.Document luceneDocument = getDocumentFromFile(file);
            indexWriter.updateDocument(new Term("id", file.getId()), luceneDocument);
        });
    }

    @Override
    public void updateFile(final File file) {
        handle(indexWriter -> {
            org.apache.lucene.document.Document luceneDocument = getDocumentFromFile(file);
            indexWriter.updateDocument(new Term("id", file.getId()), luceneDocument);
        });
    }

    @Override
    public void updateDocument(final Document document) {
        handle(indexWriter -> {
            org.apache.lucene.document.Document luceneDocument = getDocumentFromDocument(document);
            indexWriter.updateDocument(new Term("id", document.getId()), luceneDocument);
        });
    }

    @Override
    public void deleteDocument(final String id) {
        handle(indexWriter -> indexWriter.deleteDocuments(new Term("id", id)));
    }

    @Override
    public void createAcl(String sourceId, PermType perm, String targetId) {
        // Lucene does not index ACLs
    }

    @Override
    public void deleteAcl(String sourceId, PermType perm, String targetId) {
        // Lucene does not index ACLs
    }

    @Override
    public void findByCriteria(PaginatedList<DocumentDto> paginatedList, List<String> suggestionList, DocumentCriteria criteria, SortCriteria sortCriteria) throws Exception {
        Map<String, Object> parameterMap = new HashMap<>();
        List<String> criteriaList = new ArrayList<>();
        Map<String, String> documentSearchMap = Maps.newHashMap();

        boolean scopedByTag = !Strings.isNullOrEmpty(criteria.getTagId());
        StringBuilder sb = new StringBuilder("select distinct d.DOC_ID_C c0, d.DOC_TITLE_C c1, d.DOC_DESCRIPTION_C c2, d.DOC_CREATEDATE_D c3, d.DOC_LANGUAGE_C c4, d.DOC_IDFILE_C, ");
        sb.append(" s.count c5, ");
        sb.append(" rs2.RTP_ID_C c7, rs2.RTP_NAME_C, d.DOC_UPDATEDATE_D c8, u.USE_USERNAME_C ");
        if (scopedByTag) {
            sb.append(", coalesce(dt_order.DOT_ORDER_N, 999999999) c9 ");
        }
        sb.append(" from T_DOCUMENT d ");
        sb.append(" left join T_USER u on u.USE_ID_C = d.DOC_IDUSER_C ");
        if (scopedByTag) {
            sb.append(" join T_DOCUMENT_TAG dt_order on dt_order.DOT_IDDOCUMENT_C = d.DOC_ID_C and dt_order.DOT_IDTAG_C = :scopedTagId and dt_order.DOT_DELETEDATE_D is null ");
            parameterMap.put("scopedTagId", criteria.getTagId());
        }
        sb.append(" left join (SELECT count(s.SHA_ID_C) count, ac.ACL_SOURCEID_C " +
                "   FROM T_SHARE s, T_ACL ac " +
                "   WHERE ac.ACL_TARGETID_C = s.SHA_ID_C AND ac.ACL_DELETEDATE_D IS NULL AND " +
                "         s.SHA_DELETEDATE_D IS NULL group by ac.ACL_SOURCEID_C) s on s.ACL_SOURCEID_C = d.DOC_ID_C ");
        sb.append(" left join (select rs.*, rs3.idDocument " +
                "from T_ROUTE_STEP rs " +
                "join (select r.RTE_IDDOCUMENT_C idDocument, rs.RTP_IDROUTE_C idRoute, min(rs.RTP_ORDER_N) minOrder from T_ROUTE_STEP rs join T_ROUTE r on r.RTE_ID_C = rs.RTP_IDROUTE_C and r.RTE_DELETEDATE_D is null where rs.RTP_DELETEDATE_D is null and rs.RTP_ENDDATE_D is null group by rs.RTP_IDROUTE_C, r.RTE_IDDOCUMENT_C) rs3 on rs.RTP_IDROUTE_C = rs3.idRoute and rs.RTP_ORDER_N = rs3.minOrder " +
                "where rs.RTP_IDTARGET_C in (:targetIdList)) rs2 on rs2.idDocument = d.DOC_ID_C ");

        // Add search criterias
        if (!SecurityUtil.skipAclCheck(criteria.getTargetIdList())) {
            // Read permission is enough for searching
            TagDao tagDao = new TagDao();
            Set<String> readableTagIds = tagDao.getReadableTagIds(criteria.getTargetIdList());
            sb.append(" left join T_ACL a on a.ACL_TARGETID_C in (:targetIdList) and a.ACL_SOURCEID_C = d.DOC_ID_C and a.ACL_PERM_C = 'READ' and a.ACL_DELETEDATE_D is null ");
            if (!readableTagIds.isEmpty()) {
                sb.append(" left join T_DOCUMENT_TAG dta on dta.DOT_IDDOCUMENT_C = d.DOC_ID_C and dta.DOT_IDTAG_C in (:readableTagIds) and dta.DOT_DELETEDATE_D is null ");
                criteriaList.add("(a.ACL_ID_C is not null or dta.DOT_ID_C is not null)");
                parameterMap.put("readableTagIds", readableTagIds);
            } else {
                criteriaList.add("a.ACL_ID_C is not null");
            }
        } else {
            // Even administrators must not see purely private personal-space documents of other users
            // (documents shared with any internal user/group other than the owner remain visible)
            TagDao tagDao = new TagDao();
            Set<String> otherPersonalTagIds = tagDao.getOtherUsersPersonalTagIds(criteria.getTargetIdList());
            if (!otherPersonalTagIds.isEmpty()) {
                criteriaList.add("not " + TagDao.buildPureOtherPersonalDocPredicateSql(
                        "d.DOC_ID_C", "d.DOC_IDUSER_C", "otherPersonalTagIds", true));
                parameterMap.put("otherPersonalTagIds", otherPersonalTagIds);
            }
        }
        parameterMap.put("targetIdList", criteria.getTargetIdList());
        if (!Strings.isNullOrEmpty(criteria.getSimpleSearch()) || !Strings.isNullOrEmpty(criteria.getFullSearch())) {
            documentSearchMap = search(criteria.getSimpleSearch(), criteria.getFullSearch());
            if (documentSearchMap.isEmpty()) {
                // If the search doesn't find any document, the request should return nothing
                documentSearchMap.put(UUID.randomUUID().toString(), null);
            }
            criteriaList.add("d.DOC_ID_C in :documentIdList");
            parameterMap.put("documentIdList", documentSearchMap.keySet());

            suggestSearchTerms(criteria.getFullSearch(), suggestionList);
        }
        if (criteria.getCreateDateMin() != null) {
            criteriaList.add("d.DOC_CREATEDATE_D >= :createDateMin");
            parameterMap.put("createDateMin", criteria.getCreateDateMin());
        }
        if (criteria.getCreateDateMax() != null) {
            criteriaList.add("d.DOC_CREATEDATE_D <= :createDateMax");
            parameterMap.put("createDateMax", criteria.getCreateDateMax());
        }
        if (criteria.getUpdateDateMin() != null) {
            criteriaList.add("d.DOC_UPDATEDATE_D >= :updateDateMin");
            parameterMap.put("updateDateMin", criteria.getUpdateDateMin());
        }
        if (criteria.getUpdateDateMax() != null) {
            criteriaList.add("d.DOC_UPDATEDATE_D <= :updateDateMax");
            parameterMap.put("updateDateMax", criteria.getUpdateDateMax());
        }
        if (!criteria.getTitleList().isEmpty()) {
            criteriaList.add("d.DOC_TITLE_C in :title");
            parameterMap.put("title", criteria.getTitleList());
        }
        if (!criteria.getTagIdList().isEmpty()) {
            int index = 0;
            for (List<String> tagIdList : criteria.getTagIdList()) {
                List<String> tagCriteriaList = Lists.newArrayList();
                for (String tagId : tagIdList) {
                    sb.append(String.format("left join T_DOCUMENT_TAG dt%d on dt%d.DOT_IDDOCUMENT_C = d.DOC_ID_C and dt%d.DOT_IDTAG_C = :tagId%d and dt%d.DOT_DELETEDATE_D is null ", index, index, index, index, index));
                    parameterMap.put("tagId" + index, tagId);
                    tagCriteriaList.add(String.format("dt%d.DOT_ID_C is not null", index));
                    index++;
                }
                criteriaList.add("(" + Joiner.on(" OR ").join(tagCriteriaList) + ")");
            }
        }
        if (!criteria.getExcludedTagIdList().isEmpty()) {
            int index = 0;
            for (List<String> tagIdList : criteria.getExcludedTagIdList()) {
                List<String> tagCriteriaList = Lists.newArrayList();
                for (String tagId : tagIdList) {
                    sb.append(String.format("left join T_DOCUMENT_TAG dtex%d on dtex%d.DOT_IDDOCUMENT_C = d.DOC_ID_C and dtex%d.DOT_IDTAG_C = :tagIdEx%d and dtex%d.DOT_DELETEDATE_D is null ", index, index, index, index, index));
                    parameterMap.put("tagIdEx" + index, tagId);
                    tagCriteriaList.add(String.format("dtex%d.DOT_ID_C is null", index));
                    index++;
                }
                criteriaList.add("(" + Joiner.on(" AND ").join(tagCriteriaList) + ")");
            }
        }
        if (criteria.getShared() != null && criteria.getShared()) {
            criteriaList.add("s.count > 0");
        }
        if (criteria.getMimeType() != null) {
            sb.append("left join T_FILE f0 on f0.FIL_IDDOC_C = d.DOC_ID_C and f0.FIL_MIMETYPE_C = :mimeType and f0.FIL_DELETEDATE_D is null");
            parameterMap.put("mimeType", criteria.getMimeType());
            criteriaList.add("f0.FIL_ID_C is not null");
        }
        if (criteria.getLanguage() != null) {
            criteriaList.add("d.DOC_LANGUAGE_C = :language");
            parameterMap.put("language", criteria.getLanguage());
        }
        if (criteria.getCreatorId() != null) {
            criteriaList.add("d.DOC_IDUSER_C = :creatorId");
            parameterMap.put("creatorId", criteria.getCreatorId());
        }
        if (criteria.getActiveRoute() != null && criteria.getActiveRoute()) {
            criteriaList.add("rs2.RTP_ID_C is not null");
        }

        criteriaList.add("d.DOC_DELETEDATE_D is null");
        criteriaList.add("d.DOC_WORKFLOWONLY_B = false");

        sb.append(" where ");
        sb.append(Joiner.on(" and ").join(criteriaList));

        // Perform the search
        if (scopedByTag && sortCriteria == null) {
            sortCriteria = new SortCriteria(9, true);
        }
        QueryParam queryParam = new QueryParam(sb.toString(), parameterMap);
        List<Object[]> l = PaginatedLists.executePaginatedQuery(paginatedList, queryParam, sortCriteria);

        // Assemble results
        List<DocumentDto> documentDtoList = new ArrayList<>();
        for (Object[] o : l) {
            int i = 0;
            DocumentDto documentDto = new DocumentDto();
            documentDto.setId((String) o[i++]);
            documentDto.setTitle((String) o[i++]);
            documentDto.setDescription((String) o[i++]);
            documentDto.setCreateTimestamp(QueryUtil.toEpochMillis(o[i++]));
            documentDto.setLanguage((String) o[i++]);
            documentDto.setFileId((String) o[i++]);
            Number shareCount = (Number) o[i++];
            documentDto.setShared(shareCount != null && shareCount.intValue() > 0);
            documentDto.setActiveRoute(o[i++] != null);
            documentDto.setCurrentStepName((String) o[i++]);
            documentDto.setUpdateTimestamp(QueryUtil.toEpochMillis(o[i++]));
            documentDto.setCreator((String) o[i++]);
            documentDto.setHighlight(documentSearchMap.get(documentDto.getId()));
            documentDtoList.add(documentDto);
        }

        paginatedList.setResultList(documentDtoList);
    }

    /**
     * Suggest search terms according to the user query.
     *
     * @param search User search query
     * @param suggestionList Suggestion of search query (updated by side effects)
     * @throws Exception e
     */
    private void suggestSearchTerms(String search, List<String> suggestionList) throws Exception {
        DirectoryReader reader = acquireDirectoryReader();
        if (reader == null) {
            return;
        }
        try {
            FuzzySuggester suggester = new FuzzySuggester(directory, "", new StandardAnalyzer());
            LuceneDictionary dictionary = new LuceneDictionary(reader, "title");
            suggester.build(dictionary);
            int lastIndex = search.lastIndexOf(' ');
            String suggestQuery = search.substring(Math.max(lastIndex, 0));
            List<Lookup.LookupResult> lookupResultList = suggester.lookup(suggestQuery, false, 10);
            for (Lookup.LookupResult lookupResult : lookupResultList) {
                suggestionList.add(lookupResult.key.toString());
            }
        } finally {
            releaseDirectoryReader(reader);
        }
    }

    private static final Pattern LUCENE_OPERATOR_PATTERN = Pattern.compile("[\"*?~|+\\-()]");
    private static final Pattern ALNUM_SUBSTRING_TOKEN_PATTERN = Pattern.compile("^[a-zA-Z0-9_]{2,}$");

    /**
     * Fulltext search in files and documents.
     *
     * @param simpleSearchQuery Search query on metadatas
     * @param fullSearchQuery Search query on all fields
     * @return Map of document IDs as key and highlight as value
     * @throws Exception e
     */
    Map<String, String> search(String simpleSearchQuery, String fullSearchQuery) throws Exception {
        // The fulltext query searches in all fields
        String simplePart = Strings.nullToEmpty(simpleSearchQuery).trim();
        String fullPart = Strings.nullToEmpty(fullSearchQuery).trim();
        String searchQuery = (simplePart + " " + fullPart).trim();

        // Build search query
        Analyzer analyzer = new StandardAnalyzer();

        // Search on documents and files
        BooleanQuery.Builder queryBuilder = new BooleanQuery.Builder();
        if (!searchQuery.isEmpty()) {
            String[] metaFields = new String[] {
                    "title", "description", "subject", "identifier", "publisher",
                    "format", "source", "type", "coverage", "rights", "filename"
            };
            for (String field : metaFields) {
                queryBuilder.add(buildFieldQuery(analyzer, field, searchQuery), BooleanClause.Occur.SHOULD);
            }
        }
        if (!fullPart.isEmpty()) {
            queryBuilder.add(buildFieldQuery(analyzer, "content", fullPart), BooleanClause.Occur.SHOULD);
        }
        BooleanQuery query = queryBuilder.build();

        // Search
        DirectoryReader reader = acquireDirectoryReader();
        Map<String, String> documentMap = Maps.newHashMap();
        if (reader == null) {
            // The directory reader is not yet initialized (probably because there is nothing indexed)
            return documentMap;
        }
        try {
            IndexSearcher searcher = new IndexSearcher(reader);
            TopDocs topDocs = searcher.search(query, Integer.MAX_VALUE);
            ScoreDoc[] docs = topDocs.scoreDocs;

            SimpleHTMLFormatter simpleHTMLFormatter = new SimpleHTMLFormatter("<strong>", "</strong>");
            SimpleHTMLEncoder simpleHTMLEncoder = new SimpleHTMLEncoder();
            Highlighter highlighter = new Highlighter(simpleHTMLFormatter, simpleHTMLEncoder, new QueryScorer(query));

            // Extract document IDs and highlights
            for (ScoreDoc doc : docs) {
                org.apache.lucene.document.Document document = searcher.storedFields().document(doc.doc);
                String type = document.get("doctype");
                String documentId = null;
                String highlight = null;
                if (type.equals("document")) {
                    documentId = document.get("id");
                } else if (type.equals("file")) {
                    documentId = document.get("document_id");
                    String content = document.get("content");
                    if (content != null) {
                        highlight = highlighter.getBestFragment(analyzer, "content", content);
                    }
                }

                if (documentId != null) {
                    if (highlight != null || !documentMap.containsKey(documentId)) {
                        documentMap.put(documentId, highlight);
                    }
                }
            }
        } finally {
            releaseDirectoryReader(reader);
        }

        return documentMap;
    }

    /**
     * Build a query for a single field, combining standard exact-token parsing with
     * substring wildcard matching for plain ASCII alphanumeric tokens (length >= 2)
     * so partial codes like "QP" or "0502" match indexed tokens such as "QP0502".
     */
    private Query buildFieldQuery(Analyzer analyzer, String field, String queryText) {
        Query baseQuery = buildQueryParser(analyzer, field).parse(queryText);
        if (Strings.isNullOrEmpty(queryText) || LUCENE_OPERATOR_PATTERN.matcher(queryText).find()) {
            return baseQuery;
        }
        String[] tokens = queryText.trim().split("\\s+");
        boolean hasAlnumToken = false;
        for (String token : tokens) {
            if (ALNUM_SUBSTRING_TOKEN_PATTERN.matcher(token).matches()) {
                hasAlnumToken = true;
                break;
            }
        }
        if (!hasAlnumToken) {
            return baseQuery;
        }

        BooleanQuery.Builder substringBuilder = new BooleanQuery.Builder();
        for (String token : tokens) {
            if (ALNUM_SUBSTRING_TOKEN_PATTERN.matcher(token).matches()) {
                substringBuilder.add(
                        new WildcardQuery(new Term(field, "*" + token.toLowerCase(Locale.ROOT) + "*")),
                        BooleanClause.Occur.MUST);
            } else {
                substringBuilder.add(buildQueryParser(analyzer, field).parse(token), BooleanClause.Occur.MUST);
            }
        }
        return new BooleanQuery.Builder()
                .add(baseQuery, BooleanClause.Occur.SHOULD)
                .add(substringBuilder.build(), BooleanClause.Occur.SHOULD)
                .build();
    }

    /**
     * Build a query parser for searching.
     *
     * @param analyzer Analyzer
     * @param field Field
     * @return Query parser
     */
    private SimpleQueryParser buildQueryParser(Analyzer analyzer, String field) {
        SimpleQueryParser simpleQueryParser = new SimpleQueryParser(analyzer, field);
        simpleQueryParser.setDefaultOperator(BooleanClause.Occur.MUST); // AND all the terms
        return simpleQueryParser;
    }

    /**
     * Build Lucene document from database document.
     *
     * @param document Document
     * @return Document
     */
    private org.apache.lucene.document.Document getDocumentFromDocument(Document document) {
        org.apache.lucene.document.Document luceneDocument = new org.apache.lucene.document.Document();
        luceneDocument.add(new StringField("id", document.getId(), Field.Store.YES));
        luceneDocument.add(new StringField("doctype", "document", Field.Store.YES));
        luceneDocument.add(new TextField("title", document.getTitle(), Field.Store.NO));
        if (document.getDescription() != null) {
            luceneDocument.add(new TextField("description", document.getDescription(), Field.Store.NO));
        }
        if (document.getSubject() != null) {
            luceneDocument.add(new TextField("subject", document.getSubject(), Field.Store.NO));
        }
        if (document.getIdentifier() != null) {
            luceneDocument.add(new TextField("identifier", document.getIdentifier(), Field.Store.NO));
        }
        if (document.getPublisher() != null) {
            luceneDocument.add(new TextField("publisher", document.getPublisher(), Field.Store.NO));
        }
        if (document.getFormat() != null) {
            luceneDocument.add(new TextField("format", document.getFormat(), Field.Store.NO));
        }
        if (document.getSource() != null) {
            luceneDocument.add(new TextField("source", document.getSource(), Field.Store.NO));
        }
        if (document.getType() != null) {
            luceneDocument.add(new TextField("type", document.getType(), Field.Store.NO));
        }
        if (document.getCoverage() != null) {
            luceneDocument.add(new TextField("coverage", document.getCoverage(), Field.Store.NO));
        }
        if (document.getRights() != null) {
            luceneDocument.add(new TextField("rights", document.getRights(), Field.Store.NO));
        }

        return luceneDocument;
    }

    /**
     * Build Lucene document from file.
     *
     * @param file File
     * @return Document
     */
    private org.apache.lucene.document.Document getDocumentFromFile(File file) {
        org.apache.lucene.document.Document luceneDocument = new org.apache.lucene.document.Document();
        luceneDocument.add(new StringField("id", file.getId(), Field.Store.YES));
        luceneDocument.add(new StringField("doctype", "file", Field.Store.YES));
        if (file.getName() != null) {
            luceneDocument.add(new TextField("filename", file.getName(), Field.Store.NO));
        }
        if (file.getDocumentId() != null) {
            luceneDocument.add(new StringField("document_id", file.getDocumentId(), Field.Store.YES));
        }
        if (file.getContent() != null) {
            luceneDocument.add(new TextField("content", file.getContent(), Field.Store.YES));
        }

        return luceneDocument;
    }

    /**
     * Thread-safely acquires a reference-counted {@link DirectoryReader}, reopening it whenever
     * the underlying Lucene index has committed new changes. Callers MUST invoke
     * {@link #releaseDirectoryReader(DirectoryReader)} in a {@code finally} block.
     *
     * @return an acquired DirectoryReader, or null if the index has no commits yet
     */
    private DirectoryReader acquireDirectoryReader() {
        synchronized (directoryReaderLock) {
            if (shuttingDown || directory == null) {
                return null;
            }
            if (directoryReader == null) {
                try {
                    if (!DirectoryReader.indexExists(directory)) {
                        return null;
                    }
                    directoryReader = DirectoryReader.open(directory);
                } catch (IOException e) {
                    log.error("Error creating the directory reader", e);
                    return null;
                }
            } else {
                try {
                    DirectoryReader newReader = DirectoryReader.openIfChanged(directoryReader);
                    if (newReader != null) {
                        DirectoryReader oldReader = directoryReader;
                        directoryReader = newReader;
                        try {
                            oldReader.decRef();
                        } catch (IOException e) {
                            log.warn("Error releasing previous directory reader", e);
                        }
                    }
                } catch (AlreadyClosedException e) {
                    log.warn("Lucene DirectoryReader was closed unexpectedly; reopening", e);
                    directoryReader = null;
                    try {
                        if (!DirectoryReader.indexExists(directory)) {
                            return null;
                        }
                        directoryReader = DirectoryReader.open(directory);
                    } catch (IOException reopenEx) {
                        log.error("Error reopening the directory reader", reopenEx);
                        return null;
                    }
                } catch (IOException e) {
                    log.error("Error while reopening the directory reader", e);
                }
            }

            if (directoryReader == null) {
                return null;
            }
            if (!directoryReader.tryIncRef()) {
                directoryReader = null;
                try {
                    if (!DirectoryReader.indexExists(directory)) {
                        return null;
                    }
                    directoryReader = DirectoryReader.open(directory);
                    if (!directoryReader.tryIncRef()) {
                        return null;
                    }
                } catch (IOException e) {
                    log.error("Error reopening closed directory reader", e);
                    return null;
                }
            }
            return directoryReader;
        }
    }

    private void releaseDirectoryReader(DirectoryReader reader) {
        if (reader == null) {
            return;
        }
        try {
            reader.decRef();
        } catch (IOException e) {
            log.warn("Error releasing directory reader reference", e);
        }
    }

    /**
     * Encapsulate a process into a Lucene context.
     *
     * @param runnable Runnable
     */
    private void handle(LuceneRunnable runnable) {
        if (shuttingDown) {
            return;
        }
        boolean retried = false;
        while (true) {
            IndexWriter writer;
            try {
                writer = ensureOpenIndexWriter();
                if (writer == null) {
                    log.error("Lucene IndexWriter is unavailable");
                    return;
                }
            } catch (Exception e) {
                log.error("Failed to reopen Lucene IndexWriter; please restart the server or rebuild the index", e);
                return;
            }

            try {
                runnable.run(writer);
                writer.commit();
                return;
            } catch (AlreadyClosedException e) {
                if (!retried && !shuttingDown) {
                    retried = true;
                    log.warn("Lucene IndexWriter closed unexpectedly; reopening and retrying write once", e);
                    continue;
                }
                log.error("Lucene IndexWriter remained closed after recovery retry; please restart the server or rebuild the index", e);
                return;
            } catch (IOException e) {
                log.error("Cannot commit index writer", e);
                return;
            } catch (Exception e) {
                log.error("Error in running index writing", e);
                try {
                    if (writer.isOpen()) {
                        writer.commit();
                    }
                } catch (Exception commitEx) {
                    log.error("Cannot commit index writer", commitEx);
                }
                return;
            }
        }
    }

    /**
     * Lucene runnable.
     *
     * @author bgamard
     */
    private interface LuceneRunnable {
        /**
         * Code to run in a Lucene context.
         *
         * @param indexWriter Index writer
         * @throws Exception e
         */
        void run(IndexWriter indexWriter) throws Exception;
    }
}
