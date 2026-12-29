package com.sismics.docs.core.dao;

import com.sismics.docs.core.constant.AclTargetType;
import com.sismics.docs.core.constant.AclType;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.constant.PermType;
import com.sismics.docs.core.dao.dto.AclDto;
import com.sismics.docs.core.model.jpa.Acl;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.SecurityUtil;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.*;

/**
 * ACL DAO.
 *
 * @author bgamard
 */
public class AclDao {
    /**
     * Creates a new ACL.
     *
     * @param acl ACL
     * @param userId User ID
     * @return New ID
     */
    public String create(Acl acl, String userId) {
        // Create the UUID
        acl.setId(UUID.randomUUID().toString());

        // Create the ACL
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.persist(acl);

        // Create audit log
        AuditLogUtil.create(acl, AuditLogType.CREATE, userId);

        return acl.getId();
    }

    /**
     * Search ACLs by target ID.
     *
     * @param targetId Target ID
     * @return ACL list
     */
    @SuppressWarnings("unchecked")
    public List<Acl> getByTargetId(String targetId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select a from Acl a where a.targetId = :targetId and a.deleteDate is null");
        q.setParameter("targetId", targetId);

        return q.getResultList();
    }

    /**
     * Search ACLs by source ID.
     *
     * @param sourceId Source ID
     * @return ACL DTO list
     */
    @SuppressWarnings("unchecked")
    public List<AclDto> getBySourceId(String sourceId, AclType type) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        StringBuilder sb = new StringBuilder("select a.ACL_ID_C, a.ACL_PERM_C, a.ACL_TARGETID_C, ")
                .append(" u.USE_USERNAME_C, s.SHA_ID_C, s.SHA_NAME_C, s.SHA_ALLOWEXPORT_B, ")
                .append(" s.SHA_ALLOWUPLOAD_B, s.SHA_UPLOADONLY_B, s.SHA_REQUIREUPLOADERNAME_B, ")
                .append(" s.SHA_EXPIREDATE_D, s.SHA_MAXUPLOADCOUNT_N, g.GRP_NAME_C ")
                .append(" from T_ACL a ")
                .append(" left join T_USER u on u.USE_ID_C = a.ACL_TARGETID_C ")
                .append(" left join T_SHARE s on s.SHA_ID_C = a.ACL_TARGETID_C ")
                .append(" left join T_GROUP g on g.GRP_ID_C = a.ACL_TARGETID_C ")
                .append(" where a.ACL_DELETEDATE_D is null and a.ACL_SOURCEID_C = :sourceId ");
        if (type != null) {
            sb.append(" and a.ACL_TYPE_C = :type");
        }

        // Perform the query
        Query q = em.createNativeQuery(sb.toString());
        q.setParameter("sourceId", sourceId);
        if (type != null) {
            q.setParameter("type", type.name());
        }
        List<Object[]> l = q.getResultList();

