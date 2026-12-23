package com.sismics.docs.core.model.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.Date;

/**
 * Per-user dismissal record for a system announcement banner.
 */
@Entity
@Table(name = "T_ANNOUNCEMENT_DISMISS")
public class AnnouncementDismiss {
    @Id
    @Column(name = "AND_ID_C", nullable = false, length = 36)
    private String id;

    @Column(name = "AND_IDANNOUNCEMENT_C", nullable = false, length = 36)
    private String announcementId;

    @Column(name = "AND_IDUSER_C", nullable = false, length = 36)
    private String userId;

    @Column(name = "AND_DISMISSDATE_D", nullable = false)
    private Date dismissDate;

    public String getId() {
        return id;
    }

    public AnnouncementDismiss setId(String id) {
        this.id = id;
        return this;
    }

    public String getAnnouncementId() {
        return announcementId;
    }

    public AnnouncementDismiss setAnnouncementId(String announcementId) {
        this.announcementId = announcementId;
        return this;
    }

    public String getUserId() {
        return userId;
    }

    public AnnouncementDismiss setUserId(String userId) {
        this.userId = userId;
        return this;
    }

    public Date getDismissDate() {
        return dismissDate;
    }

    public AnnouncementDismiss setDismissDate(Date dismissDate) {
        this.dismissDate = dismissDate;
        return this;
    }
}
