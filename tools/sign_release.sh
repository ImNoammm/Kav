#!/usr/bin/env bash
# Signs the release GitHub built from a tag, on my own computer: GitHub never has the key that signs Kav's updates.
# Stops at the first thing that's wrong, and only fills the draft; publishing stays a command of its own.
#
#   tools/sign_release.sh v6.0
#
# Needs git, gh (signed in), gpg, zip, python3 and the Android SDK, and the two keys below.
set -euo pipefail
cd "$(dirname "$0")/.."

tag=${1:?usage: tools/sign_release.sh v6.0}
version=${tag#v}
repo=ImNoammm/Kav
keystore=$HOME/.android/debug.keystore
cert=9d183d4386584059f53376987ce0a5de4960cd7a9bf4495e2cf0e120f0580f44
pgp=0699BC45D1CAFF01A02D39C6229D464E76EE3306
export GNUPGHOME=$HOME/.IMPORTANTDONTREMOVE/kav-release-pgp
sdk=$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/* | sort -V | tail -1)

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
unsigned=$work/kav-$version.unsigned
apk=$work/kav-$version.apk
pay=$work/assets/kavpay/kavpay.apk

step() { printf '== %s\n' "$*"; }
stop() { printf 'STOPPED: %s\nNothing was uploaded.\n' "$*" >&2; exit 1; }
# With signature scheme v2 alone, as every release so far.
sign() {
  "$sdk/apksigner" sign --ks "$keystore" --ks-pass pass:android --v1-signing-enabled false --v2-signing-enabled true \
    --v3-signing-enabled false --v4-signing-enabled false "$1" || stop "signing failed"
}
signed_right() {
  "$sdk/apksigner" verify -v --print-certs "$1" > "$work/signature" || stop "$2's signature doesn't verify"
  grep -q "certificate SHA-256 digest: $cert$" "$work/signature" || stop "$2 is signed with another key than Kav's"
  [ "$(grep '^Verified using.*: true' "$work/signature")" = "Verified using v2 scheme (APK Signature Scheme v2): true" ] ||
    stop "$2 isn't signed with scheme v2 alone"
}

step "The tag"
git fetch -q --no-tags origin "refs/tags/$tag" || stop "GitHub has no tag $tag"
git verify-tag --raw FETCH_HEAD 2>&1 | grep "^\[GNUPG:\] VALIDSIG .*$pgp$" > /dev/null || stop "$tag isn't signed with the release key"
[ "$(git cat-file tag FETCH_HEAD | sed -n 's/^tag //p;/^$/q')" = "$tag" ] || stop "the signed tag names another version"
commit=$(git rev-parse 'FETCH_HEAD^{commit}')

step "The build GitHub made from it"
[ "$(gh release view "$tag" --repo "$repo" --json isDraft -q .isDraft)" = true ] || stop "there's no draft release $tag"
gh release download "$tag" --repo "$repo" --pattern "kav-$version.unsigned" --dir "$work" || stop "the draft has no kav-$version.unsigned"
gh attestation verify "$unsigned" --repo "$repo" --signer-workflow "$repo/.github/workflows/release.yml" \
  --source-ref "refs/tags/$tag" --source-digest "$commit" --deny-self-hosted-runners > /dev/null ||
  stop "GitHub doesn't confirm it built this file from $tag"
"$sdk/aapt2" dump badging "$unsigned" | grep "^package: name='uk.noammm.kav' .* versionName='$version' " || stop "it isn't Kav $version"

step "Signing"
# Kav payments first, the APK inside Kav: signed by the same key, and its SHA-256 beside it is the signed one's.
unzip -q "$unsigned" 'assets/kavpay/*' -d "$work"
sign "$pay"
signed_right "$pay" "Kav payments"
sed -i -E "s/(\"sha256\":\")[0-9a-f]{64}/\1$(sha256sum "$pay" | cut -d' ' -f1)/" "${pay%.apk}.json"
touch -d '1981-01-01 01:01:02' "$pay" "${pay%.apk}.json"
cp "$unsigned" "$work/packed.zip"
(cd "$work" && zip -q -X packed.zip assets/kavpay/kavpay.apk assets/kavpay/kavpay.json)
"$sdk/zipalign" -P 16 4 "$work/packed.zip" "$apk"
sign "$apk"
signed_right "$apk" "Kav"
python3 tools/compare_apks.py "$apk" "$unsigned" || stop "the signed APK isn't the build GitHub made"

step "SHA256SUMS and its signature"
(cd "$work" && sha256sum "kav-$version.apk" | tee SHA256SUMS)
gpg --batch --quiet --local-user "$pgp" --armor --detach-sign "$work/SHA256SUMS" || stop "gpg couldn't sign"
gpg --batch --quiet --verify "$work/SHA256SUMS.asc" "$work/SHA256SUMS" 2> /dev/null || stop "the signature doesn't verify"

step "Uploading to the draft"
gh release upload "$tag" "$apk" "$work/SHA256SUMS" "$work/SHA256SUMS.asc" --repo "$repo" --clobber
[ "$(gh release view "$tag" --repo "$repo" --json assets -q '.assets[].name' | grep '\.apk$')" = "kav-$version.apk" ] ||
  { echo "STOPPED: the draft must hold one .apk, kav-$version.apk: remove any other before publishing." >&2; exit 1; }

echo "Signed, and still a draft. To publish it: gh release edit $tag --repo $repo --draft=false --latest"