        // Assemble results
        List<AclDto> aclDtoList = new ArrayList<>();
        for (Object[] o : l) {
            int i = 0;
            AclDto aclDto = new AclDto();
            aclDto.setId((String) o[i++]);
            aclDto.setPerm(PermType.valueOf((String) o[i++]));
            aclDto.setTargetId((String) o[i++]);
            String userName = (String) o[i++];
            String shareId = (String) o[i++];
            String shareName = (String) o[i++];
            Object shareAllowExportObj = o[i++];
            Object shareAllowUploadObj = o[i++];
            Object shareUploadOnlyObj = o[i++];
            Object shareRequireNameObj = o[i++];
            Object shareExpireDateObj = o[i++];
            Object shareMaxUploadObj = o[i++];
            String groupName = (String) o[i];
            if (userName != null) {
                aclDto.setTargetName(userName);
                aclDto.setTargetType(AclTargetType.USER.name());
            }
            if (shareId != null) { // Use ID because share name is nullable
                aclDto.setTargetName(shareName);
                aclDto.setTargetType(AclTargetType.SHARE.name());
                aclDto.setShareAllowExport(asBool(shareAllowExportObj));
                aclDto.setShareAllowUpload(asBool(shareAllowUploadObj));
                aclDto.setShareUploadOnly(asBool(shareUploadOnlyObj));
                aclDto.setShareRequireUploaderName(asBool(shareRequireNameObj));
                aclDto.setShareExpireDate(com.sismics.docs.core.util.jpa.QueryUtil.toDate(shareExpireDateObj));
                aclDto.setShareMaxUploadCount(shareMaxUploadObj instanceof Number ? ((Number) shareMaxUploadObj).intValue() : null);
            }
            if (groupName != null) {
                aclDto.setTargetName(groupName);
                aclDto.setTargetType(AclTargetType.GROUP.name());
            }
            aclDtoList.add(aclDto);
        }
        return aclDtoList;
    }

    private static boolean asBool(Object val) {
        if (val instanceof Boolean) {
            return (Boolean) val;
        }
        return val != null && ("1".equals(String.valueOf(val)) || "true".equalsIgnoreCase(String.valueOf(val)));
    }

    /**
     * Check if a source is accessible to a target.
     *
     * @param sourceId ACL source entity ID
     * @param perm Necessary permission
     * @param targetIdList List of targets
     * @return True if the document is accessible
     */
    public boolean checkPermission(String sourceId, PermType perm, List<String> targetIdList) {
        if (SecurityUtil.skipAclCheck(targetIdList)) {
            if (sourceId != null) {
                TagDao tagDao = new TagDao();
                com.sismics.docs.core.model.jpa.Tag personalRoot = tagDao.getPersonalRootOf(sourceId);
                if (personalRoot != null && (targetIdList == null || !targetIdList.contains(personalRoot.getUserId()))) {
                    return false;
                }
                // Also protect documents tagged exclusively inside another user's personal space
                // unless explicitly shared/routed to targetIdList via direct ACL
                Set<String> otherPersonalTagIds = tagDao.getOtherUsersPersonalTagIds(targetIdList);
                if (!otherPersonalTagIds.isEmpty()) {
                    EntityManager em = ThreadLocalContext.get().getEntityManager();
                    @SuppressWarnings("unchecked")
                    List<String> docTags = em.createNativeQuery(
                            "select dt.DOT_IDTAG_C from T_DOCUMENT_TAG dt where dt.DOT_IDDOCUMENT_C = :docId and dt.DOT_DELETEDATE_D is null")
                            .setParameter("docId", sourceId)
                            .getResultList();
                    if (!docTags.isEmpty()) {
                        boolean allInOtherPersonal = true;
                        for (String tid : docTags) {
                            if (!otherPersonalTagIds.contains(tid)) {
                                allInOtherPersonal = false;
                                break;
                            }
                        }
                        if (allInOtherPersonal) {
                            @SuppressWarnings("unchecked")
                            List<String> owners = em.createNativeQuery(
                                    "select d.DOC_IDUSER_C from T_DOCUMENT d where d.DOC_ID_C = :docId")
                                    .setParameter("docId", sourceId)
                                    .getResultList();
                            if (!owners.isEmpty()) {
                                String docOwner = owners.get(0);
                                Query otherInternalAclQ = em.createNativeQuery(
                                        "select a.ACL_ID_C from T_ACL a where a.ACL_SOURCEID_C = :docId " +
                                                "and a.ACL_DELETEDATE_D is null and a.ACL_PERM_C in ('READ', 'WRITE') " +
                                                "and a.ACL_TARGETID_C <> :docOwner " +
                                                "and (exists (select 1 from T_USER u2 where u2.USE_ID_C = a.ACL_TARGETID_C) " +
                                                "     or exists (select 1 from T_GROUP g2 where g2.GRP_ID_C = a.ACL_TARGETID_C))");
                                otherInternalAclQ.setParameter("docId", sourceId);
                                otherInternalAclQ.setParameter("docOwner", docOwner);
                                if (otherInternalAclQ.getResultList().isEmpty()) {
                                    return false;
                                }
                            }
                        }
                    }
                }
            }
            return true;
        }
        if (targetIdList == null || targetIdList.isEmpty() || sourceId == null) {
            return false;
        }

        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TagDao tagDao = new TagDao();
        List<String> allowedPerms = perm == PermType.READ ?
                Arrays.asList(PermType.READ.name(), PermType.WRITE.name()) :
                Collections.singletonList(PermType.WRITE.name());

        // 1. Check direct ACL on sourceId, or if sourceId is a tag, on its effective ancestors
        List<String> effectiveSourceTagIds = tagDao.getEffectiveAclTagIds(sourceId);
        if (effectiveSourceTagIds.isEmpty()) {
            effectiveSourceTagIds = Collections.singletonList(sourceId);
        }
        Query q = em.createNativeQuery("select a.ACL_ID_C from T_ACL a " +
                "where a.ACL_TARGETID_C in (:targetIdList) and a.ACL_SOURCEID_C in (:sourceIds) " +
                "and a.ACL_PERM_C in (:allowedPerms) and a.ACL_DELETEDATE_D is null");
        q.setParameter("targetIdList", targetIdList);
        q.setParameter("sourceIds", effectiveSourceTagIds);
        q.setParameter("allowedPerms", allowedPerms);
        if (!q.getResultList().isEmpty()) {
            return true;
        }

        // 2. If sourceId is a document, check permissions via the document's tags (and their ancestors)
        Query docTagQuery = em.createNativeQuery("select dt.DOT_IDTAG_C from T_DOCUMENT_TAG dt, T_DOCUMENT d " +
                "where dt.DOT_IDDOCUMENT_C = d.DOC_ID_C and dt.DOT_DELETEDATE_D is null " +
                "and d.DOC_ID_C = :docId and d.DOC_DELETEDATE_D is null");
        docTagQuery.setParameter("docId", sourceId);
        @SuppressWarnings("unchecked")
        List<String> docTags = docTagQuery.getResultList();
        if (!docTags.isEmpty()) {
            Set<String> effectiveDocTagIds = tagDao.getEffectiveAclTagIds(docTags);
            if (!effectiveDocTagIds.isEmpty()) {
                Query tagAclQuery = em.createNativeQuery("select a.ACL_ID_C from T_ACL a " +
                        "where a.ACL_TARGETID_C in (:targetIdList) and a.ACL_SOURCEID_C in (:tagIds) " +
                        "and a.ACL_PERM_C in (:allowedPerms) and a.ACL_DELETEDATE_D is null");
                tagAclQuery.setParameter("targetIdList", targetIdList);
                tagAclQuery.setParameter("tagIds", effectiveDocTagIds);
                tagAclQuery.setParameter("allowedPerms", allowedPerms);
                if (!tagAclQuery.getResultList().isEmpty()) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * Delete an ACL.
     *
     * @param sourceId Source ID
     * @param perm Permission
     * @param targetId Target ID
     * @param userId User ID
     * @param type Type
     */
    @SuppressWarnings("unchecked")
    public void delete(String sourceId, PermType perm, String targetId, String userId, AclType type) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();

        // Create audit log
        Query q = em.createQuery("from Acl a where a.sourceId = :sourceId and a.perm = :perm and a.targetId = :targetId and a.type = :type and a.deleteDate is null");
        q.setParameter("sourceId", sourceId);
        q.setParameter("perm", perm);
        q.setParameter("targetId", targetId);
        q.setParameter("type", type);
        List<Acl> aclList = q.getResultList();
        for (Acl acl : aclList) {
            AuditLogUtil.create(acl, AuditLogType.DELETE, userId);
        }

        // Soft delete the ACLs
        q = em.createQuery("update Acl a set a.deleteDate = :dateNow where a.sourceId = :sourceId and a.perm = :perm and a.targetId = :targetId and a.type = :type and a.deleteDate is null");
        q.setParameter("sourceId", sourceId);
        q.setParameter("perm", perm);
        q.setParameter("targetId", targetId);
        q.setParameter("type", type);
        q.setParameter("dateNow", new Date());
        q.executeUpdate();
    }

    /**
     * Ensures the specified user has direct READ and WRITE USER ACLs on the given source entity.
     *
     * @param sourceId Source entity ID (Document, Tag, or RouteModel)
     * @param targetUserId Target user ID
     * @param actorUserId User ID performing the action (for audit logging)
     */
    public void ensureDirectUserReadWriteAcl(String sourceId, String targetUserId, String actorUserId) {
        List<AclDto> existingAcls = getBySourceId(sourceId, AclType.USER);
        boolean hasRead = false;
        boolean hasWrite = false;
        for (AclDto dto : existingAcls) {
            if (targetUserId.equals(dto.getTargetId())) {
                if (dto.getPerm() == PermType.READ) {
                    hasRead = true;
                } else if (dto.getPerm() == PermType.WRITE) {
                    hasWrite = true;
                }
            }
        }
        if (!hasRead) {
            Acl acl = new Acl();
            acl.setSourceId(sourceId);
            acl.setPerm(PermType.READ);
            acl.setTargetId(targetUserId);
            acl.setType(AclType.USER);
            create(acl, actorUserId);
        }
        if (!hasWrite) {
            Acl acl = new Acl();
            acl.setSourceId(sourceId);
            acl.setPerm(PermType.WRITE);
            acl.setTargetId(targetUserId);
            acl.setType(AclType.USER);
            create(acl, actorUserId);
        }
    }

    /**
     * Checks whether a direct active ACL with the exact sourceId, perm, targetId, and type exists.
     *
     * @param sourceId Source entity ID
     * @param perm Permission
     * @param targetId Target entity ID
     * @param type ACL type
     * @return True if direct ACL exists
     */
    public boolean hasDirectAcl(String sourceId, PermType perm, String targetId, AclType type) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select count(a.id) from Acl a where a.sourceId = :sourceId and a.perm = :perm and a.targetId = :targetId and a.type = :type and a.deleteDate is null");
        q.setParameter("sourceId", sourceId);
        q.setParameter("perm", perm);
        q.setParameter("targetId", targetId);
        q.setParameter("type", type);
        Long count = (Long) q.getSingleResult();
        return count != null && count > 0;
    }

    /**
     * Copies all active ACL permissions granted to sourceUserId over to targetUserId
     * (covering tags, documents, and route models owned by other users such as admin).
     * If WRITE permission is present, also ensures READ permission is granted.
     *
     * @param sourceUserId Source user ID
     * @param targetUserId Target user ID
     * @param actorUserId User ID performing the transfer (for audit logging)
     * @return Number of new ACL records created for targetUserId
     */
    public int copyUserAcls(String sourceUserId, String targetUserId, String actorUserId) {
        List<Acl> sourceAcls = getByTargetId(sourceUserId);
        int copied = 0;
        for (Acl sourceAcl : sourceAcls) {
            String srcId = sourceAcl.getSourceId();
            PermType perm = sourceAcl.getPerm();
            AclType type = sourceAcl.getType() != null ? sourceAcl.getType() : AclType.USER;
            if (!hasDirectAcl(srcId, perm, targetUserId, type)) {
                Acl newAcl = new Acl();
                newAcl.setSourceId(srcId);
                newAcl.setPerm(perm);
                newAcl.setTargetId(targetUserId);
                newAcl.setType(type);
                create(newAcl, actorUserId);
                copied++;
            }
            if (perm == PermType.WRITE && !hasDirectAcl(srcId, PermType.READ, targetUserId, type)) {
                Acl readAcl = new Acl();
                readAcl.setSourceId(srcId);
                readAcl.setPerm(PermType.READ);
                readAcl.setTargetId(targetUserId);
                readAcl.setType(type);
                create(readAcl, actorUserId);
                copied++;
            }
        }
        return copied;
    }
}