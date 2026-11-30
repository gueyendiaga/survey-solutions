package com.surveysolutions.analytics.surveysolutions;

import static com.surveysolutions.analytics.surveysolutions.SurveySolutionsDtos.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class SurveySolutionsService {
    private static final int QUESTIONNAIRE_PAGE_SIZE = 40;
    private static final int INTERVIEW_PAGE_SIZE = 100;
    private static final int MAX_PAGES = 1000;

    private static final int WORKSPACE_PAGE_SIZE = 100;
    /** Versions de questionnaire gardées en cache (leur structure ne change jamais dans HQ). */
    private static final int STRUCTURE_CACHE_SIZE = 64;

    private final SurveySolutionsClientFactory clients;
    private final RestClient testClient;
    private final Map<String, List<Question>> questionsCache = lruCache();
    private final Map<String, List<String>> identifyingCache = lruCache();

    @Autowired
    public SurveySolutionsService(SurveySolutionsClientFactory clients) {
        this.clients = clients;
        this.testClient = null;
    }

    SurveySolutionsService(RestClient testClient) {
        this.clients = null;
        this.testClient = testClient;
    }

    public List<Questionnaire> getQuestionnaires() {
        RestClient client = currentClient();
        List<Questionnaire> questionnaires = new ArrayList<>();
        int offset = 1;
        int totalCount;
        int pages = 0;
        do {
            int currentOffset = offset;
            QuestionnairePage page = client.get()
                    .uri(uri -> uri.path("/api/v1/questionnaires")
                            .queryParam("limit", QUESTIONNAIRE_PAGE_SIZE)
                            .queryParam("offset", currentOffset)
                            .build())
                    .retrieve()
                    .body(QuestionnairePage.class);
            if (page == null || page.questionnaires() == null) {
                throw new IllegalStateException("HQ a renvoyé un catalogue de questionnaires vide ou invalide.");
            }
            questionnaires.addAll(page.questionnaires());
            totalCount = page.totalCount();
            offset++;
            pages++;
            ensurePaginationProgress(questionnaires.size(), totalCount, page.questionnaires().size(), pages);
        } while (questionnaires.size() < totalCount);
        return List.copyOf(questionnaires);
    }

    /**
     * Vérifie les identifiants fournis par un utilisateur sur une route HQ réservée à l'API.
     * Les identifiants sont retenus dans le principal de session pour les appels HQ ultérieurs.
     */
    /** Résultat de la vérification d'un compte auprès de l'API HQ. */
    public enum ApiUserCheck {
        /** Compte API user valide pour le workspace configuré. */
        VALID,
        /** HQ refuse les identifiants (401). */
        INVALID_CREDENTIALS,
        /** Identifiants reconnus, mais sans accès à ce workspace ou sans rôle API (403). */
        ACCESS_DENIED
    }

    /** Résultat de la lecture des workspaces d'un compte. */
    public record WorkspaceListing(ApiUserCheck check, boolean supported, List<HqWorkspace> workspaces) {}

    /**
     * Workspaces actifs accessibles au compte. La route racine est essayée d'abord ; si HQ la
     * refuse (elle pointe sur le workspace par défaut), la route du workspace de repli est essayée.
     * {@code supported = false} : HQ sans gestion des workspaces (route absente).
     */
    public WorkspaceListing listWorkspaces(String username, String password, String fallbackWorkspace) {
        RestClient client = rootClientFor(username, password);
        WorkspaceListing listing = listWorkspaces(client, "");
        if (listing.check() == ApiUserCheck.ACCESS_DENIED
                && fallbackWorkspace != null && !fallbackWorkspace.isBlank()) {
            WorkspaceListing fallback = listWorkspaces(client, fallbackWorkspace.trim());
            if (fallback.supported()) {
                return fallback;
            }
        }
        return listing;
    }

    private WorkspaceListing listWorkspaces(RestClient client, String workspace) {
        Map<String, HqWorkspace> workspaces = new java.util.LinkedHashMap<>();
        int pages = 0;
        try {
            int totalCount;
            do {
                int offset = workspaces.size();
                WorkspacePage page = client.get()
                        .uri(uri -> uri.path(inWorkspace(workspace, "/api/v1/workspaces"))
                                .queryParam("offset", offset)
                                .queryParam("limit", WORKSPACE_PAGE_SIZE)
                                .build())
                        .retrieve()
                        .body(WorkspacePage.class);
                if (page == null || page.workspaces() == null) {
                    throw new IllegalStateException("HQ a renvoyé une liste de workspaces invalide.");
                }
                int before = workspaces.size();
                page.workspaces().forEach(item -> {
                    if (item.name() != null && !item.name().isBlank()) {
                        workspaces.putIfAbsent(item.name(), item);
                    }
                });
                totalCount = page.totalCount();
                pages++;
                // Arrêt si HQ ne renvoie plus rien de nouveau (pagination ignorée ou terminée).
                if (workspaces.size() == before || pages >= MAX_PAGES) {
                    break;
                }
            } while (workspaces.size() < totalCount);
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == HttpStatus.UNAUTHORIZED.value()) {
                return new WorkspaceListing(ApiUserCheck.INVALID_CREDENTIALS, true, List.of());
            }
            if (status == HttpStatus.FORBIDDEN.value()) {
                return new WorkspaceListing(ApiUserCheck.ACCESS_DENIED, true, List.of());
            }
            if (status == HttpStatus.NOT_FOUND.value()) {
                return new WorkspaceListing(ApiUserCheck.VALID, false, List.of());
            }
            throw exception;
        }
        return new WorkspaceListing(ApiUserCheck.VALID, true, workspaces.values().stream()
                .filter(item -> item.disabledAtUtc() == null || item.disabledAtUtc().isBlank())
                .toList());
    }

    /** Vérifie le compte sur un workspace précis (rôle API et accès au workspace). */
    public ApiUserCheck checkApiUser(String username, String password, String workspace) {
        return checkApiUser(rootClientFor(username, password), inWorkspace(workspace, "/api/v1/questionnaires"));
    }

    public ApiUserCheck checkApiUser(String username, String password) {
        return checkApiUser(clientFor(username, password), "/api/v1/questionnaires");
    }

    /** Workspace des appels HQ en cours (vide pour un client de test). */
    public String currentWorkspace() {
        return clients == null ? "" : clients.currentWorkspace();
    }

    private ApiUserCheck checkApiUser(RestClient client, String path) {
        try {
            QuestionnairePage page = client
                    .get()
                    .uri(uri -> uri.path(path)
                            .queryParam("limit", 1)
                            .queryParam("offset", 1)
                            .build())
                    .retrieve()
                    .body(QuestionnairePage.class);
            if (page == null || page.questionnaires() == null) {
                throw new IllegalStateException("HQ a renvoyé un catalogue de questionnaires vide ou invalide.");
            }
            return ApiUserCheck.VALID;
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().value() == HttpStatus.UNAUTHORIZED.value()) {
                return ApiUserCheck.INVALID_CREDENTIALS;
            }
            if (exception.getStatusCode().value() == HttpStatus.FORBIDDEN.value()) {
                return ApiUserCheck.ACCESS_DENIED;
            }
            throw exception;
        }
    }

    public List<Interview> getInterviews(UUID questionnaireId, Long version) {
        RestClient client = currentClient();
        List<Interview> interviews = new ArrayList<>();
        int pageNumber = 1;
        int totalCount;
        int pages = 0;
        do {
            int currentPage = pageNumber;
            InterviewPage page = client.get()
                    .uri(uri -> {
                        var builder = uri.path("/api/v1/interviews")
                                .queryParam("pageSize", INTERVIEW_PAGE_SIZE)
                                .queryParam("page", currentPage);
                        if (questionnaireId != null) {
                            builder.queryParam("questionnaireId", questionnaireId);
                        }
                        if (version != null) {
                            builder.queryParam("questionnaireVersion", version);
                        }
                        return builder.build();
                    })
                    .retrieve()
                    .body(InterviewPage.class);
            if (page == null || page.interviews() == null) {
                throw new IllegalStateException("HQ a renvoyé une page d'interviews vide ou invalide.");
            }
            interviews.addAll(page.interviews());
            totalCount = page.totalCount();
            pageNumber++;
            pages++;
            ensurePaginationProgress(interviews.size(), totalCount, page.interviews().size(), pages);
        } while (interviews.size() < totalCount);
        return List.copyOf(interviews);
    }

    public int getSupervisorCount() {
        RestClient client = currentClient();
        UserPage page = client.get()
                .uri(uri -> uri.path("/api/v1/supervisors")
                        .queryParam("limit", 1)
                        .queryParam("offset", 1)
                        .build())
                .retrieve()
                .body(UserPage.class);
        if (page == null) {
            throw new IllegalStateException("HQ a renvoyé une liste de superviseurs invalide.");
        }
        return page.totalCount();
    }

    /**
     * Affectations actives (non archivées) d'une version, toutes pages confondues. Contrairement
     * aux autres listes HQ, Offset est ici le nombre de lignes à sauter (base 0).
     */
    public List<Assignment> getAssignments(UUID questionnaireId, long version) {
        RestClient client = currentClient();
        Map<Integer, Assignment> assignments = new java.util.LinkedHashMap<>();
        int totalCount;
        int pages = 0;
        do {
            int currentOffset = assignments.size();
            AssignmentPage response = client.get()
                    .uri(uri -> uri.path("/api/v1/assignments")
                            .queryParam("QuestionnaireId", questionnaireId + "$" + version)
                            .queryParam("ShowArchive", false)
                            .queryParam("Limit", QUESTIONNAIRE_PAGE_SIZE)
                            .queryParam("Offset", currentOffset)
                            .build())
                    .retrieve()
                    .body(AssignmentPage.class);
            if (response == null || response.assignments() == null) {
                throw new IllegalStateException("HQ a renvoyé une liste d'affectations invalide.");
            }
            int before = assignments.size();
            response.assignments().forEach(assignment -> assignments.putIfAbsent(assignment.id(), assignment));
            totalCount = response.totalCount();
            pages++;
            ensurePaginationProgress(assignments.size(), totalCount, assignments.size() - before, pages);
        } while (assignments.size() < totalCount);
        return List.copyOf(assignments.values());
    }

    /** Composition des équipes : nom d'enquêteur → nom de son superviseur. */
    public Map<String, String> getTeams() {
        Map<String, String> teams = new java.util.LinkedHashMap<>();
        for (User supervisor : getUsers("/api/v1/supervisors")) {
            for (User interviewer : getUsers(supervisorInterviewersPath(supervisor))) {
                if (interviewer.userName() != null) {
                    teams.put(interviewer.userName(), supervisor.userName());
                }
            }
        }
        return Map.copyOf(teams);
    }

    /** Enquêteurs des équipes, avec l'état de leur compte (verrouillé) et de leur tablette. */
    public List<TeamMember> getTeamMembers() {
        Map<String, TeamMember> members = new java.util.LinkedHashMap<>();
        for (User supervisor : getUsers("/api/v1/supervisors")) {
            for (User interviewer : getUsers(supervisorInterviewersPath(supervisor))) {
                if (interviewer.userName() != null) {
                    members.put(interviewer.userName(), new TeamMember(
                            interviewer.userName(),
                            supervisor.userName(),
                            Boolean.TRUE.equals(interviewer.isLocked()),
                            interviewer.deviceId() == null ? Boolean.FALSE : !interviewer.deviceId().isBlank()));
                }
            }
        }
        return List.copyOf(members.values());
    }

    private static final int GRAPHQL_PAGE_SIZE = 100;

    /** Mode de collecte, réception par l'enquêteur et rendez-vous de chaque interview (GraphQL). */
    public List<InterviewMetadata> getInterviewMetadata(UUID questionnaireId, long version) {
        String query = """
                query($questionnaireId: UUID!, $version: Long!, $skip: Int!, $take: Int!) {
                  interviews(skip: $skip, take: $take, where: {
                    questionnaireId: { eq: $questionnaireId },
                    questionnaireVersion: { eq: $version } },
                    order: [{ key: ASC }]) {
                    filteredCount
                    nodes {
                      key interviewMode receivedByInterviewerAtUtc responsibleName
                      calendarEvent { startUtc isCompleted comment }
                    }
                  }
                }""";
        List<InterviewMetadata> result = new ArrayList<>();
        long total;
        int pages = 0;
        do {
            JsonNode interviews = graphql(query, Map.of(
                    "questionnaireId", questionnaireId.toString(), "version", version,
                    "skip", result.size(), "take", GRAPHQL_PAGE_SIZE)).path("interviews");
            total = interviews.path("filteredCount").asLong();
            int before = result.size();
            for (JsonNode node : interviews.path("nodes")) {
                result.add(new InterviewMetadata(
                        text(node, "key"),
                        text(node, "interviewMode"),
                        HqDates.parse(text(node, "receivedByInterviewerAtUtc")),
                        text(node, "responsibleName"),
                        calendar(node.path("calendarEvent"))));
            }
            pages++;
            ensurePaginationProgress(result.size(), (int) total, result.size() - before, pages);
        } while (result.size() < total);
        return result;
    }

    /** Rendez-vous posés sur les affectations d'une version (GraphQL). */
    public List<AssignmentCalendar> getAssignmentCalendars(UUID questionnaireId, long version) {
        String query = """
                query($questionnaireId: UUID!, $version: Long!, $skip: Int!, $take: Int!) {
                  assignments(skip: $skip, take: $take, where: {
                    questionnaireId: { id: { eq: $questionnaireId }, version: { eq: $version } },
                    archived: { eq: false } }) {
                    filteredCount
                    nodes { id calendarEvent { startUtc isCompleted comment } }
                  }
                }""";
        List<AssignmentCalendar> result = new ArrayList<>();
        int seen = 0;
        long total;
        int pages = 0;
        do {
            JsonNode assignments = graphql(query, Map.of(
                    "questionnaireId", questionnaireId.toString(), "version", version,
                    "skip", seen, "take", GRAPHQL_PAGE_SIZE)).path("assignments");
            total = assignments.path("filteredCount").asLong();
            int before = seen;
            for (JsonNode node : assignments.path("nodes")) {
                seen++;
                CalendarEntry calendar = calendar(node.path("calendarEvent"));
                if (calendar != null && node.path("id").canConvertToInt()) {
                    result.add(new AssignmentCalendar(node.path("id").asInt(), calendar));
                }
            }
            pages++;
            ensurePaginationProgress(seen, (int) total, seen - before, pages);
        } while (seen < total);
        return result;
    }

    /** Variables des questions d'identification (région, commune, zone…), dans l'ordre du questionnaire. */
    public List<String> getIdentifyingVariables(UUID questionnaireId, long version) {
        String key = structureKey(questionnaireId, version);
        List<String> cached = identifyingCache.get(key);
        if (cached != null) {
            return cached;
        }
        List<String> variables = loadIdentifyingVariables(questionnaireId, version);
        identifyingCache.put(key, variables);
        return variables;
    }

    private List<String> loadIdentifyingVariables(UUID questionnaireId, long version) {
        JsonNode items = graphql("""
                query($id: UUID!, $version: Long!) {
                  questionnaireItems(id: $id, version: $version) { variable identifying entityType }
                }""", Map.of("id", questionnaireId.toString(), "version", version)).path("questionnaireItems");
        List<String> variables = new ArrayList<>();
        for (JsonNode item : items) {
            if (item.path("identifying").asBoolean(false) && !text(item, "variable").isEmpty()) {
                variables.add(text(item, "variable"));
            }
        }
        return List.copyOf(variables);
    }

    private JsonNode graphql(String query, Map<String, Object> variables) {
        JsonNode response = currentClient().post()
                .uri("/graphql")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("query", query, "variables", variables))
                .retrieve()
                .body(JsonNode.class);
        if (response == null || response.has("errors") || !response.has("data")) {
            String detail = response == null ? "" : response.path("errors").path(0).path("message").asText("");
            throw new IllegalStateException("HQ GraphQL a renvoyé une erreur" + (detail.isEmpty() ? "." : " : " + detail));
        }
        return response.path("data");
    }

    private static CalendarEntry calendar(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        java.time.Instant start = HqDates.parse(text(node, "startUtc"));
        if (start == null) {
            return null;
        }
        String comment = text(node, "comment");
        return new CalendarEntry(start, node.path("isCompleted").asBoolean(false), comment.isEmpty() ? null : comment);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText("");
    }

    public List<User> getReviewInterviewers() {
        Map<String, User> interviewers = new java.util.LinkedHashMap<>();
        for (User supervisor : getUsers("/api/v1/supervisors")) {
            for (User interviewer : getUsers(supervisorInterviewersPath(supervisor))) {
                if (interviewer.userId() != null && interviewer.userName() != null) {
                    interviewers.putIfAbsent(interviewer.userId(), interviewer);
                }
            }
        }
        return List.copyOf(interviewers.values());
    }

    private String supervisorInterviewersPath(User supervisor) {
        return "/api/v1/supervisors/" + supervisor.userId() + "/interviewers";
    }

    private List<User> getUsers(String path) {
        RestClient client = currentClient();
        List<User> users = new ArrayList<>();
        int page = 1;
        int totalCount;
        int pages = 0;
        do {
            int currentPage = page;
            UserPage response = client.get()
                    .uri(uri -> uri.path(path)
                            .queryParam("limit", QUESTIONNAIRE_PAGE_SIZE)
                            .queryParam("offset", currentPage)
                            .build())
                    .retrieve()
                    .body(UserPage.class);
            if (response == null || response.users() == null) {
                throw new IllegalStateException("HQ a renvoyé une liste d'utilisateurs invalide.");
            }
            users.addAll(response.users());
            totalCount = response.totalCount();
            page++;
            pages++;
            ensurePaginationProgress(users.size(), totalCount, response.users().size(), pages);
        } while (users.size() < totalCount);
        return users;
    }

    /**
     * Questions d'une version. La structure d'une version publiée dans HQ ne change pas : elle est
     * gardée en cache par workspace, ce qui évite deux appels HQ (dont le document complet) à
     * chaque affichage.
     */
    public List<Question> getQuestions(UUID questionnaireId, long version) {
        String key = structureKey(questionnaireId, version);
        List<Question> cached = questionsCache.get(key);
        if (cached != null) {
            return cached;
        }
        List<Question> questions = loadQuestions(questionnaireId, version);
        questionsCache.put(key, questions);
        return questions;
    }

    private List<Question> loadQuestions(UUID questionnaireId, long version) {
        RestClient client = currentClient();
        Question[] questions = client.get()
                .uri(uri -> uri.path("/api/v1/statistics/questions")
                        .queryParam("questionnaireId", questionnaireId)
                        .queryParam("version", version)
                        .build())
                .retrieve()
                .body(Question[].class);
        if (questions == null) {
            throw new IllegalStateException("HQ a renvoyé une liste de questions invalide.");
        }
        JsonNode document = client.get()
                .uri("/api/v1/questionnaires/{id}/{version}/document", questionnaireId, version)
                .retrieve()
                .body(JsonNode.class);
        if (document == null || document.isNull()) {
            throw new IllegalStateException("HQ a renvoyé un document de questionnaire invalide.");
        }
        List<Question> documentQuestions = new ArrayList<>();
        collectDocumentQuestions(document, List.of(), List.of(), documentQuestions);
        if (questions.length == 0) {
            return List.copyOf(documentQuestions);
        }

        Map<String, List<String>> rosterTitlesByQuestionId = documentQuestions.stream()
                .filter(question -> question.id() != null
                        && !question.id().isBlank()
                        && !question.rosterTitleQuestionIds().isEmpty())
                .collect(java.util.stream.Collectors.toMap(
                        Question::id,
                        Question::rosterTitleQuestionIds,
                        (first, ignored) -> first));
        return java.util.Arrays.stream(questions)
                .map(question -> new Question(
                        question.id(),
                        question.variableName(),
                        question.questionText(),
                        question.label(),
                        question.type(),
                        question.breadcrumbs(),
                        question.answers(),
                        rosterTitlesByQuestionId.getOrDefault(question.id(), List.of())))
                .toList();
    }

    private void collectDocumentQuestions(
            JsonNode node,
            List<String> breadcrumbs,
            List<String> rosterTitleQuestionIds,
            List<Question> questions) {
        if (node.isArray()) {
            node.forEach(child -> collectDocumentQuestions(child, breadcrumbs, rosterTitleQuestionIds, questions));
            return;
        }
        if (!node.isObject()) {
            return;
        }

        List<String> childRosterTitleQuestionIds = rosterTitleQuestionIds;
        if (node.path("$type").asText().endsWith("Group") && node.path("IsRoster").asBoolean()) {
            childRosterTitleQuestionIds = new ArrayList<>(rosterTitleQuestionIds);
            JsonNode rosterTitleQuestionId = node.get("RosterTitleQuestionId");
            childRosterTitleQuestionIds.add(
                    rosterTitleQuestionId != null && !rosterTitleQuestionId.isNull()
                            ? rosterTitleQuestionId.asText()
                            : "");
        }

        JsonNode variable = node.get("VariableName");
        JsonNode text = node.get("QuestionText");
        if (variable != null && variable.isTextual()
                && !variable.asText().isBlank()
                && text != null && text.isTextual()) {
            questions.add(documentQuestion(
                    node, breadcrumbs, variable.asText(), text.asText(), childRosterTitleQuestionIds));
        }

        List<String> childBreadcrumbs = breadcrumbs;
        JsonNode children = node.get("Children");
        JsonNode title = node.get("Title");
        if (children != null && children.isArray()
                && !children.isEmpty() && title != null && title.isTextual()
                && !title.asText().isBlank()
                && !node.path("$type").asText().endsWith("QuestionnaireDocument")) {
            childBreadcrumbs = new ArrayList<>(breadcrumbs);
            childBreadcrumbs.add(title.asText());
        }
        if (children != null) {
            collectDocumentQuestions(children, childBreadcrumbs, childRosterTitleQuestionIds, questions);
        }
    }

    private Question documentQuestion(
            JsonNode node,
            List<String> breadcrumbs,
            String variableName,
            String questionText,
            List<String> rosterTitleQuestionIds) {
        List<QuestionOption> answers = new ArrayList<>();
        JsonNode answerNodes = node.get("Answers");
        if (answerNodes != null && answerNodes.isArray()) {
            answerNodes.forEach(answer -> {
                JsonNode answerText = answer.get("AnswerText");
                JsonNode value = answer.get("AnswerValue");
                Integer code = optionCode(answer.get("AnswerCode"), value);
                if (code != null && answerText != null && answerText.isTextual()) {
                    answers.add(new QuestionOption(
                            code,
                            answerText.asText(),
                            value == null || value.isNull() ? null : value.asText()));
                }
            });
        }

        String questionType = questionType(node);
        return new Question(
                node.path("PublicKey").asText(""),
                variableName,
                questionText,
                node.path("VariableLabel").asText(""),
                questionType,
                List.copyOf(breadcrumbs),
                List.copyOf(answers),
                List.copyOf(rosterTitleQuestionIds));
    }

    /**
     * Le document HQ ne renseigne pas toujours AnswerCode (par exemple pour les options ajoutées
     * après la première) : AnswerValue porte alors le code de la modalité.
     */
    private Integer optionCode(JsonNode code, JsonNode value) {
        if (code != null && code.canConvertToInt()) {
            return code.asInt();
        }
        if (value != null && value.isTextual()) {
            try {
                return new java.math.BigDecimal(value.asText().trim()).intValueExact();
            } catch (NumberFormatException | ArithmeticException ignored) {
                return null;
            }
        }
        return value != null && value.canConvertToInt() ? value.asInt() : null;
    }

    /**
     * Empreinte des données d'une version (nombre d'interviews et dernière modification), lue en
     * une requête GraphQL. Si elle n'a pas changé depuis la dernière synchronisation, l'export
     * HQ n'est pas relancé.
     */
    public String getDataFingerprint(UUID questionnaireId, long version) {
        RestClient client = currentClient();
        String query = """
                query($questionnaireId: UUID!, $version: Long!) {
                  interviews(take: 1, where: {
                    questionnaireId: { eq: $questionnaireId },
                    questionnaireVersion: { eq: $version } },
                    order: [{ updateDateUtc: DESC }]) {
                    filteredCount
                    nodes { updateDateUtc }
                  }
                }""";
        JsonNode response = client.post()
                .uri("/graphql")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("query", query, "variables", Map.of(
                        "questionnaireId", questionnaireId.toString(),
                        "version", version)))
                .retrieve()
                .body(JsonNode.class);
        if (response == null || response.has("errors")) {
            throw new IllegalStateException("HQ GraphQL n'a pas renvoyé l'état des interviews.");
        }
        JsonNode interviews = response.path("data").path("interviews");
        if (!interviews.has("filteredCount")) {
            throw new IllegalStateException("HQ GraphQL a renvoyé un état d'interviews invalide.");
        }
        return interviews.path("filteredCount").asLong() + "|"
                + interviews.path("nodes").path(0).path("updateDateUtc").asText("");
    }

    private String questionType(JsonNode node) {
        JsonNode type = node.get("QuestionType");
        if (type != null && type.canConvertToInt()) {
            return switch (type.asInt()) {
                case 0 -> "SingleOption";
                case 3 -> "MultyOption";
                case 4 -> "Numeric";
                case 5 -> "DateTime";
                case 6 -> "GPS";
                case 7 -> "Text";
                case 9 -> "TextList";
                case 10 -> "QRBarcode";
                case 11 -> "Multimedia";
                case 12 -> "Area";
                case 13 -> "Audio";
                default -> "Unsupported";
            };
        }

        String documentType = node.path("$type").asText();
        if (documentType.endsWith("GpsCoordinateQuestion")) {
            return "GPS";
        }
        if (documentType.endsWith("NumericQuestion")) {
            return "Numeric";
        }
        if (documentType.endsWith("DateTimeQuestion")) {
            return "DateTime";
        }
        if (documentType.endsWith("TextQuestion")) {
            return "Text";
        }
        if (documentType.endsWith("SingleQuestion") && !node.path("Answers").isEmpty()) {
            return "SingleOption";
        }
        return "Unsupported";
    }

    public InterviewDetails getInterviewDetails(UUID interviewId) {
        RestClient client = currentClient();
        InterviewDetails details = client.get()
                .uri("/api/v1/interviews/{id}", interviewId)
                .retrieve()
                .body(InterviewDetails.class);
        if (details == null || details.answers() == null) {
            throw new IllegalStateException("HQ a renvoyé les réponses d'interview dans un format invalide.");
        }
        return details;
    }

    public InterviewHistory getInterviewHistory(UUID interviewId) {
        InterviewHistory history = currentClient().get()
                .uri("/api/v1/interviews/{id}/history", interviewId)
                .retrieve()
                .body(InterviewHistory.class);
        if (history == null || history.records() == null) {
            throw new IllegalStateException("HQ a renvoyé un historique d’interview invalide.");
        }
        return history;
    }

    public InterviewStatistics getInterviewStatistics(UUID interviewId) {
        InterviewStatistics statistics = currentClient().get()
                .uri("/api/v1/interviews/{id}/stats", interviewId)
                .retrieve()
                .body(InterviewStatistics.class);
        if (statistics == null) {
            throw new IllegalStateException("HQ a renvoyé des statistiques d’interview invalides.");
        }
        return statistics;
    }

    public void addInterviewComment(
            UUID interviewId,
            String variable,
            List<Integer> rosterVector,
            String comment) {
        if (variable == null || variable.isBlank() || comment == null || comment.isBlank()) {
            throw new IllegalArgumentException("La variable et le commentaire sont obligatoires.");
        }
        if (comment.length() > 2_000) {
            throw new IllegalArgumentException("Le commentaire ne peut pas dépasser 2000 caractères.");
        }
        currentClient().post()
                .uri(uri -> {
                    var builder = uri.path("/api/v1/interviews/{id}/comment-by-variable/{variable}")
                            .queryParam("comment", comment.trim());
                    if (rosterVector != null && !rosterVector.isEmpty()) {
                        builder.queryParam("rosterVector", rosterVector.toArray());
                    }
                    return builder.build(interviewId, variable);
                })
                .retrieve()
                .toBodilessEntity();
    }

    public InterviewTranscript getInterviewTranscript(UUID interviewId) {
        RestClient client = currentClient();
        ResponseEntity<byte[]> response = client.get()
                .uri("/api/v1/interviews/{id}/pdf", interviewId)
                .accept(MediaType.APPLICATION_PDF)
                .retrieve()
                .toEntity(byte[].class);
        byte[] content = response.getBody();
        if (content == null || content.length == 0) {
            throw new IllegalStateException("HQ a renvoyé une transcription PDF vide.");
        }

        String filename = response.getHeaders().getContentDisposition().getFilename();
        if (filename == null || filename.isBlank()) {
            filename = "interview-" + interviewId + ".pdf";
        }
        return new InterviewTranscript(filename, content);
    }

    public void approveInterviewAsHeadquarters(UUID interviewId, String comment) {
        patchInterviewAction(interviewId, "hqapprove", comment, null);
    }

    public void rejectInterviewAsHeadquarters(UUID interviewId, String comment, UUID responsibleId) {
        patchInterviewAction(interviewId, "hqreject", comment, responsibleId);
    }

    public void unapproveInterviewAsHeadquarters(UUID interviewId, String comment) {
        patchInterviewAction(interviewId, "hqunapprove", comment, null);
    }

    private void patchInterviewAction(
            UUID interviewId,
            String action,
            String comment,
            UUID responsibleId) {
        currentClient().patch()
                .uri(uri -> {
                    var builder = uri.path("/api/v1/interviews/{id}/" + action);
                    if (comment != null && !comment.isBlank()) {
                        builder.queryParam("comment", comment);
                    }
                    if (responsibleId != null) {
                        builder.queryParam("responsibleId", responsibleId);
                    }
                    return builder.build(interviewId);
                })
                .retrieve()
                .toBodilessEntity();
    }

    private void ensurePaginationProgress(
            int received,
            int totalCount,
            int pageSize,
            int pages) {
        if (totalCount < 0 || pageSize == 0 && received < totalCount) {
            throw new IllegalStateException("La pagination HQ n'a pas permis de récupérer toutes les données.");
        }
        if (pages >= MAX_PAGES && received < totalCount) {
            throw new IllegalStateException("La pagination HQ dépasse la limite de sécurité de 1000 pages.");
        }
    }

    private RestClient currentClient() {
        return clients == null ? testClient : clients.currentUserClient();
    }

    private String structureKey(UUID questionnaireId, long version) {
        return currentWorkspace() + "|" + questionnaireId.toString().toLowerCase() + "|" + version;
    }

    private static <T> Map<String, T> lruCache() {
        return java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, T> eldest) {
                return size() > STRUCTURE_CACHE_SIZE;
            }
        });
    }

    private static String inWorkspace(String workspace, String path) {
        return workspace == null || workspace.isBlank() ? path : "/" + workspace.trim() + path;
    }

    /** Client sur la racine du HQ (sans workspace), pour des chemins déjà préfixés. */
    private RestClient rootClientFor(String username, String password) {
        return clients == null
                ? testClient.mutate().defaultHeaders(headers -> headers.setBasicAuth(username, password)).build()
                : clients.forCredentials(username, password, "");
    }

    private RestClient clientFor(String username, String password) {
        return clients == null
                ? testClient.mutate().defaultHeaders(headers -> headers.setBasicAuth(username, password)).build()
                : clients.forCredentials(username, password);
    }

    public record InterviewTranscript(String filename, byte[] content) {}
}
