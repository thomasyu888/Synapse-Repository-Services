# AWS Emulator (github.com/aws/aws-emulator), the local stack's AWS. AWS publishes no image, only Linux packages, so this
# installs the package at AWS_EMULATOR_VERSION (compose.yml), after checking AWS's signature on it against the key
# fingerprint in AWS's docs (docs.aws.amazon.com/emulator/latest/userguide/getting-started-linux.html, "To verify the
# package"). Each version stays at LTS/aws-emulator-<version>-1-<arch>.rpm; LTS/versions.json lists them.
FROM public.ecr.aws/amazonlinux/amazonlinux:2023-minimal@sha256:158a9044f9dc0777f098b76c8b54346f6ed4560b9a6a416dec7a5ba3bc483af4
ARG AWS_EMULATOR_VERSION
ARG TARGETARCH
ARG AWS_PUBLISHING_KEY_FPR=98BCF336A3BE53B734E967C52E5BF49BD940F624
RUN set -eu; \
    case "$TARGETARCH" in amd64) arch=x86_64 ;; arm64) arch=aarch64 ;; *) echo "no package for $TARGETARCH" >&2; exit 1 ;; esac; \
    base=https://downloads.aws.com/aws-emulator/packages/aws-emulator/LTS; \
    pkg="aws-emulator-${AWS_EMULATOR_VERSION}-1-$arch.rpm"; \
    cd /tmp; \
    curl -fsSLO "$base/$pkg"; curl -fsSLO "$base/$pkg.sig"; \
    curl -fsSLo key.asc https://downloads.aws.com/keys/gpg/current.asc; \
    export GNUPGHOME=/tmp/gnupg; mkdir -m 700 "$GNUPGHOME"; \
    gpg --batch --dearmor < key.asc > key.gpg; \
    gpg --batch --no-default-keyring --keyring /tmp/key.gpg --status-fd 1 --verify "$pkg.sig" "$pkg" > status.txt 2>/dev/null || true; \
    grep -q "^\[GNUPG:\] VALIDSIG .* $AWS_PUBLISHING_KEY_FPR\$" status.txt \
      || { echo "signature check failed for $pkg:" >&2; cat status.txt >&2; exit 1; }; \
    rpm -i "$pkg"; \
    rm -rf /tmp/*
# The emulator writes its certificate, new on every start, here
RUN mkdir -p /home/emulator/.aws/emulator && chown -R 1000 /home/emulator
USER 1000
ENV HOME=/home/emulator EMULATOR_TELEMETRY=off
EXPOSE 9297
HEALTHCHECK --interval=2s --timeout=3s --retries=60 CMD curl -sfk https://127.0.0.1:9297/__admin/health
# Auth off: it checks no signature, though it still enforces the policies that aws-provision.py sets, as AWS does
ENTRYPOINT ["aws-emulator", "-b", "0.0.0.0", "--telemetry", "off", "--auth", "off"]
