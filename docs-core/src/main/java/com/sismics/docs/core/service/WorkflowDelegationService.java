package com.sismics.docs.core.service;

import com.google.common.base.Strings;
import com.sismics.docs.core.constant.Constants;
import com.sismics.docs.core.constant.RouteStepType;
import com.sismics.docs.core.dao.GroupDao;
import com.sismics.docs.core.dao.RoleBaseFunctionDao;
import com.sismics.docs.core.dao.RouteDao;
import com.sismics.docs.core.dao.RouteStepDao;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.dao.UserDelegationDao;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.dao.dto.RouteStepDto;
import com.sismics.docs.core.dao.dto.UserDelegationDto;
import com.sismics.docs.core.model.jpa.Route;
import com.sismics.docs.core.model.jpa.User;
import com.sismics.docs.core.util.RoutingUtil;
import com.sismics.util.context.ThreadLocalContext;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Centralized dynamic authorization service for workflow-scoped (direct, no-switch) delegation.
 * Never persists any {@code T_ACL} rows; evaluates all 4 real-time security predicates on every call
 * and strictly blocks chained delegation inside Act-As sessions, guest accounts, and ADMIN accounts.
 */
public class WorkflowDelegationService {

    public static final class ActiveWorkflowDelegation {
        private final String delegationId;
        private final String principalUserId;
        private final String principalUsername;
        private final String principalName;
        private final long createTimestamp;
        private final Set<String> allowedRouteModelIds;
        private final Set<String> principalTargetIds;

        public ActiveWorkflowDelegation(String delegationId, String principalUserId, String principalUsername,
                                        String principalName, long createTimestamp,
                                        Set<String> allowedRouteModelIds, Set<String> principalTargetIds) {
            this.delegationId = delegationId;
            this.principalUserId = principalUserId;
            this.principalUsername = principalUsername;
            this.principalName = principalName;
            this.createTimestamp = createTimestamp;
            this.allowedRouteModelIds = Collections.unmodifiableSet(new LinkedHashSet<>(allowedRouteModelIds));
            this.principalTargetIds = Collections.unmodifiableSet(new LinkedHashSet<>(principalTargetIds));
        }

        public String getDelegationId() {
            return delegationId;
        }

        public String getPrincipalUserId() {
            return principalUserId;
        }

        public String getPrincipalUsername() {
            return principalUsername;
        }

        public String getPrincipalName() {
            return principalName;
        }

        public long getCreateTimestamp() {
            return createTimestamp;
        }

        public Set<String> getAllowedRouteModelIds() {
            return allowedRouteModelIds;
        }

        public Set<String> getPrincipalTargetIds() {
            return principalTargetIds;
        }
    }

    public static final class DelegatedPrincipalCandidate {
        private final String userId;
        private final String username;
        private final String name;
        private final String delegationId;

        public DelegatedPrincipalCandidate(String userId, String username, String name, String delegationId) {
            this.userId = userId;
            this.username = username;
            this.name = name;
            this.delegationId = delegationId;
        }

        public String getUserId() {
            return userId;
        }

        public String getUsername() {
            return username;
        }

        public String getName() {
            return name;
        }

        public String getDelegationId() {
            return delegationId;
        }
    }

    public static final class DelegatedStepMatch {
        private final RouteStepDto step;
        private final String routeId;
        private final String routeModelId;
        private final String documentId;
        private final DelegatedPrincipalCandidate primaryPrincipal;
        private final List<DelegatedPrincipalCandidate> candidates;

        public DelegatedStepMatch(RouteStepDto step, String routeId, String routeModelId, String documentId,
                                  DelegatedPrincipalCandidate primaryPrincipal,
                                  List<DelegatedPrincipalCandidate> candidates) {
            this.step = step;
            this.routeId = routeId;
            this.routeModelId = routeModelId;
            this.documentId = documentId;
            this.primaryPrincipal = primaryPrincipal;
            this.candidates = Collections.unmodifiableList(new ArrayList<>(candidates));
        }

        public RouteStepDto getStep() {
            return step;
        }

        public String getRouteId() {
            return routeId;
        }

        public String getRouteModelId() {
            return routeModelId;
        }

        public String getDocumentId() {
            return documentId;
        }

        public DelegatedPrincipalCandidate getPrimaryPrincipal() {
            return primaryPrincipal;
        }

