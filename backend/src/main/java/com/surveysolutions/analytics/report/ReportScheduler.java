package com.surveysolutions.analytics.report;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.surveysolutions.analytics.config.SurveySolutionsProperties;
import com.surveysolutions.analytics.store.InterviewFilter;
import com.surveysolutions.analytics.config.HqApiUserPrincipal;
import com.surveysolutions.analytics.surveysolutions.HqCredentialContext;
import org.springframework.security.core.session.SessionRegistry;

/**
 * Génère chaque jour (ANALYTICS_REPORT_CRON) le rapport complet de chaque version ayant des
 * interviews, et l'archive en base. Un échec sur une version n'empêche pas les suivantes.
 */
@Component
public class ReportScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(ReportScheduler.class);
    private static final InterviewFilter NO_FILTER = new InterviewFilter(null, null, null, null, null, null, null);

    private final ReportService reports;
    private final ReportArchive archive;
    private final int retention;
    private final SessionRegistry sessionRegistry;

    public ReportScheduler(
            ReportService reports,
            ReportArchive archive,
            SurveySolutionsProperties properties,
            SessionRegistry sessionRegistry) {
        this.reports = reports;
        this.archive = archive;
        this.retention = properties.getReportRetention();
        this.sessionRegistry = sessionRegistry;
    }

    @Scheduled(cron = "${survey-solutions.report-cron:0 0 7 * * *}", zone = "Africa/Dakar")
    public void generateDailyReports() {
        List<HqApiUserPrincipal> principals = sessionRegistry.getAllPrincipals().stream()
                .filter(HqApiUserPrincipal.class::isInstance)
                .map(HqApiUserPrincipal.class::cast)
                .filter(user -> !sessionRegistry.getAllSessions(user, false).isEmpty())
                .toList();
        if (principals.isEmpty()) {
            LOG.info("Rapports automatiques ignorés : aucun utilisateur HQ connecté.");
            return;
        }
        for (ReportArchive.VersionRef version : archive.versionsWithInterviews()) {
            // Chaque version est générée avec un utilisateur connecté ayant accès à son workspace.
            Optional<HqApiUserPrincipal> principal = principals.stream()
                    .filter(user -> hasAccess(user, version.workspace()))
                    .findFirst();
            if (principal.isEmpty()) {
                LOG.info("Rapport automatique ignoré pour {} v{} : aucun utilisateur connecté au workspace {}.",
                        version.questionnaireId(), version.version(), version.workspace());
                continue;
            }
            HqCredentialContext.Snapshot credentials = new HqCredentialContext.Snapshot(
                    principal.get(), version.workspace() == null ? principal.get().workspace() : version.workspace());
            HqCredentialContext.with(credentials, () -> generate(version));
        }
    }

    private static boolean hasAccess(HqApiUserPrincipal user, String workspace) {
        return workspace == null || user.workspaces() == null
                || user.workspaces().stream().anyMatch(item -> item.name().equals(workspace));
    }

    private void generate(ReportArchive.VersionRef version) {
        try {
            ReportService.ReportFile file =
                    reports.generate(version.questionnaireId(), version.version(), NO_FILTER);
            archive.save(version.questionnaireId(), version.version(), "SCHEDULED", file, Instant.now());
            archive.prune(version.questionnaireId(), version.version(), retention);
            LOG.info("Rapport automatique archivé : {}", file.filename());
        } catch (RuntimeException exception) {
            LOG.warn("Rapport automatique impossible pour {} v{} : {}",
                    version.questionnaireId(), version.version(), exception.getMessage());
        }
    }
}
