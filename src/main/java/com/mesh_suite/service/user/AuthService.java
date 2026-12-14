package com.mesh_suite.service.user;


import com.mesh_suite.constant.forms.UserStatus;
import com.mesh_suite.constant.shared.AppConstants;
import com.mesh_suite.dao.user.PasswordResetTokenRepository;
import com.mesh_suite.dao.user.RoleRepository;
import com.mesh_suite.dao.user.UserRepository;
import com.mesh_suite.domain.user.RefreshToken;
import com.mesh_suite.domain.user.Role;
import com.mesh_suite.domain.user.Users;
import com.mesh_suite.dto.request.LoginRequest;
import com.mesh_suite.dto.request.RefreshTokenRequest;
import com.mesh_suite.dto.request.RegisterRequest;
import com.mesh_suite.dto.response.JwtResponse;
import com.mesh_suite.dto.response.MessageResponse;
import com.mesh_suite.exception.BadRequestException;
import com.mesh_suite.exception.DuplicateResourceException;
import com.mesh_suite.exception.ResourceNotFoundException;
import com.mesh_suite.exception.TokenRefreshException;
import com.mesh_suite.integration.GreenAccountClient;
import com.mesh_suite.integration.GreenAccountProfile;
import com.mesh_suite.interceptor.TenantContext;
import com.mesh_suite.security.JwtTokenProvider;
import com.mesh_suite.security.PasswordPolicy;
import com.mesh_suite.security.MasterTenantValidator;
import com.mesh_suite.service.notify.EmailService;
import com.mesh_suite.util.CodeGenerator;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtTokenProvider jwtTokenProvider;
    private final RefreshTokenService refreshTokenService;
    private final RoleRepository userRoleRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final EmailService emailService;
    private final CodeGenerator codeGenerator;
    private final MasterTenantValidator masterTenantValidator;
    private final GreenAccountClient greenAccountClient;


    private Role getRole(Long id) {
        return userRoleRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User role not found"));
    }

    public JwtResponse login(LoginRequest loginRequest, String tenantHeader) {
        String requestedTenant = StringUtils.hasText(tenantHeader) ? tenantHeader : AppConstants.DEFAULT_TENANT_ID;
        log.info(" ===== LOGIN START =====");

        try {

            TenantContext.setCurrentTenant(requestedTenant);
            log.info(" Tenant context set to: {}", requestedTenant);

            String loginEmail = loginRequest.getEmail();
            Boolean greenAccount = greenAccountClient.emailExists(loginEmail);
            if (Boolean.TRUE.equals(greenAccount) || (greenAccount == null && userRepository.findByEmail(loginEmail).isEmpty())) {
                Users adopted = adoptGreenAccount(loginRequest);
                if (Boolean.TRUE.equals(greenAccount) && adopted == null) {
                    // Email exists in Green Account but password did not match there.
                    // If this tenant already has a local Suite user, fall through to local auth
                    // so company-dashboard credentials still work.
                    if (userRepository.findByEmail(loginEmail).isEmpty()) {
                        throw new BadCredentialsException("Invalid email or password");
                    }
                    log.info("Green account auth failed for {}; falling back to local credentials", loginEmail);
                }
                if (adopted != null) {
                    loginEmail = adopted.getEmail();
                }
            }

            log.info(" Attempting authentication...");
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            loginEmail,
                            loginRequest.getPassword()
                    )
            );
            log.info(" Authentication successful! Principal: {}", authentication.getPrincipal());

            // Get the authenticated user
            UserDetails userDetails = (UserDetails) authentication.getPrincipal();
            log.info(" UserDetails username: {}", userDetails.getUsername());

            // Find the user in the database
            Users user = userRepository.findByEmail(userDetails.getUsername())
                    .orElseThrow(() -> new BadCredentialsException("User not found"));
            log.info(" User found in database: {}", user.getEmail());

            // Generate JWT tokens
            String accessToken = jwtTokenProvider.createAccessToken(authentication);
            String refreshTokenStr = refreshTokenService.createRefreshToken(user.getUsername()).getToken();

            // Determine the final tenant
            String finalTenant = requestedTenant;
            if (!StringUtils.hasText(finalTenant) || AppConstants.DEFAULT_TENANT_ID.equals(finalTenant)) {
                finalTenant = user.getCompanyIdentifier();
                log.info(" Using user's company identifier as tenant: {}", finalTenant);
            }

            JwtResponse response = JwtResponse.builder()
                    .id(user.getId())
                    .email(user.getEmail())
                    .firstName(user.getFirstName())
                    .lastName(user.getLastName())
                    .accessToken(accessToken)
                    .refreshToken(refreshTokenStr)
                    .tenantId(finalTenant)
                    .roleName(user.getRoleName())
                    .roleId(user.getRole() != null ? user.getRole().getId() : null)
                    .build();

            log.info(" ===== LOGIN SUCCESSFUL =====");
            if (user.isVerified()) {
                publishGreenAccount(user);
            }
            return response;

        } catch (BadCredentialsException e) {
            log.warn(" Login failed - Bad credentials for: {}", loginRequest.getEmail());
            log.warn("Error: {}", e.getMessage());
            throw e;
        } catch (Exception e) {
            log.error(" Login error for user: {}", loginRequest.getEmail(), e);
            throw new BadCredentialsException("Invalid email or password");
        } finally {
            log.info(" ===== LOGIN END =====");
        }
    }

    @Transactional
    public JwtResponse refreshToken(RefreshTokenRequest request) {
        String requestRefreshToken = request.getRefreshToken();

        return refreshTokenService.findByToken(requestRefreshToken)
                .map(refreshTokenService::verifyExpiration)
                .map(RefreshToken::getUser)
                .map(user -> {
                    String accessToken = jwtTokenProvider.createAccessTokenFromUsername(user.getUsername());

                    return JwtResponse.builder()
                            .accessToken(accessToken)
                            .refreshToken(requestRefreshToken)
                            .id(user.getId())
                            .email(user.getUsername())
                            .firstName(user.getFirstName())
                            .roleName(user.getRoleName())
                            .roleId(user.getId())
                            .lastName(user.getLastName())
                            .build();
                })
                .orElseThrow(() -> new TokenRefreshException(requestRefreshToken,
                        "Refresh token is not found in database!"));
    }


    @Transactional
    public MessageResponse register(RegisterRequest registerRequest,  HttpServletRequest request) {
        try {
            boolean privilegedCaller = callerIsPlatformAdmin();
            String companyTenant = resolveCompanyTenant(registerRequest.getCompanyIdentifier(), request);
            if (StringUtils.hasText(companyTenant)) {
                TenantContext.setCurrentTenant(companyTenant);
            }

            Boolean greenAccount = greenAccountClient.emailExists(registerRequest.getEmail());
            if (Boolean.TRUE.equals(greenAccount)) {
                if (privilegedCaller) {
                    throw new DuplicateResourceException("This email already belongs to a Green Account. Please log in instead.");
                }
                Optional<GreenAccountProfile> match = greenAccountClient.authenticate(
                        registerRequest.getEmail(),
                        registerRequest.getPassword());
                if (match.isEmpty()) {
                    throw new DuplicateResourceException("This email already belongs to a Green Account. Please log in instead.");
                }
                adoptGreenAccount(
                        new LoginRequest(match.get().getEmail(), registerRequest.getPassword()),
                        companyTenant);
                return new MessageResponse("Your Green Account is ready on Green Business Suite. Sign in to continue.");
            }

            if (userRepository.existsByEmail(registerRequest.getEmail())) {
                throw new DuplicateResourceException("Email is already in use!");
            }

            if (userRepository.existsByUsername(registerRequest.getUsername())) {
                throw new DuplicateResourceException("Username is already in use!");
            }

            Role userRole = resolveSignupRole(registerRequest.getRoleId());
            boolean isPrivilegedUser = isPrivilegedRole(userRole.getRoleName());

            String rawPassword = isPrivilegedUser
                    ? codeGenerator.generateTemporaryPassword()
                    : registerRequest.getPassword();
            if (!isPrivilegedUser) {
                PasswordPolicy.require(rawPassword);
            }

            String tenantId = StringUtils.hasText(companyTenant)
                    ? companyTenant
                    : TenantContext.getCurrentTenant();

            Users user = Users.builder()
                    .firstName(registerRequest.getFirstName())
                    .lastName(registerRequest.getLastName())
                    .username(registerRequest.getUsername())
                    .email(registerRequest.getEmail())
                    .password(passwordEncoder.encode(rawPassword))
                    .roleName(userRole.getRoleName())
                    .role(userRole)
                    .companyIdentifier(tenantId)
                    .tenantId(tenantId)
                    .profileImage(StringUtils.hasText(registerRequest.getProfile_image())
                            ? registerRequest.getProfile_image()
                            : "")
                    .phoneNumber(registerRequest.getPhone())
                    .status(registerRequest.getStatus() != null ? registerRequest.getStatus() : UserStatus.ACTIVE)
                    .isVerified(true)
                    .enabled(true)
                    .createdOn(LocalDateTime.now())
                    .build();


            userRepository.saveAndFlush(user);
            if (user.isVerified()) {
                publishGreenAccount(user);
            }

            // Delete any previous tokens for this user
            passwordResetTokenRepository.deleteByUser(user);

            // Send email asynchronously, but catch and log failures without failing registration
            try {
                if (isPrivilegedUser) {
                    emailService.sendTemporaryPasswordEmail(user, rawPassword);
                    return new MessageResponse("User registered successfully! A temporary password has been sent to your email. If not received, contact support.");
                } else {
                    emailService.sendVerificationLinkEmail(user, request);
                    return new MessageResponse("User registered successfully! Please check your email to activate your account. If not received, contact support.");
                }
            } catch (Exception emailEx) {
                log.error("Failed to send registration email for user {}: {}", user.getEmail(), emailEx.getMessage(), emailEx);
                return new MessageResponse("User registered successfully, but email sending failed. Please contact support for assistance.");
            }
        } catch (DuplicateResourceException | BadRequestException e) {
            throw e;
        } catch (DataIntegrityViolationException e) {
            log.error("Registration failed: {}", e.getMessage(), e);
            throw new RuntimeException("Registration failed due to data constraints: " + e.getMostSpecificCause().getMessage());
        } catch (Exception e) {
            log.error("Unexpected registration error: {}", e.getMessage(), e);
            throw new RuntimeException("Registration failed: " + e.getMessage());
        }
    }


    @Transactional
    public MessageResponse verifyAccount(String email) {
        Users user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with email: " + email));

        if (user.isVerified()) {
            return new MessageResponse("Account already verified.");
        }

        user.setVerified(true);
        userRepository.save(user);
        publishGreenAccount(user);
        return new MessageResponse("Account verified successfully!");
    }


    @Transactional
    public MessageResponse logout(RefreshTokenRequest request) {
        return refreshTokenService.findByToken(request.getRefreshToken())
                .map(token -> {
                    refreshTokenService.revokeAllUserTokens(token.getUser());
                    return new MessageResponse("Logout successful!");
                })
                .orElseThrow(() -> new TokenRefreshException(request.getRefreshToken(),
                        "Refresh token is not found in database!"));
    }

    private Users adoptGreenAccount(LoginRequest loginRequest) {
        return adoptGreenAccount(loginRequest, TenantContext.getCurrentTenant());
    }

    private Users adoptGreenAccount(LoginRequest loginRequest, String companyTenant) {
        Optional<GreenAccountProfile> match = greenAccountClient.authenticate(
                loginRequest.getEmail(),
                loginRequest.getPassword());
        if (match.isEmpty()) {
            return null;
        }
        GreenAccountProfile account = match.get();
        String tenantId = StringUtils.hasText(companyTenant)
                ? companyTenant.trim()
                : TenantContext.getCurrentTenant();
        if (StringUtils.hasText(tenantId)) {
            TenantContext.setCurrentTenant(tenantId);
        }

        Optional<Users> existing = userRepository.findByEmail(account.getEmail());
        if (existing.isPresent()) {
            Users user = existing.get();
            user.setPassword(passwordEncoder.encode(loginRequest.getPassword()));
            if (!StringUtils.hasText(user.getPhoneNumber()) && StringUtils.hasText(account.getPhone())) {
                user.setPhoneNumber(account.getPhone());
            }
            if (StringUtils.hasText(tenantId)
                    && !isPrivilegedRole(user.getRoleName())
                    && (!StringUtils.hasText(user.getCompanyIdentifier())
                        || AppConstants.DEFAULT_TENANT_ID.equals(user.getCompanyIdentifier()))) {
                user.setCompanyIdentifier(tenantId);
                user.setTenantId(tenantId);
            }
            user.setVerified(true);
            user.setEnabled(true);
            Users saved = userRepository.saveAndFlush(user);
            publishGreenAccount(saved);
            return saved;
        }

        String[] names = splitName(account.getDisplayName(), account.getEmail());
        String username = account.getEmail();
        if (userRepository.existsByUsername(username)) {
            username = account.getEmail() + "." + UUID.randomUUID().toString().substring(0, 8);
        }
        Role role = memberRole();
        Users user = Users.builder()
                .firstName(names[0])
                .lastName(names[1])
                .username(username)
                .email(account.getEmail())
                .password(passwordEncoder.encode(loginRequest.getPassword()))
                .phoneNumber(StringUtils.hasText(account.getPhone()) ? account.getPhone() : null)
                .profileImage("")
                .status(UserStatus.ACTIVE)
                .role(role)
                .roleName(role.getRoleName())
                .companyIdentifier(tenantId)
                .tenantId(tenantId)
                .enabled(true)
                .isVerified(true)
                .createdOn(LocalDateTime.now())
                .build();
        Users saved = userRepository.saveAndFlush(user);
        log.info("Registered Suite user {} from Green account {}", saved.getEmail(), account.getGreenAccountId());
        publishGreenAccount(saved);
        return saved;
    }

    private String resolveCompanyTenant(String companyIdentifier, HttpServletRequest request) {
        // Single-company product: every client belongs to BusinessSuite (busi88056).
        return AppConstants.DEFAULT_COMPANY_IDENTIFIER;
    }

    private Role resolveSignupRole(Long requestedRoleId) {
        if (callerIsPlatformAdmin() && requestedRoleId != null) {
            return getRole(requestedRoleId);
        }
        return memberRole();
    }

    private boolean callerIsPlatformAdmin() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        return authentication.getAuthorities().stream().anyMatch(authority -> {
            String role = authority.getAuthority();
            return "ROLE_SUPERADMIN".equals(role) || "ROLE_APEX".equals(role);
        });
    }

    private Role memberRole() {
        String tenantId = TenantContext.getCurrentTenant();
        // Company tenants provision CLIENT; prefer that for Green Account customers.
        return userRoleRepository.findByRoleNameAndTenantId("CLIENT", tenantId)
                .or(() -> userRoleRepository.findByRoleNameAndTenantId("USER", tenantId))
                .orElseGet(() -> userRoleRepository.save(Role.builder()
                        .roleName("CLIENT")
                        .description("Green Account customer")
                        .tenantId(tenantId)
                        .permissions(new HashSet<>())
                        .build()));
    }

    private void publishGreenAccount(Users user) {
        try {
            greenAccountClient.provision(user);
        } catch (RuntimeException ex) {
            log.warn("Green account publish failed for {}: {}", user.getEmail(), ex.getMessage());
        }
    }

    private static String[] splitName(String displayName, String email) {
        String source = StringUtils.hasText(displayName) ? displayName.trim() : email;
        int space = source.indexOf(' ');
        if (space < 0) {
            return new String[]{source, "Account"};
        }
        String last = source.substring(space + 1).trim();
        if (!StringUtils.hasText(last)) {
            last = "Account";
        }
        return new String[]{source.substring(0, space), last};
    }

    private String generateRandomPassword() {
        return UUID.randomUUID().toString().substring(0, 12);
    }

    /**
     * Helper method to determine privileged roles.
     */
    private boolean isPrivilegedRole(String roleName) {
        if (!StringUtils.hasText(roleName)) {
            return false;
        }
        return List.of("SUPERADMIN", "SUPER", "ADMIN", "APEX")
                .contains(roleName.trim().toUpperCase());
    }
}