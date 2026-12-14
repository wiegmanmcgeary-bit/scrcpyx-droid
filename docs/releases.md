# Publishing Android releases

GitHub Actions builds the Android client and standalone server on pushes to `main` and pull requests. CI saves a debug APK on each successful run.

1. Set `versionName` and increment `versionCode` in `app/build.gradle` for each new stable version.
2. Push the changes to `main` and check that Android CI passes.
3. Tag that commit and push the tag. Use `v1.2.0-rc.1` for a preview of version 1.2.0 or `v1.2.0` for the stable release.
4. Android Release builds and checks the APK, then publishes it with release notes and a SHA-256 checksum in GitHub Releases.

Add highlights in `docs/releases/<version>.md` if you want to supply a release summary. Other versions use GitHub’s generated notes.

To run the release workflow for an existing tag, use `gh workflow run release.yml --ref v1.2.0-rc.1`.

Preview builds have the application ID `org.client.scrcpy.preview` and install separately from the stable app. They use the runner’s Android debug certificate, which can change between runs.

## Stable signing

Set these repository secrets in **Settings → Secrets and variables → Actions**. Use the same release key for every stable version so Android can update existing installs.

| Secret | Value |
| --- | --- |
| `SIGNING_KEY` | Base64-encoded release keystore |
| `KEY_STORE_PASSWORD` | Keystore password |
| `ALIAS` | Signing key alias |
| `KEY_PASSWORD` | Signing key password |

Keep a secure backup of the keystore. GitHub does not expose saved secret values.
