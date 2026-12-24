# syntax=docker/dockerfile:1.7
# M13: one Dockerfile for both Spring services, multi-stage.
#   docker build -f docker/service.Dockerfile --build-arg MODULE=recon-service -t recon-service .
#   docker build -f docker/service.Dockerfile --build-arg MODULE=ledger-service -t ledger-service .

# ── Stage 1: build the jar. Has the JDK and Maven; none of this ends up in the final image. ──────────────
FROM eclipse-temurin:21-jdk AS build
ARG MODULE
ARG MAVEN_OPTS=""
# Optional: a company/proxy CA certificate, passed as a build SECRET (never stored in a layer).
# Unused in CI; needed only where HTTPS is inspected by a proxy. keytool imports one certificate per file, so a
# bundle is split first.
RUN --mount=type=secret,id=ca,required=false \
    if [ -s /run/secrets/ca ]; then \
      cp /run/secrets/ca /usr/local/share/ca-certificates/build-ca.crt && update-ca-certificates >/dev/null && \
      csplit -s -z -f /tmp/ca- /run/secrets/ca '/-----BEGIN CERTIFICATE-----/' '{*}' && \
      for c in /tmp/ca-*; do keytool -importcert -noprompt -cacerts -storepass changeit -alias "$(basename $c)" -file "$c" >/dev/null; done; \
    fi
WORKDIR /src
COPY . .
# The Maven repository is a cache mount: kept between builds on this machine, but not in the image.
RUN --mount=type=cache,target=/root/.m2 \
    MAVEN_OPTS="$MAVEN_OPTS" ./mvnw -B -q -pl ${MODULE} -am package -DskipTests \
 && cp ${MODULE}/target/${MODULE}-*-SNAPSHOT.jar /app.jar \
 && java -Djarmode=tools -jar /app.jar extract --layers --launcher --destination /layers

# ── Stage 2: what runs. Only a JRE and the app, as a non-root user. ───────────────────────────────────────
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 app
WORKDIR /app
# The only folder the app may write to: recon keeps uploaded settlement files in ./data (Helm mounts /data instead).
RUN install -d -o app /app/data
# Layers from least to most often changed: a code change only rebuilds the last, small layer.
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
# A numeric user: Kubernetes runAsNonRoot can only verify a number is not 0 (root), not a name.
USER 10001
# Use up to 75% of the container's memory limit for the heap (the JVM reads the cgroup limit).
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
