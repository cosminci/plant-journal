FROM --platform=$BUILDPLATFORM eclipse-temurin:26-jdk-resolute@sha256:f42e54e2560dea931cbe805510687fae97e64938e1751bd4bff6eeb8ae6c4944 AS sbt
COPY project/build.properties /tmp/build.properties
RUN set -eu; \
    apt-get update -qq; \
    apt-get install -y --no-install-recommends curl; \
    version="$(sed -n 's/^sbt.version=//p' /tmp/build.properties)"; \
    curl -fsSL "https://github.com/sbt/sbt/releases/download/v${version}/sbt-${version}.tgz" | tar -xz -C /opt

FROM eclipse-temurin:26-jdk-resolute@sha256:f42e54e2560dea931cbe805510687fae97e64938e1751bd4bff6eeb8ae6c4944
COPY --from=sbt /opt/sbt /opt/sbt
ENV PATH=/opt/sbt/bin:$PATH