        public List<DelegatedPrincipalCandidate> getCandidates() {
            return candidates;
        }
    }

    /**
     * Lists all active incoming {@code WORKFLOW}-scoped delegations for {@code actorUserId},
     * sorted deterministically by creation time ascending (then ID ascending).
     * Strictly returns empty if the caller is in an Act-As delegation session, guest, disabled, or ADMIN.
     */
    public List<ActiveWorkflowDelegation> findActiveIncomingWorkflowDelegations(
            String actorUserId, boolean isDelegatingSession, Date now) {
        if (isDelegatingSession || Strings.isNullOrEmpty(actorUserId) || Constants.GUEST_USER_ID.equals(actorUserId)) {
            return Collections.emptyList();
        }
        UserDao userDao = new UserDao();
        User actorUser = userDao.getById(actorUserId);
        if (actorUser == null || actorUser.getDeleteDate() != null || actorUser.getDisableDate() != null) {
            return Collections.emptyList();
        }
        GroupDao groupDao = new GroupDao();
        if (isUserAdmin(actorUser, groupDao)) {
            return Collections.emptyList();
        }

        Date ref = now != null ? now : new Date();
        List<UserDelegationDto> incoming = new UserDelegationDao().findIncomingByDelegateId(actorUserId);
        if (incoming.isEmpty()) {
            return Collections.emptyList();
        }

        List<ActiveWorkflowDelegation> active = new ArrayList<>();
        for (UserDelegationDto dto : incoming) {
            if (!dto.isWorkflowScope() || !dto.isActiveNow(ref)) {
                continue;
            }
            Set<String> allowedModels = dto.getRouteModelIds();
            if (allowedModels.isEmpty()) {
                continue;
            }
            User principalUser = userDao.getById(dto.getPrincipalUserId());
            if (principalUser == null
                    || principalUser.getDeleteDate() != null
                    || principalUser.getDisableDate() != null
                    || Constants.GUEST_USER_ID.equals(principalUser.getId())
                    || isUserAdmin(principalUser, groupDao)) {
                continue;
            }
            Set<String> principalTargets = buildUserTargetIdSet(principalUser.getId(), groupDao);
            long createTs = dto.getCreateTimestamp() != null ? dto.getCreateTimestamp() : 0L;
            active.add(new ActiveWorkflowDelegation(
                    dto.getId(),
                    principalUser.getId(),
                    Strings.nullToEmpty(principalUser.getUsername()),
                    Strings.nullToEmpty(principalUser.getName()),
                    createTs,
                    allowedModels,
                    principalTargets));
        }

        active.sort(Comparator.comparingLong(ActiveWorkflowDelegation::getCreateTimestamp)
                .thenComparing(ActiveWorkflowDelegation::getDelegationId));
        return active;
    }

    /**
     * Resolves all currently pending steps on {@code documentId} for which {@code actorUserId}
     * is an authorized workflow-scoped delegate (excluding steps where the actor is already a direct target).
     */
    public Map<String, DelegatedStepMatch> resolveDelegatedStepsForDocument(
            String actorUserId, Collection<String> actorTargetIds, boolean isDelegatingSession,
            String documentId, Date now) {
        if (Strings.isNullOrEmpty(documentId)) {
            return Collections.emptyMap();
        }
        List<ActiveWorkflowDelegation> delegations = findActiveIncomingWorkflowDelegations(actorUserId, isDelegatingSession, now);
        if (delegations.isEmpty()) {
            return Collections.emptyMap();
        }

        List<RouteStepDto> currentSteps = new RouteStepDao().getCurrentSteps(documentId);
        if (currentSteps.isEmpty()) {
            return Collections.emptyMap();
        }

        Set<String> selfTargets = actorTargetIds != null ? new HashSet<>(actorTargetIds) : Collections.emptySet();
        Map<String, Route> routeCache = new HashMap<>();
        Map<String, DelegatedStepMatch> matches = new LinkedHashMap<>();

        for (RouteStepDto step : currentSteps) {
            if (!isActionablePendingStep(step)) {
                continue;
            }
            // Self-wins priority: if the actor is already directly assigned (or in the assigned group), never delegate
            if (selfTargets.contains(step.getTargetId())) {
                continue;
            }
            Route route = routeCache.computeIfAbsent(step.getRouteId(),
                    rid -> ThreadLocalContext.get().getEntityManager().find(Route.class, rid));
            if (route == null || route.getDeleteDate() != null || Strings.isNullOrEmpty(route.getRouteModelId())) {
                continue;
            }
            String routeModelId = route.getRouteModelId();

            List<DelegatedPrincipalCandidate> candidates = new ArrayList<>();
            for (ActiveWorkflowDelegation del : delegations) {
                if (del.getAllowedRouteModelIds().contains(routeModelId)
                        && del.getPrincipalTargetIds().contains(step.getTargetId())) {
                    candidates.add(new DelegatedPrincipalCandidate(
                            del.getPrincipalUserId(),
                            del.getPrincipalUsername(),
                            del.getPrincipalName(),
                            del.getDelegationId()));
                }
            }
            if (!candidates.isEmpty()) {
                matches.put(step.getId(), new DelegatedStepMatch(
                        step,
                        route.getId(),
                        routeModelId,
                        documentId,
                        candidates.get(0),
                        candidates));
            }
        }
        return matches;
    }

