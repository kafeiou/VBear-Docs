package com.sismics.docs.core.dao.dto;

import java.util.Date;

import com.sismics.docs.core.constant.PermType;

/**
 * Acl DTO.
 *
 * @author bgamard 
 */
public class AclDto {
    /**
     * Acl ID.
     */
    private String id;
    
    /**
     * Target name.
     */
    private String targetName;
    
    /**
     * Permission.
     */
    private PermType perm;
    
    /**
     * Source ID.
     */
    private String sourceId;
    
    /**
     * Target ID.
     */
    private String targetId;
    
    /**
     * Target type.
     */
    private String targetType;

    /**
     * Allow export / download when target is SHARE.
     */
    private Boolean shareAllowExport;

    /**
     * Allow upload when target is SHARE.
     */
    private Boolean shareAllowUpload;

    /**
     * Upload-only dropbox mode when target is SHARE.
     */
    private Boolean shareUploadOnly;

    /**
     * Require uploader name when target is SHARE.
     */
    private Boolean shareRequireUploaderName;

    /**
     * Expiration date when target is SHARE.
     */
    private Date shareExpireDate;

    /**
     * Max active file count on document when target is SHARE.
     */
    private Integer shareMaxUploadCount;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getTargetName() {
        return targetName;
    }

    public void setTargetName(String targetName) {
        this.targetName = targetName;
    }

    public PermType getPerm() {
        return perm;
    }

    public void setPerm(PermType perm) {
        this.perm = perm;
    }

    public String getSourceId() {
        return sourceId;
    }

    public void setSourceId(String sourceId) {
        this.sourceId = sourceId;
    }

    public String getTargetId() {
        return targetId;
    }

    public void setTargetId(String targetId) {
        this.targetId = targetId;
    }

    public String getTargetType() {
        return targetType;
    }

    public void setTargetType(String targetType) {
        this.targetType = targetType;
    }

    public Boolean getShareAllowExport() {
        return shareAllowExport;
    }

    public void setShareAllowExport(Boolean shareAllowExport) {
        this.shareAllowExport = shareAllowExport;
    }

    public Boolean getShareAllowUpload() {
        return shareAllowUpload;
    }

    public void setShareAllowUpload(Boolean shareAllowUpload) {
        this.shareAllowUpload = shareAllowUpload;
    }

    public Boolean getShareUploadOnly() {
        return shareUploadOnly;
    }

    public void setShareUploadOnly(Boolean shareUploadOnly) {
        this.shareUploadOnly = shareUploadOnly;
    }

    public Boolean getShareRequireUploaderName() {
        return shareRequireUploaderName;
    }

    public void setShareRequireUploaderName(Boolean shareRequireUploaderName) {
        this.shareRequireUploaderName = shareRequireUploaderName;
    }

    public Date getShareExpireDate() {
        return shareExpireDate;
    }

    public void setShareExpireDate(Date shareExpireDate) {
        this.shareExpireDate = shareExpireDate;
    }

    public Integer getShareMaxUploadCount() {
        return shareMaxUploadCount;
    }

    public void setShareMaxUploadCount(Integer shareMaxUploadCount) {
        this.shareMaxUploadCount = shareMaxUploadCount;
    }
}
