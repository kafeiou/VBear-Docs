package com.sismics.docs.core.model.jpa;

import java.util.Date;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import com.google.common.base.MoreObjects;

/**
 * Tag.
 * 
 * @author bgamard
 */
@Entity
@Table(name = "T_TAG")
public class Tag implements Loggable {
    /**
     * Tag ID.
     */
    @Id
    @Column(name = "TAG_ID_C", length = 36)
    private String id;
    
    /**
     * Tag name.
     */
    @Column(name = "TAG_NAME_C", nullable = false, length = 36)
    private String name;

    /**
     * Tag description.
     */
    @Column(name = "TAG_DESCRIPTION_C", length = 200)
    private String description;
    
    /**
     * User ID.
     */
    @Column(name = "TAG_IDUSER_C", nullable = false, length = 36)
    private String userId;
    
    /**
     * User ID.
     */
    @Column(name = "TAG_IDPARENT_C", length = 36)
    private String parentId;
    
    /**
     * Creation date.
     */
    @Column(name = "TAG_CREATEDATE_D", nullable = false)
    private Date createDate;
    
    /**
     * Deletion date.
     */
    @Column(name = "TAG_DELETEDATE_D")
    private Date deleteDate;
    
    /**
     * Tag name.
     */
    @Column(name = "TAG_COLOR_C", nullable = false, length = 7)
    private String color;
    
    /**
     * Display order.
     */
    @Column(name = "TAG_ORDER_N")
    private Integer order;

    /**
     * Whether this tag inherits permissions from ancestor tags.
     */
    @Column(name = "TAG_INHERIT_ACL_B", nullable = false)
    private boolean inheritAcl = true;

    /**
     * Whether this tag is hidden from the regular document tag sidebar/pickers.
     */
    @Column(name = "TAG_HIDDEN_B", nullable = false)
    private boolean hidden = false;

    /**
     * Whether this tag is a user's protected personal space root tag.
     */
    @Column(name = "TAG_PERSONAL_ROOT_B", nullable = false)
    private boolean personalRoot = false;

    /**
     * Whether downloading files under this tag (and inheriting descendants) is blocked.
     */
    @Column(name = "TAG_BLOCK_DOWNLOAD_B", nullable = false)
    private boolean blockDownload = false;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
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
    
    public String getColor() {
        return color;
    }

    public void setColor(String color) {
        this.color = color;
    }

    @Override
    public Date getDeleteDate() {
        return deleteDate;
    }

    public void setDeleteDate(Date deleteDate) {
        this.deleteDate = deleteDate;
    }
    
    public String getParentId() {
        return parentId;
    }

    public void setParentId(String parentId) {
        this.parentId = parentId;
    }

    public Integer getOrder() {
        return order;
    }

    public void setOrder(Integer order) {
        this.order = order;
    }

    public boolean isInheritAcl() {
        return inheritAcl;
    }

    public void setInheritAcl(boolean inheritAcl) {
        this.inheritAcl = inheritAcl;
    }

    public boolean isHidden() {
        return hidden;
    }

    public void setHidden(boolean hidden) {
        this.hidden = hidden;
    }

    public boolean isPersonalRoot() {
        return personalRoot;
    }

    public void setPersonalRoot(boolean personalRoot) {
        this.personalRoot = personalRoot;
    }

    public boolean isBlockDownload() {
        return blockDownload;
    }

    public void setBlockDownload(boolean blockDownload) {
        this.blockDownload = blockDownload;
    }

    @Override
    public String toString() {
        return MoreObjects.toStringHelper(this)
                .add("id", id)
                .add("name", name)
                .add("parentId", parentId)
                .toString();
    }

    @Override
    public String toMessage() {
        return name;
    }
}
