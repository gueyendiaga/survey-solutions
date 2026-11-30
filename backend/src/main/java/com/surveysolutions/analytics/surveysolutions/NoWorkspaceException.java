package com.surveysolutions.analytics.surveysolutions;

/** Le compte HQ connecté n'a accès à aucun workspace : aucune donnée ne peut être lue. */
public class NoWorkspaceException extends RuntimeException {
    public NoWorkspaceException() {
        super("Aucun workspace HQ n'est accessible avec ce compte.");
    }
}
