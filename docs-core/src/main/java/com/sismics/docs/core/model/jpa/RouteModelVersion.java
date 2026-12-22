package com.sismics.docs.core.model.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.Date;

/**
 * Immutable historical snapshot of a RouteModel version prior to an update.
 */
@Entity
@Table(name = "T_ROUTE_MODEL_VERSION")
public class RouteModelVersion {
    @Id
    @Column(name = "RMV_ID_C", length = 36)
    private String id;

    @Column(name = "RMV_IDROUTEMODEL_C", nullable = false, length = 36)
    private String routeModelId;

    public static final String CURRENT_SCHEMA_VERSION = "4.0";

    @Column(name = "RMV_VERSION_N", nullable = false)
    private Integer version;

    @Column(name = "RMV_SCHEMAVERSION_C", nullable = false, length = 20)
    private String schemaVersion = CURRENT_SCHEMA_VERSION;

    @Column(name = "RMV_NAME_C", nullable = false, length = 100)
    private String name;

    @Column(name = "RMV_CATEGORY_C", length = 100)
    private String category;

    @Column(name = "RMV_HEADER_C", length = 4000)
    private String header;

    @Column(name = "RMV_FOOTER_C", length = 4000)
    private String footer;

    @Column(name = "RMV_STEPS_C", nullable = false, columnDefinition = "clob")
    private String steps;

    @Column(name = "RMV_FORMFIELDS_C", columnDefinition = "clob")
    private String formFields;

    @Column(name = "RMV_REQUIREFILES_B", nullable = false)
    private boolean requireFiles;

    @Column(name = "RMV_APISLUG_C", length = 100)
    private String apiSlug;

    @Column(name = "RMV_IDUSER_C", length = 36)
    private String userId;

    @Column(name = "RMV_CREATEDATE_D", nullable = false)
    private Date createDate;

    public String getId() { return id; }
    public RouteModelVersion setId(String id) { this.id = id; return this; }

    public String getRouteModelId() { return routeModelId; }
    public RouteModelVersion setRouteModelId(String routeModelId) { this.routeModelId = routeModelId; return this; }

    public Integer getVersion() { return version; }
    public RouteModelVersion setVersion(Integer version) { this.version = version; return this; }

    public String getSchemaVersion() { return schemaVersion; }
    public RouteModelVersion setSchemaVersion(String schemaVersion) { this.schemaVersion = schemaVersion; return this; }

    public String getName() { return name; }
    public RouteModelVersion setName(String name) { this.name = name; return this; }

    public String getCategory() { return category; }
    public RouteModelVersion setCategory(String category) { this.category = category; return this; }

    public String getHeader() { return header; }
    public RouteModelVersion setHeader(String header) { this.header = header; return this; }

    public String getFooter() { return footer; }
    public RouteModelVersion setFooter(String footer) { this.footer = footer; return this; }

    public String getSteps() { return steps; }
    public RouteModelVersion setSteps(String steps) { this.steps = steps; return this; }

    public String getFormFields() { return formFields; }
    public RouteModelVersion setFormFields(String formFields) { this.formFields = formFields; return this; }

    public boolean isRequireFiles() { return requireFiles; }
    public RouteModelVersion setRequireFiles(boolean requireFiles) { this.requireFiles = requireFiles; return this; }

    public String getApiSlug() { return apiSlug; }
    public RouteModelVersion setApiSlug(String apiSlug) { this.apiSlug = apiSlug; return this; }

    public String getUserId() { return userId; }
    public RouteModelVersion setUserId(String userId) { this.userId = userId; return this; }

    public Date getCreateDate() { return createDate; }
    public RouteModelVersion setCreateDate(Date createDate) { this.createDate = createDate; return this; }
}
