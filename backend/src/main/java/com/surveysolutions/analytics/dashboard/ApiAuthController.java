package com.surveysolutions.analytics.dashboard;

import com.surveysolutions.analytics.config.HqAccessDeniedException;
import com.surveysolutions.analytics.config.HqApiUserPrincipal;
import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ApiAuthController {
    private final AuthenticationManager authenticationManager;
    private final SecurityContextRepository securityContextRepository;
    private final SessionAuthenticationStrategy sessionAuthenticationStrategy;
    private final CookieCsrfTokenRepository csrfTokenRepository;

    public ApiAuthController(
            AuthenticationManager authenticationManager,
            SecurityContextRepository securityContextRepository,
            SessionAuthenticationStrategy sessionAuthenticationStrategy,
            CookieCsrfTokenRepository csrfTokenRepository) {
        this.authenticationManager = authenticationManager;
        this.securityContextRepository = securityContextRepository;
        this.sessionAuthenticationStrategy = sessionAuthenticationStrategy;
        this.csrfTokenRepository = csrfTokenRepository;
    }

    @GetMapping("/api/auth/csrf")
    public CsrfResponse csrf(CsrfToken csrfToken) {
        return new CsrfResponse(csrfToken.getToken());
    }

    @GetMapping("/api/auth/session")
    public SessionResponse session(Authentication authentication) {
        return SessionResponse.from(authentication);
    }

    @PostMapping("/api/auth/login")
    public ResponseEntity<?> login(
            @Valid @RequestBody LoginRequest credentials,
            HttpServletRequest request,
            HttpServletResponse response) {
        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(
                            credentials.username().trim(), credentials.password()));
        } catch (HqAccessDeniedException exception) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(new LoginError("HQ_ACCESS_DENIED", exception.getWorkspace()));
        } catch (BadCredentialsException exception) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (AuthenticationServiceException exception) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }

        request.getSession(true);
        sessionAuthenticationStrategy.onAuthentication(authentication, request, response);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, request, response);
        csrfTokenRepository.saveToken(null, request, response);
        return ResponseEntity.ok(SessionResponse.from(authentication));
    }

    /** Workspaces accessibles et workspace courant de la session. */
    @GetMapping("/api/workspaces")
    public SessionResponse workspaces(Authentication authentication) {
        return SessionResponse.from(authentication);
    }

    /** Change le workspace courant de la session (parmi ceux accessibles au compte). */
    @PutMapping("/api/workspaces/current")
    public ResponseEntity<SessionResponse> selectWorkspace(
            @Valid @RequestBody WorkspaceRequest request,
            Authentication authentication) {
        if (!(authentication.getPrincipal() instanceof HqApiUserPrincipal principal)
                || !principal.selectWorkspace(request.name().trim())) {
            throw new IllegalArgumentException("Ce workspace n'est pas accessible avec votre compte HQ.");
        }
        return ResponseEntity.ok(SessionResponse.from(authentication));
    }

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {}

    public record WorkspaceRequest(@NotBlank String name) {}

    public record CsrfResponse(String token) {}

    /** Motif d'un refus de connexion : code stable pour le frontend et workspace HQ concerné. */
    public record LoginError(String code, String workspace) {}

    /**
     * @param workspace  workspace courant (null : aucun workspace accessible, ou HQ sans workspaces)
     * @param workspaces workspaces accessibles (null : HQ sans workspaces, le workspace configuré s'applique)
     */
    public record SessionResponse(
            boolean authenticated,
            String username,
            boolean canReviewInterviews,
            String workspace,
            List<HqApiUserPrincipal.Workspace> workspaces) {
        static SessionResponse from(Authentication authentication) {
            if (authentication == null || !authentication.isAuthenticated()
                    || "anonymousUser".equals(authentication.getPrincipal())) {
                return new SessionResponse(false, null, false, null, null);
            }
            boolean canReview = authentication.getAuthorities().contains(
                    new SimpleGrantedAuthority("ROLE_HQ_API_USER"));
            if (authentication.getPrincipal() instanceof HqApiUserPrincipal principal) {
                return new SessionResponse(true, authentication.getName(), canReview,
                        principal.workspace(), principal.workspaces());
            }
            return new SessionResponse(true, authentication.getName(), canReview, null, null);
        }
    }
}
