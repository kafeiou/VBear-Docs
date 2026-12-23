package com.sismics.docs.core.service;

import com.sismics.docs.BaseTransactionalTest;
import com.sismics.docs.core.constant.ConfigType;
import com.sismics.docs.core.dao.ConfigDao;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.NotificationDao;
import com.sismics.docs.core.dao.SystemAnnouncementDao;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.model.jpa.Group;
import com.sismics.docs.core.model.jpa.Notification;
import com.sismics.docs.core.model.jpa.SystemAnnouncement;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.model.jpa.UserGroup;
import com.sismics.util.context.ThreadLocalContext;
import org.junit.Assert;
import org.junit.Test;

import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Unit tests for Group hierarchy helpers, SystemAnnouncementDao, NotificationDao, and NotificationCleanupService.
 */
public class TestNotificationAndAnnouncementCore extends BaseTransactionalTest {

    @Test
    public void testGroupManagerHierarchyAndVisibility() throws Exception {
        User divMgr = createUser("ann_div_mgr");
        User deptMgr = createUser("ann_dept_mgr");
        User teamMember = createUser("ann_team_member");
        User outsider = createUser("ann_outsider");

        GroupDao groupDao = new GroupDao();
        Group div = new Group().setName("R&D Division").setOrgLevel(3).setManagerId(divMgr.getId());
        String divId = groupDao.create(div, "admin");

        Group dept = new Group().setName("Software Dept").setOrgLevel(2).setParentId(divId).setManagerId(deptMgr.getId());
        String deptId = groupDao.create(dept, "admin");

        Group team = new Group().setName("Backend Section").setOrgLevel(1).setParentId(deptId);
        String teamId = groupDao.create(team, "admin");

        Group finance = new Group().setName("Finance Dept").setOrgLevel(2);
        String financeId = groupDao.create(finance, "admin");

        // Only add teamMember directly to Backend Section (L1); deptMgr is manager of Software Dept (L2) without direct membership
        UserGroup ug1 = new UserGroup();
        ug1.setGroupId(teamId);
        ug1.setUserId(teamMember.getId());
        groupDao.addMember(ug1);
        UserGroup ug2 = new UserGroup();
        ug2.setGroupId(financeId);
        ug2.setUserId(outsider.getId());
        groupDao.addMember(ug2);
        ThreadLocalContext.get().getEntityManager().flush();

        // Division manager recursively manages Division, Dept, and Section (but NOT Finance)
        Set<String> divManagedIds = groupDao.findManagedGroupsRecursive(divMgr.getId())
                .stream().map(GroupDto::getId).collect(Collectors.toSet());
        Assert.assertEquals(3, divManagedIds.size());
        Assert.assertTrue(divManagedIds.contains(divId));
        Assert.assertTrue(divManagedIds.contains(deptId));
        Assert.assertTrue(divManagedIds.contains(teamId));
        Assert.assertFalse(divManagedIds.contains(financeId));

        // Dept manager recursively manages Dept and Section (NOT parent Division)
        Set<String> deptManagedIds = groupDao.findManagedGroupsRecursive(deptMgr.getId())
                .stream().map(GroupDto::getId).collect(Collectors.toSet());
        Assert.assertEquals(2, deptManagedIds.size());
        Assert.assertTrue(deptManagedIds.contains(deptId));
        Assert.assertTrue(deptManagedIds.contains(teamId));
        Assert.assertFalse(deptManagedIds.contains(divId));

        // Team member sees L1 + parent L2 + grandparent L3
        Set<String> memberVisible = groupDao.findVisibleGroupIdsForUser(teamMember.getId());
        Assert.assertTrue(memberVisible.contains(teamId));
        Assert.assertTrue(memberVisible.contains(deptId));
        Assert.assertTrue(memberVisible.contains(divId));
        Assert.assertFalse(memberVisible.contains(financeId));

        // Dept manager (not in T_USER_GROUP) still sees managed L2 + parent L3!
        Set<String> deptMgrVisible = groupDao.findVisibleGroupIdsForUser(deptMgr.getId());
        Assert.assertTrue(deptMgrVisible.contains(deptId));
        Assert.assertTrue(deptMgrVisible.contains(divId));
        Assert.assertFalse(deptMgrVisible.contains(financeId));

        // Announcement visibility & severity ordering & dismiss
        SystemAnnouncementDao annDao = new SystemAnnouncementDao();
        Date now = new Date();
        SystemAnnouncement infoAll = new SystemAnnouncement()
                .setTitle("Info All")
                .setContent("General info")
                .setLevel(SystemAnnouncement.LEVEL_INFO)
                .setScope(SystemAnnouncement.SCOPE_ALL)
                .setShowOnLogin(true)
                .setEnabled(true)
                .setUserId("admin");
        String infoAllId = annDao.create(infoAll, null, "admin");

        SystemAnnouncement urgentDept = new SystemAnnouncement()
                .setTitle("Urgent Dept")
                .setContent("Urgent **notice**")
                .setLevel(SystemAnnouncement.LEVEL_URGENT)
                .setScope(SystemAnnouncement.SCOPE_GROUPS)
                .setShowOnLogin(false)
                .setEnabled(true)
                .setUserId(deptMgr.getId());
        String urgentDeptId = annDao.create(urgentDept, Collections.singletonList(deptId), deptMgr.getId());
        ThreadLocalContext.get().getEntityManager().flush();

        // Public login announcements ONLY return ALL + showOnLogin=true
        List<SystemAnnouncement> publicList = annDao.findPublicLoginAnnouncements(now);
        Assert.assertTrue(publicList.stream().anyMatch(a -> infoAllId.equals(a.getId())));
        Assert.assertTrue(publicList.stream().noneMatch(a -> urgentDeptId.equals(a.getId())));

        // Team member sees URGENT first, then INFO
        List<SystemAnnouncement> activeForMember = annDao.findActiveForUser(teamMember.getId(), memberVisible, now);
        Assert.assertEquals(2, activeForMember.size());
        Assert.assertEquals(urgentDeptId, activeForMember.get(0).getId());
        Assert.assertEquals(infoAllId, activeForMember.get(1).getId());

        // Outsider (Finance) only sees ALL announcement, NOT Software Dept announcement
        Set<String> outsiderVisible = groupDao.findVisibleGroupIdsForUser(outsider.getId());
        List<SystemAnnouncement> activeForOutsider = annDao.findActiveForUser(outsider.getId(), outsiderVisible, now);
        Assert.assertEquals(1, activeForOutsider.size());
        Assert.assertEquals(infoAllId, activeForOutsider.get(0).getId());

        // Dismiss is idempotent and removes only that announcement from active list
        annDao.dismiss(urgentDeptId, teamMember.getId());
        annDao.dismiss(urgentDeptId, teamMember.getId());
        ThreadLocalContext.get().getEntityManager().flush();
        List<SystemAnnouncement> afterDismiss = annDao.findActiveForUser(teamMember.getId(), memberVisible, now);
        Assert.assertEquals(1, afterDismiss.size());
        Assert.assertEquals(infoAllId, afterDismiss.get(0).getId());
        // History still contains both
        Assert.assertEquals(2, annDao.countHistoryForUser(memberVisible, now));
    }

