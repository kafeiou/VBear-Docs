package com.sismics.docs.core.dao;

import com.google.common.base.Joiner;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.dao.criteria.TagCriteria;
import com.sismics.docs.core.dao.dto.TagDto;
import com.sismics.docs.core.model.jpa.DocumentTag;
import com.sismics.docs.core.model.jpa.Tag;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.SecurityUtil;
import com.sismics.docs.core.util.jpa.QueryParam;
import com.sismics.docs.core.util.jpa.QueryUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.persistence.EntityManager;
import jakarta.persistence.NoResultException;
import jakarta.persistence.Query;
import java.util.*;

/**
 * Tag DAO.
 * 
 * @author bgamard
 */
public class TagDao {
    public static final int MAX_TAG_DEPTH = 5;
    public static final String PERSONAL_ROOT_DEFAULT_NAME = "personal";
    public static final String PERSONAL_ROOT_DEFAULT_COLOR = "#0f766e";

    private static final Object[] PERSONAL_ROOT_LOCKS = new Object[128];
    static {
        for (int i = 0; i < PERSONAL_ROOT_LOCKS.length; i++) {
            PERSONAL_ROOT_LOCKS[i] = new Object();
        }
    }

    private static Object lockForUser(String userId) {
        int idx = (userId == null ? 0 : userId.hashCode()) & (PERSONAL_ROOT_LOCKS.length - 1);
        return PERSONAL_ROOT_LOCKS[idx];
    }

