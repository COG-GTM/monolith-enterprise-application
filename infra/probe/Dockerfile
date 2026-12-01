# Minimal probe image for the authorized/unauthorized Cloud Run probe jobs (AB-661).
FROM mirror.gcr.io/library/alpine:3.20
RUN apk add --no-cache netcat-openbsd
COPY connectivity-probe.sh /probe/connectivity-probe.sh
RUN chmod 0555 /probe/connectivity-probe.sh && adduser -D -u 10001 probe
USER 10001
ENTRYPOINT ["/probe/connectivity-probe.sh"]
