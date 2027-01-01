package com.sismics.docs.core.dao;

import com.sismics.docs.core.model.jpa.AuthenticationToken;
import com.sismics.util.context.ThreadLocalContext;
import org.joda.time.DateTime;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.Date;
import java.util.List;
import java.util.UUID;

/**
 * Authentication token DAO.
 * 
 * @author jtremeaux
 */
public class AuthenticationTokenDao {
    /**
     * Gets an authentication token.
     * 
     * @param id Authentication token ID
     * @return Authentication token
     */
    public AuthenticationToken get(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        return em.find(AuthenticationToken.class, id);
    }

    /**
     * Creates a new authentication token.
     * 
     * @param authenticationToken Authentication token
     * @return Authentication token ID
     */
    public String create(AuthenticationToken authenticationToken) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
            
        authenticationToken.setId(UUID.randomUUID().toString());
        authenticationToken.setCreationDate(new Date());
        em.persist(authenticationToken);
        
        return authenticationToken.getId();
    }

    /**
     * Deletes the authentication token.
     *
     * @param authenticationTokenId Authentication token ID
     * @throws Exception if the token does not exist
     */
    public void delete(String authenticationTokenId) throws Exception {
        int deleted = deleteIfExists(authenticationTokenId);
        if (deleted == 0) {
            throw new Exception("Token not found: " + authenticationTokenId);
        }
    }

    /**
     * Deletes the authentication token idempotently via a bulk JPQL delete.
     * Safe under concurrent requests (e.g. parallel SPA requests carrying the same expired token
     * or duplicate logout clicks), avoiding Hibernate OptimisticLockException when another thread
     * has already removed the row.
     *
     * @param authenticationTokenId Authentication token ID
     * @return Number of deleted rows (0 or 1)
     */
    public int deleteIfExists(String authenticationTokenId) {
        if (authenticationTokenId == null || authenticationTokenId.isEmpty()) {
            return 0;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        AuthenticationToken managed = em.find(AuthenticationToken.class, authenticationTokenId);
        if (managed != null) {
            em.detach(managed);
        }
        Query q = em.createQuery("delete from AuthenticationToken a where a.id = :id");
        q.setParameter("id", authenticationTokenId);
        return q.executeUpdate();
    }

    /**
     * Deletes old short lived tokens.
     *
     * @param userId User ID
     * @throws Exception
     */
    public void deleteOldSessionToken(String userId) {
        StringBuilder sb = new StringBuilder("delete from T_AUTHENTICATION_TOKEN AS ato ");
        sb.append(" where ato.AUT_IDUSER_C = :userId and ato.AUT_LONGLASTED_B = :longLasted");
        sb.append(" and ato.AUT_LASTCONNECTIONDATE_D < :minDate ");

        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(sb.toString());
        q.setParameter("userId", userId);
        q.setParameter("longLasted", false);
        q.setParameter("minDate", DateTime.now().minusDays(1).toDate());
        q.executeUpdate();
    }

    /**
     * Deletes old short lived tokens.
     *
     * @param id Token id
     * @throws Exception
     */
    public void updateLastConnectionDate(String id) {
        if (id == null || id.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder("update T_AUTHENTICATION_TOKEN ato ");
        sb.append(" set AUT_LASTCONNECTIONDATE_D = :currentDate ");
        sb.append(" where ato.AUT_ID_C = :id");

        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(sb.toString());
        q.setParameter("currentDate", new Date());
        q.setParameter("id", id);
        q.executeUpdate();
    }
    
    /**
     * Returns all authentication tokens of an user.
     * 
     * @param userId
     * @return
     */
    @SuppressWarnings("unchecked")
    public List<AuthenticationToken> getByUserId(String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select a from AuthenticationToken a where a.userId = :userId");
        q.setParameter("userId", userId);
        return q.getResultList();
    }
    
    /**
     * Deletes all authentication tokens of an user except the specified one.
     * 
     * @param userId User ID
     * @param id Token ID to keep
     */
    public void deleteByUserId(String userId, String id) {
        if (id == null || id.isEmpty()) {
            deleteByUserId(userId);
            return;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("delete AuthenticationToken a where a.userId = :userId and a.id != :id");
        q.setParameter("userId", userId);
        q.setParameter("id", id);
        q.executeUpdate();
    }

    /**
     * Deletes all authentication tokens of a user.
     *
     * @param userId User ID
     */
    public void deleteByUserId(String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("delete AuthenticationToken a where a.userId = :userId");
        q.setParameter("userId", userId);
        q.executeUpdate();
    }

    /**
     * Sentinel marker stored in AUT_DELEGATEID_C when a delegation session is actively revoked,
     * so the next request still recognizes it as a revoked delegation token and returns 401 DelegationExpired.
     */
    public static final String REVOKED_DELEGATION_MARKER = "REVOKED";

    /**
     * Marks all active delegation tokens for a specific (principal, delegate) pair as revoked.
     */
    public void deleteDelegationTokensForPair(String principalUserId, String delegateUserId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("update AuthenticationToken a set a.delegateUserId = :revoked "
                + "where a.userId = :principalUserId and a.delegateUserId = :delegateUserId");
        q.setParameter("revoked", REVOKED_DELEGATION_MARKER);
        q.setParameter("principalUserId", principalUserId);
        q.setParameter("delegateUserId", delegateUserId);
        q.executeUpdate();
    }

    /**
     * Marks all active delegation tokens where the specified user is either the principal or the delegate actor as revoked.
     */
    public void deleteDelegationTokensForUser(String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("update AuthenticationToken a set a.delegateUserId = :revoked "
                + "where a.delegateUserId is not null and (a.userId = :userId or a.delegateUserId = :userId)");
        q.setParameter("revoked", REVOKED_DELEGATION_MARKER);
        q.setParameter("userId", userId);
        q.executeUpdate();
    }
}
