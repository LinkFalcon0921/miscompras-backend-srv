# ==============================================================================
# Stage 1: Builder (resolves GitHub Packages & builds installDist distribution)
# GPR_OWNER, GPR_USER, GPR_KEY and CORE_VERSION exist ONLY in this build stage,
# are passed inline to the Gradle invocation (never in ENV), and never reach `runtime`.
# ==============================================================================
FROM eclipse-temurin:21-jdk-alpine AS builder

WORKDIR /workspace

ARG GPR_OWNER
ARG GPR_USER
ARG GPR_KEY
ARG CORE_VERSION=""

COPY gradlew ./
COPY gradle ./gradle
COPY build-logic ./build-logic
COPY build.gradle.kts settings.gradle.kts gradle.properties ./

RUN chmod +x ./gradlew

COPY src ./src

RUN GPR_OWNER="${GPR_OWNER}" \
    GPR_USER="${GPR_USER}" \
    GPR_KEY="${GPR_KEY}" \
    CORE_VERSION="${CORE_VERSION}" \
    ./gradlew --no-daemon installDist -x test -x integrationTest

# ==============================================================================
# Stage 2: Runtime (minimal JRE, non-root user, no build credentials)
# ==============================================================================
FROM eclipse-temurin:21-jre-alpine AS runtime

RUN apk add --no-cache curl \
    && addgroup -S appgroup \
    && adduser -S appuser -G appgroup

WORKDIR /app

COPY --from=builder --chown=appuser:appgroup /workspace/build/install/miscompras-backend-srv /app

USER appuser

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD curl -fsS http://127.0.0.1:${PORT:-8080}/health/live || exit 1

ENTRYPOINT ["/app/bin/miscompras-backend-srv"]
