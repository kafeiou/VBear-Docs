package com.sismics.docs.core.model.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.Date;

/**
 * Personal in-app notification entity.
 */
@Entity
@Table(name = "T_NOTIFICATION")
public class Notification {
    public static final String TYPE_DOCUMENT_NOTIFY = "DOCUMENT_NOTIFY";
    public static final String TYPE_TAG_NOTIFY = "TAG_NOTIFY";
    public static final String TYPE_SHARE_UPLOAD = "SHARE_UPLOAD";

    public static final String TARGET_DOCUMENT = "DOCUMENT";
    public static final String TARGET_TAG = "TAG";

    @Id
    @Column(name = "NTF_ID_C", nullable = false, length = 36)
    private String id;

    @Column(name = "NTF_IDUSER_C", nullable = false, length = 36)
    private String userId;

    @Column(name = "NTF_IDSENDER_C", length = 36)
    private String senderId;

    @Column(name = "NTF_TYPE_C", nullable = false, length = 40)
    private String type;

    @Column(name = "NTF_TITLE_C", nullable = false, length = 250)
    private String title;

    @Column(name = "NTF_MESSAGE_C", length = 2000)
    private String message;

    @Column(name = "NTF_TARGETTYPE_C", length = 30)
    private String targetType;

    @Column(name = "NTF_TARGETID_C", length = 36)
    private String targetId;

    @Column(name = "NTF_READDATE_D")
    private Date readDate;

    @Column(name = "NTF_CREATEDATE_D", nullable = false)
    private Date createDate;

    @Column(name = "NTF_DELETEDATE_D")
    private Date deleteDate;

    public String getId() {
        return id;
    }

    public Notification setId(String id) {
        this.id = id;
        return this;
    }

    public String getUserId() {
        return userId;
    }

    public Notification setUserId(String userId) {
        this.userId = userId;
        return this;
    }

    public String getSenderId() {
        return senderId;
    }

    public Notification setSenderId(String senderId) {
        this.senderId = senderId;
        return this;
    }

    public String getType() {
        return type;
    }

    public Notification setType(String type) {
        this.type = type;
        return this;
    }

    public String getTitle() {
        return title;
    }

    public Notification setTitle(String title) {
        this.title = title;
        return this;
    }

    public String getMessage() {
        return message;
    }

    public Notification setMessage(String message) {
        this.message = message;
        return this;
    }

    public String getTargetType() {
        return targetType;
    }

    public Notification setTargetType(String targetType) {
        this.targetType = targetType;
        return this;
    }

    public String getTargetId() {
        return targetId;
    }

    public Notification setTargetId(String targetId) {
        this.targetId = targetId;
        return this;
    }

    public Date getReadDate() {
        return readDate;
    }

    public Notification setReadDate(Date readDate) {
        this.readDate = readDate;
        return this;
    }

    public Date getCreateDate() {
        return createDate;
    }

    public Notification setCreateDate(Date createDate) {
        this.createDate = createDate;
        return this;
    }

    public Date getDeleteDate() {
        return deleteDate;
    }

    public Notification setDeleteDate(Date deleteDate) {
        this.deleteDate = deleteDate;
        return this;
    }
}
