# Releasing Beemio

1. Push the version tag `vX.Y.Z` that matches `APP_VERSION`. The release notes workflow creates the release.
2. The `Release Packages` workflow builds the published Stade Core source pinned in the workflow and runs the desktop tests. It builds the Windows and Linux packages and checks the Core library, Tor and licenses inside every package. It then attaches the packages without overwriting existing assets.
3. The Android APK and the macOS DMG are built from the same tag and signed outside CI: Android with the release key, macOS with Developer ID, then notarized and stapled. Attach them to the release.
4. Run `Release Manifest` with the tag and the `sha256:name` list of every package. It signs `beemio-release.txt` and `beemio-release.sig`, which the in-app updater verifies.
