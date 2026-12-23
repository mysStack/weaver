# Linux/amd64 sync job, built with the verified ORAS binary from the workflow.
FROM node:24-alpine
COPY --chmod=0555 oras /usr/local/bin/oras
COPY oci.mjs /app/oci.mjs
USER 1000:1000
ENTRYPOINT ["node", "/app/oci.mjs", "pull"]
