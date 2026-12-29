package com.sismics.docs.core.util.authentication;

import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.model.jpa.User;
import org.apache.directory.api.ldap.model.entry.DefaultEntry;
import org.apache.directory.api.ldap.model.entry.Entry;
import org.junit.Assert;
import org.junit.Test;

/**
 * Unit tests for LDAP first-time local-to-LDAP migration profile sync and attribute extraction.
 */
public class LdapAuthenticationHandlerTest {

    @Test
    public void testFirstMigrationOverwritesNameAndEmailWhenPresent() {
        User user = new User();
        user.setId("u-1");
        user.setUsername("jdoe");
        user.setName("Local Name");
        user.setEmail("local@example.com");
        user.setAuthSource("INTERNAL");
        user.setPassword("old-bcrypt-hash");

        LdapAuthenticationHandler.ExistingUserSyncResult result =
                LdapAuthenticationHandler.applyExistingUserLdapSync(
                        user, "jdoe", "LDAP Display Name", "jdoe@corp.example.com");

        Assert.assertTrue(result.needsUpdate);
        Assert.assertTrue(result.passwordReset);
        Assert.assertEquals("LDAP", user.getAuthSource());
        Assert.assertNotEquals("old-bcrypt-hash", user.getPassword());
        Assert.assertEquals("LDAP Display Name", user.getName());
        Assert.assertEquals("jdoe@corp.example.com", user.getEmail());
    }

    @Test
    public void testFirstMigrationKeepsExistingNameWhenLdapNameMissing() {
        User user = new User();
        user.setId("u-2");
        user.setUsername("alice");
        user.setName("林雅婷 Local");
        user.setEmail("alice.local@example.com");
        user.setAuthSource("INTERNAL");
        user.setPassword("old-hash");

        LdapAuthenticationHandler.ExistingUserSyncResult result =
                LdapAuthenticationHandler.applyExistingUserLdapSync(
                        user, "alice", null, "alice@corp.example.com");

        Assert.assertTrue(result.needsUpdate);
        Assert.assertTrue(result.passwordReset);
        Assert.assertEquals("LDAP", user.getAuthSource());
        Assert.assertEquals("林雅婷 Local", user.getName());
        Assert.assertEquals("alice@corp.example.com", user.getEmail());
    }

    @Test
    public void testFirstMigrationKeepsExistingEmailWhenLdapEmailMissing() {
        User user = new User();
        user.setId("u-3");
        user.setUsername("bob");
        user.setName("Old Bob");
        user.setEmail("bob.local@example.com");
        user.setAuthSource("INTERNAL");
        user.setPassword("old-hash");

        LdapAuthenticationHandler.ExistingUserSyncResult result =
                LdapAuthenticationHandler.applyExistingUserLdapSync(
                        user, "bob", "陳志明 Bob", "");

        Assert.assertTrue(result.needsUpdate);
        Assert.assertTrue(result.passwordReset);
        Assert.assertEquals("LDAP", user.getAuthSource());
        Assert.assertEquals("陳志明 Bob", user.getName());
        Assert.assertEquals("bob.local@example.com", user.getEmail());
    }

    @Test
    public void testSubsequentLdapLoginDoesNotOverwriteExistingProfile() {
        User user = new User();
        user.setId("u-4");
        user.setUsername("carol");
        user.setName("Carol Custom");
        user.setEmail("carol.custom@example.com");
        user.setAuthSource("LDAP");
        user.setPassword("random-uuid");

        LdapAuthenticationHandler.ExistingUserSyncResult result =
                LdapAuthenticationHandler.applyExistingUserLdapSync(
                        user, "carol", "Carol AD New", "carol.new@corp.example.com");

        Assert.assertFalse(result.needsUpdate);
        Assert.assertFalse(result.passwordReset);
        Assert.assertEquals("Carol Custom", user.getName());
        Assert.assertEquals("carol.custom@example.com", user.getEmail());
        Assert.assertEquals("random-uuid", user.getPassword());
    }

    @Test
    public void testSubsequentLdapLoginBackfillsEmptyDisplayNameOnly() {
        User user = new User();
        user.setId("u-5");
        user.setUsername("dave");
        user.setName("");
        user.setEmail("dave@example.com");
        user.setAuthSource("LDAP");
        user.setPassword("random-uuid");

        LdapAuthenticationHandler.ExistingUserSyncResult result =
                LdapAuthenticationHandler.applyExistingUserLdapSync(
                        user, "dave", "Dave From AD", "dave.new@corp.example.com");

        Assert.assertTrue(result.needsUpdate);
        Assert.assertFalse(result.passwordReset);
        Assert.assertEquals("Dave From AD", user.getName());
        Assert.assertEquals("dave@example.com", user.getEmail());
    }

    @Test
    public void testAdminBreakGlassProtectionNeverMigratesOrOverwrites() {
        User admin = new User();
        admin.setId(Constants.ADMIN_USER_ID);
        admin.setUsername("admin");
        admin.setName("System Administrator");
        admin.setEmail("admin@local.dev");
        admin.setAuthSource("INTERNAL");
        admin.setPassword("admin-hash");

        LdapAuthenticationHandler.ExistingUserSyncResult result =
                LdapAuthenticationHandler.applyExistingUserLdapSync(
                        admin, "admin", "LDAP Admin", "ldap-admin@corp.example.com");

        Assert.assertFalse(result.needsUpdate);
        Assert.assertFalse(result.passwordReset);
        Assert.assertEquals("INTERNAL", admin.getAuthSource());
        Assert.assertEquals("admin-hash", admin.getPassword());
        Assert.assertEquals("System Administrator", admin.getName());
        Assert.assertEquals("admin@local.dev", admin.getEmail());
    }

    @Test
    public void testResolveLdapEmailAndDisplayName() throws Exception {
        Entry entry = new DefaultEntry("uid=alice,dc=example,dc=com");
        entry.add("displayName", "   林雅婷 Alice   ");
        entry.add("mail", "   alice@corp.example.com   ");
        Assert.assertEquals("林雅婷 Alice", LdapAuthenticationHandler.resolveLdapDisplayName(entry, "displayName"));
        Assert.assertEquals("alice@corp.example.com", LdapAuthenticationHandler.resolveLdapEmail(entry));

        Entry emptyEntry = new DefaultEntry("uid=empty,dc=example,dc=com");
        emptyEntry.add("mail", "    ");
        Assert.assertNull(LdapAuthenticationHandler.resolveLdapDisplayName(emptyEntry, "displayName"));
        Assert.assertNull(LdapAuthenticationHandler.resolveLdapEmail(emptyEntry));
    }
}
