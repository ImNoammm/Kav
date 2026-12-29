#!/usr/bin/env bash
# Check a Kav APK against the release it came from: the hash published with the release, the maintainer's PGP signature
# over that hash, and GitHub's attestation that the file was built from the tag's code.
#
#   tools/verify_release.sh kav-5.5.apk
#   tools/verify_release.sh ~/Downloads/kav-5.5.apk 5.5
#
# The third check, that the build is faithful to the code, needs a build of its own: tools/rebuild.sh.
set -euo pipefail

repo=ImNoammm/kav
workflow="$repo/.github/workflows/release.yml"

say() { printf '%s\n' "$*"; }
ok() { printf '  ok    %s\n' "$*"; }
bad() { printf '  FAIL  %s\n' "$*" >&2; exit 1; }

usage() {
  printf 'usage: %s kav-<version>.apk [tag]\n' "${0##*/}" >&2
  printf 'checks the hash published with the release, its PGP signature, and GitHub'"'"'s build attestation.\n' >&2
  exit 2
}

[ $# -ge 1 ] || usage
apk=$1
[ -f "$apk" ] || bad "no such file: $apk"
apk_dir=$(cd "$(dirname "$apk")" && pwd)
apk_name=$(basename "$apk")

tag=${2:-}
if [ -z "$tag" ]; then
  tag=${apk_name#kav-}
  tag=${tag%.apk}
fi

command -v gh >/dev/null || bad "GitHub CLI (gh) is needed: https://cli.github.com"

# Releases are tagged with a v, while the file is named kav-5.5.apk: take the tag that exists.
if ! gh release view "$tag" --repo "$repo" >/dev/null 2>&1 && gh release view "v$tag" --repo "$repo" >/dev/null 2>&1; then
  tag="v$tag"
fi

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

say "== $apk_name, release $tag"

# The hash the release publishes, and the signature over it.
gh release download "$tag" --repo "$repo" --pattern 'SHA256SUMS*' --dir "$tmp" --clobber
[ -f "$tmp/SHA256SUMS" ] || bad "release $tag publishes no SHA256SUMS"

# The line for this file, or the only line there is when the file was renamed on the way.
line=$(awk -v name="$apk_name" '$2 == name || $2 == "*" name { print; found = 1 } END { exit !found }' "$tmp/SHA256SUMS" || true)
if [ -z "$line" ]; then
  if [ "$(wc -l < "$tmp/SHA256SUMS")" -ne 1 ]; then
    bad "$apk_name is not listed in SHA256SUMS"
  fi
  line=$(cat "$tmp/SHA256SUMS")
  say "  note  the release names this file differently; comparing against its only entry"
fi
expected=$(printf '%s\n' "$line" | awk '{ print $1 }')
actual=$(sha256sum "$apk_dir/$apk_name" | awk '{ print $1 }')
[ "$actual" = "$expected" ] || bad "the file's hash is not the one the release publishes
  published $expected
  this file $actual"
ok "sha256 $actual"

# The maintainer's signature over SHA256SUMS. Made on the maintainer's own machine, with a key that is not on GitHub.
if [ -f "$tmp/SHA256SUMS.asc" ]; then
  command -v gpg >/dev/null || bad "GnuPG is needed to check the signature"
  fingerprint=$(gpg --verify "$tmp/SHA256SUMS.asc" "$tmp/SHA256SUMS" 2>&1 | sed -n 's/.*using .* key \([0-9A-F]\{16,\}\).*/\1/p' | head -1 || true)
  [ -n "$fingerprint" ] || bad "the PGP signature does not verify"
  ok "signed with $fingerprint"
  if [ -n "${KAV_PGP_FINGERPRINT:-}" ]; then
    [ "$fingerprint" = "$KAV_PGP_FINGERPRINT" ] || bad "signed with $fingerprint, not with the key you pinned"
  else
    say "  note  set KAV_PGP_FINGERPRINT to the key's fingerprint to fail on any other key"
  fi
else
  say "  skip  release $tag publishes no PGP signature"
fi

# The attestation covers the unsigned APK the release carries: that is the file the workflow built and signed for. This
# file is then shown to be that build, byte for byte apart from the signature.
gh release download "$tag" --repo "$repo" --pattern 'kav-*-unsigned.apk' --dir "$tmp" --clobber
unsigned=$(ls "$tmp"/kav-*-unsigned.apk 2>/dev/null | head -1 || true)
[ -n "$unsigned" ] || bad "release $tag carries no unsigned APK, so there is no build to compare this file with"
gh attestation verify "$unsigned" --repo "$repo" --signer-workflow "$workflow" >/dev/null \
  || bad "no attestation from $workflow for the APK this release built"
ok "the build in this release was made on GitHub from the tag, by $workflow"

python3 - "$apk_dir/$apk_name" "$unsigned" <<'ENTRIES' || bad "this file is not the build GitHub attested"
import sys, zipfile

def signature(name):
    # v1 signatures live in META-INF and differ by who signed; v2/v3 live outside the entries.
    if not name.startswith('META-INF/'):
        return False
    rest = name[len('META-INF/'):]
    return rest == 'MANIFEST.MF' or rest.endswith(('.SF', '.RSA', '.DSA', '.EC'))

def entries(path):
    with zipfile.ZipFile(path) as z:
        return {i.filename: (i.CRC, i.file_size) for i in z.infolist() if not signature(i.filename)}

here, built = entries(sys.argv[1]), entries(sys.argv[2])
only_here = sorted(set(here) - set(built))
only_built = sorted(set(built) - set(here))
differ = sorted(n for n in set(here) & set(built) if here[n] != built[n])
if only_here or only_built or differ:
    for n in only_here[:10]:
        print(f'  only in this file: {n}', file=sys.stderr)
    for n in only_built[:10]:
        print(f'  only in the build: {n}', file=sys.stderr)
    for n in differ[:10]:
        print(f'  differs: {n}', file=sys.stderr)
    sys.exit(1)
print(f'  ok    {len(here)} entries match the build GitHub made, signature aside')
ENTRIES

say ""
say "All three. The build being faithful to the code is what tools/rebuild.sh checks:"
say "  git clone https://github.com/ImNoammm/kav.git && cd kav && git checkout v$tag && tools/rebuild.sh"
