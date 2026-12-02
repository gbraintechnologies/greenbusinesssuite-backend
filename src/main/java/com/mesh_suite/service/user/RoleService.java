package com.mesh_suite.service.user;


import com.mesh_suite.constant.shared.AppConstants;
import com.mesh_suite.dto.Paginate;
import com.mesh_suite.dto.request.RoleRequest;
import com.mesh_suite.exception.BadRequestException;
import com.mesh_suite.exception.ResourceNotFoundException;
import com.mesh_suite.domain.user.Permission;
import com.mesh_suite.domain.user.Role;
import com.mesh_suite.dao.user.PermissionRepository;
import com.mesh_suite.dao.user.RoleRepository;
import com.mesh_suite.interceptor.TenantContext;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.data.domain.Sort;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.Set;

import javax.management.relation.RoleNotFoundException;

@Service
@RequiredArgsConstructor
public class RoleService {
    private final RoleRepository RoleRepository;
    private final PermissionRepository permissionRepository;

    public List<Permission> listPermissions() {
        return permissionRepository.findAll(Sort.by(Sort.Order.asc("module"), Sort.Order.asc("action")));
    }

    @Transactional
    public Long createRoleWithPermissions(RoleRequest request) {
        if (request.getPermissions() == null || request.getPermissions().isEmpty()) {
            throw new BadRequestException("At least one permission is required");
        }
        if (request.getRoleName() == null || request.getRoleName().isBlank()) {
            throw new BadRequestException("Role name is required");
        }
        if (!RoleRepository.findAllByNormalizedRoleName(request.getRoleName()).isEmpty()) {
            throw new BadRequestException("A role named " + request.getRoleName().trim() + " already exists");
        }
        // Create or get existing permissions
        Set<Permission> permissions = request.getPermissions().stream()
                .map(permRequest -> {
                    String permissionName = Permission.buildName(
                            permRequest.getModule(),
                            permRequest.getSubModule(),
                            permRequest.getAction()
                    );

                    return permissionRepository.findByName(permissionName)
                            .orElseGet(() -> permissionRepository.save(
                                    Permission.builder()
                                            .name(permissionName)
                                            .module(permRequest.getModule())
                                            .subModule(permRequest.getSubModule())
                                            .action(permRequest.getAction())
                                            .description(permRequest.getDescription())
                                            .build()
                            ));
                })
                .collect(Collectors.toSet());

        // Create and save the role
        Role role = Role.builder()
                .roleName(request.getRoleName())
                .description(request.getDescription())
                .permissions(permissions)
                .build();

        return RoleRepository.save(role).getId();
    }
    @Transactional
    public Role updateRoleWithPermissions(Long roleId, RoleRequest request) {
        // Check if role exists
        if (roleId == null) {
            throw new ResourceNotFoundException("Role ID cannot be null");
        }
        
        Role role;

        try {
            role = RoleRepository.findById(roleId)
                    .orElseThrow(() -> new RoleNotFoundException("Role not found"));
        } catch (RoleNotFoundException e) {
            throw new ResourceNotFoundException("Role not found with ID: " + roleId);
        }

        // Update basic role info
        if (request.getRoleName() != null && !request.getRoleName().isBlank()) {
            boolean taken = RoleRepository.findAllByNormalizedRoleName(request.getRoleName()).stream()
                    .anyMatch(existing -> !existing.getId().equals(roleId));
            if (taken) {
                throw new BadRequestException("A role named " + request.getRoleName().trim() + " already exists");
            }
            role.setRoleName(request.getRoleName().trim());
        }
        if (request.getDescription() != null) {
            role.setDescription(request.getDescription());
        }

        // An empty list means the caller is only renaming the role.
        // Permission membership is replaced by the dedicated permissions endpoint.
        if (request.getPermissions() != null && !request.getPermissions().isEmpty()) {
            // Get names of requested permissions
            Set<String> requestedPermissionNames = request.getPermissions().stream()
                    .map(perm -> Permission.buildName(
                            perm.getModule(),
                            perm.getSubModule(),
                            perm.getAction()))
                    .collect(Collectors.toSet());

            // Remove permissions not in the request
            role.getPermissions().removeIf(
                    existingPerm -> !requestedPermissionNames.contains(existingPerm.getName())
            );

            // Add new permissions
            request.getPermissions().forEach(permRequest -> {
                String permName = Permission.buildName(
                        permRequest.getModule(),
                        permRequest.getSubModule(),
                        permRequest.getAction());

                // Check if permission already exists in role
                boolean permissionExists = role.getPermissions().stream()
                        .anyMatch(p -> p.getName().equals(permName));

                if (!permissionExists) {
                    Permission permission = permissionRepository.findByName(permName)
                            .orElseGet(() -> permissionRepository.save(
                                    Permission.builder()
                                            .name(permName)
                                            .module(permRequest.getModule())
                                            .subModule(permRequest.getSubModule())
                                            .action(permRequest.getAction())
                                            .description(permRequest.getDescription())
                                            .build()));
                    role.addPermission(permission);
                }
            });
        }

        return RoleRepository.save(role);
    }

