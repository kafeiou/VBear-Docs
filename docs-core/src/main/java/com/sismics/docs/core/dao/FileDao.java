package com.sismics.docs.core.dao;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.model.jpa.File;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.persistence.EntityManager;
import jakarta.persistence.NoResultException;
import jakarta.persistence.Query;
import jakarta.persistence.TypedQuery;

/**
 * File DAO.
 * 
 * @author bgamard
 */
public class FileDao {
    /**
     * Creates a new file.
     * 
     * @param file File
     * @param userId User ID
     * @return New ID
     */
    public String create(File file, String userId) {
        return create(file, userId, null);
    }

    /**
     * Creates a new file with a custom audit log actor and message.
     *
     * @param file File
     * @param auditUserId User ID recorded on the CREATE audit log
     * @param auditMessage Optional custom audit log message (defaults to {@code file.toMessage()} if null)
     * @return New ID
     */
    public String create(File file, String auditUserId, String auditMessage) {
        // Create the UUID
        file.setId(UUID.randomUUID().toString());
        
        // Create the file
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        file.setCreateDate(new Date());
        em.persist(file);
        
        // Create audit log
        if (auditMessage != null) {
            AuditLogUtil.create(file, AuditLogType.CREATE, auditUserId, auditMessage);
        } else {
            AuditLogUtil.create(file, AuditLogType.CREATE, auditUserId);
        }
        
        return file.getId();
    }

