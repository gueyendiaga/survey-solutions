FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /workspace
COPY pom.xml .
RUN mvn -q dependency:go-offline
COPY src ./src
RUN mvn -q test package

FROM eclipse-temurin:17-jre
WORKDIR /app
# Utilisateur sans privilèges ; curl sert au contrôle de santé.
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system analytics && useradd --system --gid analytics --home /app analytics
COPY --from=build /workspace/target/survey-analytics-api-0.1.0.jar app.jar
COPY docker/entrypoint.sh /app/entrypoint.sh
RUN chmod 0755 /app/entrypoint.sh
USER analytics
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -Duser.timezone=UTC"
EXPOSE 8081
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD curl -fsS http://localhost:8081/api/health || exit 1
ENTRYPOINT ["/app/entrypoint.sh"]
