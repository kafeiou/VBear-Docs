package com.sismics.docs.core.dao;

import com.sismics.docs.BaseTransactionalTest;
import com.sismics.docs.core.dao.dto.UserDelegationDto;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.model.jpa.UserDelegation;
import com.sismics.docs.core.util.TransactionUtil;
import org.junit.Assert;
import org.junit.Test;

import java.util.Date;
import java.util.List;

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
}
