package com.surveysolutions.analytics.config;

import java.util.List;
import com.surveysolutions.analytics.surveysolutions.SurveySolutionsService;
import com.surveysolutions.analytics.surveysolutions.SurveySolutionsService.ApiUserCheck;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class SurveySolutionsApiAuthenticationProvider implements AuthenticationProvider {
    private final SurveySolutionsService surveySolutions;
    private final SurveySolutionsProperties properties;

    public SurveySolutionsApiAuthenticationProvider(
            SurveySolutionsService surveySolutions, SurveySolutionsProperties properties) {
        this.surveySolutions = surveySolutions;
        this.properties = properties;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        String username = authentication.getName();
        Object suppliedPassword = authentication.getCredentials();
        if (!StringUtils.hasText(username) || !(suppliedPassword instanceof String password)
                || !StringUtils.hasText(password)) {
            throw new BadCredentialsException("Identifiants HQ invalides.");
        }

        String user = username.trim();
        HqApiUserPrincipal principal;
        try {
            principal = verify(user, password);
        } catch (AuthenticationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new AuthenticationServiceException("Survey Solutions HQ est indisponible.", exception);
        }

        return UsernamePasswordAuthenticationToken.authenticated(
                principal,
                null,
                List.of(
                        new SimpleGrantedAuthority("ROLE_ANALYTICS_USER"),
                        new SimpleGrantedAuthority("ROLE_HQ_API_USER")));
    }

    /**
     * Lit les workspaces actifs du compte puis vérifie le rôle API sur le premier, qui devient le
     * workspace courant. Un compte sans workspace peut se connecter : l'interface l'indique.
     * Sur un HQ sans workspaces, le workspace configuré s'applique comme avant.
     */
    private HqApiUserPrincipal verify(String username, String password) {
        SurveySolutionsService.WorkspaceListing listing =
                surveySolutions.listWorkspaces(username, password, properties.getWorkspace());
        if (listing.check() == ApiUserCheck.INVALID_CREDENTIALS) {
            throw new BadCredentialsException("Identifiants HQ invalides.");
        }
        if (listing.check() == ApiUserCheck.ACCESS_DENIED) {
            throw new HqAccessDeniedException(properties.getWorkspace());
        }
        if (!listing.supported()) {
            requireApiUser(surveySolutions.checkApiUser(username, password), properties.getWorkspace());
            return new HqApiUserPrincipal(username, password);
        }
        List<HqApiUserPrincipal.Workspace> workspaces = listing.workspaces().stream()
                .map(item -> new HqApiUserPrincipal.Workspace(item.name(),
                        item.displayName() == null || item.displayName().isBlank() ? item.name() : item.displayName()))
                .toList();
        if (!workspaces.isEmpty()) {
            String first = workspaces.get(0).name();
            requireApiUser(surveySolutions.checkApiUser(username, password, first), first);
        }
        return new HqApiUserPrincipal(username, password, workspaces);
    }

    private static void requireApiUser(ApiUserCheck check, String workspace) {
        if (check == ApiUserCheck.ACCESS_DENIED) {
            throw new HqAccessDeniedException(workspace);
        }
        if (check != ApiUserCheck.VALID) {
            throw new BadCredentialsException("Identifiants HQ invalides.");
        }
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