    /**
     * Resolves a single delegated step for signing/reassignment, strictly validating any optional
     * {@code preferredPrincipalUserId} disambiguation hint against the authorized DB candidates.
     *
     * @throws SecurityException if {@code preferredPrincipalUserId} was supplied but is not an authorized candidate
     */
    public Optional<DelegatedStepMatch> resolveDelegatedStep(
            String actorUserId, Collection<String> actorTargetIds, boolean isDelegatingSession,
            String documentId, String requestedStepId, String preferredPrincipalUserId, Date now) {
        Map<String, DelegatedStepMatch> matches = resolveDelegatedStepsForDocument(
                actorUserId, actorTargetIds, isDelegatingSession, documentId, now);
        if (matches.isEmpty()) {
            return Optional.empty();
        }

        DelegatedStepMatch chosen;
        if (!Strings.isNullOrEmpty(requestedStepId)) {
            chosen = matches.get(requestedStepId);
        } else {
            chosen = matches.values().iterator().next();
        }
        if (chosen == null) {
            return Optional.empty();
        }

        if (!Strings.isNullOrEmpty(preferredPrincipalUserId)) {
            String trimmed = preferredPrincipalUserId.trim();
            DelegatedPrincipalCandidate matchedCandidate = null;
            for (DelegatedPrincipalCandidate c : chosen.getCandidates()) {
                if (trimmed.equals(c.getUserId()) || trimmed.equalsIgnoreCase(c.getUsername())) {
                    matchedCandidate = c;
                    break;
                }
            }
            if (matchedCandidate == null) {
                throw new SecurityException("Requested delegated principal is not authorized for this workflow step");
            }
            return Optional.of(new DelegatedStepMatch(
                    chosen.getStep(),
                    chosen.getRouteId(),
                    chosen.getRouteModelId(),
                    chosen.getDocumentId(),
                    matchedCandidate,
                    chosen.getCandidates()));
        }

        return Optional.of(chosen);
    }

    public boolean hasActiveDelegatedStepForDocument(
            String actorUserId, Collection<String> actorTargetIds, boolean isDelegatingSession,
            String documentId, Date now) {
        return !resolveDelegatedStepsForDocument(actorUserId, actorTargetIds, isDelegatingSession, documentId, now).isEmpty();
    }

    public boolean hasActiveDelegatedAllowUploadStep(
            String actorUserId, Collection<String> actorTargetIds, boolean isDelegatingSession,
            String documentId, Date now) {
        Map<String, DelegatedStepMatch> matches = resolveDelegatedStepsForDocument(
                actorUserId, actorTargetIds, isDelegatingSession, documentId, now);
        for (DelegatedStepMatch m : matches.values()) {
            if (m.getStep().isAllowUpload()) {
                return true;
            }
        }
        return false;
    }

