package com.surveysolutions.analytics.config;

import org.springframework.security.authentication.BadCredentialsException;

/**
 * Identifiants reconnus par HQ, mais le compte n'a pas accès au workspace configuré
 * ou n'a pas le rôle API user (HQ répond 403).
 */
public class HqAccessDeniedException extends BadCredentialsException {
    private final String workspace;

    public HqAccessDeniedException(String workspace) {
        super("Compte HQ sans accès au workspace « " + workspace + " » ou sans rôle API.");
        this.workspace = workspace;
    }

    public String getWorkspace() {
        return workspace;
    }
}
