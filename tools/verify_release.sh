#!/usr/bin/env bash
# Checks a Kav APK you downloaded: that I signed its hash, and that it's the build GitHub made from the code.
#
#   tools/verify_release.sh kav-6.0.apk
#
# Needs GitHub CLI (signed in), gpg and python3. For releases from 6.0 on.
set -euo pipefail

apk=$(realpath "${1:?usage: tools/verify_release.sh kav-6.0.apk}")
version=$(basename "$apk" | sed -nE 's/^kav-([0-9]+(\.[0-9]+)+).*/\1/p')
repo=ImNoammm/Kav
cd "$(dirname "$0")/.."

ok() { printf 'OK    %s\n' "$*"; }
bad() { printf 'FAIL  %s\n' "$*" >&2; exit 1; }
[ -n "$version" ] || bad "the file's name has no version in it: name it kav-6.0.apk, as it was"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export GNUPGHOME=$work/gpg
mkdir -m 700 "$GNUPGHOME"

gh release download "v$version" --repo "$repo" --pattern 'SHA256SUMS*' --pattern "kav-$version.unsigned" --dir "$work" ||
  bad "couldn't get v$version's files. Up to 5.5 there were none, and this checks the APK: gh attestation verify $(basename "$apk") --repo $repo"

gpg --batch --quiet --import .github/kav-release-signing-key.asc
gpg --batch --status-fd 1 --verify "$work/SHA256SUMS.asc" "$work/SHA256SUMS" 2> /dev/null > "$work/status" || bad "the signature on SHA256SUMS isn't mine"
fingerprint=$(sed -n 's/^\[GNUPG:\] VALIDSIG //p' "$work/status" | cut -d' ' -f1)
[ "$(sha256sum "$apk" | cut -d' ' -f1)  kav-$version.apk" = "$(cat "$work/SHA256SUMS")" ] || bad "this isn't the APK I published"
ok "I published this file. My key: $fingerprint"
echo "      Compare it with https://kavapp.link/en/docs/verify and https://github.com/ImNoammm"

gh attestation verify "$work/kav-$version.unsigned" --repo "$repo" --signer-workflow "$repo/.github/workflows/release.yml" \
  --source-ref "refs/tags/v$version" --deny-self-hosted-runners > /dev/null || bad "GitHub doesn't confirm it built v$version"
ok "GitHub built v$version from the code"

python3 tools/compare_apks.py "$apk" "$work/kav-$version.unsigned" || bad "this file isn't that build"
ok "This file is that build, with my signature added"
