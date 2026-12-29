#!/usr/bin/env bash
# Build a Kav release tag yourself and compare it with the APK that was published: every entry in the APK has to match,
# name, size and CRC, with the signature left out. That is what makes the published file evidence about the code.
#
#   tools/rebuild.sh            # the newest tag
#   tools/rebuild.sh v5.5       # a tag you name
#
# Needs docker, python3, and GitHub CLI for the published APK. diffoscope, if installed, shows byte-level differences.
set -euo pipefail

say() { printf '%s\n' "$*"; }
bad() { printf 'differs: %s\n' "$*" >&2; exit 1; }

cd "$(dirname "$0")/.."
[ -d android ] || bad "run this from a Kav checkout"

tag=${1:-}
if [ -z "$tag" ]; then
  tag=$(git describe --tags --abbrev=0 2>/dev/null) || bad "no tag here; name one: tools/rebuild.sh v5.5"
fi
case "$tag" in v*) ;; *) tag="v$tag" ;; esac
version=${tag#v}

say "== building $tag"
git checkout --quiet "$tag"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT

docker build --quiet -f tools/rebuild.Dockerfile -t kav-rebuild . > /dev/null
docker run --rm -v "$PWD:/src" -v "$out:/out" kav-rebuild \
  bash -lc 'cd android && ./gradlew --no-daemon :app:assembleRelease && cp app/build/outputs/apk/release/app-release-unsigned.apk /out/'

rebuilt=$out/app-release-unsigned.apk
[ -f "$rebuilt" ] || rebuilt=$out/app-release.apk
[ -f "$rebuilt" ] || bad "the build produced no APK in $out"

say "== the published APK"
published_dir=$(mktemp -d)
gh release download "$tag" --repo ImNoammm/kav --pattern "kav-$version.apk" --dir "$published_dir" --clobber
published=$published_dir/kav-$version.apk
[ -f "$published" ] || bad "release $tag publishes no kav-$version.apk"

say "== comparing"
python3 - "$rebuilt" "$published" <<'PY'
import sys, zipfile, hashlib

def signature(name):
    # v1 signatures live in META-INF and differ by who signed; v2/v3 live outside the entries. Everything else in
    # META-INF is build output and has to match like any other file.
    if not name.startswith('META-INF/'):
        return False
    rest = name[len('META-INF/'):]
    return rest == 'MANIFEST.MF' or rest.endswith(('.SF', '.RSA', '.DSA', '.EC'))

def entries(path):
    with zipfile.ZipFile(path) as z:
        return {i.filename: (i.CRC, i.file_size) for i in z.infolist() if not signature(i.filename)}

a, b = entries(sys.argv[1]), entries(sys.argv[2])
only_a = sorted(set(a) - set(b))
only_b = sorted(set(b) - set(a))
differ = sorted(n for n in set(a) & set(b) if a[n] != b[n])
if not (only_a or only_b or differ):
    print(f'  ok    {len(a)} entries identical, signature aside')
    print(f'  ok    sha256 of your build: {hashlib.sha256(open(sys.argv[1], "rb").read()).hexdigest()}')
    sys.exit(0)
for n in only_a[:10]:
    print(f'  only in your build: {n}')
for n in only_b[:10]:
    print(f'  only in the published APK: {n}')
for n in differ[:10]:
    print(f'  differs: {n}')
print(f'  {len(only_a)} only here, {len(only_b)} only there, {len(differ)} different')
sys.exit(1)
PY
say ""
say "The build is faithful to the code at $tag."
say "For byte-level differences when they exist: diffoscope $rebuilt $published"
