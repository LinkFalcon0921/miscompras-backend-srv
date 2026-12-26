# syntax=docker/dockerfile:1.7

# ==============================================================================
# Stage 1: Builder — BuildKit Cache + BuildKit Secrets + Layered `installDist`
# Security rule (GEMINI.md §5): GitHub Packages credentials (`gpr_user`, `gpr_key`)
# are mounted ONLY via BuildKit secrets (`/run/secrets/*`) during Gradle RUN steps.
# Zero credentials in ARG, ENV, or image layers.
# ==============================================================================
FROM eclipse-temurin:21-jdk-alpine AS builder

WORKDIR /workspace

ARG GPR_OWNER=linkfalcon0921
ARG CORE_VERSION=""

# Step A: Copy Gradle wrapper, build-logic, and build metadata only
COPY gradlew ./
COPY gradle ./gradle
COPY build-logic ./build-logic
COPY settings.gradle.kts gradle.properties build.gradle.kts ./
COPY contracts/build.gradle.kts ./contracts/build.gradle.kts

RUN chmod +x ./gradlew

# Step B: Pre-warm dependency caches using BuildKit cache mounts + BuildKit secrets
RUN --mount=type=cache,target=/root/.gradle/caches \
    --mount=type=cache,target=/root/.gradle/wrapper \
    --mount=type=secret,id=gpr_user,required=false \
    --mount=type=secret,id=gpr_key,required=false \
    set -eu; \
    GPR_USER="$( [ -f /run/secrets/gpr_user ] && cat /run/secrets/gpr_user || true )"; \
    GPR_KEY="$( [ -f /run/secrets/gpr_key ] && cat /run/secrets/gpr_key || true )"; \
    export GPR_OWNER="${GPR_OWNER}" GPR_USER GPR_KEY CORE_VERSION="${CORE_VERSION}"; \
    ./gradlew --no-daemon \
      :dependencies --configuration runtimeClasspath \
      :contracts:dependencies --configuration runtimeClasspath

# Step C: Copy only main sources (tests/docs excluded by .dockerignore) & build installDist
COPY contracts/src/main ./contracts/src/main
COPY src/main ./src/main

RUN --mount=type=cache,target=/root/.gradle/caches \
    --mount=type=cache,target=/root/.gradle/wrapper \
    --mount=type=secret,id=gpr_user,required=false \
    --mount=type=secret,id=gpr_key,required=false \
    set -eu; \
    GPR_USER="$( [ -f /run/secrets/gpr_user ] && cat /run/secrets/gpr_user || true )"; \
    GPR_KEY="$( [ -f /run/secrets/gpr_key ] && cat /run/secrets/gpr_key || true )"; \
    export GPR_OWNER="${GPR_OWNER}" GPR_USER GPR_KEY CORE_VERSION="${CORE_VERSION}"; \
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
# Stage 2: Runtime — Minimal JRE 21 Alpine, non-root user, read-only app libs
# ==============================================================================
FROM eclipse-temurin:21-jre-alpine AS runtime

ARG IMAGE_VERSION="0.6.7"
ARG IMAGE_REVISION="dev"
ARG IMAGE_SOURCE="https://github.com/LinkFalcon0921/miscompras-backend-srv"

LABEL org.opencontainers.image.title="miscompras-backend-srv" \
      org.opencontainers.image.description="Zero-Knowledge E2EE stateless BFF for MisCompras (Ktor CIO)" \
      org.opencontainers.image.source="${IMAGE_SOURCE}" \
      org.opencontainers.image.version="${IMAGE_VERSION}" \
      org.opencontainers.image.revision="${IMAGE_REVISION}"

RUN apk add --no-cache curl \
    && addgroup -g 10001 -S appgroup \
    && adduser -u 10001 -S -G appgroup -H -D appuser \
    && mkdir -p /app/lib \
    && chown -R appuser:appgroup /app

WORKDIR /app

# Stable heavy dependency layer (~95% cache hit across deploys)
COPY --from=builder --chown=appuser:appgroup --chmod=0444 /dist/libs-deps/ /app/lib/

# Tiny application layer (< 1 MB — only layer rebuilt on Kotlin code edits)
COPY --from=builder --chown=appuser:appgroup --chmod=0444 /dist/libs-app/ /app/lib/

RUN chmod 0555 /app /app/lib

# Container-aware JVM flags tuned for low RAM (< 150 MB target); overridable in Dokploy/Compose
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"
ENV LOGBACK_CONFIG="logback.xml"

USER appuser

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD curl -fsS http://127.0.0.1:${PORT:-8080}/health/live || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -Dlogback.configurationFile=${LOGBACK_CONFIG:-logback.xml} -cp '/app/lib/*' com.miscompras.backend.ApplicationKt"]
