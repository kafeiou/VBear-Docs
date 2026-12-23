package com.sismics.docs.core.model.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Association between a group-scoped system announcement and its target group.
 */
@Entity
@Table(name = "T_ANNOUNCEMENT_GROUP")
public class AnnouncementGroup {
    @Id
    @Column(name = "ANG_ID_C", nullable = false, length = 36)
    private String id;

    @Column(name = "ANG_IDANNOUNCEMENT_C", nullable = false, length = 36)
    private String announcementId;

    @Column(name = "ANG_IDGROUP_C", nullable = false, length = 36)
    private String groupId;

    public String getId() {
        return id;
    }

    public AnnouncementGroup setId(String id) {
        this.id = id;
        return this;
    }

    public String getAnnouncementId() {
        return announcementId;
    }

    public AnnouncementGroup setAnnouncementId(String announcementId) {
        this.announcementId = announcementId;
        return this;
    }

    public String getGroupId() {
        return groupId;
    }

    public AnnouncementGroup setGroupId(String groupId) {
        this.groupId = groupId;
        return this;
    }
}
