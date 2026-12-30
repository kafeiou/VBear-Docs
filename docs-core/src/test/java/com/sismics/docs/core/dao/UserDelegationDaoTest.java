package com.sismics.docs.core.dao;

import com.sismics.docs.BaseTransactionalTest;
import com.sismics.docs.core.constant.RouteStepType;
import com.sismics.docs.core.dao.dto.UserDelegationDto;
import com.sismics.docs.core.model.jpa.Document;
import com.sismics.docs.core.model.jpa.Route;
import com.sismics.docs.core.model.jpa.RouteModel;
import com.sismics.docs.core.model.jpa.RouteStep;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.model.jpa.UserDelegation;
import com.sismics.docs.core.service.WorkflowDelegationService;
import com.sismics.docs.core.util.TransactionUtil;
import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Unit tests for {@link UserDelegationDao} and delegation status window evaluation.
 */
public class UserDelegationDaoTest extends BaseTransactionalTest {

    @Test
    public void testCrudAndStatusComputation() throws Exception {
        User alice = createUser("udl_alice");
        User bob = createUser("udl_bob");
        User carol = createUser("udl_carol");
        TransactionUtil.commit();

        UserDelegationDao dao = new UserDelegationDao();
        long now = System.currentTimeMillis();

        // 1. Always-active delegation (null start, null end, enabled=true)
        UserDelegation d1 = new UserDelegation()
                .setPrincipalUserId(alice.getId())
                .setDelegateUserId(bob.getId())
                .setEnabled(true)
                .setNote("Always active")
                .setCreatedBy(alice.getId());
        String id1 = dao.create(d1);

        // 2. Scheduled future delegation
        UserDelegation d2 = new UserDelegation()
                .setPrincipalUserId(alice.getId())
                .setDelegateUserId(carol.getId())
                .setEnabled(true)
                .setStartDate(new Date(now + 3600_000L))
                .setEndDate(new Date(now + 7200_000L))
                .setNote("Future leave")
                .setCreatedBy(alice.getId());
        String id2 = dao.create(d2);

        // 3. Bidirectional delegation (Bob -> Alice, expired)
        UserDelegation d3 = new UserDelegation()
                .setPrincipalUserId(bob.getId())
                .setDelegateUserId(alice.getId())
                .setEnabled(true)
                .setStartDate(new Date(now - 7200_000L))
                .setEndDate(new Date(now - 3600_000L))
                .setCreatedBy(bob.getId());
        String id3 = dao.create(d3);
        TransactionUtil.commit();

        Assert.assertEquals(2L, dao.countByPrincipalId(alice.getId()));
        Assert.assertNotNull(dao.findByPair(alice.getId(), bob.getId()));
        Assert.assertNotNull(dao.findByPair(bob.getId(), alice.getId()));

        List<UserDelegationDto> outgoingAlice = dao.findOutgoingByPrincipalId(alice.getId());
        Assert.assertEquals(2, outgoingAlice.size());

        Date ref = new Date(now);
        for (UserDelegationDto dto : outgoingAlice) {
            if (dto.getId().equals(id1)) {
                Assert.assertEquals("ACTIVE", dto.computeStatus(ref));
                Assert.assertTrue(dto.isActiveNow(ref));
            } else if (dto.getId().equals(id2)) {
                Assert.assertEquals("SCHEDULED", dto.computeStatus(ref));
                Assert.assertFalse(dto.isActiveNow(ref));
            }
        }

        List<UserDelegationDto> incomingAlice = dao.findIncomingByDelegateId(alice.getId());
        Assert.assertEquals(1, incomingAlice.size());
        Assert.assertEquals("EXPIRED", incomingAlice.get(0).computeStatus(ref));

        // Disable d1 -> DISABLED
        UserDelegation loaded = dao.getById(id1);
        loaded.setEnabled(false);
        dao.update(loaded);
        TransactionUtil.commit();
        Assert.assertEquals("DISABLED", dao.getById(id1).computeStatus(ref));

        // Delete all
        dao.delete(id1);
        dao.delete(id2);
        dao.delete(id3);
        TransactionUtil.commit();
        Assert.assertEquals(0L, dao.countByPrincipalId(alice.getId()));
    }

    private User createStandardUser(String userName) throws Exception {
        UserDao userDao = new UserDao();
        User user = new User();
        user.setUsername(userName);
        user.setPassword("12345678");
        user.setEmail(userName + "@docs.com");
        user.setRoleId("user");
        user.setStorageQuota(100_000L);
        userDao.create(user, userName);
        return user;
    }

