package com.sismics.docs.core.util.authentication;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.apache.directory.api.ldap.model.cursor.EntryCursor;
import org.apache.directory.api.ldap.model.entry.Attribute;
import org.apache.directory.api.ldap.model.entry.Entry;
import org.apache.directory.api.ldap.model.entry.Value;
import org.apache.directory.api.ldap.model.filter.FilterEncoder;
import org.apache.directory.api.ldap.model.message.SearchScope;
import org.apache.directory.ldap.client.api.LdapConnection;
import org.apache.directory.ldap.client.api.LdapConnectionConfig;
import org.apache.directory.ldap.client.api.LdapNetworkConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.dao.ConfigDao;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.LdapConfigDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.model.jpa.Config;
import com.sismics.docs.core.model.jpa.LdapConfig;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.model.jpa.UserGroup;
import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.util.ClasspathScanner;

/**
 * LDAP authentication handler supporting multiple LDAP servers in priority order.
 *
 * @author bgamard
 */
@ClasspathScanner.Priority(50) // Before the internal database
public class LdapAuthenticationHandler implements AuthenticationHandler {
    /**
     * Logger.
     */
    private static final Logger log = LoggerFactory.getLogger(LdapAuthenticationHandler.class);

    /**
     * Build an LdapNetworkConnection for a given LdapConfig.
     */
    private static LdapNetworkConnection createConnection(LdapConfig ldapCfg) {
        LdapConnectionConfig config = new LdapConnectionConfig();
        config.setLdapHost(ldapCfg.getHost());
        config.setLdapPort(ldapCfg.getPort() != null ? ldapCfg.getPort() : (ldapCfg.isUseSsl() ? 636 : 389));
        config.setUseSsl(ldapCfg.isUseSsl());
        if ((ldapCfg.isUseSsl() || ldapCfg.isUseStartTls()) && ldapCfg.isTrustSelfSigned()) {
            // Extend X509ExtendedTrustManager so JSSE also skips endpoint/SAN hostname verification
            // when connecting to internal LDAPS/STARTTLS servers by IP with self-signed certificates.
            config.setTrustManagers(new javax.net.ssl.X509ExtendedTrustManager() {
                @Override
                public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType, java.net.Socket socket) {
                }

                @Override
                public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType, java.net.Socket socket) {
                }

                @Override
                public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType, javax.net.ssl.SSLEngine engine) {
                }

                @Override
                public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType, javax.net.ssl.SSLEngine engine) {
                }

