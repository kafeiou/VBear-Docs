package com.sismics.docs.core.dao.dto;

import java.util.Date;

/**
 * Tag DTO.
 *
 * @author bgamard 
 */
public class TagDto {
    /**
     * Tag ID.
     */
    private String id;
    
    /**
     * Name.
     */
    private String name;

    /**
     * Description.
     */
    private String description;
    
    /**
     * Color.
     */
    private String color;
    
    /**
     * Parent ID.
     */
    private String parentId;

    /**
     * Creator.
     */
    private String creator;

    /**
     * Display order.
     */
    private Integer order;

    /**
     * Creation date.
     */
    private Date createDate;

    /**
     * Whether this tag inherits permissions from ancestor tags.
     */
    private boolean inheritAcl = true;

    /**
     * Whether this tag is displayed only as a path container.
     */
    private boolean container = false;

    /**
     * Whether this tag is hidden from the regular document tag sidebar/pickers.
     */
    private boolean hidden = false;

    /**
     * Whether this tag is effectively hidden (either itself or an ancestor tag is hidden).
     */
    private boolean effectiveHidden = false;

    /**
     * Whether this tag is a user's protected personal space root tag.
     */
    private boolean personalRoot = false;

    /**
     * Whether this tag directly blocks file downloads.
     */
    private boolean blockDownload = false;

    /**
     * Whether this tag is effectively download-blocked (directly or inherited from an ancestor).
     */
    private boolean effectiveBlockDownload = false;

    /**
     * Tag ID that originates the effective download block (either self or an ancestor).
     */
    private String blockDownloadSourceTagId;

    /**
     * Tag name that originates the effective download block.
     */
    private String blockDownloadSourceTagName;

    public String getId() {
        return id;
    }

    public TagDto setId(String id) {
        this.id = id;
        return this;
    }

    public String getName() {
        return name;
    }

    public TagDto setName(String name) {
        this.name = name;
        return this;
    }

    public String getDescription() {
        return description;
    }

    public TagDto setDescription(String description) {
        this.description = description;
        return this;
    }

    public String getColor() {
        return color;
    }

    public TagDto setColor(String color) {
        this.color = color;
        return this;
    }
    
    public String getParentId() {
        return parentId;
    }

    public TagDto setParentId(String parentId) {
        this.parentId = parentId;
        return this;
    }

    public String getCreator() {
        return creator;
    }

    public TagDto setCreator(String creator) {
        this.creator = creator;
        return this;
    }

    public Integer getOrder() {
        return order;
    }

    public TagDto setOrder(Integer order) {
        this.order = order;
        return this;
    }

    public Date getCreateDate() {
        return createDate;
    }

    public TagDto setCreateDate(Date createDate) {
        this.createDate = createDate;
        return this;
    }

    public boolean isInheritAcl() {
        return inheritAcl;
    }

    public TagDto setInheritAcl(boolean inheritAcl) {
        this.inheritAcl = inheritAcl;
        return this;
    }

    public boolean isContainer() {
        return container;
    }

    public TagDto setContainer(boolean container) {
        this.container = container;
        return this;
    }

    public boolean isHidden() {
        return hidden;
    }

    public TagDto setHidden(boolean hidden) {
        this.hidden = hidden;
        return this;
    }

    public boolean isEffectiveHidden() {
        return effectiveHidden;
    }

    public TagDto setEffectiveHidden(boolean effectiveHidden) {
        this.effectiveHidden = effectiveHidden;
        return this;
    }

    public boolean isPersonalRoot() {
        return personalRoot;
    }

    public TagDto setPersonalRoot(boolean personalRoot) {
        this.personalRoot = personalRoot;
        return this;
    }

    public boolean isBlockDownload() {
        return blockDownload;
    }

    public TagDto setBlockDownload(boolean blockDownload) {
        this.blockDownload = blockDownload;
        return this;
    }

    public boolean isEffectiveBlockDownload() {
        return effectiveBlockDownload;
    }

    public TagDto setEffectiveBlockDownload(boolean effectiveBlockDownload) {
        this.effectiveBlockDownload = effectiveBlockDownload;
        return this;
    }

    public String getBlockDownloadSourceTagId() {
        return blockDownloadSourceTagId;
    }

    public TagDto setBlockDownloadSourceTagId(String blockDownloadSourceTagId) {
        this.blockDownloadSourceTagId = blockDownloadSourceTagId;
        return this;
    }

    public String getBlockDownloadSourceTagName() {
        return blockDownloadSourceTagName;
    }

    public TagDto setBlockDownloadSourceTagName(String blockDownloadSourceTagName) {
        this.blockDownloadSourceTagName = blockDownloadSourceTagName;
        return this;
    }
}
