#!/usr/bin/env bash
# Sign a Kav release with the key that lives on this machine, and publish it. Runs on the maintainer's machine only:
# GitHub builds and attests the unsigned APK, and nothing in GitHub ever holds the signing key.
#
#   tools/sign_release.sh v5.5 ~/kav-release.jks
#
# Needs: gh (signed in), the Android SDK's apksigner, gpg with the release key, and a keystore that has never been
# uploaded anywhere.
set -euo pipefail

say() { printf '%s\n' "$*"; }
bad() { printf 'failed: %s\n' "$*" >&2; exit 1; }

usage() {
  printf 'usage: %s <tag> <keystore>\n' "${0##*/}" >&2
  printf 'signs the unsigned APK the tag built and attested, and uploads it with SHA256SUMS and its PGP signature.\n' >&2
  exit 2
}

[ $# -eq 2 ] || usage
tag=$1
keystore=$2
case "$tag" in v*) ;; *) bad "the tag starts with v, as in v5.5" ;; esac
version=${tag#v}
[ -f "$keystore" ] || bad "no such keystore: $keystore"

repo=ImNoammm/kav
workflow="$repo/.github/workflows/release.yml"

apksigner=$(command -v apksigner || true)
if [ -z "$apksigner" ]; then
  sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
  [ -n "$sdk" ] || bad "set ANDROID_HOME to the Android SDK, or put apksigner on PATH"
  apksigner=$(ls -d "$sdk"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1)
fi
[ -n "$apksigner" ] || bad "no apksigner in the Android SDK"
command -v gh >/dev/null || bad "GitHub CLI (gh) is needed: https://cli.github.com"
command -v gpg >/dev/null || bad "GnuPG is needed for the release signature"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

say "== the unsigned APK that $tag built"
gh release download "$tag" --repo "$repo" --pattern "kav-$version-unsigned.apk" --dir "$work" --clobber
unsigned=$work/kav-$version-unsigned.apk
[ -f "$unsigned" ] || bad "release $tag has no kav-$version-unsigned.apk"

say "== it is the one GitHub built from the tag"
gh attestation verify "$unsigned" --repo "$repo" --signer-workflow "$workflow" >/dev/null \
  || bad "no attestation from $workflow for this file"
say "  ok    attested"

say "== signing with $keystore"
signed=$work/kav-$version.apk
"$apksigner" sign --ks "$keystore" --out "$signed" "$unsigned"
"$apksigner" verify --print-certs "$signed" | sed -n 's/^Signer #1 certificate SHA-256 digest: /  signed with /p'

say "== the hash, and the release key's signature over it"
(cd "$work" && sha256sum "kav-$version.apk" > SHA256SUMS)
gpg --detach-sign --armor --output "$work/SHA256SUMS.asc" "$work/SHA256SUMS"
gpg --verify "$work/SHA256SUMS.asc" "$work/SHA256SUMS" 2>&1 | sed -n 's/^gpg: Good signature from /  ok    signed by /p'

say "== uploading"
gh release upload "$tag" "$signed" "$work/SHA256SUMS" "$work/SHA256SUMS.asc" --repo "$repo" --clobber

cat <<EOF

Signed. Two things are left, and they are the point of doing this here:
  1. Publish the release:  gh release edit $tag --repo $repo --draft=false
  2. Make sure this key's fingerprint is published in two places that do not share an owner: Kav's site, and the
     maintainer's GitHub profile. A key found in only one place is a key that one compromised account can replace.
EOF
