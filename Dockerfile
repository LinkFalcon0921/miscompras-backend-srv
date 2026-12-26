# syntax=docker/dockerfile:1.7

# ==============================================================================
# Stage 1: Builder — BuildKit Cache + Layered `installDist` (JDK 21)
# Security rule (GEMINI.md §5): GPR_OWNER, GPR_USER, GPR_KEY and CORE_VERSION
# exist ONLY as ARG in this stage, are passed inline on RUN commands (never ENV),
# and never leak into the `runtime` image.
# ==============================================================================
FROM eclipse-temurin:21-jdk-alpine AS builder

WORKDIR /workspace

ARG GPR_OWNER=linkfalcon0921
ARG GPR_USER
ARG GPR_KEY
ARG CORE_VERSION=""

# Step A: Copy Gradle wrapper, build-logic, and build metadata only
COPY gradlew ./
COPY gradle ./gradle
COPY build-logic ./build-logic
COPY settings.gradle.kts gradle.properties build.gradle.kts ./
COPY contracts/build.gradle.kts ./contracts/build.gradle.kts

RUN chmod +x ./gradlew

# Step B: Pre-warm dependency caches using BuildKit cache mounts
RUN --mount=type=cache,target=/root/.gradle/caches \
    --mount=type=cache,target=/root/.gradle/wrapper \
    GPR_OWNER="${GPR_OWNER}" \
    GPR_USER="${GPR_USER}" \
    GPR_KEY="${GPR_KEY}" \
    CORE_VERSION="${CORE_VERSION}" \
    ./gradlew --no-daemon \
      :dependencies --configuration runtimeClasspath \
      :contracts:dependencies --configuration runtimeClasspath

# Step C: Copy only main sources (tests/docs excluded by .dockerignore) & build installDist
COPY contracts/src/main ./contracts/src/main
COPY src/main ./src/main

RUN --mount=type=cache,target=/root/.gradle/caches \
    --mount=type=cache,target=/root/.gradle/wrapper \
    GPR_OWNER="${GPR_OWNER}" \
    GPR_USER="${GPR_USER}" \
    GPR_KEY="${GPR_KEY}" \
    CORE_VERSION="${CORE_VERSION}" \
    ./gradlew :installDist --no-daemon -x test

# Step D: Split third-party/core JARs from small app JARs for fast layer caching
RUN set -eux; \
    mkdir -p /dist/libs-deps /dist/libs-app; \
    for jar in /workspace/build/install/miscompras-backend-srv/lib/*.jar; do \
        base="$(basename "$jar")"; \
        case "$base" in \
            miscompras-backend-srv*.jar|contracts-*.jar|contracts.jar) \
                cp "$jar" /dist/libs-app/ ;; \
            *) \
                cp "$jar" /dist/libs-deps/ ;; \
        esac; \
    done

# ==============================================================================
# Stage 2: Runtime — Minimal JRE 21 Alpine, non-root user, layered classpath
# ==============================================================================
FROM eclipse-temurin:21-jre-alpine AS runtime

RUN apk add --no-cache curl \
    && addgroup -g 10001 -S appgroup \
    && adduser -u 10001 -S -G appgroup -H -D appuser

WORKDIR /app

# Stable heavy dependency layer (~95% cache hit across deploys)
COPY --from=builder --chown=appuser:appgroup /dist/libs-deps/ /app/lib/

# Tiny application layer (< 1 MB — only layer rebuilt on Kotlin code edits)
COPY --from=builder --chown=appuser:appgroup /dist/libs-app/ /app/lib/

# Container-aware JVM flags tuned for low RAM (< 150 MB target); overridable in Dokploy/Compose
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"
ENV LOGBACK_CONFIG="logback.xml"

USER appuser

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD curl -fsS http://127.0.0.1:${PORT:-8080}/health/live || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -Dlogback.configurationFile=${LOGBACK_CONFIG:-logback.xml} -cp '/app/lib/*' com.miscompras.backend.ApplicationKt"]
