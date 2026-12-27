FROM eclipse-temurin:25-jre-noble
LABEL author="Tomek Jaworski"
ARG VERSION=3.1
LABEL version=$VERSION

WORKDIR /app

# Create non-root user with home directory.
# No setcap for ports 443 and 80 (server.port, server.http.ports): Docker 20.10+ on Linux 4.11+ sets
# net.ipv4.ip_unprivileged_port_start=0 in every container with its own network namespace, so aisuser
# may bind them. deploy-remote.sh refuses an older kernel or engine; it cannot catch a compose
# `network_mode: host` or a `sysctls:` override of that value, so keep both out of docker-compose.yml.
RUN useradd -m -s /usr/sbin/nologin aisuser && \
    mkdir -p /app/logs /app/cert /app/sync-backups /app/sync-work

# Copy application files
COPY cert/server.p12 cert/server.p12
COPY target/serial-protocol-${VERSION}.jar app.jar

# Set proper permissions
RUN chown -R aisuser:aisuser /app && \
    chmod 750 /app && \
    chmod 750 /app/logs && \
    chmod 750 /app/cert && \
    chmod 750 /app/sync-backups && \
    chmod 750 /app/sync-work && \
    chmod 600 /app/cert/server.p12 && \
    chmod 644 /app/app.jar

# The container starts as root only to fix what root alone can, then runs the app as aisuser:
#  - the logs and sync-work volumes may hold root-owned files left by an earlier run as root
#    (sync-work: per-upload directories that aisuser could not purge otherwise);
#  - serial devices keep the host's owning group (dialout, its GID differs per distro), so
#    aisuser joins whatever group owns them.
# It stays root, with a warning, only when a serial device is still not accessible to aisuser.
# Written inline because the deploy script ships just this Dockerfile, the jar and the cert.
RUN printf '%s\n' \
    '#!/bin/sh' \
    '[ "$(id -u)" = 0 ] || exec "$@"' \
    'chown -R aisuser:aisuser /app/logs /app/sync-work' \
    'ttys=$(ls /dev/ttyS* /dev/ttyUSB* /dev/ttyACM* 2>/dev/null)' \
    'groups=$(stat -c %g $ttys 2>/dev/null | sort -u | paste -sd,)' \
    'drop="setpriv --reuid aisuser --regid aisuser --groups ${groups:-$(id -g aisuser)}"' \
    'for t in $ttys; do' \
    '    $drop test -r "$t" -a -w "$t" && continue' \
    '    echo "WARN: aisuser cannot access $t, running the app as root" >&2' \
    '    exec "$@"' \
    'done' \
    'exec $drop "$@"' \
    > /usr/local/bin/entrypoint.sh && \
    chmod 755 /usr/local/bin/entrypoint.sh

# Commit the jar was built from. start_docker.sh, CI and the deploy clients set it; last, to keep the layer cache.
ARG GIT_COMMIT=unknown
LABEL org.opencontainers.image.revision=$GIT_COMMIT

EXPOSE 443 8081

ENTRYPOINT ["entrypoint.sh"]
# JVM flags live here, not in JAVA_TOOL_OPTIONS: docker-compose.yml sets that variable and would replace them.
# --enable-native-access: jSerialComm loads a native library, which Java 25 otherwise warns about.
CMD ["java", "-XX:+UseCompactObjectHeaders", "--enable-native-access=ALL-UNNAMED", "-jar", "app.jar"]