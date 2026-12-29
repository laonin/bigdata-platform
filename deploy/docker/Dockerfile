# syntax=docker/dockerfile:1.6
# ==============================================================================
# BDP Multi-Stage Production Dockerfile (deploy/docker/Dockerfile)
# Build from repository root:
#   docker build -f deploy/docker/Dockerfile --target bdp-server -t bdp-server:2.0.0 .
#   docker build -f deploy/docker/Dockerfile --target bdp-backfill-worker -t bdp-backfill-worker:2.0.0 .
# ==============================================================================

# ------------------------------------------------------------------------------
# Stage 1: Frontend SPA Builder (Node 20 Alpine)
# ------------------------------------------------------------------------------
ARG KUBECTL_IMAGE=registry.k8s.io/kubectl:v1.32.3
ARG FLINK_CLI_IMAGE=flink:2.3.1-java17
FROM ${KUBECTL_IMAGE} AS kubectl-cli
FROM ${FLINK_CLI_IMAGE} AS flink-cli
FROM node:20-alpine AS ui-builder
WORKDIR /ui

COPY platform-ui/package*.json ./
RUN npm ci --no-audit --no-fund

COPY platform-ui/tsconfig*.json platform-ui/vite.config.* platform-ui/postcss.config.* platform-ui/tailwind.config.* platform-ui/index.html ./
COPY platform-ui/src/ ./src/
RUN npm run build

# ------------------------------------------------------------------------------
# Stage 2: Maven Control-Plane & Flink Dynamic Runtime Builder (JDK 17)
# ------------------------------------------------------------------------------
FROM maven:3.9.9-eclipse-temurin-17 AS maven-builder
WORKDIR /workspace

COPY pom.xml ./
COPY platform-common/pom.xml ./platform-common/
COPY platform-common/src/ ./platform-common/src/
COPY platform-cluster/pom.xml ./platform-cluster/
COPY platform-cluster/src/ ./platform-cluster/src/
COPY platform-datasource/pom.xml ./platform-datasource/
COPY platform-datasource/src/ ./platform-datasource/src/
COPY platform-job-ops/pom.xml ./platform-job-ops/
COPY platform-job-ops/src/ ./platform-job-ops/src/
COPY platform-feature-center/pom.xml ./platform-feature-center/
COPY platform-feature-center/src/ ./platform-feature-center/src/
COPY platform-data-explorer/pom.xml ./platform-data-explorer/
COPY platform-data-explorer/src/ ./platform-data-explorer/src/
COPY platform-offline-scheduler/pom.xml ./platform-offline-scheduler/
COPY platform-offline-scheduler/src/ ./platform-offline-scheduler/src/
COPY platform-server/pom.xml ./platform-server/
COPY platform-server/src/ ./platform-server/src/
COPY flink-dynamic-runtime/pom.xml ./flink-dynamic-runtime/
COPY flink-dynamic-runtime/src/ ./flink-dynamic-runtime/src/

# Embed compiled SPA static bundle into Spring Boot classpath static directory
COPY --from=ui-builder /ui/dist ./platform-server/src/main/resources/static/

RUN mvn -B -DskipTests clean package

# ------------------------------------------------------------------------------
# Stage 3: BDP Control-Plane Server Runtime (JRE 17 Non-Root)
# ------------------------------------------------------------------------------
FROM eclipse-temurin:17-jre-jammy AS bdp-server
COPY --from=kubectl-cli /bin/kubectl /usr/local/bin/kubectl
COPY --from=flink-cli --chown=10001:10001 /opt/flink /opt/flink
ENV FLINK_HOME=/opt/flink FLINK_LOG_DIR=/opt/bdp/logs HOME=/opt/bdp/work
RUN kubectl version --client=true && test -x /opt/flink/bin/flink

