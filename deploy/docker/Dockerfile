# syntax=docker/dockerfile:1.7
#
# One image recipe for every PayLink application (ADR 006). It packages the Spring Boot jar Maven
# has already built and tested; it never runs Maven. The build context is the module's target/
# directory (see Dockerfile.dockerignore), so the context is one jar:
#
#   docker build -f deploy/docker/Dockerfile --build-arg JAR=account-service-0.1.0-SNAPSHOT.jar \
#       -t paylink-account-service services/account-service/target
#
# deploy/scripts/build-images.sh does this for all eight applications.

# Pinned by the digest of the multi-arch index, so amd64 and arm64 builds get the same release.
ARG JRE_IMAGE=eclipse-temurin:21-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443

# Stage 1 runs on the build machine's own platform: the layers it produces are plain files, the
# same on every platform, so an arm64 image needs no emulation to build.
FROM --platform=$BUILDPLATFORM ${JRE_IMAGE} AS layers
ARG JAR
WORKDIR /build
COPY ${JAR} app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

# Stage 2: the JRE base with Ubuntu's security updates applied (#123). The base image is rebuilt on
# Adoptium's schedule; a fix Ubuntu has published (the first image scan found one in glibc) should
# not wait for it. This RUN executes on the target platform, so an arm64 image built on amd64 needs
# QEMU here, and only here. It is the only layer that changes when Ubuntu publishes a fix.
FROM ${JRE_IMAGE} AS runtime
RUN apt-get update \
 && DEBIAN_FRONTEND=noninteractive apt-get -y upgrade --no-install-recommends \
 && apt-get clean \
 && rm -rf /var/lib/apt/lists/*

# Stage 3 only copies the app in. Layers go from least to most likely to change, so a code-only
# change replaces the last, small layer.
FROM runtime
ARG APP
LABEL org.opencontainers.image.title="paylink-${APP}" \
      org.opencontainers.image.source="https://github.com/mawusikpodo/paylink-gh" \
      org.opencontainers.image.licenses="MIT"
WORKDIR /app
# Owned by UID 10001 and group 0: OpenShift runs the container as a random UID in group 0, which
# can still read every file. Nothing in /app is written at runtime; Tomcat and the JVM write to
# /tmp, which Kubernetes mounts as an emptyDir under a read-only root filesystem.
COPY --from=layers --chown=10001:0 /build/extracted/dependencies/ ./
COPY --from=layers --chown=10001:0 /build/extracted/spring-boot-loader/ ./
COPY --from=layers --chown=10001:0 /build/extracted/snapshot-dependencies/ ./
COPY --from=layers --chown=10001:0 /build/extracted/application/ ./
USER 10001:0
# Memory (#121, measured under load in docs/metrics.md): the heap is half the container's limit,
# because a Spring Boot app here needs about 270 MB outside the heap (metaspace, code cache,
# symbols, native allocations), so a larger share lets the kernel kill the container before the
# JVM notices. MALLOC_ARENA_MAX caps glibc's per-CPU allocation pools. A JVM that runs out of heap
# exits and is restarted rather than limping on. Apps listen on all interfaces inside the
# container; their management ports stay on 127.0.0.1 unless the deployment sets MANAGEMENT_ADDRESS.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=50 -XX:+ExitOnOutOfMemoryError" \
    MALLOC_ARENA_MAX=2 \
    SERVER_ADDRESS=0.0.0.0
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
