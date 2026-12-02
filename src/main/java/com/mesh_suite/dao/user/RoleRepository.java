package com.mesh_suite.dao.user;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.mesh_suite.domain.user.Role;

@Repository
public interface RoleRepository extends JpaRepository<Role,Long> {
    boolean existsByRoleName(String roleName);
    boolean existsByIdAndRoleName(Long roleId, String roleName);
    Optional<Role> findByRoleName(String roleName);

    List<Role> findAllByRoleName(String roleName);

    Optional<Role> findByRoleNameAndTenantId(String roleName, String tenantId);

    @Query("SELECT DISTINCT r.roleName FROM Role r ORDER BY r.roleName ASC")
    List<String> findAllRoleNames();

    @Query("SELECT r FROM Role r WHERE lower(trim(r.roleName)) = lower(trim(:roleName))")
    List<Role> findAllByNormalizedRoleName(@Param("roleName") String roleName);
    Optional<Role> findByRoleNameIgnoreCase(String roleName);
}