package com.surveysolutions.analytics.config;

import java.io.Serializable;
import java.util.List;
import org.springframework.security.core.AuthenticatedPrincipal;

/**
 * Utilisateur HQ connecté : ses identifiants (rejoués sur l'API HQ) et les workspaces auxquels il
 * a accès. Le workspace courant se change en cours de session ; l'objet reste le même pour que le
 * registre des sessions continue de le reconnaître.
 */
public final class HqApiUserPrincipal implements AuthenticatedPrincipal, Serializable {
    /** Workspace HQ accessible à l'utilisateur. */
    public record Workspace(String name, String displayName) implements Serializable {}

    private final String username;
    private final String password;
    /** null : workspaces non chargés (le workspace configuré s'applique). */
    private final List<Workspace> workspaces;
    private volatile String workspace;

    public HqApiUserPrincipal(String username, String password) {
        this(username, password, null);
    }

    public HqApiUserPrincipal(String username, String password, List<Workspace> workspaces) {
        this.username = username;
        this.password = password;
        this.workspaces = workspaces == null ? null : List.copyOf(workspaces);
        this.workspace = this.workspaces == null || this.workspaces.isEmpty()
                ? null : this.workspaces.get(0).name();
    }

    @Override
    public String getName() {
        return username;
    }

    public String password() {
        return password;
    }

    /** Workspaces accessibles, ou null s'ils n'ont pas été chargés à la connexion. */
    public List<Workspace> workspaces() {
        return workspaces;
    }

    /** Workspace courant, ou null (aucun workspace accessible, ou liste non chargée). */
    public String workspace() {
        return workspace;
    }

    /** Change le workspace courant ; renvoie false s'il ne fait pas partie des workspaces accessibles. */
    public boolean selectWorkspace(String name) {
        if (workspaces == null || workspaces.stream().noneMatch(item -> item.name().equals(name))) {
            return false;
        }
        this.workspace = name;
        return true;
    }

    @Override
    public String toString() {
        return username;
    }
}
