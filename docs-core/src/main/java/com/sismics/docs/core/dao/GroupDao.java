package com.sismics.docs.core.dao;

import com.google.common.base.Joiner;
import com.sismics.docs.core.constant.AuditLogType;
import com.sismics.docs.core.dao.criteria.GroupCriteria;
import com.sismics.docs.core.dao.dto.GroupDto;
import com.sismics.docs.core.model.jpa.Group;
import com.sismics.docs.core.model.jpa.UserGroup;
import com.sismics.docs.core.util.AuditLogUtil;
import com.sismics.docs.core.util.jpa.QueryParam;
import com.sismics.docs.core.util.jpa.QueryUtil;
import com.sismics.docs.core.util.jpa.SortCriteria;
import com.sismics.util.context.ThreadLocalContext;

import jakarta.persistence.EntityManager;
import jakarta.persistence.NoResultException;
import jakarta.persistence.Query;
import java.util.*;

/**
 * Group DAO.
 * 
 * @author bgamard
 */
public class GroupDao {
    /**
     * Returns a group by name.
     * 
     * @param name Name
     * @return Group
     */
    public Group getActiveByName(String name) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select g from Group g where g.name = :name and g.deleteDate is null");
        q.setParameter("name", name);
        try {
            return (Group) q.getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }
    
