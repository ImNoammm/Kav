---
title: Verifying a download
description: Check that the APK you downloaded was built on GitHub from the code, that it is what the maintainer published, and that it matches a build of the source.
---

# Verifying a download

Kav comes from the download page or from [Releases](https://github.com/ImNoammm/kav/releases), and updates itself from there. Three checks answer three different questions. Each stands on its own, and none replaces another.

## That GitHub built the file from the tag {#built-on-github}

Every release is built by GitHub Actions from its tag, and that leaves a cryptographic claim tying the file's digest to the repository, the commit and the workflow file that built it. The build itself leaves the build unsigned, as `kav-5.5-unsigned.apk` next to the file you install, and that is the file the claim is about. [GitHub CLI](https://cli.github.com) checks it:

```sh
gh release download v5.5 --repo ImNoammm/kav --pattern 'kav-*-unsigned.apk'
gh attestation verify kav-5.5-unsigned.apk --repo ImNoammm/kav \
  --signer-workflow ImNoammm/kav/.github/workflows/release.yml
```

You can also check it without the machine being online: download the attestation and the trusted roots once, and carry them to the offline machine.

```sh
gh attestation download kav-5.5-unsigned.apk -R ImNoammm/kav
gh attestation trusted-root > trusted_root.jsonl
# on the offline machine:
gh attestation verify kav-5.5-unsigned.apk -R ImNoammm/kav \
  --bundle sha256:....jsonl --custom-trusted-root trusted_root.jsonl
```

This proves the build ran on GitHub, from the code at the tag, and nowhere else. It does not prove the build itself is faithful to the code: a server that took over the workflow or one of its dependencies could build something else and attest that too. That is what the third check is for.

It also does not prove that the file you install is that build, since Android's signature is added after it. That is what the comparison is for: `tools/verify_release.sh` downloads the unsigned file, checks the claim on it, and compares it with the signed one, entry by entry, signature aside.

## That the file is what the maintainer published {#published-by-the-maintainer}

Each release carries a `SHA256SUMS` file next to the APK, and a PGP signature over it, `SHA256SUMS.asc`. The signature is made on the maintainer's own machine with a key that is not on GitHub, so a file swapped on the way will not match it.

```sh
gpg --verify SHA256SUMS.asc SHA256SUMS
sha256sum -c SHA256SUMS --ignore-missing
```

The signature has to come from the key whose fingerprint is published in two independent places: on Kav's site, here, and on the maintainer's GitHub profile. For both places to point at a malicious key, both would have to be in on it.

## That the build is faithful to the code {#rebuild}

This is the only check that answers the question that matters most: is the APK what the code produces. Build the tag yourself and compare.

```sh
git clone https://github.com/ImNoammm/kav.git
cd kav
git checkout v5.5
tools/rebuild.sh
```

The script builds the unsigned APK in Docker with the same tools the release was built with, and compares it with the published one. Android's signature covers every byte of the APK, so the contents and the signature are compared separately: [apksigcopier](https://github.com/obfusk/apksigcopier) copies the signature from the published file onto the one you built, and if the two are identical apart from the signature the comparison passes. [`diffoscope`](https://diffoscope.org) shows exactly what differs when they are not.

If the comparison fails, that is the thing to report, with the `diffoscope` output.

## All three in one command {#one-command}

`tools/verify_release.sh` runs all three on a file you downloaded:

```sh
tools/verify_release.sh kav-5.5.apk
```

## What none of this proves {#limits}

- Android's signature proves the update keeps coming from the same key. It does not prove who built the file.
- GitHub's signature proves who built it and from which code. It does not prove the build is faithful to that code.
- A rebuild proves the build is faithful to the code you can read. It does not prove the code does only what it says.
