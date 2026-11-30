package com.surveysolutions.analytics.surveysolutions;

import java.util.function.Supplier;
import com.surveysolutions.analytics.config.HqApiUserPrincipal;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Identifiants HQ de l'appel en cours : ceux de la requête HTTP, ou ceux transmis explicitement à
 * un traitement en arrière-plan.
 *
 * <p>Un traitement en arrière-plan reçoit un {@link Snapshot} pris au moment où il est planifié :
 * il continue sur le même workspace même si l'utilisateur en change entre-temps.
 */
public final class HqCredentialContext {
    /** Utilisateur HQ et workspace figés pour un traitement. */
    public record Snapshot(HqApiUserPrincipal principal, String workspace) {}

    private static final ThreadLocal<Snapshot> CURRENT = new ThreadLocal<>();

    private HqCredentialContext() {}

    public static HqApiUserPrincipal current() {
        return snapshot().principal();
    }

    /** Workspace de l'appel en cours, ou null si l'utilisateur n'en a pas (ou s'ils ne sont pas chargés). */
    public static String currentWorkspace() {
        return snapshot().workspace();
    }

    public static Snapshot snapshot() {
        Snapshot bound = CURRENT.get();
        if (bound != null) {
            return bound;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof HqApiUserPrincipal hqPrincipal) {
            return new Snapshot(hqPrincipal, hqPrincipal.workspace());
        }
        throw new AuthenticationCredentialsNotFoundException("Une session HQ authentifiée est requise.");
    }

    public static <T> T with(HqApiUserPrincipal principal, Supplier<T> action) {
        return with(new Snapshot(principal, principal.workspace()), action);
    }

    public static void with(HqApiUserPrincipal principal, Runnable action) {
        with(new Snapshot(principal, principal.workspace()), action);
    }

    public static <T> T with(Snapshot snapshot, Supplier<T> action) {
        Snapshot previous = CURRENT.get();
        CURRENT.set(snapshot);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    public static void with(Snapshot snapshot, Runnable action) {
        with(snapshot, () -> {
            action.run();
            return null;
        });
    }
}