    public Set<String> findDelegatedRouteIdsForDocument(
            String actorUserId, Collection<String> actorTargetIds, boolean isDelegatingSession,
            String documentId, Date now) {
        Map<String, DelegatedStepMatch> matches = resolveDelegatedStepsForDocument(
                actorUserId, actorTargetIds, isDelegatingSession, documentId, now);
        if (matches.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> routeIds = new LinkedHashSet<>();
        for (DelegatedStepMatch m : matches.values()) {
            routeIds.add(m.getRouteId());
        }
        return routeIds;
    }

    /**
     * Computes deduplicated pending route IDs for a single active incoming delegation, respecting its scope:
     * {@code ALL} counts all pending routes of the principal; {@code WORKFLOW} counts only routes matching
     * its bound route model IDs. Routes already in {@code selfRouteIds} are excluded.
     */
    public Set<String> findPendingRouteIdsForDelegation(
            UserDelegationDto delegation, Collection<String> principalTargetIds, Set<String> selfRouteIds, RouteDao routeDao) {
        if (delegation == null || principalTargetIds == null || principalTargetIds.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> principalRouteIds;
        if (delegation.isWorkflowScope()) {
            Set<String> allowedModels = delegation.getRouteModelIds();
            if (allowedModels.isEmpty()) {
                return Collections.emptySet();
            }
            principalRouteIds = new LinkedHashSet<>(routeDao.findPendingRouteIdsByModels(principalTargetIds, allowedModels));
        } else {
            principalRouteIds = new LinkedHashSet<>(routeDao.findPendingRouteIds(new ArrayList<>(principalTargetIds)));
        }
        if (selfRouteIds != null && !selfRouteIds.isEmpty()) {
            principalRouteIds.removeAll(selfRouteIds);
        }
        return principalRouteIds;
    }

    /**
     * Computes the total deduplicated pending route IDs across all active incoming {@code WORKFLOW} delegations
     * for {@code actorUserId} (excluding any route where the actor already has a direct/group pending step).
     */
    public Set<String> findAllDirectDelegatedPendingRouteIds(
            String actorUserId, Collection<String> actorTargetIds, boolean isDelegatingSession, Date now) {
        List<ActiveWorkflowDelegation> delegations = findActiveIncomingWorkflowDelegations(actorUserId, isDelegatingSession, now);
        if (delegations.isEmpty()) {
            return Collections.emptySet();
        }
        RouteDao routeDao = new RouteDao();
        List<String> selfTargets = actorTargetIds != null ? new ArrayList<>(actorTargetIds) : Collections.emptyList();
        Set<String> selfStepTargetSet = new HashSet<>(selfTargets);
        Set<String> delegatedRouteIds = new LinkedHashSet<>();

        for (ActiveWorkflowDelegation del : delegations) {
            List<Map<String, Object>> rows = routeDao.findPendingStepRows(
                    del.getPrincipalTargetIds(), del.getAllowedRouteModelIds(), null, null, null, null);
            for (Map<String, Object> row : rows) {
                String targetId = (String) row.get("step_target_id");
                if (targetId != null && selfStepTargetSet.contains(targetId)) {
                    continue;
                }
                String routeId = (String) row.get("route_id");
                if (routeId != null) {
                    delegatedRouteIds.add(routeId);
                }
            }
        }
        return delegatedRouteIds;
    }

    private static boolean isActionablePendingStep(RouteStepDto step) {
        if (step == null || step.getEndDateTimestamp() != null) {
            return false;
        }
        if (step.getType() == RouteStepType.NOTIFY || step.getType() == RouteStepType.ACTIVATE_DELEGATION) {
            return false;
        }
        return !Strings.isNullOrEmpty(step.getTargetId())
                && !RoutingUtil.UNASSIGNED_TARGET_ID.equals(step.getTargetId());
    }

    public static Set<String> buildUserTargetIdSet(String userId, GroupDao groupDao) {
        Set<String> ids = new LinkedHashSet<>();
        ids.add(userId);
        List<GroupDto> groups = groupDao.findByCriteria(
                new GroupCriteria().setUserId(userId).setRecursive(true), null);
        for (GroupDto g : groups) {
            ids.add(g.getId());
        }
        return ids;
    }

    public static boolean isUserAdmin(User user, GroupDao groupDao) {
        if (user == null) {
            return false;
        }
        Set<String> roleIds = new HashSet<>();
        if (user.getRoleId() != null) {
            roleIds.add(user.getRoleId());
        }
        List<GroupDto> groups = groupDao.findByCriteria(
                new GroupCriteria().setUserId(user.getId()).setRecursive(true), null);
        for (GroupDto g : groups) {
            if (g.getRoleId() != null) {
                roleIds.add(g.getRoleId());
            }
        }
        Set<String> baseFunctions = new RoleBaseFunctionDao().findByRoleId(roleIds);
        return baseFunctions != null && baseFunctions.contains("ADMIN");
    }
}