    /**
     * Counts all active (non-deleted) latest-version files belonging to a document.
     *
     * @param documentId Document ID
     * @return Count of active latest-version files
     */
    public int countActiveLatestByDocumentId(String documentId) {
        if (documentId == null || documentId.isEmpty()) {
            return 0;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Long cnt = em.createQuery(
                "select count(f.id) from File f where f.documentId = :documentId and f.latestVersion = true and f.deleteDate is null",
                Long.class)
                .setParameter("documentId", documentId)
                .getSingleResult();
        return cnt != null ? cnt.intValue() : 0;
    }

    /**
     * Returns filenames of all active latest-version files belonging to a document.
     *
     * @param documentId Document ID
     * @return List of filenames
     */
    public List<String> findActiveLatestNamesByDocumentId(String documentId) {
        if (documentId == null || documentId.isEmpty()) {
            return Collections.emptyList();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.createQuery(
                "select f.name from File f where f.documentId = :documentId and f.latestVersion = true and f.deleteDate is null and f.name is not null",
                String.class)
                .setParameter("documentId", documentId)
                .getResultList();
    }

    /**
     * Returns filenames of all active latest-version files belonging to a user.
     *
     * @param userId User ID
     * @return List of filenames
     */
    public List<String> findActiveLatestNamesByUserId(String userId) {
        if (userId == null || userId.isEmpty()) {
            return Collections.emptyList();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.createQuery(
                "select f.name from File f where f.userId = :userId and f.latestVersion = true and f.deleteDate is null and f.name is not null",
                String.class)
                .setParameter("userId", userId)
                .getResultList();
    }
    
    /**
     * Returns the list of all files.
     *
     * @param offset Offset
     * @param limit Limit
     * @return List of files
     */
    public List<File> findAll(int offset, int limit) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.deleteDate is null", File.class);
        q.setFirstResult(offset);
        q.setMaxResults(limit);
        return q.getResultList();
    }

    /**
     * Returns the number of active files.
     *
     * @return Number of files
     */
    public long getFileCount() {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query query = em.createNativeQuery("select count(f.FIL_ID_C) from T_FILE f where f.FIL_DELETEDATE_D is null");
        return ((Number) query.getSingleResult()).longValue();
    }
    
    /**
     * Returns the list of all files from a user.
     * 
     * @param userId User ID
     * @return List of files
     */
    public List<File> findByUserId(String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.userId = :userId and f.deleteDate is null", File.class);
        q.setParameter("userId", userId);
        return q.getResultList();
    }

    /**
     * Returns a list of active files.
     *
     * @param ids Files IDs
     * @return List of files
     */
    public List<File> getFiles(List<String> ids) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.id in :ids and f.deleteDate is null", File.class);
        q.setParameter("ids", ids);
        return q.getResultList();
    }
    
    /**
     * Returns an active file or null.
     * 
     * @param id File ID
     * @return File
     */
    public File getFile(String id) {
        List<File> files = getFiles(List.of(id));
        if (files.isEmpty()) {
            return null;
        } else {
            return files.get(0);
        }
    }
    
    /**
     * Returns an active file.
     * 
     * @param id File ID
     * @param userId User ID
     * @return File
     */
    public File getFile(String id, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.id = :id and f.userId = :userId and f.deleteDate is null", File.class);
        q.setParameter("id", id);
        q.setParameter("userId", userId);
        try {
            return q.getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }
    
    /**
     * Deletes a file.
     * 
     * @param id File ID
     * @param userId User ID
     */
    public void delete(String id, String userId) {
        Date dateNow = ConfigUtil.isFileDelete() ? new Date(0L) : new Date();
        EntityManager em = ThreadLocalContext.get().getEntityManager();
            
        // Get the file
        TypedQuery<File> q = em.createQuery("select f from File f where f.id = :id and f.deleteDate is null", File.class);
        q.setParameter("id", id);
        File fileDb = q.getSingleResult();
        
        // Delete the file
        fileDb.setDeleteDate(dateNow);
        
        // Create audit log
        AuditLogUtil.create(fileDb, AuditLogType.DELETE, userId);
    }

    /**
     * Silently deletes a file version without creating an audit log.
     *
     * @param id File ID
     */
    public void deleteSilently(String id) {
        Date dateNow = ConfigUtil.isFileDelete() ? new Date(0L) : new Date();
        EntityManager em = ThreadLocalContext.get().getEntityManager();

        TypedQuery<File> q = em.createQuery("select f from File f where f.id = :id and f.deleteDate is null", File.class);
        q.setParameter("id", id);
        File fileDb = q.getSingleResult();

        fileDb.setDeleteDate(dateNow);
    }

    /**
     * Gets a soft-deleted file (in Trash) by its ID.
     *
     * @param id File ID
     * @return Soft-deleted File or null
     */
    public File getDeletedById(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.id = :id and f.deleteDate is not null", File.class);
        q.setParameter("id", id);
        try {
            File f = q.getSingleResult();
            return (f.getDeleteDate() != null && f.getDeleteDate().getTime() > 0L) ? f : null;
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Returns all active (non-deleted) files (all versions) attached to a document.
     *
     * @param documentId Document ID
     * @return List of active files
     */
    public List<File> getActiveByDocumentId(String documentId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.documentId = :documentId and f.deleteDate is null", File.class);
        q.setParameter("documentId", documentId);
        return q.getResultList();
    }

    /**
     * Returns all files that were soft-deleted together with a document.
     *
     * @param documentId Document ID
     * @param docDeleteDate Document deletion timestamp
     * @return List of files deleted with the document
     */
    public List<File> getDeletedWithDocument(String documentId, Date docDeleteDate) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        long windowStartMs = Math.max(1L, docDeleteDate.getTime() - 1000L);
        TypedQuery<File> q = em.createQuery("select f from File f where f.documentId = :documentId and f.deleteDate is not null order by f.order asc, f.version asc", File.class);
        q.setParameter("documentId", documentId);
        List<File> result = new ArrayList<>();
        for (File f : q.getResultList()) {
            if (f.getDeleteDate() != null && f.getDeleteDate().getTime() >= windowStartMs) {
                result.add(f);
            }
        }
        return result;
    }

    /**
     * Returns all soft-deleted files belonging to a document.
     *
     * @param documentId Document ID
     * @return List of soft-deleted files
     */
    public List<File> getAllSoftDeletedByDocumentId(String documentId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.documentId = :documentId and f.deleteDate is not null", File.class);
        q.setParameter("documentId", documentId);
        List<File> result = new ArrayList<>();
        for (File f : q.getResultList()) {
            if (f.getDeleteDate() != null && f.getDeleteDate().getTime() > 0L) {
                result.add(f);
            }
        }
        return result;
    }

    /**
     * Restores a single soft-deleted file.
     *
     * @param id File ID
     * @param userId User ID performing the restoration
     * @return Restored File
     */
    public File restore(String id, String userId) {
        File fileDb = getDeletedById(id);
        if (fileDb == null) {
            return null;
        }
        fileDb.setDeleteDate(null);
        AuditLogUtil.create(fileDb, AuditLogType.RESTORE, userId);
        return fileDb;
    }

    /**
     * Permanently purges a single soft-deleted file from the Trash.
     *
     * @param id File ID
     * @param userId User ID performing the purge
     */
    public void purge(String id, String userId) {
        File fileDb = getDeletedById(id);
        if (fileDb == null) {
            return;
        }
        fileDb.setDeleteDate(new Date(0L));
        AuditLogUtil.create(fileDb, AuditLogType.DELETE, userId);
    }
    
    /**
     * Update a file.
     * 
     * @param file File to update
     * @return Updated file
     */
    public File update(File file) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();

        TypedQuery<File> q = em.createQuery("select f from File f where f.id = :id and f.deleteDate is null", File.class);
        q.setParameter("id", file.getId());
        File fileDb = q.getSingleResult();
        String sDocumentId = fileDb.getDocumentId();
        if (sDocumentId != null && !sDocumentId.equals(file.getDocumentId())) {
           em.createNativeQuery("update t_file set fil_iddoc_c='"+file.getDocumentId()+"' where fil_iddoc_c='"+sDocumentId+"'");
        }
        
        // Update the file
        if (file.getUserId() != null) {
            fileDb.setUserId(file.getUserId());
        }
        fileDb.setDocumentId(file.getDocumentId());
        fileDb.setName(file.getName());
        fileDb.setContent(file.getContent());
        fileDb.setOrder(file.getOrder());
        fileDb.setMimeType(file.getMimeType());
        fileDb.setVersionId(file.getVersionId());
        fileDb.setVersionLabel(file.getVersionLabel());
        fileDb.setLatestVersion(file.isLatestVersion());
        fileDb.setSize(file.getSize());
        return file;
    }

    /**
     * Gets a file by its ID.
     * 
     * @param id File ID
     * @return File
     */
    public File getActiveById(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.id = :id and f.deleteDate is null", File.class);
        q.setParameter("id", id);
        try {
            return q.getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Gets a file by its ID.
     * 
     * @param name File ID
     * @return File
     */
    public List<File> getByUserIdFileName(String userId,String name) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.userId = :userId and f.name = :name and f.latestVersion = true and f.deleteDate is null", File.class);
        q.setParameter("userId", userId);
        q.setParameter("name", name);
        try {
          if(  q.getResultList().size()>0 )
            return q.getResultList();
          else return null;
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Gets a file by its ID.
     * f.userId = :userId
     * @param name File ID
     * @return File
     */
    public List<File> getByName(String name) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.name = :name and f.deleteDate is null", File.class);
        q.setParameter("name", name);
        try {
          if(  q.getResultList().size()>0 )
            return q.getResultList();
          else return null;
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Gets a file by its ID.
     * 
     * @param id File ID
     * @return File
     */
    public File getById(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.id = :id and f.deleteDate is null", File.class);
        q.setParameter("id", id);
        try {
            return q.getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }

    /**
     * Get files by document ID or all orphan files of a user.
     * 
     * @param userId User ID
     * @param documentId Document ID
     * @return List of files
     */
    public List<File> getByDocumentId(String userId, String documentId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        if (documentId == null) {
            TypedQuery<File> q = em.createQuery("select f from File f where f.documentId is null and f.deleteDate is null and f.latestVersion = true and f.userId = :userId order by f.createDate asc", File.class);
            q.setParameter("userId", userId);
            return q.getResultList();
        } else {
            return getByDocumentsIds(Collections.singleton(documentId));
        }
    }

    /**
     * Get files by document ID or all orphan files of a user.
     * 
     * @param userId User ID
     * @param documentId Document ID
     * @return List of files
     */
    public List<File> getAllByUserIdAndDocumentId(String userId, String documentId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
            TypedQuery<File> q = em.createQuery("select f from File f where f.documentId = :documentId and f.userId = :userId ", File.class);
            q.setParameter("documentId", documentId);
            q.setParameter("userId", userId);
            return q.getResultList();
    }


    /**
     * Get files by documents IDs.
     *
     * @param documentIds Documents IDs
     * @return List of files
     */
    public List<File> getByDocumentsIds(Iterable<String> documentIds) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.documentId in :documentIds and f.latestVersion = true and f.deleteDate is null order by f.order asc", File.class);
        q.setParameter("documentIds", documentIds);
        return q.getResultList();
    }

    /**
     * Get all active (non-deleted) file versions for the given document IDs,
     * ordered by file order, version number, and creation date.
     *
     * @param documentIds Document IDs
     * @return List of all active file versions
     */
    public List<File> getAllVersionsByDocumentsIds(Iterable<String> documentIds) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.documentId in :documentIds and f.deleteDate is null order by f.order asc, f.version asc, f.createDate asc", File.class);
        q.setParameter("documentIds", documentIds);
        return q.getResultList();
    }

    /**
     * Get files count by documents IDs.
     *
     * @param documentIds Documents IDs
     * @return the number of files per document id
     */
    public Map<String, Long> countByDocumentsIds(Iterable<String> documentIds) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select f.documentId, count(*) from File f where f.documentId in :documentIds and f.latestVersion = true and f.deleteDate is null group by (f.documentId)");
        q.setParameter("documentIds", documentIds);
        Map<String, Long> result = new HashMap<>();
        q.getResultList().forEach(o -> {
            Object[] resultLine = (Object[]) o;
            result.put((String) resultLine[0], (Long) resultLine[1]);
        });
        return result;
    }

    /**
     * Get all files from a version.
     *
     * @param versionId Version ID
     * @return List of files
     */
    public List<File> getByVersionId(String versionId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.versionId = :versionId and f.deleteDate is null order by f.version asc, f.createDate asc", File.class);
        q.setParameter("versionId", versionId);
        return q.getResultList();
    }

    public List<File> getFilesWithUnknownSize(int limit) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        TypedQuery<File> q = em.createQuery("select f from File f where f.size = :size and f.deleteDate is null order by f.order asc", File.class);
        q.setParameter("size", File.UNKNOWN_SIZE);
        q.setMaxResults(limit);
        return q.getResultList();
    }
}