    @Test
    public void testWorkflowScopedModelsSoftDeleteAndServiceResolution() throws Exception {
        User principal1 = createStandardUser("udl_wf_p1");
        User principal2 = createStandardUser("udl_wf_p2");
        User delegate = createStandardUser("udl_wf_del");
        User outsider = createStandardUser("udl_wf_out");
        User adminActor = createUser("udl_wf_admin");
        TransactionUtil.commit();

        RouteModelDao rmDao = new RouteModelDao();
        String rmLeaveId = rmDao.create(new RouteModel()
                .setName("Leave Form")
                .setCategory("HR")
                .setSteps("[]"), principal1.getId());
        String rmPurchaseId = rmDao.create(new RouteModel()
                .setName("Purchase Form")
                .setCategory("Finance")
                .setSteps("[]"), principal1.getId());
        TransactionUtil.commit();

        UserDelegationDao dao = new UserDelegationDao();
        // Empty collection guard (PostgreSQL IN() safety)
        Assert.assertTrue(dao.countDelegationsByRouteModelIds(Collections.emptyList()).isEmpty());

        // Create WORKFLOW delegation: principal1 -> delegate for Leave Form
        String d1Id = dao.create(new UserDelegation()
                .setPrincipalUserId(principal1.getId())
                .setDelegateUserId(delegate.getId())
                .setEnabled(true)
                .setScope(UserDelegation.SCOPE_WORKFLOW)
                .setCreatedBy(principal1.getId()));
        dao.replaceRouteModels(d1Id, Arrays.asList(rmLeaveId, rmPurchaseId));

        // Create ALL delegation: principal2 -> delegate (must NOT appear in direct workflow service)
        String d2Id = dao.create(new UserDelegation()
                .setPrincipalUserId(principal2.getId())
                .setDelegateUserId(delegate.getId())
                .setEnabled(true)
                .setScope(UserDelegation.SCOPE_ALL)
                .setCreatedBy(principal2.getId()));
        TransactionUtil.commit();

        Assert.assertEquals(1L, dao.countDelegationsByRouteModelId(rmLeaveId));
        Map<String, Long> batchCounts = dao.countDelegationsByRouteModelIds(Arrays.asList(rmLeaveId, rmPurchaseId));
        Assert.assertEquals(Long.valueOf(1L), batchCounts.get(rmLeaveId));
        Assert.assertEquals(Long.valueOf(1L), batchCounts.get(rmPurchaseId));

        List<UserDelegationDto> incoming = dao.findIncomingByDelegateId(delegate.getId());
        UserDelegationDto wfDto = incoming.stream().filter(d -> d.getId().equals(d1Id)).findFirst().orElse(null);
        Assert.assertNotNull(wfDto);
        Assert.assertTrue(wfDto.isWorkflowScope());
        Assert.assertEquals(2, wfDto.getRouteModels().size());
        Assert.assertEquals(2, wfDto.getActiveRouteModelCount());

        // Soft-delete Purchase Form -> DTO marks deleted=true, active count drops to 1
        rmDao.delete(rmPurchaseId, principal1.getId());
        TransactionUtil.commit();

        wfDto = dao.findIncomingByDelegateId(delegate.getId()).stream()
                .filter(d -> d.getId().equals(d1Id)).findFirst().orElse(null);
        Assert.assertNotNull(wfDto);
        Assert.assertEquals(2, wfDto.getRouteModels().size());
        Assert.assertEquals(1, wfDto.getActiveRouteModelCount());
        Assert.assertTrue(wfDto.getRouteModels().stream().anyMatch(m -> m.getId().equals(rmPurchaseId) && m.isDeleted()));

        // Create in-flight route using soft-deleted Purchase Form targeting principal1 -> delegate must STILL match!
        Document doc = new Document();
        doc.setUserId(principal1.getId());
        doc.setTitle("In-flight Purchase");
        doc.setLanguage("eng");
        doc.setCreateDate(new Date());
        String docId = new DocumentDao().create(doc, principal1.getId());

        Route route = new Route()
                .setDocumentId(docId)
                .setName("Purchase Form")
                .setRouteModelId(rmPurchaseId)
                .setCreatorUserId(principal1.getId());
        String routeId = new RouteDao().create(route, principal1.getId());

        RouteStep step = new RouteStep()
                .setRouteId(routeId)
                .setName("Manager Approval")
                .setType(RouteStepType.APPROVE)
                .setOrder(0)
                .setTargetId(principal1.getId());
        String stepId = new RouteStepDao().create(step);
        TransactionUtil.commit();

        WorkflowDelegationService service = new WorkflowDelegationService();
        Date now = new Date();
        // Normal session -> matches principal1 for soft-deleted in-flight route
        Optional<WorkflowDelegationService.DelegatedStepMatch> match = service.resolveDelegatedStep(
                delegate.getId(), Collections.singletonList(delegate.getId()), false, docId, stepId, null, now);
        Assert.assertTrue("In-flight soft-deleted model route must still match", match.isPresent());
        Assert.assertEquals(principal1.getId(), match.get().getPrimaryPrincipal().getUserId());

        // Act-As session -> strictly blocked (no chaining)
        Optional<WorkflowDelegationService.DelegatedStepMatch> chained = service.resolveDelegatedStep(
                delegate.getId(), Collections.singletonList(delegate.getId()), true, docId, stepId, null, now);
        Assert.assertFalse("Act-As session must block workflow delegation", chained.isPresent());

        // Forged preferredPrincipalUserId -> must throw SecurityException
        try {
            service.resolveDelegatedStep(delegate.getId(), Collections.singletonList(delegate.getId()),
                    false, docId, stepId, outsider.getId(), now);
            Assert.fail("Forged principal must throw SecurityException");
        } catch (SecurityException expected) {
            // expected
        }

        // Self-wins priority: if delegate's target list contains principal1 (simulating shared group), never delegates
        Optional<WorkflowDelegationService.DelegatedStepMatch> selfWins = service.resolveDelegatedStep(
                delegate.getId(), Arrays.asList(delegate.getId(), principal1.getId()), false, docId, stepId, null, now);
        Assert.assertFalse("Self-wins priority must exclude direct/group target steps", selfWins.isPresent());

        // ADMIN account is strictly blocked from participating as workflow delegate
        Assert.assertTrue("ADMIN must never receive incoming workflow delegations",
                service.findActiveIncomingWorkflowDelegations(adminActor.getId(), false, now).isEmpty());

        // Deleting delegation removes child route model links cleanly
        dao.delete(d1Id);
        dao.delete(d2Id);
        TransactionUtil.commit();
        Assert.assertTrue(dao.findRouteModelIdsByDelegationId(d1Id).isEmpty());
        Assert.assertEquals(0L, dao.countDelegationsByRouteModelId(rmLeaveId));
    }
}
