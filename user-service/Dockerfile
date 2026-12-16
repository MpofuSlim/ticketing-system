# syntax=docker/dockerfile:1.7
# Build from repo root:
#     docker build -f user-service/Dockerfile -t ticketing-user-service .

FROM eclipse-temurin:21-jdk-alpine AS builder
WORKDIR /workspace

COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN chmod +x mvnw
RUN for i in 1 2 3; do ./mvnw -B -ntp -version && break || sleep 15; done

# Copy every module's pom so the Maven reactor can resolve; sources come later.
COPY common/pom.xml common/
COPY api-gateway/pom.xml api-gateway/
COPY user-service/pom.xml user-service/
COPY event-service/pom.xml event-service/
COPY seat-service/pom.xml seat-service/
COPY booking-service/pom.xml booking-service/
COPY payment-service/pom.xml payment-service/

# Warm the dependency cache. Layer survives until a pom changes.
RUN ./mvnw -B -pl user-service -am -DskipTests dependency:go-offline || true

COPY common/src common/src
COPY user-service/src user-service/src
RUN ./mvnw -B -pl user-service -am -DskipTests package spring-boot:repackage \
    && cp user-service/target/user-service-*.jar /workspace/app.jar

FROM eclipse-temurin:21-jre-alpine AS runtime
# Refresh the apk index, then force each security-relevant package to a PINNED
# MINIMUM version. The floor is what makes this work: a bare `apk upgrade <pkg>`
# is a constant RUN string, so buildx replays the CACHED layer and the upgrade
# never re-runs when a new Alpine point release ships a fix — which is how
# CVE-2026-14456 shipped in every image despite openssl already being listed
# here. Bumping a floor changes the instruction (busting the cache) AND makes
# apk fail loudly if the fixed version is not reachable, instead of silently
# keeping the vulnerable one. Raise the floor when Trivy reports a new CVE.
# libssl3 / libcrypto3 / openssl >= 3.5.9-r2
#   CVE-2026-14456 (HIGH) — unbounded memory growth in QUIC server handling.
#   CVE-2026-45447 (HIGH) — PKCS#7 / S/MIME signed-message handling.
#   CVE-2026-124709 (HIGH) — denial of service via a memory leak in QUIC stream
#   handling. The alpine 3.24.4 base ships 3.5.9-r1; failed the Release Trivy
#   gate for all six images on the #892 merge.
# p11-kit / p11-kit-trust >= 0.26.2-r0
#   CVE-2026-2100 (HIGH) — NULL-deref via C_DeriveKey with NULL params.
# libexpat >= 2.10.0-r0
#   CVE-2026-56131 / CVE-2026-56407 / CVE-2026-56408 (HIGH) — missing call-depth
#   tracking + integer overflows in doProlog / copyString. Fixed in 2.8.2-r0.
#   CVE-2026-66046 (HIGH) — denial of service in Expat through 2.8.3.
#   CVE-2026-76641 (HIGH) — affects expat < 2.8.3-2. Both fixed in 2.8.4-r0.
#   CVE-2026-93990 (HIGH) — XML injection via malformed UTF-16 input. Fixed in
#   2.8.5-r0.
#   CVE-2026-77214 (HIGH) — heap buffer over-read in XML_ParseBuffer (information
#   disclosure). Fixed in 2.9.0-r0.
#   CVE-2026-117610 (HIGH) — NULL pointer dereference; CVE-2026-118370 (HIGH) —
#   signed integer overflow. Both "through 2.9.0", fixed in 2.10.0-r0. Failed
#   the Release Trivy gate on the 2026-11-03 merges (#753-#756).
#   NOTE: the previous floor of 2.8.2-r0 was SATISFIED by the vulnerable
#   2.8.3-r0, so apk had no reason to upgrade and both CVEs shipped. That is
#   precisely why the floor exists and must be raised per CVE, not left behind.
# brotli-libs >= 1.2.1-r0
#   CVE-2026-111497 (HIGH) — out-of-bounds write in the Brotli decoder. The
#   alpine 3.24.3 base ships 1.2.0-r1; failed the Release Trivy gate for all
#   six images on the #729 merge.
# busybox / busybox-binsh / ssl_client >= 1.37.0-r32
#   CVE-2026-140044 (HIGH) — information disclosure through an unconfigured
#   HTTP daemon document root. The alpine 3.24.4 base ships 1.37.0-r31; failed
#   the Release Trivy gate for all six images on the #897 / #898 merges.
# sqlite-libs: REMOVED, with gnupg, instead of pinned.
#   CVE-2026-119586 (HIGH), fixed in 3.54.1-r1, which Alpine 3.24-stable does
#   not carry yet (only 3.54.1-r0); failed the Release Trivy gate for all six
#   images on the #967 / #968 merges (2026-12-16). Earlier floors were for
#   CVE-2026-119373 / CVE-2026-119374 / CVE-2026-119379.
#   The only thing in the image that needs sqlite-libs is gpg (the
#   eclipse-temurin base keeps gnupg in /etc/apk/world for its own build). The
#   services never run gpg, so `apk del gnupg` purges it, sqlite-libs and the
#   rest of its 29 dependencies, and no future sqlite CVE can reach the image.
#   The `! apk info -e sqlite-libs` check fails the build if anything ever
#   pulls it back in; then re-add a floor here instead.
RUN apk update \
 && apk add --no-cache --upgrade \
      'libssl3>=3.5.9-r2' 'libcrypto3>=3.5.9-r2' 'openssl>=3.5.9-r2' \
      'p11-kit>=0.26.2-r0' 'p11-kit-trust>=0.26.2-r0' \
      'libexpat>=2.10.0-r0' \
      'brotli-libs>=1.2.1-r0' \
      'busybox>=1.37.0-r32' 'busybox-binsh>=1.37.0-r32' 'ssl_client>=1.37.0-r32' \
 && apk del --no-cache gnupg \
 && ! apk info -e sqlite-libs \
 && addgroup -S app && adduser -S -G app app
WORKDIR /app
USER app

COPY --from=builder --chown=app:app /workspace/app.jar /app/app.jar

EXPOSE 8081

# k8s-style probe: hits actuator/health from inside the container. Spring Boot
# returns 200 + {"status":"UP"} once the context is fully refreshed; before
# that, hits to /actuator/health return 503 and the orchestrator holds traffic.
# start-period gives the JVM + Flyway + Hibernate enough time to come up before
# failures start counting against retries.
HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=3 \
    CMD wget --quiet --tries=1 --spider http://localhost:8081/actuator/health || exit 1

ENTRYPOINT ["java", "-Duser.timezone=UTC", "-jar", "/app/app.jar"]
