package com.surveysolutions.analytics.surveysolutions;

import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.web.client.RestClient;
import com.surveysolutions.analytics.config.SurveySolutionsProperties;

public class SurveySolutionsClientFactory {
    private final RestClient.Builder builder;
    private final SurveySolutionsProperties properties;
    private final SessionRegistry sessionRegistry;

    public SurveySolutionsClientFactory(
            RestClient.Builder builder,
            SurveySolutionsProperties properties,
            SessionRegistry sessionRegistry) {
        this.builder = builder;
        this.properties = properties;
        this.sessionRegistry = sessionRegistry;
    }

    /** Client sur le workspace configuré (vérification des identifiants à la connexion). */
    public RestClient forCredentials(String username, String password) {
        return forCredentials(username, password, properties.getWorkspace());
    }

    /** Client sur un workspace donné ; null ou vide : racine du HQ. */
    public RestClient forCredentials(String username, String password, String workspace) {
        return builder.clone()
                .baseUrl(properties.getApiBaseUrl(workspace))
                .defaultHeaders(headers -> {
                    headers.setBasicAuth(username, password);
                    headers.set(HttpHeaders.ACCEPT, "application/json");
                })
                .build();
    }

    public RestClient currentUserClient() {
        var principal = HqCredentialContext.current();
        if (sessionRegistry.getAllSessions(principal, false).isEmpty()) {
            throw new AuthenticationCredentialsNotFoundException("La session HQ a expiré ou a été fermée.");
        }
        return forCredentials(principal.getName(), principal.password(), currentWorkspace());
    }

    /**
     * Workspace des appels HQ en cours : celui choisi par l'utilisateur, ou le workspace configuré
     * si la liste de ses workspaces n'a pas été chargée.
     *
     * @throws NoWorkspaceException si l'utilisateur n'a accès à aucun workspace
     */
    public String currentWorkspace() {
        HqCredentialContext.Snapshot snapshot = HqCredentialContext.snapshot();
        if (snapshot.workspace() != null) {
            return snapshot.workspace();
        }
        if (snapshot.principal().workspaces() == null) {
            return properties.getWorkspace();
        }
        throw new NoWorkspaceException();
    }
}
