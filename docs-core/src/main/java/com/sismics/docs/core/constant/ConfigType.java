package com.sismics.docs.core.constant;

/**
 * Configuration parameters.
 *
 * @author jtremeaux
 */
public enum ConfigType {
    /**
     * Lucene directory storage type.
     */
    LUCENE_DIRECTORY_STORAGE,
    /**
     * Theme configuration.
     */
    THEME,

    /**
     * Guest login.
     */
    GUEST_LOGIN,

    /**
     * OCR enabled and extensible OCR provider settings.
     */
    OCR_ENABLED,
    OCR_ENGINE,
    OCR_FALLBACK_TESSERACT,
    OCR_AI_BASE_URL,
    OCR_AI_API_KEY,
    OCR_AI_MODEL,
    OCR_AI_TIMEOUT_SECONDS,
    OCR_AI_PROMPT,
    OCR_PDF_FORCE_AI,
    OCR_TESSERACT_PATH,

    /**
     * Default language.
     */
    DEFAULT_LANGUAGE,

    /**
     * Base URL for external links and emails.
     */
    BASE_URL,

    /**
     * Restic local/remote full backup settings (UI-configured, password encrypted at rest).
     */
    RESTIC_REPOSITORY,
    RESTIC_PASSWORD,

    /**
     * File storage, deletion, duplication and encryption settings.
     */
    FILE_DELETE,
    FILE_DUPLICATE,
    FILE_DOWNLOAD,
    FILE_ENCRYPT,
    FILE_ENCRYPT_LOCKED,

    /**
     * Allow privileged users (administrators / tag_editor) to silently swap file versions in-place.
     */
    FILE_SWAP,

    /**
     * Allow non-admin users to view groups they do not belong to and their members.
     */
    GROUP_VIEW_ALL,

    /**
     * Allow search engine crawlers to index the site via /robots.txt and X-Robots-Tag (default false: private).
     */
    ROBOTS_INDEXING_ENABLED,

    /**
     * Document preview watermark settings.
     */
    PREVIEW_WATERMARK_ENABLED,
    PREVIEW_WATERMARK_DATE_FORMAT,

    /**
     * SMTP server configuration.
     */
    SMTP_HOSTNAME,
    SMTP_PORT,
    SMTP_FROM,
    SMTP_FROM_NAME,
    SMTP_USERNAME,
    SMTP_PASSWORD,
    SMTP_SECURITY,
    /**
     * Whether workflow step notification emails are enabled (default false).
     */
    WORKFLOW_EMAIL_ENABLED,
    /**
     * Whether manual document/tag notifications are allowed to also send Email (default false).
     */
    ITEM_NOTIFY_EMAIL_ENABLED,
    /**
     * Retention days for read personal in-app notifications before automatic cleanup (default 90; 0 = never).
     */
    NOTIFICATION_RETENTION_DAYS,
    /**
     * Comma-separated list of group IDs delegated full workflow management permissions.
     */
    WORKFLOW_MANAGER_GROUPS,
    /**
     * Whether workflow webhooks are allowed to target loopback addresses (localhost / 127.0.0.1 / ::1).
     */
    WEBHOOK_ALLOW_LOOPBACK,
    /**
     * JSON map of custom multi-language labels overriding built-in org levels (1..4).
     */
    ORG_LEVELS,
    /**
     * JSON map of custom multi-language labels overriding built-in job ranks (1..10).
     */
    JOB_RANKS,
    /**
     * JSON map of custom multi-language default job titles per job rank (1..10).
     */
    JOB_RANK_TITLES,

    /**
     * Inbox scanning configuration.
     */
    INBOX_ENABLED,
    INBOX_HOSTNAME,
    INBOX_PORT,
    INBOX_STARTTLS,
    INBOX_USERNAME,
    INBOX_PASSWORD,
    INBOX_FOLDER,
    INBOX_TAG,
    INBOX_AUTOMATIC_TAGS,
    INBOX_DELETE_IMPORTED,

    /**
     * LDAP connection.
     */
    LDAP_ENABLED,
    LDAP_HOST,
    LDAP_PORT,
    LDAP_USESSL,
    LDAP_USESTARTTLS,
    LDAP_TRUST_SELF_SIGNED,
    LDAP_ADMIN_DN,
    LDAP_ADMIN_PASSWORD,
    LDAP_BASE_DN,
    LDAP_FILTER,
    LDAP_DEFAULT_EMAIL,
    LDAP_DEFAULT_STORAGE,
    LDAP_DEFAULT_GROUP,
    LDAP_DEFAULT_GROUPMEMBERSHIP,
    LDAP_GROUP_SYNC_MODE,
    LDAP_DEFAULT_NAMEATTRIBUTE,
    /**
     * Comma-separated list of bundled plugin zip filenames already seeded into the plugins document.
     */
    PLUGINS_SEEDED,
    /**
     * Comma-separated list of bundled user manual PDF filenames already seeded into the manuals document.
     */
    MANUALS_SEEDED,

    /**
     * Optional OnlyOffice Document Server online editing configuration.
     */
    ONLYOFFICE_ENABLED,
    ONLYOFFICE_PUBLIC_URL,
    ONLYOFFICE_INTERNAL_URL,
    ONLYOFFICE_CALLBACK_URL,
    ONLYOFFICE_JWT_SECRET,
    ONLYOFFICE_TRUST_SELF_SIGNED,
    ONLYOFFICE_EDITABLE_TYPES,

    /**
     * File version diff master toggle and enabled format categories.
     */
    FILE_DIFF_ENABLED,
    FILE_DIFF_TYPES,

    /**
     * Allow non-admin users to self-manage their own delegates (default false).
     */
    USER_DELEGATION_SELF_MANAGE,

    /**
     * Enable personal private tag space (auto-provisioned owner-only root tag) for non-guest users (default true).
     */
    PERSONAL_TAG_SPACE_ENABLED,

    /**
     * Allow unauthenticated intranet queries to GET /api/route/pending_count from configured TCP CIDR allowlist (default false).
     */
    PENDING_COUNT_INTRANET_ENABLED,

    /**
     * Comma/newline-separated IPv4/IPv6 IP or CIDR allowlist for unauthenticated intranet pending_count queries.
     */
    PENDING_COUNT_INTRANET_CIDRS
}