    /**
     * Finds the active personal space root tag owned by a user, if any.
     */
    @SuppressWarnings("unchecked")
    public Tag findPersonalRootByUserId(String userId) {
        if (userId == null) {
            return null;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery(
                "select t from Tag t where t.userId = :userId and t.personalRoot = true and t.deleteDate is null order by t.createDate asc");
        q.setParameter("userId", userId);
        q.setMaxResults(1);
        List<Tag> list = q.getResultList();
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * Lazily and idempotently ensures the given user has a single active personal space root tag
     * with exclusive READ+WRITE ACLs for that user only.
     */
    public Tag ensurePersonalRoot(String userId, String actorUserId) {
        if (userId == null || userId.isEmpty()) {
            return null;
        }
        synchronized (lockForUser(userId)) {
            Tag existing = findPersonalRootByUserId(userId);
            if (existing != null) {
                return existing;
            }
            Tag tag = new Tag();
            tag.setName(PERSONAL_ROOT_DEFAULT_NAME);
            tag.setColor(PERSONAL_ROOT_DEFAULT_COLOR);
            tag.setUserId(userId);
            tag.setParentId(null);
            tag.setOrder(-1);
            tag.setInheritAcl(true);
            tag.setHidden(false);
            tag.setPersonalRoot(true);
            tag.setBlockDownload(false);
            String actor = actorUserId != null ? actorUserId : userId;
            String id = create(tag, actor);

            AclDao aclDao = new AclDao();
            aclDao.ensureDirectUserReadWriteAcl(id, userId, actor);
            return tag;
        }
    }

    /**
     * Walks up the parent chain from tagId (cycle-safe) and returns the ancestor personal root tag,
     * or null if this tag belongs to the shared public tag space.
     */
    public Tag getPersonalRootOf(String tagId) {
        if (tagId == null) {
            return null;
        }
        Set<String> visited = new HashSet<>();
        String currentId = tagId;
        while (currentId != null && visited.add(currentId)) {
            Tag tag = getById(currentId);
            if (tag == null || tag.getDeleteDate() != null) {
                return null;
            }
            if (tag.isPersonalRoot()) {
                return tag;
            }
            currentId = tag.getParentId();
        }
        return null;
    }

    /**
     * Returns true if tagId is a personal root tag or a descendant of any personal root tag.
     */
    public boolean isPersonalTag(String tagId) {
        return getPersonalRootOf(tagId) != null;
    }

    /**
     * Returns the set of active tag IDs belonging to personal tag spaces whose owner is NOT
     * present in {@code targetIdList}. Used so even administrators (who normally bypass ACL checks)
     * never see or mutate other users' private personal tag spaces unless impersonating or delegated.
     */
    public Set<String> getOtherUsersPersonalTagIds(List<String> targetIdList) {
        return getOtherUsersPersonalTagIds(targetIdList, false);
    }

    /**
     * Returns the set of tag IDs (optionally including soft-deleted tags for audit log isolation)
     * belonging to personal tag spaces whose owner is NOT present in {@code targetIdList}.
     */
    @SuppressWarnings("unchecked")
    public Set<String> getOtherUsersPersonalTagIds(List<String> targetIdList, boolean includeDeleted) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        String sql = includeDeleted
                ? "select t.TAG_ID_C, t.TAG_IDPARENT_C, t.TAG_PERSONAL_ROOT_B, t.TAG_IDUSER_C from T_TAG t"
                : "select t.TAG_ID_C, t.TAG_IDPARENT_C, t.TAG_PERSONAL_ROOT_B, t.TAG_IDUSER_C from T_TAG t where t.TAG_DELETEDATE_D is null";
        List<Object[]> rows = em.createNativeQuery(sql).getResultList();
        Map<String, String> parentMap = new HashMap<>();
        Map<String, String> personalRootOwnerMap = new HashMap<>();
        for (Object[] row : rows) {
            String id = (String) row[0];
            parentMap.put(id, (String) row[1]);
            boolean isRoot = row[2] != null && ((row[2] instanceof Boolean)
                    ? (Boolean) row[2]
                    : ((Number) row[2]).intValue() != 0);
            if (isRoot) {
                personalRootOwnerMap.put(id, (String) row[3]);
            }
        }
        if (personalRootOwnerMap.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> targetSet = targetIdList == null ? Collections.emptySet() : new HashSet<>(targetIdList);
        Set<String> excluded = new HashSet<>();
        for (String id : parentMap.keySet()) {
            Set<String> visited = new HashSet<>();
            String curr = id;
            while (curr != null && visited.add(curr)) {
                String ownerId = personalRootOwnerMap.get(curr);
                if (ownerId != null) {
                    if (!targetSet.contains(ownerId)) {
                        excluded.add(id);
                    }
                    break;
                }
                curr = parentMap.get(curr);
            }
        }
        return excluded;
    }

    /**
     * Builds a pure ANSI SQL predicate evaluating to true when a document belongs purely to
     * another user's personal tag space (at least one tag in {@code :otherPersonalTagParamName},
     * zero active tags outside it, and zero active direct READ/WRITE ACLs granted to any
     * internal user or group other than the document owner). Anonymous share links (T_SHARE)
     * do not break personal privacy.
     *
     * @param docIdExpr SQL expression for the document ID (e.g. "d.DOC_ID_C")
     * @param docOwnerExpr SQL expression for the document owner ID (e.g. "d.DOC_IDUSER_C"),
     *                     or null to resolve via a subquery on T_DOCUMENT
     * @param otherPersonalTagParamName Named query parameter holding other users' personal tag IDs
     * @param activeTagsOnly Whether the presence check requires DOT_DELETEDATE_D is null
     */
    public static String buildPureOtherPersonalDocPredicateSql(
            String docIdExpr,
            String docOwnerExpr,
            String otherPersonalTagParamName,
            boolean activeTagsOnly) {
        String dtpActive = activeTagsOnly ? " and dtp.DOT_DELETEDATE_D is null" : "";
        String noOtherInternalAclClause;
        if (docOwnerExpr != null) {
            noOtherInternalAclClause = "not exists ("
                    + "select 1 from T_ACL ap where ap.ACL_SOURCEID_C = " + docIdExpr
                    + " and ap.ACL_DELETEDATE_D is null and ap.ACL_PERM_C in ('READ', 'WRITE') "
                    + " and ap.ACL_TARGETID_C <> " + docOwnerExpr
                    + " and (exists (select 1 from T_USER u2 where u2.USE_ID_C = ap.ACL_TARGETID_C) "
                    + "      or exists (select 1 from T_GROUP g2 where g2.GRP_ID_C = ap.ACL_TARGETID_C))"
                    + ")";
        } else {
            noOtherInternalAclClause = "exists ("
                    + "select 1 from T_DOCUMENT pd where pd.DOC_ID_C = " + docIdExpr
                    + " and not exists ("
                    + "   select 1 from T_ACL ap where ap.ACL_SOURCEID_C = pd.DOC_ID_C "
                    + "   and ap.ACL_DELETEDATE_D is null and ap.ACL_PERM_C in ('READ', 'WRITE') "
                    + "   and ap.ACL_TARGETID_C <> pd.DOC_IDUSER_C "
                    + "   and (exists (select 1 from T_USER u2 where u2.USE_ID_C = ap.ACL_TARGETID_C) "
                    + "        or exists (select 1 from T_GROUP g2 where g2.GRP_ID_C = ap.ACL_TARGETID_C))"
                    + " )"
                    + ")";
        }
        return "("
                + "exists (select 1 from T_DOCUMENT_TAG dtp where dtp.DOT_IDDOCUMENT_C = " + docIdExpr
                + dtpActive + " and dtp.DOT_IDTAG_C in (:" + otherPersonalTagParamName + ")) "
                + "and not exists (select 1 from T_DOCUMENT_TAG dtn where dtn.DOT_IDDOCUMENT_C = " + docIdExpr
                + " and dtn.DOT_DELETEDATE_D is null and dtn.DOT_IDTAG_C not in (:" + otherPersonalTagParamName + ")) "
                + "and " + noOtherInternalAclClause
                + ")";
    }

    /**
     * Computes 1-based depth of a tag (1 for a root tag, 2 for its child, etc.).
     */
    public int getDepth(String tagId) {
        if (tagId == null) {
            return 0;
        }
        int depth = 0;
        Set<String> visited = new HashSet<>();
        String currentId = tagId;
        while (currentId != null && visited.add(currentId)) {
            Tag tag = getById(currentId);
            if (tag == null || tag.getDeleteDate() != null) {
                break;
            }
            depth++;
            currentId = tag.getParentId();
        }
        return depth;
    }

    /**
     * Computes the maximum subtree height rooted at tagId (1 for a leaf tag).
     */
    @SuppressWarnings("unchecked")
    public int getMaxSubtreeDepth(String tagId) {
        if (tagId == null) {
            return 0;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<Object[]> rows = em.createQuery("select t.id, t.parentId from Tag t where t.deleteDate is null").getResultList();
        Map<String, List<String>> children = new HashMap<>();
        for (Object[] row : rows) {
            String id = (String) row[0];
            String parentId = (String) row[1];
            if (parentId != null) {
                children.computeIfAbsent(parentId, k -> new ArrayList<>()).add(id);
            }
        }
        return computeSubtreeHeight(tagId, children, new HashSet<>());
    }

    private int computeSubtreeHeight(String id, Map<String, List<String>> children, Set<String> visited) {
        if (!visited.add(id)) {
            return 0;
        }
        int maxChild = 0;
        for (String childId : children.getOrDefault(id, Collections.emptyList())) {
            maxChild = Math.max(maxChild, computeSubtreeHeight(childId, children, visited));
        }
        return 1 + maxChild;
    }
    /**
     * Gets a tag by its ID.
     * 
     * @param id Tag ID
     * @return Tag
     */
    public Tag getById(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        try {
            return em.find(Tag.class, id);
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Returns the list of all active tags owned by a user.
     *
     * @param userId User ID
     * @return List of active tags
     */
    @SuppressWarnings("unchecked")
    public List<Tag> findByUserId(String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select t from Tag t where t.userId = :userId and t.deleteDate is null");
        q.setParameter("userId", userId);
        return q.getResultList();
    }
    
    /**
     * Update tags on a document.
     * 
     * @param documentId Document ID
     * @param tagIdSet Set of tag ID
     */
    public void updateTagList(String documentId, Set<String> tagIdSet) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        
        // Get current tag links
        Query q = em.createQuery("select dt from DocumentTag dt where dt.documentId = :documentId and dt.deleteDate is null");
        q.setParameter("documentId", documentId);
        @SuppressWarnings("unchecked")
        List<DocumentTag> documentTagList = q.getResultList();
        
        // Deleting tags no longer linked
        for (DocumentTag documentTag : documentTagList) {
            if (!tagIdSet.contains(documentTag.getTagId())) {
                documentTag.setDeleteDate(new Date());
            }
        }
        
        // Adding new tag links
        for (String tagId : tagIdSet) {
            boolean found = false;
            for (DocumentTag documentTag : documentTagList) {
                if (documentTag.getTagId().equals(tagId)) {
                    found = true;
                    break;
                }
            }
            
            if (!found) {
                DocumentTag documentTag = new DocumentTag();
                documentTag.setId(UUID.randomUUID().toString());
                documentTag.setDocumentId(documentId);
                documentTag.setTagId(tagId);
                Integer maxOrder = getMaxDocumentOrderByTag(tagId);
                documentTag.setOrder(maxOrder == null ? 0 : maxOrder + 1);
                em.persist(documentTag);
            }
        }
    }
    
    /**
     * Creates a new tag.
     * 
     * @param tag Tag
     * @param userId User ID
     * @return New ID
     */
    public String create(Tag tag, String userId) {
        // Create the UUID
        tag.setId(UUID.randomUUID().toString());
        
        // Compute initial order if not set
        if (tag.getOrder() == null) {
            Integer max = getMaxOrderByParent(tag.getParentId());
            tag.setOrder(max == null ? 0 : max + 1);
        }
        
        // Create the tag
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        tag.setCreateDate(new Date());
        em.persist(tag);
        
        // Create audit log
        AuditLogUtil.create(tag, AuditLogType.CREATE, userId);
        
        return tag.getId();
    }
    
    /**
     * Check if a tag has active children.
     * 
     * @param tagId Tag ID
     * @return True if tag has children
     */
    public boolean hasChildren(String tagId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select count(t.id) from Tag t where t.parentId = :tagId and t.deleteDate is null");
        q.setParameter("tagId", tagId);
        Long count = (Long) q.getSingleResult();
        return count != null && count > 0;
    }

    /**
     * Deletes a tag.
     * 
     * @param tagId Tag ID
     * @param userId User ID
     */
    public void delete(String tagId, String userId) {
        if (hasChildren(tagId)) {
            throw new IllegalStateException("Cannot delete a tag that has child tags");
        }

        EntityManager em = ThreadLocalContext.get().getEntityManager();
            
        // Get the tag
        Query q = em.createQuery("select t from Tag t where t.id = :id and t.deleteDate is null");
        q.setParameter("id", tagId);
        Tag tagDb = (Tag) q.getSingleResult();
        
        // Delete the tag
        Date dateNow = new Date();
        tagDb.setDeleteDate(dateNow);

        // Delete linked data
        q = em.createQuery("update DocumentTag dt set dt.deleteDate = :dateNow where dt.tagId = :tagId and dt.deleteDate is null");
        q.setParameter("dateNow", dateNow);
        q.setParameter("tagId", tagId);
        q.executeUpdate();

        q = em.createQuery("update Acl a set a.deleteDate = :dateNow where a.sourceId = :tagId and a.deleteDate is null");
        q.setParameter("tagId", tagId);
        q.setParameter("dateNow", dateNow);
        q.executeUpdate();

        q = em.createQuery("update Tag t set t.parentId = null where t.parentId = :tagId and t.deleteDate is null");
        q.setParameter("tagId", tagId);
        q.executeUpdate();
        
        // Create audit log
        AuditLogUtil.create(tagDb, AuditLogType.DELETE, userId);
    }
    
    /**
     * Update a tag.
     * 
     * @param tag Tag to update
     * @param userId User ID
     * @return Updated tag
     */
    public Tag update(Tag tag, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        
        // Get the tag
        Query q = em.createQuery("select t from Tag t where t.id = :id and t.deleteDate is null");
        q.setParameter("id", tag.getId());
        Tag tagDb = (Tag) q.getSingleResult();
        
        // Update the tag
        if (tag.getUserId() != null) {
            tagDb.setUserId(tag.getUserId());
        }
        tagDb.setName(tag.getName());
        tagDb.setColor(tag.getColor());
        tagDb.setDescription(tag.getDescription());
        tagDb.setParentId(tag.getParentId());
        tagDb.setOrder(tag.getOrder());
        tagDb.setInheritAcl(tag.isInheritAcl());
        tagDb.setHidden(tag.isHidden());
        tagDb.setPersonalRoot(tag.isPersonalRoot());
        tagDb.setBlockDownload(tag.isBlockDownload());
        
        // Create audit log
        AuditLogUtil.create(tagDb, AuditLogType.UPDATE, userId);
        
        return tagDb;
    }

    /**
     * Traverses upward from tagId collecting effective ACL tag IDs.
     * Stops traversal if a tag has inheritAcl == false or is soft-deleted.
     * Protected against cyclic references.
     *
     * @param tagId Starting tag ID
     * @return List of effective tag IDs (starting with tagId and ancestors until inheritance is broken)
     */
    public List<String> getEffectiveAclTagIds(String tagId) {
        List<String> effectiveIds = new ArrayList<>();
        if (tagId == null) {
            return effectiveIds;
        }
        Set<String> visited = new HashSet<>();
        String currentId = tagId;
        while (currentId != null && visited.add(currentId)) {
            effectiveIds.add(currentId);
            Tag tag = getById(currentId);
            if (tag == null || tag.getDeleteDate() != null || !tag.isInheritAcl()) {
                break;
            }
            currentId = tag.getParentId();
        }
        return effectiveIds;
    }

    /**
     * Returns union of effective ACL tag IDs for a collection of tag IDs.
     *
     * @param tagIds Collection of tag IDs
     * @return Set of effective tag IDs
     */
    public Set<String> getEffectiveAclTagIds(Collection<String> tagIds) {
        Set<String> result = new HashSet<>();
        if (tagIds == null || tagIds.isEmpty()) {
            return result;
        }
        for (String tagId : tagIds) {
            result.addAll(getEffectiveAclTagIds(tagId));
        }
        return result;
    }

    /**
     * Returns the set of all tag IDs that are readable by the given targets,
     * taking into account ancestor ACL inheritance and broken inheritance boundaries.
     *
     * @param targetIdList List of target IDs (user, groups, shares)
     * @return Set of readable tag IDs
     */
    public Set<String> getReadableTagIds(List<String> targetIdList) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        if (SecurityUtil.skipAclCheck(targetIdList)) {
            Query q = em.createQuery("select t.id from Tag t where t.deleteDate is null");
            @SuppressWarnings("unchecked")
            List<String> allIds = q.getResultList();
            Set<String> result = new HashSet<>(allIds);
            result.removeAll(getOtherUsersPersonalTagIds(targetIdList));
            return result;
        }
        if (targetIdList == null || targetIdList.isEmpty()) {
            return Collections.emptySet();
        }

        // Get all active tags
        Query q = em.createQuery("select t.id, t.parentId, t.inheritAcl from Tag t where t.deleteDate is null");
        @SuppressWarnings("unchecked")
        List<Object[]> allTags = q.getResultList();
        Map<String, String> parentMap = new HashMap<>();
        Map<String, Boolean> inheritMap = new HashMap<>();
        for (Object[] row : allTags) {
            String id = (String) row[0];
            String parentId = (String) row[1];
            Boolean inherit = (Boolean) row[2];
            parentMap.put(id, parentId);
            inheritMap.put(id, inherit == null ? true : inherit);
        }

        // Get all tags with direct READ or WRITE ACL
        Query aclQuery = em.createNativeQuery("select distinct a.ACL_SOURCEID_C from T_ACL a " +
                "where a.ACL_TARGETID_C in (:targetIdList) and a.ACL_PERM_C in ('READ', 'WRITE') and a.ACL_DELETEDATE_D is null");
        aclQuery.setParameter("targetIdList", targetIdList);
        @SuppressWarnings("unchecked")
        List<String> grantedList = aclQuery.getResultList();
        Set<String> grantedSet = new HashSet<>(grantedList);

        // Compute readable tags via upward inheritance
        Set<String> readableTagIds = new HashSet<>();
        for (String tagId : parentMap.keySet()) {
            Set<String> visited = new HashSet<>();
            String curr = tagId;
            while (curr != null && visited.add(curr)) {
                if (grantedSet.contains(curr)) {
                    readableTagIds.add(tagId);
                    break;
                }
                Boolean inherit = inheritMap.get(curr);
                if (inherit == null || !inherit) {
                    break;
                }
                curr = parentMap.get(curr);
            }
        }
        return readableTagIds;
    }

    /**
     * Returns the set of ancestor tag IDs that are not readable themselves, but are necessary
     * path containers for the user to navigate to their accessible tags in the hierarchy.
     *
     * @param readableTagIds Set of tag IDs readable by the user
     * @return Set of container tag IDs
     */
    public Set<String> getContainerTagIds(Set<String> readableTagIds) {
        if (readableTagIds == null || readableTagIds.isEmpty()) {
            return Collections.emptySet();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select t.id, t.parentId from Tag t where t.deleteDate is null");
        @SuppressWarnings("unchecked")
        List<Object[]> allTags = q.getResultList();
        Map<String, String> parentMap = new HashMap<>();
        for (Object[] row : allTags) {
            parentMap.put((String) row[0], (String) row[1]);
        }

        Set<String> containerTagIds = new HashSet<>();
        for (String tagId : readableTagIds) {
            Set<String> visited = new HashSet<>();
            String parentId = parentMap.get(tagId);
            while (parentId != null && visited.add(parentId)) {
                if (!readableTagIds.contains(parentId)) {
                    containerTagIds.add(parentId);
                }
                parentId = parentMap.get(parentId);
            }
        }
        return containerTagIds;
    }

    /**
     * Returns the list of all tags.
     *
     * @param criteria Search criteria
     * @param sortCriteria Sort criteria
     * @return List of groups
     */
    public List<TagDto> findByCriteria(TagCriteria criteria, SortCriteria sortCriteria) {
        Map<String, Object> parameterMap = new HashMap<>();
        List<String> criteriaList = new ArrayList<>();

        StringBuilder sb = new StringBuilder("select distinct t.TAG_ID_C as c0, t.TAG_NAME_C as c1, t.TAG_COLOR_C as c2, t.TAG_IDPARENT_C as c3, u.USE_USERNAME_C as c4, t.TAG_ORDER_N as c5, t.TAG_CREATEDATE_D as c6, t.TAG_INHERIT_ACL_B as c7, t.TAG_HIDDEN_B as c8, t.TAG_DESCRIPTION_C as c9, coalesce(t.TAG_ORDER_N, 999999999) as c10, t.TAG_PERSONAL_ROOT_B as c11, t.TAG_BLOCK_DOWNLOAD_B as c12 ");
        sb.append(" from T_TAG t ");
        sb.append(" join T_USER u on t.TAG_IDUSER_C = u.USE_ID_C ");

        // Add search criterias
        if (criteria.getId() != null) {
            criteriaList.add("t.TAG_ID_C = :id");
            parameterMap.put("id", criteria.getId());
        }
        Set<String> containerTagIds = Collections.emptySet();
        if (criteria.getTargetIdList() != null && !SecurityUtil.skipAclCheck(criteria.getTargetIdList())) {
            Set<String> readableTagIds = getReadableTagIds(criteria.getTargetIdList());
            containerTagIds = getContainerTagIds(readableTagIds);
            Set<String> visibleTagIds = new HashSet<>(readableTagIds);
            visibleTagIds.addAll(containerTagIds);
            if (visibleTagIds.isEmpty()) {
                criteriaList.add("1 = 0");
            } else {
                criteriaList.add("t.TAG_ID_C in (:visibleTagIds)");
                parameterMap.put("visibleTagIds", visibleTagIds);
            }
        } else if (criteria.getTargetIdList() != null && SecurityUtil.skipAclCheck(criteria.getTargetIdList())) {
            Set<String> otherPersonalIds = getOtherUsersPersonalTagIds(criteria.getTargetIdList());
            if (!otherPersonalIds.isEmpty()) {
                criteriaList.add("t.TAG_ID_C not in (:otherPersonalTagIds)");
                parameterMap.put("otherPersonalTagIds", otherPersonalIds);
            }
        }
        if (criteria.getDocumentId() != null) {
            sb.append(" join T_DOCUMENT_TAG dt on dt.DOT_IDTAG_C = t.TAG_ID_C and dt.DOT_DELETEDATE_D is null ");
            criteriaList.add("dt.DOT_IDDOCUMENT_C = :documentId");
            parameterMap.put("documentId", criteria.getDocumentId());
        }

        criteriaList.add("t.TAG_DELETEDATE_D is null");

        sb.append(" where ");
        sb.append(Joiner.on(" and ").join(criteriaList));

        // Perform the search
        QueryParam queryParam;
        if (sortCriteria != null) {
            queryParam = QueryUtil.getSortedQueryParam(new QueryParam(sb.toString(), parameterMap), sortCriteria);
        } else {
            sb.append(" order by coalesce(t.TAG_ORDER_N, 999999999) asc, t.TAG_CREATEDATE_D asc, t.TAG_NAME_C asc");
            queryParam = new QueryParam(sb.toString(), parameterMap);
        }
        @SuppressWarnings("unchecked")
        List<Object[]> l = QueryUtil.getNativeQuery(queryParam).getResultList();

        // Assemble results
        Set<String> effectiveHiddenIds = getEffectiveHiddenTagIds();
        Map<String, BlockDownloadSource> effectiveBlockDownloadMap = getEffectiveBlockDownloadMap();
        List<TagDto> tagDtoList = new ArrayList<>();
        for (Object[] o : l) {
            int i = 0;
            TagDto tagDto = new TagDto()
                    .setId((String) o[i++])
                    .setName((String) o[i++])
                    .setColor((String) o[i++])
                    .setParentId((String) o[i++])
                    .setCreator((String) o[i++])
                    .setOrder(o[i] == null ? null : ((Number) o[i]).intValue());
            i++;
            tagDto.setCreateDate(QueryUtil.toDate(o[i++]));
            tagDto.setInheritAcl(o[i] == null ? true : toBoolean(o[i]));
            i++;
            tagDto.setHidden(toBoolean(o[i]));
            i++;
            tagDto.setDescription((String) o[i]);
            i += 2; // skip c10 (coalesce order)
            tagDto.setPersonalRoot(toBoolean(o[i++]));
            tagDto.setBlockDownload(toBoolean(o[i]));
            boolean effHidden = tagDto.isHidden() || effectiveHiddenIds.contains(tagDto.getId());
            tagDto.setEffectiveHidden(effHidden);
            BlockDownloadSource blockSource = effectiveBlockDownloadMap.get(tagDto.getId());
            tagDto.setEffectiveBlockDownload(blockSource != null);
            if (blockSource != null) {
                tagDto.setBlockDownloadSourceTagId(blockSource.getSourceTagId());
                tagDto.setBlockDownloadSourceTagName(blockSource.getSourceTagName());
            }
            if (criteria.getHidden() != null && criteria.getHidden().booleanValue() != effHidden) {
                continue;
            }
            tagDto.setContainer(containerTagIds.contains(tagDto.getId()));
            tagDtoList.add(tagDto);
        }

        if (sortCriteria == null) {
            return sortHierarchically(tagDtoList);
        }

        return tagDtoList;
    }

    /**
     * Returns the set of tag IDs that are hidden either directly or via an ancestor tag.
     */
    @SuppressWarnings("unchecked")
    public Set<String> getEffectiveHiddenTagIds() {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<Object[]> rows = em.createNativeQuery(
                "select t.TAG_ID_C, t.TAG_IDPARENT_C, t.TAG_HIDDEN_B from T_TAG t where t.TAG_DELETEDATE_D is null")
                .getResultList();
        Map<String, String> parentMap = new HashMap<>();
        Map<String, Boolean> hiddenMap = new HashMap<>();
        for (Object[] row : rows) {
            String id = (String) row[0];
            parentMap.put(id, (String) row[1]);
            hiddenMap.put(id, row[2] != null && (Boolean) row[2]);
        }
        Set<String> effectiveHidden = new HashSet<>();
        for (String id : hiddenMap.keySet()) {
            Set<String> visited = new HashSet<>();
            String curr = id;
            while (curr != null && visited.add(curr)) {
                if (Boolean.TRUE.equals(hiddenMap.get(curr))) {
                    effectiveHidden.add(id);
                    break;
                }
                curr = parentMap.get(curr);
            }
        }
        return effectiveHidden;
    }

    /**
     * Source tag information for an effectively download-blocked tag.
     */
    public static final class BlockDownloadSource {
        private final String sourceTagId;
        private final String sourceTagName;

        public BlockDownloadSource(String sourceTagId, String sourceTagName) {
            this.sourceTagId = sourceTagId;
            this.sourceTagName = sourceTagName;
        }

        public String getSourceTagId() {
            return sourceTagId;
        }

        public String getSourceTagName() {
            return sourceTagName;
        }
    }

    private static boolean toBoolean(Object val) {
        if (val instanceof Boolean) {
            return (Boolean) val;
        }
        if (val instanceof Number) {
            return ((Number) val).intValue() != 0;
        }
        return val != null && Boolean.parseBoolean(String.valueOf(val));
    }

    /**
     * Computes the map of all active public tag IDs that are effectively download-blocked
     * (directly via {@code TAG_BLOCK_DOWNLOAD_B = true} or inherited from an ancestor tag).
     * Traversal stops at any tag with {@code TAG_INHERIT_ACL_B = false} (broken inheritance boundary).
     * Personal space tags are always excluded.
     */
    @SuppressWarnings("unchecked")
    public Map<String, BlockDownloadSource> getEffectiveBlockDownloadMap() {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<Object[]> rows = em.createNativeQuery(
                "select t.TAG_ID_C, t.TAG_IDPARENT_C, t.TAG_INHERIT_ACL_B, t.TAG_BLOCK_DOWNLOAD_B, t.TAG_PERSONAL_ROOT_B, t.TAG_NAME_C " +
                        "from T_TAG t where t.TAG_DELETEDATE_D is null")
                .getResultList();
        Map<String, String> parentMap = new HashMap<>();
        Map<String, Boolean> inheritMap = new HashMap<>();
        Map<String, Boolean> blockMap = new HashMap<>();
        Map<String, Boolean> personalRootMap = new HashMap<>();
        Map<String, String> nameMap = new HashMap<>();
        for (Object[] row : rows) {
            String id = (String) row[0];
            parentMap.put(id, (String) row[1]);
            inheritMap.put(id, row[2] == null ? true : toBoolean(row[2]));
            blockMap.put(id, toBoolean(row[3]));
            personalRootMap.put(id, toBoolean(row[4]));
            nameMap.put(id, (String) row[5]);
        }

        // Identify all personal space tags (root + descendants) so they never participate in download blocking
        Set<String> personalIds = new HashSet<>();
        for (String id : parentMap.keySet()) {
            Set<String> visited = new HashSet<>();
            String curr = id;
            while (curr != null && visited.add(curr)) {
                if (Boolean.TRUE.equals(personalRootMap.get(curr))) {
                    personalIds.add(id);
                    break;
                }
                curr = parentMap.get(curr);
            }
        }

        Map<String, BlockDownloadSource> effective = new HashMap<>();
        for (String id : parentMap.keySet()) {
            if (personalIds.contains(id)) {
                continue;
            }
            Set<String> visited = new HashSet<>();
            String curr = id;
            while (curr != null && visited.add(curr)) {
                if (Boolean.TRUE.equals(blockMap.get(curr))) {
                    effective.put(id, new BlockDownloadSource(curr, nameMap.get(curr)));
                    break;
                }
                if (!Boolean.TRUE.equals(inheritMap.get(curr))) {
                    // Broken inheritance boundary: stop traversing upward
                    break;
                }
                curr = parentMap.get(curr);
            }
        }
        return effective;
    }

    /**
     * Returns true if the given active tag is effectively download-blocked.
     */
    public boolean isTagEffectivelyDownloadBlocked(String tagId) {
        if (tagId == null || tagId.isEmpty()) {
            return false;
        }
        return getEffectiveBlockDownloadMap().containsKey(tagId);
    }

    /**
     * Batch-loads active bound tag IDs for the given document IDs (prevents N+1 queries during export).
     */
    @SuppressWarnings("unchecked")
    public Map<String, Set<String>> getActiveTagIdsByDocumentIds(Collection<String> documentIds) {
        if (documentIds == null || documentIds.isEmpty()) {
            return Collections.emptyMap();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "select dt.DOT_IDDOCUMENT_C, dt.DOT_IDTAG_C " +
                        "from T_DOCUMENT_TAG dt " +
                        "join T_TAG t on t.TAG_ID_C = dt.DOT_IDTAG_C and t.TAG_DELETEDATE_D is null " +
                        "where dt.DOT_DELETEDATE_D is null and dt.DOT_IDDOCUMENT_C in (:docIds)");
        q.setParameter("docIds", documentIds);
        List<Object[]> rows = q.getResultList();
        Map<String, Set<String>> map = new HashMap<>();
        for (Object[] row : rows) {
            String docId = (String) row[0];
            String tagId = (String) row[1];
            map.computeIfAbsent(docId, k -> new HashSet<>()).add(tagId);
        }
        return map;
    }

    /**
     * Sorts tags hierarchically. Root tags first (ordered by order ASC, createDate ASC, name ASC),
     * followed immediately by their children in a depth-first traversal.
     *
     * @param tagDtoList List of tags
     * @return Hierarchically sorted list of tags
     */
    public List<TagDto> sortHierarchically(List<TagDto> tagDtoList) {
        if (tagDtoList == null || tagDtoList.size() <= 1) {
            return tagDtoList;
        }

        Comparator<TagDto> siblingComparator = (a, b) -> {
            if (a.isPersonalRoot() != b.isPersonalRoot()) {
                return a.isPersonalRoot() ? -1 : 1;
            }
            int orderA = a.getOrder() != null ? a.getOrder() : Integer.MAX_VALUE;
            int orderB = b.getOrder() != null ? b.getOrder() : Integer.MAX_VALUE;
            if (orderA != orderB) {
                return Integer.compare(orderA, orderB);
            }
            Date dateA = a.getCreateDate();
            Date dateB = b.getCreateDate();
            if (dateA != null && dateB != null && !dateA.equals(dateB)) {
                return dateA.compareTo(dateB);
            } else if (dateA != null && dateB == null) {
                return -1;
            } else if (dateA == null && dateB != null) {
                return 1;
            }
            String nameA = a.getName() != null ? a.getName() : "";
            String nameB = b.getName() != null ? b.getName() : "";
            return nameA.compareToIgnoreCase(nameB);
        };

        Set<String> allIds = new HashSet<>();
        for (TagDto dto : tagDtoList) {
            allIds.add(dto.getId());
        }

        List<TagDto> roots = new ArrayList<>();
        Map<String, List<TagDto>> childrenByParent = new HashMap<>();

        for (TagDto dto : tagDtoList) {
            String parentId = dto.getParentId();
            if (parentId == null || !allIds.contains(parentId)) {
                roots.add(dto);
            } else {
                childrenByParent.computeIfAbsent(parentId, k -> new ArrayList<>()).add(dto);
            }
        }

        roots.sort(siblingComparator);

        List<TagDto> result = new ArrayList<>(tagDtoList.size());
        Set<String> visited = new HashSet<>();

        for (TagDto root : roots) {
            traverseTagTree(root, childrenByParent, siblingComparator, result, visited);
        }

        // Add any remaining unvisited tags (e.g. loops in detached subgraphs)
        if (result.size() < tagDtoList.size()) {
            List<TagDto> remaining = new ArrayList<>();
            for (TagDto dto : tagDtoList) {
                if (!visited.contains(dto.getId())) {
                    remaining.add(dto);
                }
            }
            remaining.sort(siblingComparator);
            for (TagDto dto : remaining) {
                traverseTagTree(dto, childrenByParent, siblingComparator, result, visited);
            }
        }

        return result;
    }

    private void traverseTagTree(TagDto current, Map<String, List<TagDto>> childrenByParent,
                                 Comparator<TagDto> comparator, List<TagDto> result, Set<String> visited) {
        if (!visited.add(current.getId())) {
            return;
        }
        result.add(current);
        List<TagDto> children = childrenByParent.get(current.getId());
        if (children != null) {
            children.sort(comparator);
            for (TagDto child : children) {
                traverseTagTree(child, childrenByParent, comparator, result, visited);
            }
        }
    }

    /**
     * Returns a map of tag ID to the set of readable active document IDs directly linked to that tag.
     *
     * @param targetIdList List of security targets for ACL check
     * @return Map of tagId to Set of documentId
     */
    public Map<String, Set<String>> getReadableDocumentIdsByTag(List<String> targetIdList) {
        Map<String, Object> parameterMap = new HashMap<>();
        StringBuilder sb = new StringBuilder("select distinct dt.DOT_IDTAG_C, dt.DOT_IDDOCUMENT_C ");
        sb.append(" from T_DOCUMENT_TAG dt ");
        sb.append(" join T_DOCUMENT d on d.DOC_ID_C = dt.DOT_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null and d.DOC_WORKFLOWONLY_B = false ");
        sb.append(" join T_TAG t on t.TAG_ID_C = dt.DOT_IDTAG_C and t.TAG_DELETEDATE_D is null ");

        List<String> criteriaList = new ArrayList<>();
        criteriaList.add("dt.DOT_DELETEDATE_D is null");

        if (targetIdList != null && !SecurityUtil.skipAclCheck(targetIdList)) {
            Set<String> readableTagIds = getReadableTagIds(targetIdList);
            if (readableTagIds.isEmpty()) {
                return Collections.emptyMap();
            }
            sb.append(" left join T_ACL a on a.ACL_TARGETID_C in (:targetIdList) and a.ACL_SOURCEID_C = d.DOC_ID_C and a.ACL_PERM_C = 'READ' and a.ACL_DELETEDATE_D is null ");
            sb.append(" left join T_DOCUMENT_TAG dta on dta.DOT_IDDOCUMENT_C = d.DOC_ID_C and dta.DOT_IDTAG_C in (:readableTagIds) and dta.DOT_DELETEDATE_D is null ");
            criteriaList.add("(a.ACL_ID_C is not null or dta.DOT_ID_C is not null)");
            criteriaList.add("dt.DOT_IDTAG_C in (:readableTagIds)");
            parameterMap.put("targetIdList", targetIdList);
            parameterMap.put("readableTagIds", readableTagIds);
        } else if (targetIdList != null && SecurityUtil.skipAclCheck(targetIdList)) {
            Set<String> otherPersonalIds = getOtherUsersPersonalTagIds(targetIdList);
            if (!otherPersonalIds.isEmpty()) {
                criteriaList.add("dt.DOT_IDTAG_C not in (:otherPersonalTagIds)");
                parameterMap.put("otherPersonalTagIds", otherPersonalIds);
            }
        }

        sb.append(" where ");
        sb.append(Joiner.on(" and ").join(criteriaList));

        QueryParam queryParam = new QueryParam(sb.toString(), parameterMap);
        @SuppressWarnings("unchecked")
        List<Object[]> rows = QueryUtil.getNativeQuery(queryParam).getResultList();

        Map<String, Set<String>> result = new HashMap<>();
        for (Object[] row : rows) {
            String tagId = (String) row[0];
            String docId = (String) row[1];
            result.computeIfAbsent(tagId, k -> new HashSet<>()).add(docId);
        }
        return result;
    }

    /**
     * Gets the maximum order number for tags in a given hierarchy level.
     *
     * @param parentId Parent tag ID, or null for root tags
     * @return Maximum order number, or null if no tags exist
     */
    public Integer getMaxOrderByParent(String parentId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder sb = new StringBuilder("select max(t.order) from Tag t where t.deleteDate is null ");
        if (parentId == null) {
            sb.append("and t.parentId is null");
        } else {
            sb.append("and t.parentId = :parentId");
        }
        Query q = em.createQuery(sb.toString());
        if (parentId != null) {
            q.setParameter("parentId", parentId);
        }
        try {
            return (Integer) q.getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Updates the order of a tag.
     *
     * @param tagId Tag ID
     * @param order New order
     */
    public void updateOrder(String tagId, int order) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("update Tag t set t.order = :order where t.id = :tagId and t.deleteDate is null");
        q.setParameter("order", order);
        q.setParameter("tagId", tagId);
        q.executeUpdate();
    }

    /**
     * Initializes tag orders for existing tags where order is null.
     * Orders them sequentially within each parent level based on creation date ASC.
     */
    public void initializeTagOrdersIfNeeded() {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query countQuery = em.createQuery("select count(t) from Tag t where t.order is null and t.deleteDate is null");
        Long nullCount = (Long) countQuery.getSingleResult();
        if (nullCount == null || nullCount == 0L) {
            return;
        }

        // Get all active tags
        Query q = em.createQuery("select t from Tag t where t.deleteDate is null order by t.createDate asc, t.id asc");
        @SuppressWarnings("unchecked")
        List<Tag> allTags = q.getResultList();

        // Group by parentId
        Map<String, List<Tag>> grouped = new HashMap<>();
        for (Tag t : allTags) {
            String p = t.getParentId() == null ? "" : t.getParentId();
            grouped.computeIfAbsent(p, k -> new ArrayList<>()).add(t);
        }

        for (List<Tag> list : grouped.values()) {
            for (int i = 0; i < list.size(); i++) {
                Tag t = list.get(i);
                if (t.getOrder() == null) {
                    t.setOrder(i);
                }
            }
        }
    }
    
    /**
     * Gets the maximum order number for documents within a tag.
     *
     * @param tagId Tag ID
     * @return Maximum order number, or null if no documents exist
     */
    public Integer getMaxDocumentOrderByTag(String tagId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select max(dt.order) from DocumentTag dt, Document d where dt.documentId = d.id and d.deleteDate is null and dt.tagId = :tagId and dt.deleteDate is null");
        q.setParameter("tagId", tagId);
        try {
            return (Integer) q.getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Cleans ghost/orphan DocumentTag records where the document is deleted.
     *
     * @param tagId Tag ID
     */
    public void cleanGhostDocumentTags(String tagId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Date now = new Date();
        Query q = em.createQuery("update DocumentTag dt set dt.deleteDate = :now where dt.deleteDate is null and dt.tagId = :tagId and dt.documentId in (select d.id from Document d where d.deleteDate is not null)");
        q.setParameter("now", now);
        q.setParameter("tagId", tagId);
        q.executeUpdate();
    }

    /**
     * Reorders documents within a tag, auto-compacting active documents into consecutive orders.
     *
     * @param tagId Tag ID
     * @param orderedDocIds List of document IDs in their new order
     * @param offset Optional page offset
     */
    public void reorderDocumentsInTag(String tagId, List<String> orderedDocIds, Integer offset) {
        if (orderedDocIds == null || orderedDocIds.isEmpty()) {
            return;
        }

        EntityManager em = ThreadLocalContext.get().getEntityManager();
        cleanGhostDocumentTags(tagId);

        // Fetch all active DocumentTag records for this tag
        Query q = em.createQuery("select dt from DocumentTag dt, Document d where dt.documentId = d.id and d.deleteDate is null and dt.tagId = :tagId and dt.deleteDate is null order by coalesce(dt.order, 999999999) asc, d.title asc");
        q.setParameter("tagId", tagId);
        @SuppressWarnings("unchecked")
        List<DocumentTag> allActive = q.getResultList();

        Map<String, DocumentTag> map = new HashMap<>();
        for (DocumentTag dt : allActive) {
            map.put(dt.getDocumentId(), dt);
        }

        Set<String> reorderedSet = new HashSet<>(orderedDocIds);
        int startOffset = (offset != null && offset >= 0) ? offset : 0;
        if (startOffset > allActive.size()) {
            startOffset = allActive.size();
        }

        List<DocumentTag> before = new ArrayList<>();
        List<DocumentTag> current = new ArrayList<>();
        List<DocumentTag> after = new ArrayList<>();

        for (int i = 0; i < allActive.size(); i++) {
            DocumentTag dt = allActive.get(i);
            if (reorderedSet.contains(dt.getDocumentId())) {
                continue; // Handled in current
            }
            if (i < startOffset) {
                before.add(dt);
            } else {
                after.add(dt);
            }
        }

        for (String docId : orderedDocIds) {
            DocumentTag dt = map.get(docId);
            if (dt != null) {
                current.add(dt);
            }
        }

        List<DocumentTag> finalOrder = new ArrayList<>(allActive.size());
        finalOrder.addAll(before);
        finalOrder.addAll(current);
        finalOrder.addAll(after);

        // Assign clean consecutive 0, 1, 2... orders
        for (int i = 0; i < finalOrder.size(); i++) {
            finalOrder.get(i).setOrder(i);
        }
    }

    /**
     * Lightweight summary of a document for tag-tree expansion.
     */
    public static final class TreeDocumentItem {
        private final String id;
        private final String title;
        private final Date createDate;
        private final String creator;
        private final int fileCount;

        public TreeDocumentItem(String id, String title, Date createDate, String creator, int fileCount) {
            this.id = id;
            this.title = title;
            this.createDate = createDate;
            this.creator = creator;
            this.fileCount = fileCount;
        }

        public String getId() { return id; }
        public String getTitle() { return title; }
        public Date getCreateDate() { return createDate; }
        public String getCreator() { return creator; }
        public int getFileCount() { return fileCount; }
    }

    /**
     * Paginated result for direct documents under a tag or untagged documents.
     */
    public static final class TreeDocumentPage {
        private final long total;
        private final List<TreeDocumentItem> documents;

        public TreeDocumentPage(long total, List<TreeDocumentItem> documents) {
            this.total = total;
            this.documents = documents;
        }

        public long getTotal() { return total; }
        public List<TreeDocumentItem> getDocuments() { return documents; }
    }

    /**
     * Returns paginated readable documents directly tagged with the given tagId (not via descendant tags).
     */
    @SuppressWarnings("unchecked")
    public TreeDocumentPage findDirectDocumentsByTag(String tagId, List<String> targetIdList, int offset, int limit) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        boolean checkAcl = targetIdList != null && !SecurityUtil.skipAclCheck(targetIdList);
        Set<String> readableTagIds = checkAcl ? getReadableTagIds(targetIdList) : Collections.emptySet();
        boolean tagReadable = !checkAcl || readableTagIds.contains(tagId);

        StringBuilder where = new StringBuilder(" from T_DOCUMENT_TAG dt ");
        where.append(" join T_DOCUMENT d on d.DOC_ID_C = dt.DOT_IDDOCUMENT_C and d.DOC_DELETEDATE_D is null and d.DOC_WORKFLOWONLY_B = false ");
        where.append(" left join T_USER u on u.USE_ID_C = d.DOC_IDUSER_C ");
        where.append(" where dt.DOT_IDTAG_C = :tagId and dt.DOT_DELETEDATE_D is null ");
        if (checkAcl && !tagReadable) {
            where.append(" and exists (select 1 from T_ACL a where a.ACL_SOURCEID_C = d.DOC_ID_C and a.ACL_TARGETID_C in (:targetIdList) and a.ACL_PERM_C = 'READ' and a.ACL_DELETEDATE_D is null) ");
        }

        Query countQ = em.createNativeQuery("select count(distinct d.DOC_ID_C) " + where);
        countQ.setParameter("tagId", tagId);
        if (checkAcl && !tagReadable) {
            countQ.setParameter("targetIdList", targetIdList);
        }
        long total = ((Number) countQ.getSingleResult()).longValue();
        if (total == 0) {
            return new TreeDocumentPage(0, Collections.emptyList());
        }

        Query listQ = em.createNativeQuery(
                "select d.DOC_ID_C, d.DOC_TITLE_C, d.DOC_CREATEDATE_D, u.USE_USERNAME_C, "
                        + "(select count(f.FIL_ID_C) from T_FILE f where f.FIL_DELETEDATE_D is null and f.FIL_LATESTVERSION_B = true and f.FIL_IDDOC_C = d.DOC_ID_C) as fileCount, "
                        + "coalesce(dt.DOT_ORDER_N, 999999999) as ord "
                        + where
                        + " order by ord asc, d.DOC_CREATEDATE_D desc");
        listQ.setParameter("tagId", tagId);
        if (checkAcl && !tagReadable) {
            listQ.setParameter("targetIdList", targetIdList);
        }
        listQ.setFirstResult(Math.max(0, offset));
        listQ.setMaxResults(Math.max(1, Math.min(100, limit)));

        List<Object[]> rows = listQ.getResultList();
        List<TreeDocumentItem> docs = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            int fileCount = row[4] != null ? ((Number) row[4]).intValue() : 0;
            docs.add(new TreeDocumentItem((String) row[0], (String) row[1], QueryUtil.toDate(row[2]), (String) row[3], fileCount));
        }
        return new TreeDocumentPage(total, docs);
    }

    /**
     * Returns paginated readable documents that have no active tags visible to the caller.
     * <p>
     * For regular users, a directly readable document remains in "Untagged documents" when it only
     * has tags the caller cannot read (e.g., another user's private personal space tag), preventing
     * shared documents from vanishing when a colleague files them into their personal space.
     * For administrators, other users' purely private personal-space documents remain hidden, while
     * shared documents with no public/own tags remain visible in "Untagged documents".
     */
    @SuppressWarnings("unchecked")
    public TreeDocumentPage findUntaggedDocuments(List<String> targetIdList, int offset, int limit) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        boolean checkAcl = targetIdList != null && !SecurityUtil.skipAclCheck(targetIdList);
        Set<String> readableTagIds = checkAcl ? getReadableTagIds(targetIdList) : Collections.emptySet();
        Set<String> otherPersonalTagIds = checkAcl ? Collections.emptySet() : getOtherUsersPersonalTagIds(targetIdList);

        StringBuilder where = new StringBuilder(" from T_DOCUMENT d ");
        where.append(" left join T_USER u on u.USE_ID_C = d.DOC_IDUSER_C ");
        where.append(" where d.DOC_DELETEDATE_D is null and d.DOC_WORKFLOWONLY_B = false ");
        if (checkAcl) {
            if (targetIdList.isEmpty()) {
                return new TreeDocumentPage(0, Collections.emptyList());
            }
            where.append(" and exists (select 1 from T_ACL a where a.ACL_SOURCEID_C = d.DOC_ID_C and a.ACL_TARGETID_C in (:targetIdList) and a.ACL_PERM_C in ('READ', 'WRITE') and a.ACL_DELETEDATE_D is null) ");
            if (!readableTagIds.isEmpty()) {
                where.append(" and not exists (select 1 from T_DOCUMENT_TAG dt where dt.DOT_IDDOCUMENT_C = d.DOC_ID_C and dt.DOT_DELETEDATE_D is null and dt.DOT_IDTAG_C in (:readableTagIds)) ");
            }
        } else if (otherPersonalTagIds.isEmpty()) {
            where.append(" and not exists (select 1 from T_DOCUMENT_TAG dt join T_TAG t on t.TAG_ID_C = dt.DOT_IDTAG_C and t.TAG_DELETEDATE_D is null where dt.DOT_IDDOCUMENT_C = d.DOC_ID_C and dt.DOT_DELETEDATE_D is null) ");
        } else {
            where.append(" and not exists (select 1 from T_DOCUMENT_TAG dt join T_TAG t on t.TAG_ID_C = dt.DOT_IDTAG_C and t.TAG_DELETEDATE_D is null where dt.DOT_IDDOCUMENT_C = d.DOC_ID_C and dt.DOT_DELETEDATE_D is null and dt.DOT_IDTAG_C not in (:otherPersonalTagIds)) ");
            where.append(" and not ").append(buildPureOtherPersonalDocPredicateSql("d.DOC_ID_C", "d.DOC_IDUSER_C", "otherPersonalTagIds", true)).append(" ");
        }

        Query countQ = em.createNativeQuery("select count(distinct d.DOC_ID_C) " + where);
        if (checkAcl) {
            countQ.setParameter("targetIdList", targetIdList);
            if (!readableTagIds.isEmpty()) {
                countQ.setParameter("readableTagIds", readableTagIds);
            }
        } else if (!otherPersonalTagIds.isEmpty()) {
            countQ.setParameter("otherPersonalTagIds", otherPersonalTagIds);
        }
        long total = ((Number) countQ.getSingleResult()).longValue();
        if (total == 0) {
            return new TreeDocumentPage(0, Collections.emptyList());
        }

        Query listQ = em.createNativeQuery(
                "select d.DOC_ID_C, d.DOC_TITLE_C, d.DOC_CREATEDATE_D, u.USE_USERNAME_C, "
                        + "(select count(f.FIL_ID_C) from T_FILE f where f.FIL_DELETEDATE_D is null and f.FIL_LATESTVERSION_B = true and f.FIL_IDDOC_C = d.DOC_ID_C) as fileCount "
                        + where + " order by d.DOC_CREATEDATE_D desc");
        if (checkAcl) {
            listQ.setParameter("targetIdList", targetIdList);
            if (!readableTagIds.isEmpty()) {
                listQ.setParameter("readableTagIds", readableTagIds);
            }
        } else if (!otherPersonalTagIds.isEmpty()) {
            listQ.setParameter("otherPersonalTagIds", otherPersonalTagIds);
        }
        listQ.setFirstResult(Math.max(0, offset));
        listQ.setMaxResults(Math.max(1, Math.min(100, limit)));

        List<Object[]> rows = listQ.getResultList();
        List<TreeDocumentItem> docs = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            int fileCount = row[4] != null ? ((Number) row[4]).intValue() : 0;
            docs.add(new TreeDocumentItem((String) row[0], (String) row[1], QueryUtil.toDate(row[2]), (String) row[3], fileCount));
        }
        return new TreeDocumentPage(total, docs);
    }
}