                @Override
                public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                    return new java.security.cert.X509Certificate[0];
                }
            });
        }
        config.setName(ldapCfg.getAdminDn());
        config.setCredentials(ldapCfg.getAdminPassword());
        config.setTimeout(5000L);
        return new LdapNetworkConnection(config);
    }

    /**
     * Connect, optionally upgrade via STARTTLS, and bind with the configured admin credentials.
     */
    private static void connectAndBind(LdapNetworkConnection ldapConnection, LdapConfig ldapCfg) throws Exception {
        if (!ldapCfg.isUseSsl() && ldapCfg.isUseStartTls()) {
            ldapConnection.connect();
            ldapConnection.startTls();
        }
        ldapConnection.bind();
    }

    /**
     * Test connectivity, TLS/STARTTLS handshake, admin bind, and optional base DN lookup for a given LdapConfig.
     *
     * @param ldapCfg LDAP configuration to test
     * @throws Exception if connection, TLS negotiation, bind, or base DN lookup fails
     */
    public static void testConnection(LdapConfig ldapCfg) throws Exception {
        try (LdapNetworkConnection ldapConnection = createConnection(ldapCfg)) {
            connectAndBind(ldapConnection, ldapCfg);
            if (!Strings.isNullOrEmpty(ldapCfg.getBaseDn())) {
                try (EntryCursor cursor = ldapConnection.search(
                        ldapCfg.getBaseDn(),
                        "(objectClass=*)",
                        SearchScope.OBJECT)) {
                    if (!cursor.next()) {
                        throw new IllegalStateException("Base DN not found or inaccessible: " + ldapCfg.getBaseDn());
                    }
                }
            }
        }
    }

    /**
     * Retrieve enabled LDAP configurations in priority order, falling back to legacy T_CONFIG if T_LDAP_CONFIG is empty.
     */
    private List<LdapConfig> getEnabledConfigs() {
        LdapConfigDao ldapConfigDao = new LdapConfigDao();
        List<LdapConfig> allConfigs = ldapConfigDao.findAll();
        if (!allConfigs.isEmpty()) {
            return ldapConfigDao.findEnabled();
        }

        // Backward-compatibility fallback to T_CONFIG if no rows exist in T_LDAP_CONFIG
        ConfigDao configDao = new ConfigDao();
        Config ldapEnabled = configDao.getById(ConfigType.LDAP_ENABLED);
        if (ldapEnabled == null || !Boolean.parseBoolean(ldapEnabled.getValue())) {
            return new ArrayList<>();
        }
        try {
            LdapConfig legacy = new LdapConfig()
                    .setId("legacy-default")
                    .setName("Primary LDAP")
                    .setOrder(0)
                    .setEnabled(true)
                    .setHost(ConfigUtil.getConfigStringValue(ConfigType.LDAP_HOST))
                    .setPort(ConfigUtil.getConfigIntegerValue(ConfigType.LDAP_PORT))
                    .setUseSsl(ConfigUtil.getConfigBooleanValue(ConfigType.LDAP_USESSL, false))
                    .setUseStartTls(ConfigUtil.getConfigBooleanValue(ConfigType.LDAP_USESTARTTLS, false))
                    .setTrustSelfSigned(ConfigUtil.getConfigBooleanValue(ConfigType.LDAP_TRUST_SELF_SIGNED, true))
                    .setAdminDn(ConfigUtil.getConfigStringValue(ConfigType.LDAP_ADMIN_DN))
                    .setAdminPassword(ConfigUtil.getConfigStringValue(ConfigType.LDAP_ADMIN_PASSWORD))
                    .setBaseDn(ConfigUtil.getConfigStringValue(ConfigType.LDAP_BASE_DN))
                    .setFilter(ConfigUtil.getConfigStringValue(ConfigType.LDAP_FILTER))
                    .setDefaultEmail(ConfigUtil.getConfigStringValue(ConfigType.LDAP_DEFAULT_EMAIL))
                    .setDefaultStorage(ConfigUtil.getConfigLongValue(ConfigType.LDAP_DEFAULT_STORAGE));
            Config groupCfg = configDao.getById(ConfigType.LDAP_DEFAULT_GROUP);
            if (groupCfg != null) {
                legacy.setDefaultGroup(groupCfg.getValue());
            }
            Config groupAttrCfg = configDao.getById(ConfigType.LDAP_DEFAULT_GROUPMEMBERSHIP);
            if (groupAttrCfg != null) {
                legacy.setDefaultGroupMembership(groupAttrCfg.getValue());
            }
            Config groupSyncCfg = configDao.getById(ConfigType.LDAP_GROUP_SYNC_MODE);
            if (groupSyncCfg != null && !Strings.isNullOrEmpty(groupSyncCfg.getValue())) {
                legacy.setGroupSyncMode(groupSyncCfg.getValue().trim());
            }
            Config nameAttrCfg = configDao.getById(ConfigType.LDAP_DEFAULT_NAMEATTRIBUTE);
            if (nameAttrCfg != null && !Strings.isNullOrEmpty(nameAttrCfg.getValue())) {
                legacy.setDefaultNameAttribute(nameAttrCfg.getValue().trim());
            }
            List<LdapConfig> list = new ArrayList<>();
            list.add(legacy);
            return list;
        } catch (Exception e) {
            log.warn("Legacy LDAP configuration in T_CONFIG is incomplete", e);
            return new ArrayList<>();
        }
    }

    @Override
    public User authenticate(String username, String password) {
        List<LdapConfig> enabledConfigs = getEnabledConfigs();
        if (enabledConfigs.isEmpty()) {
            return null;
        }

        // Escape username per RFC 4515 before substitution to prevent LDAP injection (CWE-90).
        // FilterEncoder.encodeFilterValue() escapes: \ * ( ) \x00 and other metacharacters.
        String safeUsername = FilterEncoder.encodeFilterValue(username);

        Entry matchedEntry = null;
        LdapConfig matchedConfig = null;
        List<String> ldapGroupNames = new ArrayList<>();

        for (LdapConfig ldapCfg : enabledConfigs) {
            try (LdapNetworkConnection ldapConnection = createConnection(ldapCfg)) {
                connectAndBind(ldapConnection, ldapCfg);

                String groupAttr = Strings.nullToEmpty(ldapCfg.getDefaultGroupMembership()).trim();
                String[] requestedAttrs = groupAttr.isEmpty()
                        ? new String[] { "*" }
                        : new String[] { "*", groupAttr };
                try (EntryCursor cursor = ldapConnection.search(
                        ldapCfg.getBaseDn(),
                        ldapCfg.getFilter().replace("USERNAME", safeUsername),
                        SearchScope.SUBTREE,
                        requestedAttrs)) {
                    if (cursor.next()) {
                        Entry candidateEntry = cursor.get();
                        ldapConnection.bind(candidateEntry.getDn(), password);

                        matchedEntry = candidateEntry;
                        matchedConfig = ldapCfg;
                        ldapGroupNames = extractGroupNames(candidateEntry, ldapCfg.getDefaultGroupMembership());
                        break;
                    }
                }
            } catch (Exception e) {
                log.warn("Error authenticating \"{}\" on LDAP server \"{}\" ({}:{}), trying next server if available",
                        username, ldapCfg.getName(), ldapCfg.getHost(), ldapCfg.getPort(), e);
            }
        }

        if (matchedEntry == null || matchedConfig == null) {
            return null;
        }

        // Resolve display name and email from LDAP entry
        String ldapDisplayName = resolveLdapDisplayName(matchedEntry, matchedConfig.getDefaultNameAttribute());
        String ldapEmail = resolveLdapEmail(matchedEntry);

        UserDao userDao = new UserDao();
        User user = userDao.getActiveByUsername(username);
        if (user == null) {
            // The user is valid but never authenticated, create the user now
            log.info("\"{}\" authenticated for the first time via LDAP \"{}\", creating the internal user",
                    username, matchedConfig.getName());
            user = new User();
            user.setRoleId(Constants.DEFAULT_USER_ROLE);
            user.setUsername(username);
            user.setName(!Strings.isNullOrEmpty(ldapDisplayName) ? ldapDisplayName : username);
            user.setAuthSource("LDAP");
            user.setPassword(UUID.randomUUID().toString()); // No authentication using the internal database
            if (Strings.isNullOrEmpty(ldapEmail)) {
                String fallbackEmail = Strings.nullToEmpty(matchedConfig.getDefaultEmail()).trim();
                user.setEmail(fallbackEmail.isEmpty() ? (username + "@ldap.local") : fallbackEmail);
            } else {
                user.setEmail(ldapEmail);
            }
            user.setStorageQuota(matchedConfig.getDefaultStorage());
            try {
                userDao.create(user, "admin");
                String defaultGroupId = matchedConfig.getDefaultGroup();
                if (!Strings.isNullOrEmpty(defaultGroupId) && !defaultGroupId.trim().isEmpty()) {
                    GroupDao groupDao = new GroupDao();
                    UserGroup userGroup = new UserGroup();
                    userGroup.setGroupId(defaultGroupId.trim());
                    userGroup.setUserId(user.getId());
                    if (groupDao.getActiveById(defaultGroupId.trim()) != null) {
                        groupDao.addMember(userGroup);
                    }
                }
                if (!Strings.isNullOrEmpty(matchedConfig.getDefaultGroupMembership())) {
                    syncLdapGroups(user, ldapGroupNames, matchedConfig.getGroupSyncMode(), true);
                }
            } catch (Exception e) {
                log.error("Error while creating the internal user", e);
                return null;
            }
        } else {
            // Reject login if the existing user account has been disabled by an administrator
            if (user.getDisableDate() != null) {
                log.warn("Rejected LDAP login for disabled user \"" + username + "\"");
                return null;
            }
            // Existing user authenticated via LDAP
            ExistingUserSyncResult syncResult = applyExistingUserLdapSync(user, username, ldapDisplayName, ldapEmail);
            if (syncResult.passwordReset) {
                userDao.updatePassword(user, "admin");
            }
            if (syncResult.needsUpdate) {
                userDao.update(user, "admin");
            }
            if (!Strings.isNullOrEmpty(matchedConfig.getDefaultGroupMembership())) {
                syncLdapGroups(user, ldapGroupNames, matchedConfig.getGroupSyncMode(), false);
            }
        }

        return user;
    }

    /**
     * Extract all group names from a multi-valued LDAP attribute (e.g. memberOf).
     * Automatically extracts CN from DN strings (e.g. "CN=RD,OU=Groups,DC=corp,DC=com" -> "RD").
     */
    private static List<String> extractGroupNames(Entry entry, String groupAttr) {
        List<String> result = new ArrayList<>();
        if (entry == null || Strings.isNullOrEmpty(groupAttr)) {
            return result;
        }
        Attribute attr = entry.get(groupAttr.trim());
        if (attr == null) {
            return result;
        }
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (Value val : attr) {
            if (val == null) {
                continue;
            }
            String extracted = extractGroupNameFromValue(val.getString());
            if (!Strings.isNullOrEmpty(extracted)) {
                seen.add(extracted);
            }
        }
        result.addAll(seen);
        return result;
    }

    /**
     * Extracts the CN value from an LDAP DN string, or returns the trimmed raw string if not a DN.
     */
    public static String extractGroupNameFromValue(String raw) {
        if (Strings.isNullOrEmpty(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.contains("=")) {
            try {
                javax.naming.ldap.LdapName dn = new javax.naming.ldap.LdapName(trimmed);
                List<javax.naming.ldap.Rdn> rdns = dn.getRdns();
                for (int i = rdns.size() - 1; i >= 0; i--) {
                    javax.naming.ldap.Rdn rdn = rdns.get(i);
                    if ("cn".equalsIgnoreCase(rdn.getType()) && rdn.getValue() != null) {
                        String cn = String.valueOf(rdn.getValue()).trim();
                        if (!cn.isEmpty()) {
                            return cn;
                        }
                    }
                }
            } catch (Exception ignored) {
                // Not a valid DN; fall through to raw string
            }
        }
        return trimmed;
    }

    /**
     * Synchronize existing system groups matching LDAP group names according to syncMode:
     * - FIRST_LOGIN: add matching groups only when creating the user
     * - ADD_ONLY: add matching groups on every login without removing existing groups
     * - FULL_SYNC: add matching groups and remove non-matching ORG groups on every login
     *              (always preserves administrators and FUNCTIONAL role groups)
     */
    private static void syncLdapGroups(User user, List<String> ldapGroupNames, String syncMode, boolean isNewUser) {
        String mode = Strings.isNullOrEmpty(syncMode) ? "FIRST_LOGIN" : syncMode.trim().toUpperCase();
        if (!isNewUser && "FIRST_LOGIN".equals(mode)) {
            return;
        }

        GroupDao groupDao = new GroupDao();
        java.util.Set<String> matchedGroupIds = new java.util.LinkedHashSet<>();
        for (String groupName : ldapGroupNames) {
            com.sismics.docs.core.model.jpa.Group g = groupDao.getActiveByName(groupName);
            if (g != null) {
                matchedGroupIds.add(g.getId());
            }
        }

        List<com.sismics.docs.core.dao.dto.GroupDto> currentDirectGroups = groupDao.findByCriteria(
                new com.sismics.docs.core.dao.criteria.GroupCriteria().setUserId(user.getId()), null);
        java.util.Set<String> currentGroupIds = new java.util.HashSet<>();
        for (com.sismics.docs.core.dao.dto.GroupDto gd : currentDirectGroups) {
            currentGroupIds.add(gd.getId());
        }

        for (String gid : matchedGroupIds) {
            if (!currentGroupIds.contains(gid)) {
                UserGroup ug = new UserGroup();
                ug.setGroupId(gid);
                ug.setUserId(user.getId());
                groupDao.addMember(ug);
                currentGroupIds.add(gid);
            }
        }

        if (!isNewUser && "FULL_SYNC".equals(mode)) {
            for (com.sismics.docs.core.dao.dto.GroupDto gd : currentDirectGroups) {
                if (matchedGroupIds.contains(gd.getId())) {
                    continue;
                }
                if ("administrators".equalsIgnoreCase(gd.getName())
                        || gd.getOrgLevel() == 0) {
                    continue;
                }
                groupDao.removeMember(gd.getId(), user.getId());
            }
        }
    }

    /**
     * Result of applying LDAP profile/migration rules to an existing user account.
     */
    static final class ExistingUserSyncResult {
        final boolean needsUpdate;
        final boolean passwordReset;

        ExistingUserSyncResult(boolean needsUpdate, boolean passwordReset) {
            this.needsUpdate = needsUpdate;
            this.passwordReset = passwordReset;
        }
    }

    /**
     * Applies LDAP migration and profile sync rules to an existing user account.
     * - Built-in admin account is never converted to LDAP or overwritten (break-glass protection).
     * - On first-time migration from local (INTERNAL -> LDAP): switches auth_source to LDAP,
     *   resets local password to a random UUID, and forcefully overwrites display name and email
     *   when LDAP provides non-empty values (preserving existing values if LDAP attribute is blank).
     * - On subsequent LDAP logins (already LDAP): preserves existing profile values, only filling
     *   in an empty display name if LDAP provides one.
     */
    static ExistingUserSyncResult applyExistingUserLdapSync(
            User user, String username, String ldapDisplayName, String ldapEmail) {
        if (Constants.ADMIN_USER_ID.equals(user.getId()) || "admin".equalsIgnoreCase(username)) {
            return new ExistingUserSyncResult(false, false);
        }

        boolean needsUpdate = false;
        boolean passwordReset = false;
        if (!"LDAP".equals(user.getAuthSource())) {
            log.info("Migrating user \"" + username + "\" auth_source to LDAP and resetting local password");
            user.setAuthSource("LDAP");
            user.setPassword(UUID.randomUUID().toString());
            passwordReset = true;
            needsUpdate = true;
            if (!Strings.isNullOrEmpty(ldapDisplayName)) {
                user.setName(ldapDisplayName);
            }
            if (!Strings.isNullOrEmpty(ldapEmail)) {
                user.setEmail(ldapEmail);
            }
        } else if (Strings.isNullOrEmpty(user.getName()) && !Strings.isNullOrEmpty(ldapDisplayName)) {
            user.setName(ldapDisplayName);
            needsUpdate = true;
        }
        return new ExistingUserSyncResult(needsUpdate, passwordReset);
    }

    /**
     * Resolve user email from LDAP 'mail' attribute, trimmed and truncated to 100 characters.
     */
    static String resolveLdapEmail(Entry entry) {
        if (entry == null) {
            return null;
        }
        try {
            Attribute mailAttr = entry.get("mail");
            if (mailAttr != null && mailAttr.get() != null) {
                String val = mailAttr.getString();
                if (val != null) {
                    val = val.trim();
                    if (!val.isEmpty()) {
                        return val.length() > 100 ? val.substring(0, 100) : val;
                    }
                }
            }
        } catch (Exception ignored) {
            // Ignore non-string mail attribute
        }
        return null;
    }

    /**
     * Resolve user display name from LDAP entry using configured attribute (default 'cn'),
     * falling back to 'displayName' and then 'cn', truncated to 100 characters.
     */
    static String resolveLdapDisplayName(Entry entry, String configuredAttr) {
        if (entry == null) {
            return null;
        }
        String primaryAttr = Strings.isNullOrEmpty(configuredAttr) ? "cn" : configuredAttr.trim();
        String[] candidates = new String[] { primaryAttr, "displayName", "cn" };
        for (String attrName : candidates) {
            if (Strings.isNullOrEmpty(attrName)) {
                continue;
            }
            try {
                Attribute attr = entry.get(attrName);
                if (attr != null && attr.get() != null) {
                    String val = attr.getString();
                    if (val != null) {
                        val = val.trim();
                        if (!val.isEmpty()) {
                            return val.length() > 100 ? val.substring(0, 100) : val;
                        }
                    }
                }
            } catch (Exception ignored) {
                // Ignore binary or non-string attribute and try next candidate
            }
        }
        return null;
    }
}