    @Test
    public void testNotificationCleanupOnlyPurgesExpiredReadAndSkipsMaintenance() throws Exception {
        User u = createUser("ntf_cleanup_user");
        NotificationDao ntfDao = new NotificationDao();
        Date oldDate = new Date(System.currentTimeMillis() - (120L * 86_400_000L));
        Date recentDate = new Date(System.currentTimeMillis() - (10L * 86_400_000L));

        // 1. Expired READ notification (120 days ago) -> SHOULD be purged
        Notification oldRead = new Notification()
                .setUserId(u.getId())
                .setType(Notification.TYPE_DOCUMENT_NOTIFY)
                .setTitle("Old Read Doc")
                .setCreateDate(oldDate)
                .setReadDate(oldDate);
        String oldReadId = ntfDao.create(oldRead);

        // 2. Expired UNREAD notification (120 days ago) -> MUST NOT be purged
        Notification oldUnread = new Notification()
                .setUserId(u.getId())
                .setType(Notification.TYPE_DOCUMENT_NOTIFY)
                .setTitle("Old Unread Doc")
                .setCreateDate(oldDate);
        String oldUnreadId = ntfDao.create(oldUnread);

        // 3. Recent READ notification (10 days ago) -> MUST NOT be purged
        Notification recentRead = new Notification()
                .setUserId(u.getId())
                .setType(Notification.TYPE_TAG_NOTIFY)
                .setTitle("Recent Read Tag")
                .setCreateDate(recentDate)
                .setReadDate(recentDate);
        String recentReadId = ntfDao.create(recentRead);
        ThreadLocalContext.get().getEntityManager().flush();

        // Configure retention = 90 days
        new ConfigDao().update(ConfigType.NOTIFICATION_RETENTION_DAYS, "90");
        NotificationCleanupService svc = new NotificationCleanupService();

        // During backup maintenance mode, cleanup MUST skip and delete 0 rows
        Assert.assertTrue(SystemRestoreState.beginBackup());
        try {
            Assert.assertEquals(0, svc.runCleanupInCurrentTransaction());
        } finally {
            SystemRestoreState.endBackup();
        }
        Assert.assertNotNull(ntfDao.getActiveByIdAndUser(oldReadId, u.getId()));

        // When retention = 0 (never auto-delete), cleanup deletes 0 rows
        new ConfigDao().update(ConfigType.NOTIFICATION_RETENTION_DAYS, "0");
        Assert.assertEquals(0, svc.runCleanupInCurrentTransaction());
        Assert.assertNotNull(ntfDao.getActiveByIdAndUser(oldReadId, u.getId()));

        // Restore retention = 90 -> purges ONLY oldRead
        new ConfigDao().update(ConfigType.NOTIFICATION_RETENTION_DAYS, "90");
        int purged = svc.runCleanupInCurrentTransaction();
        ThreadLocalContext.get().getEntityManager().flush();
        ThreadLocalContext.get().getEntityManager().clear();
        Assert.assertEquals(1, purged);
        Assert.assertNull(ntfDao.getActiveByIdAndUser(oldReadId, u.getId()));
        Assert.assertNotNull(ntfDao.getActiveByIdAndUser(oldUnreadId, u.getId()));
        Assert.assertNotNull(ntfDao.getActiveByIdAndUser(recentReadId, u.getId()));
        Assert.assertEquals(1L, ntfDao.countUnread(u.getId()));
    }
}
