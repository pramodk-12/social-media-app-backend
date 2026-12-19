#!/usr/bin/env bash
# Makes a new RSA key for signing access tokens and prints it in the form .env expects.
#
#   scripts/generate-jwt-key.sh >> .env        first set-up (then delete any older JWT_PRIVATE_KEY line)
#
# Only auth-service gets the private key; the gateway fetches the public half from
# /.well-known/jwks.json. The second line is that public half, for a rotation without logging anyone out:
#   1. put the NEW key's public line in JWT_PUBLISHED_KEYS and restart auth-service: the new key is
#      published, not yet used (wait for the gateway's refresh, security.jwt.jwks-refresh-interval, 5 min)
#   2. swap JWT_PRIVATE_KEY to the new key, and put the OLD key's public line in JWT_PUBLISHED_KEYS
#   3. once the old key's last tokens have expired (security.tokens.access-token-ttl, 15 min), clear
#      JWT_PUBLISHED_KEYS
set -euo pipefail

# A file, not a pipe: binary piped through stdin is mangled on Windows (Git Bash)
dir="$(mktemp -d)"
trap 'rm -rf "$dir"' EXIT
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$dir/key.pem" 2>/dev/null
# PKCS#8, the form Java reads (PKCS8EncodedKeySpec); DER output of genpkey can be the older PKCS#1
openssl pkcs8 -topk8 -nocrypt -in "$dir/key.pem" -outform DER -out "$dir/key.der"
key="$(base64 < "$dir/key.der" | tr -d '\n')"
public="$(openssl pkey -inform DER -in "$dir/key.der" -pubout -outform DER | base64 | tr -d '\n')"

echo "JWT_PRIVATE_KEY=$key"
echo "# Public half, for JWT_PUBLISHED_KEYS during a rotation: $public"