RUN groupadd --system --gid 10001 bdp \
    && useradd --system --uid 10001 --gid 10001 --home-dir /opt/bdp --shell /usr/sbin/nologin bdp \
    && mkdir -p /opt/bdp/lib /opt/bdp/conf /opt/bdp/logs /opt/bdp/work

COPY --from=maven-builder /workspace/platform-server/target/platform-server-*.jar /tmp/server-jars/
COPY --from=maven-builder /workspace/flink-dynamic-runtime/target/flink-dynamic-runtime-*.jar /tmp/runtime-jars/

RUN find /tmp/server-jars -maxdepth 1 -type f -name 'platform-server-*.jar' ! -name '*-sources.jar' ! -name '*.original' \
        -exec cp {} /opt/bdp/lib/platform-server.jar \; \
    && find /tmp/runtime-jars -maxdepth 1 -type f -name 'flink-dynamic-runtime-*.jar' ! -name '*-sources.jar' ! -name 'original-*' \
        -exec cp {} /opt/bdp/lib/flink-dynamic-runtime.jar \; \
    && rm -rf /tmp/server-jars /tmp/runtime-jars \
    && chown -R 10001:10001 /opt/bdp

ENV BDP_HOME=/opt/bdp \
    BDP_RUNTIME_JAR_PATH=/opt/bdp/lib/flink-dynamic-runtime.jar \
    BDP_SECURITY_DEV_MODE=false \
    BDP_BACKFILL_MODE=ISOLATED_WORKER \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -Dfile.encoding=UTF-8"

WORKDIR /opt/bdp
USER 10001:10001
EXPOSE 8080

HEALTHCHECK --interval=20s --timeout=5s --start-period=40s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8080/actuator/health || exit 1

ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS} -jar /opt/bdp/lib/platform-server.jar"]

# ------------------------------------------------------------------------------
# Stage 4: BDP Isolated Offline Backfill Worker Runtime (Python 3.11 Slim Non-Root)
# Strictly isolated: zero control-plane JARs, zero BDP_MASTER_KEY, mandatory TLS
# ------------------------------------------------------------------------------
FROM python:3.11-slim-bookworm AS bdp-backfill-worker

COPY offline-backfill-runner/requirements.txt /tmp/requirements.txt
COPY offline-backfill-runner/requirements-offline.txt /tmp/requirements-offline.txt

RUN groupadd --system --gid 10002 bdp-worker \
    && useradd --system --uid 10002 --gid 10002 --home-dir /opt/bdp-worker --shell /usr/sbin/nologin bdp-worker \
    && pip install --no-cache-dir -r /tmp/requirements-offline.txt \
    && mkdir -p /opt/bdp-worker/runner /etc/bdp-worker/tls

COPY --chown=10002:10002 offline-backfill-runner/backfill_runner.py /opt/bdp-worker/runner/backfill_runner.py
COPY --chown=10002:10002 offline-backfill-runner/worker_server.py /opt/bdp-worker/runner/worker_server.py

COPY --chown=10002:10002 offline-backfill-runner/offline_executor.py /opt/bdp-worker/runner/
COPY --chown=10002:10002 offline-backfill-runner/offline_dispatch.py /opt/bdp-worker/runner/
COPY --chown=10002:10002 offline-backfill-runner/offline_process.py /opt/bdp-worker/runner/
COPY --chown=10002:10002 offline-backfill-runner/offline_sql.py /opt/bdp-worker/runner/

RUN chmod 0555 /opt/bdp-worker/runner/offline_*.py /opt/bdp-worker/runner/backfill_runner.py /opt/bdp-worker/runner/worker_server.py \
    && chown -R 10002:10002 /opt/bdp-worker

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    BDP_SECURITY_DEV_MODE=false \
    BDP_WORKER_BIND_HOST=0.0.0.0 \
    BDP_WORKER_PORT=8443

WORKDIR /opt/bdp-worker
USER 10002:10002
EXPOSE 8443

ENTRYPOINT ["python3", "/opt/bdp-worker/runner/worker_server.py", "--require-tls"]
