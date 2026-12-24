package com.sismics.docs.core.model.jpa;

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.google.common.base.MoreObjects;

/**
 * ACL target used to share a document.
 * Can only be used on a single ACL
 * 
 * @author bgamard
 */
@Entity
@Table(name = "T_SHARE")
public class Share {
    /**
     * Share ID.
     */
    @Id
    @Column(name = "SHA_ID_C", length = 36)
    private String id;

    @Column(name = "SHA_NAME_C", length = 36)
    private String name;
    
    /**
     * Creation date.
     */
    @Column(name = "SHA_CREATEDATE_D", nullable = false)
    private Date createDate;
    
    /**
     * Deletion date.
     */
    @Column(name = "SHA_DELETEDATE_D")
    private Date deleteDate;

    /**
     * Allow export / download through this share link (default false: preview only).
     */
    @Column(name = "SHA_ALLOWEXPORT_B", nullable = false)
    private boolean allowExport = false;

    /**
     * Allow unauthenticated file upload through this share link (default false).
     */
    @Column(name = "SHA_ALLOWUPLOAD_B", nullable = false)
    private boolean allowUpload = false;

    /**
     * Upload-only dropbox mode: hides existing files, comments, and tags and disables export (default false).
     */
    @Column(name = "SHA_UPLOADONLY_B", nullable = false)
    private boolean uploadOnly = false;

    /**
     * Require uploader name when uploading through this share link (default false).
     */
    @Column(name = "SHA_REQUIREUPLOADERNAME_B", nullable = false)
    private boolean requireUploaderName = false;

    /**
     * Optional expiration timestamp for this share link (applies to all share actions).
     */
    @Column(name = "SHA_EXPIREDATE_D")
    private Date expireDate;

    /**
     * Optional maximum active latest-version file count allowed on the target document.
     */
    @Column(name = "SHA_MAXUPLOADCOUNT_N")
    private Integer maxUploadCount;

    /**
     * User ID of the user who created this share link (nullable for legacy shares).
     */
    @Column(name = "SHA_IDUSER_C", length = 36)
    private String userId;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Date getCreateDate() {
        return createDate;
    }

    public void setCreateDate(Date createDate) {
        this.createDate = createDate;
    }

    public Date getDeleteDate() {
        return deleteDate;
    }

    public void setDeleteDate(Date deleteDate) {
        this.deleteDate = deleteDate;
    }

    public boolean isAllowExport() {
        return allowExport;
    }

    public void setAllowExport(boolean allowExport) {
        this.allowExport = allowExport;
    }

    public boolean isAllowUpload() {
        return allowUpload;
    }

    public void setAllowUpload(boolean allowUpload) {
        this.allowUpload = allowUpload;
    }

    public boolean isUploadOnly() {
        return uploadOnly;
    }

    public void setUploadOnly(boolean uploadOnly) {
        this.uploadOnly = uploadOnly;
    }

    public boolean isRequireUploaderName() {
        return requireUploaderName;
    }

    public void setRequireUploaderName(boolean requireUploaderName) {
        this.requireUploaderName = requireUploaderName;
    }

    public Date getExpireDate() {
        return expireDate;
    }

    public void setExpireDate(Date expireDate) {
        this.expireDate = expireDate;
    }

    public Integer getMaxUploadCount() {
        return maxUploadCount;
    }

    public void setMaxUploadCount(Integer maxUploadCount) {
        this.maxUploadCount = maxUploadCount;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public boolean isExpired() {
        return expireDate != null && expireDate.before(new Date());
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("id", id)
                .toString();
    }
}
