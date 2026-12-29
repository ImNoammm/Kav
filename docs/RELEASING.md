# Making a Kav release

A release is built by GitHub, signed on the maintainer's machine, and published by hand. GitHub never holds the key that
signs Kav's updates, and what it builds is attested, so the file it produced can be checked against the code.

## 1. Sign the tag

The tag is what ties the release to the code, so it carries a signature of its own. The workflow refuses a tag that
isn't signed with the release key.

```sh
git tag -s v5.6 -m "Kav 5.6"
git push origin v5.6
```

The key's public half is committed at `.github/kav-release-signing-key.asc`, which is how the workflow knows which
signature to accept:

```sh
gpg --armor --export <fingerprint> > .github/kav-release-signing-key.asc
```

Keep the secret key off GitHub. It is the whole point of this arrangement.

## 2. The build on GitHub

The tag starts `.github/workflows/release.yml`. It checks the tag, builds the APK unsigned, checks the package name, the
version name and that nothing signed it, runs the extension hooks, attests the APK, and attaches it to a draft release as
`kav-<version>-unsigned.apk`.

It does not sign and does not publish.

## 3. Sign it, on your machine

```sh
tools/sign_release.sh v5.6 ~/kav-release.jks
```

The script verifies the attestation, so what it signs is the file GitHub built from that tag, signs it with the keystore
on this machine, writes `SHA256SUMS`, signs that with the release PGP key, and uploads all three to the release.

The keystore is the one whose certificate every installed copy already trusts. A different key means every user has to
uninstall and install again, because Android refuses an update signed by a key other than the installed one's.

## 4. Publish

```sh
gh release edit v5.6 --repo ImNoammm/kav --draft=false
```

Before publishing, check that the PGP key's fingerprint is published in two places that nobody can compromise at once:
Kav's own site, and your GitHub profile. The page [Verifying a download](https://kavapp.link/en/docs/verify) tells users
where to look, and what each of the three checks does and does not prove.

## The rebuild

`tools/rebuild.sh v5.6` builds the tag in the same toolchain the release used and compares the result with the published
APK, entry by entry. `.github/workflows/reproducibility.yml` does the same twice, in two different paths, from the
Actions tab. Run it when a release's build looks off, and when a change touches the build config.
