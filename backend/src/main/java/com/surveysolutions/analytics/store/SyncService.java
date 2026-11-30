package com.surveysolutions.analytics.store;

import static com.surveysolutions.analytics.surveysolutions.SurveySolutionsDtos.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import com.surveysolutions.analytics.store.AnalyticsRepository.ImportCounts;
import com.surveysolutions.analytics.store.AnalyticsRepository.SyncRun;
import com.surveysolutions.analytics.surveysolutions.SurveySolutionsExportClient;
import com.surveysolutions.analytics.surveysolutions.SurveySolutionsService;
import com.surveysolutions.analytics.surveysolutions.HqCredentialContext;
import com.surveysolutions.analytics.config.HqApiUserPrincipal;
import org.springframework.security.core.session.SessionRegistry;

/**
 * Alimente l'entrepôt Analytics depuis l'Export API de HQ.
 *
 * <p>Les synchronisations s'exécutent une à la fois (fil dédié) pour ne pas surcharger HQ. Une
 * version déjà en cours de synchronisation n'est pas relancée.
 */
@Service
public class SyncService implements DisposableBean, ApplicationEventPublisherAware {
    private static final Logger LOG = LoggerFactory.getLogger(SyncService.class);

    public enum Trigger { SCHEDULED, MANUAL, ON_DEMAND }

    private record VersionKey(UUID questionnaireId, long version, String workspace) {}

    private final SurveySolutionsService surveySolutions;
    private final SurveySolutionsExportClient exportClient;
    private final TabularExportParser parser;
    private final AnalyticsRepository repository;
    private final SessionRegistry sessionRegistry;
    private final ExecutorService worker;
    private final Set<VersionKey> pending = ConcurrentHashMap.newKeySet();
    private ApplicationEventPublisher events = event -> { };

    /** Publiée après chaque import réussi, dans le fil de synchronisation (identifiants HQ actifs). */
    public record VersionSynchronized(UUID questionnaireId, long version) {}

