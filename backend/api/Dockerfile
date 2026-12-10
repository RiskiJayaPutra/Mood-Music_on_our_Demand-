# syntax=docker/dockerfile:1.7
# Multi-stage build for MOOD Cloud Run API v4.0 (JDK 17 + Ktor Netty)

FROM gradle:9.1.0-jdk17 AS builder
WORKDIR /workspace
COPY settings.gradle.kts build.gradle.kts ./
COPY src ./src
RUN gradle --no-daemon installDist

FROM eclipse-temurin:17-jre-jammy AS runtime
RUN useradd --system --uid 10001 --no-create-home moodapp
WORKDIR /app
COPY --from=builder /workspace/build/install/mood-backend-api/ /app/
USER moodapp

ENV PORT=8080
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -Djava.security.egd=file:/dev/./urandom"
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=3s --start-period=10s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8080/v1/health || exit 1

ENTRYPOINT ["/app/bin/mood-backend-api"]
