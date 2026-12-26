#!/bin/sh
set -eu
umask 077
cd -- "$(dirname -- "$0")"
# Never overwrite a deployment's identity or token. Generate in a private
# temporary directory and publish atomically when complete.
if [ -e secrets ]; then
    printf '%s\n' 'secrets already exists; use the existing credentials.' >&2
    exit 1
fi
tmp=$(mktemp -d .relay-secret-XXXXXXXX)
trap 'rm -rf -- "$tmp"' EXIT HUP INT TERM
openssl rand -hex 32 > "$tmp/token"
openssl req -x509 -newkey rsa:3072 -sha256 -days 825 -nodes \
    -subj '/CN=WristGit private relay' \
    -addext 'basicConstraints=critical,CA:FALSE' \
    -addext 'keyUsage=critical,digitalSignature,keyEncipherment' \
    -addext 'extendedKeyUsage=serverAuth' \
    -keyout "$tmp/key.pem" -out "$tmp/cert.pem"
openssl x509 -in "$tmp/cert.pem" -outform DER | openssl dgst -sha256 -r | cut -d ' ' -f 1 > "$tmp/cert_sha256.txt"
# Only the directory owner may traverse secrets. Docker binds individual files
# into its isolated non-root container, where they must be readable by UID 65532.
chmod 700 "$tmp"
chmod 444 "$tmp/token" "$tmp/key.pem" "$tmp/cert.pem"
chmod 600 "$tmp/cert_sha256.txt"
mv -T -- "$tmp" secrets
printf '%s\n' 'Created secrets/token, secrets/cert.pem, secrets/key.pem and secrets/cert_sha256.txt (not printed).'