    @Autowired
    public SyncService(
            SurveySolutionsService surveySolutions,
            SurveySolutionsExportClient exportClient,
            TabularExportParser parser,
            AnalyticsRepository repository,
            SessionRegistry sessionRegistry) {
        this(surveySolutions, exportClient, parser, repository, sessionRegistry, Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "analytics-sync");
            thread.setDaemon(true);
            return thread;
        }));
    }

    SyncService(
            SurveySolutionsService surveySolutions,
            SurveySolutionsExportClient exportClient,
            TabularExportParser parser,
            AnalyticsRepository repository,
            SessionRegistry sessionRegistry,
            ExecutorService worker) {
        this.surveySolutions = surveySolutions;
        this.exportClient = exportClient;
        this.parser = parser;
        this.repository = repository;
        this.sessionRegistry = sessionRegistry;
        this.worker = worker;
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher publisher) {
        this.events = publisher;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void markInterruptedSyncs() {
        int interrupted = repository.failInterruptedSyncs();
        if (interrupted > 0) {
            LOG.warn("{} synchronisation(s) interrompue(s) par le redémarrage marquée(s) en échec.", interrupted);
        }
    }

    /**
     * Planifie la synchronisation d'une version. Renvoie false si elle est déjà en attente ou en
     * cours.
     */
    public boolean requestSync(UUID questionnaireId, long version, Trigger trigger) {
        // Workspace figé à la demande : un changement de workspace ensuite n'affecte pas l'import.
        HqCredentialContext.Snapshot credentials = boundSnapshot();
        VersionKey key = new VersionKey(questionnaireId, version, credentials.workspace());
        if (!pending.add(key)) {
            return false;
        }
        worker.submit(() -> {
            try {
                HqCredentialContext.with(credentials,
                        () -> synchronize(questionnaireId, version, trigger, null));
            } finally {
                pending.remove(key);
            }
        });
        return true;
    }

    public boolean isPending(UUID questionnaireId, long version) {
        return pending.contains(new VersionKey(questionnaireId, version, surveySolutions.currentWorkspace()));
    }

    /** Dernière synchronisation de la version depuis le workspace courant. */
    public Optional<SyncRun> latestSync(UUID questionnaireId, long version) {
        return repository.latestSync(questionnaireId, version, surveySolutions.currentWorkspace());
    }

    /** Données de la version en base, si elles viennent du workspace courant. */
    public Optional<SyncRun> latestSuccessfulSync(UUID questionnaireId, long version) {
        return repository.latestSuccessfulSync(questionnaireId, version, surveySolutions.currentWorkspace());
    }

    /** Identifiants et workspace effectif de l'appel en cours, à transmettre au fil d'import. */
    private HqCredentialContext.Snapshot boundSnapshot() {
        return new HqCredentialContext.Snapshot(HqCredentialContext.current(), surveySolutions.currentWorkspace());
    }

    /**
     * Passe en revue le catalogue HQ et synchronise les versions dont les interviews ont changé
     * depuis la dernière synchronisation réussie.
     */
    @Scheduled(
            initialDelayString = "PT1M",
            fixedDelayString = "${survey-solutions.sync-interval:PT30M}")
    public void synchronizeChangedQuestionnaires() {
        for (HqApiUserPrincipal principal : activeHqUsers()) {
            HqCredentialContext.with(principal, this::synchronizeChangedQuestionnairesForUser);
        }
    }

    private void synchronizeChangedQuestionnairesForUser() {
        try {
            HqCredentialContext.Snapshot credentials = boundSnapshot();
            for (Questionnaire questionnaire : surveySolutions.getQuestionnaires()) {
                UUID questionnaireId = UUID.fromString(questionnaire.questionnaireId());
                long version = questionnaire.version();
                VersionKey key = new VersionKey(questionnaireId, version, credentials.workspace());
                String fingerprint = surveySolutions.getDataFingerprint(questionnaireId, version);
                Optional<SyncRun> lastSuccess =
                        repository.latestSuccessfulSync(questionnaireId, version, credentials.workspace());
                boolean unchanged = lastSuccess
                        .map(run -> fingerprint.equals(run.hqFingerprint()))
                        .orElse(false);
                // Une version sans interview n'est importée que pour effacer d'anciennes données.
                boolean nothingToImport = fingerprint.startsWith("0|") && lastSuccess.isEmpty();
                if (unchanged || nothingToImport || !pending.add(key)) {
                    continue;
                }
                worker.submit(() -> {
                    try {
                        HqCredentialContext.with(credentials,
                                () -> synchronize(questionnaireId, version, Trigger.SCHEDULED, fingerprint));
                    } finally {
                        pending.remove(key);
                    }
                });
            }
        } catch (com.surveysolutions.analytics.surveysolutions.NoWorkspaceException exception) {
            // Compte sans workspace : rien à synchroniser.
        } catch (RuntimeException exception) {
            LOG.warn("Revue planifiée du catalogue HQ impossible : {}", exception.getMessage());
        }
    }

    private List<HqApiUserPrincipal> activeHqUsers() {
        return sessionRegistry.getAllPrincipals().stream()
                .filter(HqApiUserPrincipal.class::isInstance)
                .map(HqApiUserPrincipal.class::cast)
                .filter(principal -> !sessionRegistry.getAllSessions(principal, false).isEmpty())
                .toList();
    }

    void synchronize(UUID questionnaireId, long version, Trigger trigger, String knownFingerprint) {
        String fingerprint = knownFingerprint;
        if (fingerprint == null) {
            try {
                fingerprint = surveySolutions.getDataFingerprint(questionnaireId, version);
            } catch (RuntimeException exception) {
                LOG.warn("Empreinte HQ indisponible pour {} v{} : {}",
                        questionnaireId, version, exception.getMessage());
            }
        }
        long syncId = repository.startSync(
                questionnaireId, version, surveySolutions.currentWorkspace(), trigger.name(), fingerprint);
        Path archive = null;
        try {
            Questionnaire questionnaire = surveySolutions.getQuestionnaires().stream()
                    .filter(q -> questionnaireId.toString().equalsIgnoreCase(q.questionnaireId())
                            && q.version() == version)
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Le questionnaire ou sa version n'existe pas dans HQ."));
            Map<String, String> questionTypes = new HashMap<>();
            surveySolutions.getQuestions(questionnaireId, version).forEach(question -> {
                if (question.variableName() != null) {
                    questionTypes.put(question.variableName(), question.type() == null ? "" : question.type());
                }
            });

            List<Assignment> assignments = surveySolutions.getAssignments(questionnaireId, version);
            refreshTeams();
            AnalyticsRepository.FieldMetadata metadata = fieldMetadata(questionnaireId, version);

            long jobId = exportClient.startTabularExport(questionnaireId, version);
            repository.recordExportJob(syncId, jobId);
            exportClient.awaitCompletion(jobId);
            archive = exportClient.download(jobId);

            Path file = archive;
            ImportCounts counts = repository.replaceVersion(questionnaireId, version, assignments, metadata, writer ->
                    parser.parse(file, questionTypes, questionnaire.variable(), writer));
            repository.finishSync(syncId, counts.interviews(), counts.units());
            LOG.info("Synchronisation {} v{} terminée : {} interview(s), {} unité(s).",
                    questionnaireId, version, counts.interviews(), counts.units());
            try {
                events.publishEvent(new VersionSynchronized(questionnaireId, version));
            } catch (RuntimeException exception) {
                LOG.warn("Traitement post-synchronisation {} v{} en échec : {}",
                        questionnaireId, version, exception.getMessage());
            }
        } catch (RuntimeException exception) {
            LOG.warn("Synchronisation {} v{} en échec : {}", questionnaireId, version, exception.getMessage());
            repository.failSync(syncId, exception.getMessage());
        } finally {
            if (archive != null) {
                try {
                    Files.deleteIfExists(archive);
                } catch (IOException ignored) {
                    // Fichier temporaire : le système le nettoiera.
                }
            }
        }
    }

    /**
     * Mode de collecte et rendez-vous (GraphQL HQ). Facultatifs : en cas d'échec, l'import continue
     * sans eux plutôt que d'échouer.
     */
    private AnalyticsRepository.FieldMetadata fieldMetadata(UUID questionnaireId, long version) {
        List<InterviewMetadata> interviews = List.of();
        List<AssignmentCalendar> calendars = List.of();
        try {
            interviews = surveySolutions.getInterviewMetadata(questionnaireId, version);
        } catch (RuntimeException exception) {
            LOG.warn("Métadonnées GraphQL des interviews indisponibles pour {} v{} : {}",
                    questionnaireId, version, exception.getMessage());
        }
        try {
            calendars = surveySolutions.getAssignmentCalendars(questionnaireId, version);
        } catch (RuntimeException exception) {
            LOG.warn("Rendez-vous des affectations indisponibles pour {} v{} : {}",
                    questionnaireId, version, exception.getMessage());
        }
        return new AnalyticsRepository.FieldMetadata(interviews, calendars);
    }

    /** Les équipes servent au regroupement par superviseur ; un échec n'empêche pas l'import. */
    private void refreshTeams() {
        try {
            repository.replaceTeamMembers(surveySolutions.getTeamMembers());
        } catch (RuntimeException exception) {
            LOG.warn("Composition des équipes indisponible, l'ancienne est conservée : {}",
                    exception.getMessage());
        }
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
