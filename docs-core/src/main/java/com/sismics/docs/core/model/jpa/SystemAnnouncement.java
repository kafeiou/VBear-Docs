package com.sismics.docs.core.model.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.Date;

/**
 * System or department announcement entity.
 */
@Entity
@Table(name = "T_SYSTEM_ANNOUNCEMENT")
public class SystemAnnouncement implements Loggable {
    public static final String LEVEL_INFO = "INFO";
    public static final String LEVEL_WARN = "WARN";
    public static final String LEVEL_URGENT = "URGENT";

    public static final String SCOPE_ALL = "ALL";
    public static final String SCOPE_GROUPS = "GROUPS";

    @Id
    @Column(name = "ANN_ID_C", nullable = false, length = 36)
    private String id;

    @Column(name = "ANN_TITLE_C", nullable = false, length = 200)
    private String title;

    @Column(name = "ANN_CONTENT_C", nullable = false)
    private String content;

    @Column(name = "ANN_LEVEL_C", nullable = false, length = 20)
    private String level;

    @Column(name = "ANN_SCOPE_C", nullable = false, length = 20)
    private String scope;

    @Column(name = "ANN_SHOWONLOGIN_B", nullable = false)
    private boolean showOnLogin;

    @Column(name = "ANN_ENABLED_B", nullable = false)
    private boolean enabled = true;

    @Column(name = "ANN_STARTDATE_D")
    private Date startDate;

    @Column(name = "ANN_ENDDATE_D")
    private Date endDate;

    @Column(name = "ANN_IDUSER_C", nullable = false, length = 36)
    private String userId;

    @Column(name = "ANN_CREATEDATE_D", nullable = false)
    private Date createDate;

    @Column(name = "ANN_UPDATEDATE_D", nullable = false)
    private Date updateDate;

    @Column(name = "ANN_DELETEDATE_D")
    private Date deleteDate;

    public String getId() {
        return id;
    }

    public SystemAnnouncement setId(String id) {
        this.id = id;
        return this;
    }

    public String getTitle() {
        return title;
    }

    public SystemAnnouncement setTitle(String title) {
        this.title = title;
        return this;
    }

    public String getContent() {
        return content;
    }

    public SystemAnnouncement setContent(String content) {
        this.content = content;
        return this;
    }

    public String getLevel() {
        return level;
    }

    public SystemAnnouncement setLevel(String level) {
        this.level = level;
        return this;
    }

    public String getScope() {
        return scope;
    }

    public SystemAnnouncement setScope(String scope) {
        this.scope = scope;
        return this;
    }

    public boolean isShowOnLogin() {
        return showOnLogin;
    }

    public SystemAnnouncement setShowOnLogin(boolean showOnLogin) {
        this.showOnLogin = showOnLogin;
        return this;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public SystemAnnouncement setEnabled(boolean enabled) {
        this.enabled = enabled;
        return this;
    }

    public Date getStartDate() {
        return startDate;
    }

    public SystemAnnouncement setStartDate(Date startDate) {
        this.startDate = startDate;
        return this;
    }

    public Date getEndDate() {
        return endDate;
    }

    public SystemAnnouncement setEndDate(Date endDate) {
        this.endDate = endDate;
        return this;
    }

    public String getUserId() {
        return userId;
    }

    public SystemAnnouncement setUserId(String userId) {
        this.userId = userId;
        return this;
    }

    public Date getCreateDate() {
        return createDate;
    }

    public SystemAnnouncement setCreateDate(Date createDate) {
        this.createDate = createDate;
        return this;
    }

    public Date getUpdateDate() {
        return updateDate;
    }

    public SystemAnnouncement setUpdateDate(Date updateDate) {
        this.updateDate = updateDate;
        return this;
    }

    @Override
    public Date getDeleteDate() {
        return deleteDate;
    }

    public SystemAnnouncement setDeleteDate(Date deleteDate) {
        this.deleteDate = deleteDate;
        return this;
    }

    @Override
    public String toMessage() {
        return title;
    }
}