    /**
     * Returns a group by ID.
     * 
     * @param id Group ID
     * @return Group
     */
    public Group getActiveById(String id) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select g from Group g where g.id = :id and g.deleteDate is null");
        q.setParameter("id", id);
        try {
            return (Group) q.getSingleResult();
        } catch (NoResultException e) {
            return null;
        }
    }
    
    /**
     * Creates a new group.
     * 
     * @param group Group
     * @param userId User ID
     * @return New ID
     */
    public String create(Group group, String userId) {
        // Create the UUID
        group.setId(UUID.randomUUID().toString());
        
        // Create the group
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.persist(group);
        
        // Create audit log
        AuditLogUtil.create(group, AuditLogType.CREATE, userId);
        
        return group.getId();
    }
    
    /**
     * Deletes a group.
     * 
     * @param groupId Group ID
     * @param userId User ID
     */
    public void delete(String groupId, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
            
        // Get the group
        Query q = em.createQuery("select g from Group g where g.id = :id and g.deleteDate is null");
        q.setParameter("id", groupId);
        Group groupDb = (Group) q.getSingleResult();
        
        // Delete the group
        Date dateNow = new Date();
        groupDb.setDeleteDate(dateNow);
        
        // Delete linked data
        q = em.createQuery("update UserGroup ug set ug.deleteDate = :dateNow where ug.groupId = :groupId and ug.deleteDate is null");
        q.setParameter("dateNow", dateNow);
        q.setParameter("groupId", groupId);
        q.executeUpdate();
        
        q = em.createQuery("update Acl a set a.deleteDate = :dateNow where a.targetId = :groupId and a.deleteDate is null");
        q.setParameter("groupId", groupDb.getId());
        q.setParameter("dateNow", dateNow);
        q.executeUpdate();

        q = em.createQuery("update Group g set g.parentId = null where g.parentId = :groupId and g.deleteDate is null");
        q.setParameter("groupId", groupDb.getId());
        q.executeUpdate();

        // Create audit log
        AuditLogUtil.create(groupDb, AuditLogType.DELETE, userId);
    }
    
    /**
     * Add an user to a group.
     * 
     * @param userGroup User group
     * @return New ID
     */
    public String addMember(UserGroup userGroup) {
        // Create the UUID
        userGroup.setId(UUID.randomUUID().toString());
        
        // Create the user group
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        em.persist(userGroup);
        
        return userGroup.getId();
    }
    
    /**
     * Remove an user from a group.
     * 
     * @param groupId Group ID
     * @param userId User ID
     */
    public void removeMember(String groupId, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
            
        // Get the user group
        Query q = em.createQuery("select ug from UserGroup ug where ug.groupId = :groupId and ug.userId = :userId and ug.deleteDate is null");
        q.setParameter("groupId", groupId);
        q.setParameter("userId", userId);
        UserGroup userGroupDb = (UserGroup) q.getSingleResult();
        
        // Delete the user group
        Date dateNow = new Date();
        userGroupDb.setDeleteDate(dateNow);
    }
    
    /**
     * Returns the list of all groups.
     * 
     * @param criteria Search criteria
     * @param sortCriteria Sort criteria
     * @return List of groups
     */
    public List<GroupDto> findByCriteria(GroupCriteria criteria, SortCriteria sortCriteria) {
        Map<String, Object> parameterMap = new HashMap<>();
        List<String> criteriaList = new ArrayList<>();
        
        StringBuilder sb = new StringBuilder("select g.GRP_ID_C as c0, g.GRP_NAME_C as c1, g.GRP_IDPARENT_C as c2, gp.GRP_NAME_C as c3, g.GRP_IDROLE_C, g.GRP_DESCRIPTION_C, g.GRP_ISDEPARTMENT_B, g.GRP_IDMANAGER_C, um.USE_USERNAME_C, um.USE_NAME_C, g.GRP_ORGLEVEL_N, g.GRP_DISPLAYNAMES_C ");
        if (criteria.getUserId() != null) {
            sb.append(" , ug.UGP_ID_C ");
        }
        sb.append(" from T_GROUP g ");
        sb.append(" left join T_GROUP gp on g.GRP_IDPARENT_C = gp.GRP_ID_C ");
        sb.append(" left join T_USER um on g.GRP_IDMANAGER_C = um.USE_ID_C and um.USE_DELETEDATE_D is null ");
        
        // Add search criterias (cross-language search across code, display_names JSON, and description)
        if (criteria.getSearch() != null) {
            criteriaList.add("(lower(g.GRP_NAME_C) like lower(:search) or lower(g.GRP_DISPLAYNAMES_C) like lower(:search) or lower(g.GRP_DESCRIPTION_C) like lower(:search))");
            parameterMap.put("search", "%" + criteria.getSearch() + "%");
        }
        if (criteria.getUserId() != null) {
            // Left join and post-filtering for recursive groups
            sb.append(criteria.isRecursive() ? " left " : "");
            sb.append(" join T_USER_GROUP ug on ug.UGP_IDGROUP_C = g.GRP_ID_C and ug.UGP_IDUSER_C = :userId and ug.UGP_DELETEDATE_D is null ");
            parameterMap.put("userId", criteria.getUserId());
        }
        
        criteriaList.add("g.GRP_DELETEDATE_D is null");

        sb.append(" where ");
        sb.append(Joiner.on(" and ").join(criteriaList));

        // Perform the search
        QueryParam queryParam = QueryUtil.getSortedQueryParam(new QueryParam(sb.toString(), parameterMap), sortCriteria);
        @SuppressWarnings("unchecked")
        List<Object[]> l = QueryUtil.getNativeQuery(queryParam).getResultList();
        
        // Assemble results
        List<GroupDto> groupDtoList = new ArrayList<>();
        List<GroupDto> userGroupDtoList = new ArrayList<>();
        for (Object[] o : l) {
            int i = 0;
            GroupDto groupDto = new GroupDto()
                .setId((String) o[i++])
                .setName((String) o[i++])
                .setParentId((String) o[i++])
                .setParentName((String) o[i++])
                .setRoleId((String) o[i++])
                .setDescription((String) o[i++])
                .setDepartment(Boolean.TRUE.equals(o[i++]))
                .setManagerId((String) o[i++])
                .setManagerUsername((String) o[i++])
                .setManagerName((String) o[i++])
                .setOrgLevel(o[i] == null ? 0 : ((Number) o[i]).intValue());
            i++;
            groupDto.setDisplayNames((String) o[i++]);
            groupDto.setDepartment(groupDto.getOrgLevel() > 0 || groupDto.isDepartment());
            groupDtoList.add(groupDto);
            if (criteria.getUserId() != null && o[i] != null) {
                userGroupDtoList.add(groupDto);
            }
        }
        
        // Post-query filtering for recursive groups
        if (criteria.getUserId() != null && criteria.isRecursive()) {
            Set<GroupDto> filteredGroupDtoSet = new HashSet<>();
            for (GroupDto userGroupDto : userGroupDtoList) {
                filteredGroupDtoSet.add(userGroupDto); // Direct group
                findGroupParentHierarchy(filteredGroupDtoSet, groupDtoList, userGroupDto, 0); // Indirect groups
            }
            groupDtoList = new ArrayList<>(filteredGroupDtoSet);
        }
        
        return groupDtoList;
    }
    
    /**
     * Recursively search group's parents.
     * 
     * @param parentGroupDtoSet Resulting parents
     * @param groupDtoList All groups
     * @param userGroupDto Reference group to search from
     * @param depth Depth
     */
    private void findGroupParentHierarchy(Set<GroupDto> parentGroupDtoSet, List<GroupDto> groupDtoList, GroupDto userGroupDto, int depth) {
        if (userGroupDto.getParentId() == null || depth == 10) { // Max depth 10 to avoid infinite loop
            return;
        }
        
        for (GroupDto groupDto : groupDtoList) {
            if (groupDto.getId().equals(userGroupDto.getParentId())) {
                parentGroupDtoSet.add(groupDto); // Add parent
                findGroupParentHierarchy(parentGroupDtoSet, groupDtoList, groupDto, depth + 1); // Find parent's parents
            }
        }
    }
    
    /**
     * Update a group.
     * 
     * @param group Group to update
     * @param userId User ID
     * @return Updated group
     */
    public Group update(Group group, String userId) {
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        
        // Get the group
        Query q = em.createQuery("select g from Group g where g.id = :id and g.deleteDate is null");
        q.setParameter("id", group.getId());
        Group groupDb = (Group) q.getSingleResult();
        
        // Update the group
        groupDb.setName(group.getName());
        groupDb.setParentId(group.getParentId());
        groupDb.setDescription(group.getDescription());
        groupDb.setOrgLevel(group.getOrgLevel());
        groupDb.setDepartment(group.getOrgLevel() > 0);
        groupDb.setManagerId(group.getOrgLevel() > 0 ? group.getManagerId() : null);
        groupDb.setDisplayNames(group.getDisplayNames());
        
        // Create audit log
        AuditLogUtil.create(groupDb, AuditLogType.UPDATE, userId);
        
        return groupDb;
    }

    /**
     * Returns active child groups directly under the given parent ID.
     */
    @SuppressWarnings("unchecked")
    public List<Group> findActiveChildrenByParentId(String parentId) {
        if (parentId == null) {
            return new ArrayList<>();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createQuery("select g from Group g where g.parentId = :parentId and g.deleteDate is null");
        q.setParameter("parentId", parentId);
        return q.getResultList();
    }

    /**
     * Returns active organization groups (org_level > 0) that the user directly belongs to (non-recursive).
     */
    @SuppressWarnings("unchecked")
    public List<GroupDto> findDirectDepartmentsByUserId(String userId) {
        if (userId == null) {
            return new ArrayList<>();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        Query q = em.createNativeQuery(
                "select g.GRP_ID_C, g.GRP_NAME_C, g.GRP_IDPARENT_C, g.GRP_IDMANAGER_C, um.USE_USERNAME_C, um.USE_NAME_C, g.GRP_ORGLEVEL_N, g.GRP_DISPLAYNAMES_C "
                        + "from T_GROUP g "
                        + "join T_USER_GROUP ug on ug.UGP_IDGROUP_C = g.GRP_ID_C and ug.UGP_IDUSER_C = :userId and ug.UGP_DELETEDATE_D is null "
                        + "left join T_USER um on um.USE_ID_C = g.GRP_IDMANAGER_C and um.USE_DELETEDATE_D is null "
                        + "where g.GRP_DELETEDATE_D is null and (g.GRP_ORGLEVEL_N > 0 or g.GRP_ISDEPARTMENT_B = true) "
                        + "order by g.GRP_ORGLEVEL_N asc, g.GRP_NAME_C asc");
        q.setParameter("userId", userId);
        List<Object[]> rows = q.getResultList();
        List<GroupDto> result = new ArrayList<>();
        for (Object[] o : rows) {
            int i = 0;
            GroupDto dto = new GroupDto()
                    .setId((String) o[i++])
                    .setName((String) o[i++])
                    .setParentId((String) o[i++])
                    .setDepartment(true)
                    .setManagerId((String) o[i++])
                    .setManagerUsername((String) o[i++])
                    .setManagerName((String) o[i++]);
            Number lvl = (Number) o[i++];
            dto.setOrgLevel(lvl == null ? 2 : lvl.intValue());
            dto.setDisplayNames((String) o[i]);
            result.add(dto);
        }
        return result;
    }

    /**
     * Smart leaf-unit deduplication: returns the user's direct org units (org_level > 0),
     * pruning any unit that is an ancestor of another unit in the same list.
     * Example: if user belongs to both Backend Section (L1) and its parent Software Dept (L2),
     * only Backend Section (L1) is returned so the user is not prompted unnecessarily.
     */
    public List<GroupDto> findEffectiveLeafOrgUnitsByUserId(String userId) {
        List<GroupDto> direct = findDirectDepartmentsByUserId(userId);
        if (direct.size() <= 1) {
            return direct;
        }
        Set<String> directIds = new HashSet<>();
        for (GroupDto d : direct) {
            directIds.add(d.getId());
        }
        Set<String> ancestorIdsToPrune = new HashSet<>();
        for (GroupDto d : direct) {
            String curParent = d.getParentId();
            Set<String> visited = new HashSet<>();
            visited.add(d.getId());
            int hops = 0;
            while (curParent != null && !curParent.isEmpty() && hops++ < 20 && visited.add(curParent)) {
                if (directIds.contains(curParent)) {
                    ancestorIdsToPrune.add(curParent);
                }
                Group parentGrp = getActiveById(curParent);
                curParent = parentGrp != null ? parentGrp.getParentId() : null;
            }
        }
        List<GroupDto> leaves = new ArrayList<>();
        for (GroupDto d : direct) {
            if (!ancestorIdsToPrune.contains(d.getId())) {
                leaves.add(d);
            }
        }
        return leaves.isEmpty() ? direct : leaves;
    }

    /**
     * Returns all active groups managed directly by {@code managerUserId} ({@code GRP_IDMANAGER_C = managerUserId})
     * plus all active descendant child groups recursively (cycle-safe, max depth 20).
     */
    @SuppressWarnings("unchecked")
    public List<GroupDto> findManagedGroupsRecursive(String managerUserId) {
        if (managerUserId == null || managerUserId.isEmpty()) {
            return new ArrayList<>();
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<Group> allActive = em.createQuery("select g from Group g where g.deleteDate is null", Group.class)
                .getResultList();

        java.util.Map<String, List<Group>> childrenByParent = new java.util.HashMap<>();
        java.util.Deque<Group> queue = new java.util.ArrayDeque<>();
        java.util.Map<String, Integer> depthById = new java.util.HashMap<>();
        Set<String> visited = new java.util.LinkedHashSet<>();

        for (Group g : allActive) {
            if (g.getParentId() != null && !g.getParentId().isEmpty()) {
                childrenByParent.computeIfAbsent(g.getParentId(), k -> new ArrayList<>()).add(g);
            }
            if (managerUserId.equals(g.getManagerId()) && visited.add(g.getId())) {
                queue.add(g);
                depthById.put(g.getId(), 0);
            }
        }

        List<GroupDto> result = new ArrayList<>();
        while (!queue.isEmpty()) {
            Group current = queue.poll();
            int depth = depthById.getOrDefault(current.getId(), 0);
            GroupDto dto = new GroupDto()
                    .setId(current.getId())
                    .setName(current.getName())
                    .setParentId(current.getParentId())
                    .setDepartment(current.isDepartment())
                    .setOrgLevel(current.getOrgLevel())
                    .setManagerId(current.getManagerId())
                    .setDisplayNames(current.getDisplayNames());
            result.add(dto);
            if (depth >= 20) {
                continue;
            }
            for (Group child : childrenByParent.getOrDefault(current.getId(), java.util.Collections.emptyList())) {
                if (visited.add(child.getId())) {
                    depthById.put(child.getId(), depth + 1);
                    queue.add(child);
                }
            }
        }

        result.sort((a, b) -> {
            int cmp = Integer.compare(b.getOrgLevel(), a.getOrgLevel());
            if (cmp != 0) return cmp;
            String na = a.getName() != null ? a.getName() : "";
            String nb = b.getName() != null ? b.getName() : "";
            return na.compareToIgnoreCase(nb);
        });
        return result;
    }

    /**
     * Computes all active group IDs whose group-scoped announcements should be visible to {@code userId}:
     * union of direct group memberships, groups where {@code userId} is department manager,
     * and all recursive active parent groups (cycle-safe, max depth 20).
     */
    @SuppressWarnings("unchecked")
    public Set<String> findVisibleGroupIdsForUser(String userId) {
        Set<String> visible = new java.util.LinkedHashSet<>();
        if (userId == null || userId.isEmpty()) {
            return visible;
        }
        EntityManager em = ThreadLocalContext.get().getEntityManager();
        List<Group> allActive = em.createQuery("select g from Group g where g.deleteDate is null", Group.class)
                .getResultList();
        java.util.Map<String, Group> byId = new java.util.HashMap<>();
        for (Group g : allActive) {
            byId.put(g.getId(), g);
        }

        List<String> directGroupIds = em.createNativeQuery(
                "select distinct ug.UGP_IDGROUP_C from T_USER_GROUP ug "
                        + "join T_GROUP g on g.GRP_ID_C = ug.UGP_IDGROUP_C and g.GRP_DELETEDATE_D is null "
                        + "where ug.UGP_IDUSER_C = :userId and ug.UGP_DELETEDATE_D is null")
                .setParameter("userId", userId)
                .getResultList();

        java.util.Deque<String> seedIds = new java.util.ArrayDeque<>();
        for (String gid : directGroupIds) {
            if (gid != null && byId.containsKey(gid) && visible.add(gid)) {
                seedIds.add(gid);
            }
        }
        for (Group g : allActive) {
            if (userId.equals(g.getManagerId()) && visible.add(g.getId())) {
                seedIds.add(g.getId());
            }
        }

        while (!seedIds.isEmpty()) {
            String curId = seedIds.poll();
            int hops = 0;
            Group cur = byId.get(curId);
            while (cur != null && cur.getParentId() != null && !cur.getParentId().isEmpty() && hops++ < 20) {
                String pid = cur.getParentId();
                if (!byId.containsKey(pid)) {
                    break;
                }
                if (visible.add(pid)) {
                    seedIds.add(pid);
                }
                cur = byId.get(pid);
            }
        }
        return visible;
    }
}

