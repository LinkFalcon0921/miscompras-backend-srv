# ==============================================================================
# Stage 1: Builder (resolves GitHub Packages & builds fat JAR)
# GPR_USER and GPR_KEY exist ONLY in this build stage and never reach `runtime`.
# ==============================================================================
FROM eclipse-temurin:21-jdk-alpine AS builder

WORKDIR /workspace

ARG GPR_OWNER=flintcore
ARG GPR_USER
ARG GPR_KEY

ENV GPR_OWNER=${GPR_OWNER} \
    GPR_USER=${GPR_USER} \
    GPR_KEY=${GPR_KEY} \
    GRADLE_USER_HOME=/workspace/.gradle-cache

COPY gradlew ./
COPY gradle ./gradle
COPY build.gradle.kts settings.gradle.kts gradle.properties ./

RUN chmod +x ./gradlew

COPY src ./src

RUN ./gradlew --no-daemon buildFatJar -x test -x integrationTest

# ==============================================================================
# Stage 2: Runtime (minimal JRE, non-root user, no build credentials)
# ==============================================================================
FROM eclipse-temurin:21-jre-alpine AS runtime

RUN apk add --no-cache curl \
    && addgroup -S appgroup \
    && adduser -S appuser -G appgroup

WORKDIR /app

COPY --from=builder --chown=appuser:appgroup /workspace/build/libs/miscompras-backend-all.jar /app/app.jar

USER appuser

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD curl -fsS http://127.0.0.1:${PORT:-8080}/health/live || exit 1

ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
