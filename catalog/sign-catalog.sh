#!/bin/bash
# Sign catalog/addon-catalog.json with the owner's Ed25519 key -> addon-catalog.json.sig (base64).
# Key: /root/nestworld-signing/addon-catalog-ed25519.pem (private, never commit). Public key is compiled into the Core
# (AddonRecommendations.PUBKEY_B64). Also copies the catalog into the Core jar resources as the offline fallback.
set -euo pipefail
cd "$(dirname "$0")"
KEY=${KEY:-/root/nestworld-signing/addon-catalog-ed25519.pem}
python3 -c 'import json,sys; json.load(open("addon-catalog.json"))'
openssl pkeyutl -sign -inkey "$KEY" -rawin -in addon-catalog.json | base64 -w0 > addon-catalog.json.sig
cp addon-catalog.json ../src/main/resources/nestworld/addon-catalog.json
echo "signed: $(cat addon-catalog.json.sig | cut -c1-16)…"
