package com.surveysolutions.analytics.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import com.surveysolutions.analytics.surveysolutions.SurveySolutionsDtos.HqWorkspace;
import com.surveysolutions.analytics.surveysolutions.SurveySolutionsService;
import com.surveysolutions.analytics.surveysolutions.SurveySolutionsService.ApiUserCheck;
import com.surveysolutions.analytics.surveysolutions.SurveySolutionsService.WorkspaceListing;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

class SurveySolutionsApiAuthenticationProviderTest {
    private final SurveySolutionsService hq = mock(SurveySolutionsService.class);
    private final SurveySolutionsProperties properties = properties();
    private final SurveySolutionsApiAuthenticationProvider provider =
            new SurveySolutionsApiAuthenticationProvider(hq, properties);

    @Test
    void opensTheSessionOnTheFirstWorkspaceOfTheAccount() {
        when(hq.listWorkspaces("ndiaga", "secret", "endes")).thenReturn(new WorkspaceListing(
                ApiUserCheck.VALID, true, List.of(
                        new HqWorkspace("endes", "endes", null),
                        new HqWorkspace("rvagrspil", "Recensement des véhicules", null))));
        when(hq.checkApiUser("ndiaga", "secret", "endes")).thenReturn(ApiUserCheck.VALID);

        HqApiUserPrincipal principal = principal(provider.authenticate(login("secret")));

        assertThat(principal.workspace()).isEqualTo("endes");
        assertThat(principal.workspaces()).extracting(HqApiUserPrincipal.Workspace::displayName)
                .containsExactly("endes", "Recensement des véhicules");
    }

    @Test
    void acceptsAnAccountWithoutAnyWorkspace() {
        when(hq.listWorkspaces("ndiaga", "secret", "endes"))
                .thenReturn(new WorkspaceListing(ApiUserCheck.VALID, true, List.of()));

        HqApiUserPrincipal principal = principal(provider.authenticate(login("secret")));

        assertThat(principal.workspace()).isNull();
        assertThat(principal.workspaces()).isEmpty();
        verify(hq, never()).checkApiUser("ndiaga", "secret", "endes");
    }

    @Test
    void keepsTheConfiguredWorkspaceOnHeadquartersWithoutWorkspaces() {
        when(hq.listWorkspaces("ndiaga", "secret", "endes"))
                .thenReturn(new WorkspaceListing(ApiUserCheck.VALID, false, List.of()));
        when(hq.checkApiUser("ndiaga", "secret")).thenReturn(ApiUserCheck.VALID);

        HqApiUserPrincipal principal = principal(provider.authenticate(login("secret")));

        assertThat(principal.workspaces()).isNull();
    }

    @Test
    void distinguishesWrongPasswordsFromAccountsWithoutApiAccess() {
        when(hq.listWorkspaces("ndiaga", "wrong", "endes"))
                .thenReturn(new WorkspaceListing(ApiUserCheck.INVALID_CREDENTIALS, true, List.of()));
        when(hq.listWorkspaces("ndiaga", "secret", "endes")).thenReturn(new WorkspaceListing(
                ApiUserCheck.VALID, true, List.of(new HqWorkspace("endes", "endes", null))));
        when(hq.checkApiUser("ndiaga", "secret", "endes")).thenReturn(ApiUserCheck.ACCESS_DENIED);

        assertThatThrownBy(() -> provider.authenticate(login("wrong")))
                .isExactlyInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> provider.authenticate(login("secret")))
                .isInstanceOfSatisfying(HqAccessDeniedException.class,
                        exception -> assertThat(exception.getWorkspace()).isEqualTo("endes"));
    }

    private static Authentication login(String password) {
        return UsernamePasswordAuthenticationToken.unauthenticated("ndiaga", password);
    }

    private static HqApiUserPrincipal principal(Authentication authentication) {
        return (HqApiUserPrincipal) authentication.getPrincipal();
    }

    private static SurveySolutionsProperties properties() {
        SurveySolutionsProperties properties = new SurveySolutionsProperties();
        properties.setBaseUrl("http://hq.test");
        properties.setWorkspace("endes");
        return properties;
    }
}