    @Transactional
    public Role replacePermissions(Long roleId, List<Long> permissionIds) {
        Role role = RoleRepository.findById(roleId)
                .orElseThrow(() -> new ResourceNotFoundException("Role not found with ID: " + roleId));
        Set<Long> requested = new LinkedHashSet<>(permissionIds == null ? List.of() : permissionIds);
        List<Permission> found = requested.isEmpty()
                ? List.of()
                : permissionRepository.findAllById(requested);
        if (found.size() != requested.size()) {
            throw new BadRequestException("One or more permissions were not found");
        }
        if (role.getPermissions() == null) {
            role.setPermissions(new HashSet<>());
        }
        role.getPermissions().clear();
        role.getPermissions().addAll(found);
        return RoleRepository.save(role);
    }

    public Paginate<Role> getAllRoles(int page, int size) {
        List<Role> roles = RoleRepository.findAll(Sort.by(Sort.Order.asc("id")));
        Map<String, Role> unique = new LinkedHashMap<>();
        for (Role role : roles) {
            String key = role.getRoleName() == null
                    ? ""
                    : role.getRoleName().trim().toLowerCase(Locale.ROOT);
            unique.putIfAbsent(key, role);
        }
        List<Role> all = new ArrayList<>(unique.values());
        all.sort(Comparator.comparing(
                role -> role.getRoleName() == null ? "" : role.getRoleName(),
                String.CASE_INSENSITIVE_ORDER));

        int safeSize = Math.max(size, 1);
        int from = Math.min(Math.max(page, 0) * safeSize, all.size());
        int to = Math.min(from + safeSize, all.size());
        int totalPages = all.isEmpty() ? 0 : (int) Math.ceil(all.size() / (double) safeSize);

        return new Paginate<>(
                page,
                safeSize,
                all.size(),
                totalPages,
                all.subList(from, to)
        );
    }

    public Role getRoleById(Long id) {
        return RoleRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Role not found"));
    }
    public List<String> getAllRoleNames() {
        return RoleRepository.findAllRoleNames();
    }

    public void deleteRole(Long roleId) {
        Role role;
        try {
            role = RoleRepository.findById(roleId)
                    .orElseThrow(() -> new RoleNotFoundException("Role not found with ID: " + roleId));
            RoleRepository.delete(role);
        } catch (RoleNotFoundException ex) {
            throw new ResourceNotFoundException("Role not found with ID: " + roleId);
        }
        
    }
    /**
     * Resolve permissions for a role name in a multi-tenant-safe way.
     * Roles are unique per (tenant_id, role_name), so a bare findByRoleName
     * throws NonUniqueResultException once more than one tenant has ADMIN/CLIENT.
     */
    public List<Permission> getRolePermission(String roleName) {
        Role role = resolveRoleByName(roleName)
                .orElseThrow(() -> new ResourceNotFoundException("Role not found with name: " + roleName));
        return new ArrayList<>(role.getPermissions());
    }

    private Optional<Role> resolveRoleByName(String roleName) {
        String tenantId = TenantContext.getCurrentTenant();

        if (StringUtils.hasText(tenantId)) {
            Optional<Role> scoped = RoleRepository.findByRoleNameAndTenantId(roleName, tenantId);
            if (scoped.isPresent()) {
                return scoped;
            }
            if (!AppConstants.DEFAULT_TENANT_ID.equals(tenantId)) {
                Optional<Role> master = RoleRepository.findByRoleNameAndTenantId(
                        roleName, AppConstants.DEFAULT_TENANT_ID);
                if (master.isPresent()) {
                    return master;
                }
            }
        }

        List<Role> matches = RoleRepository.findAllByRoleName(roleName);
        if (matches.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(matches.get(0));
    }
}
