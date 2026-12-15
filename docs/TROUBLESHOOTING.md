# Troubleshooting

## Desktop Linux

### `libmpv.so.2` Not Found
Install the system `mpv-libs` package:
```bash
sudo dnf install mpv-libs
```

### `desktop/node_modules` Missing When Building RPM
Run `npm --prefix desktop ci` before `./scripts/build-desktop-rpm.sh`.

### Hardware Decoding Warnings on Mesa / Nouveau
astroAnime automatically defaults to safe software decoding (`hwdec=no`) on Mesa/Nouveau GPUs to avoid CUDA/unsupported VAAPI probe warnings. You can adjust decoding preferences in **Settings -> Playback**.

---

## Android Mobile, Tablet & TV

### Installing Release APK Over a Previous Debug APK Fails (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`)
Android blocks replacing a debug-signed package with a release-signed package directly:
1. Export your local data using **Settings -> Local Backup & Restore (JSON) -> Export Backup (JSON)** (on Android TV, **Quick Save Downloads** saves to `Download/astroAnime/` so it survives uninstall).
2. Uninstall the debug build.
3. Install the production-signed release APK and use **Import Backup (JSON)** to restore your library, watch history, progress, and preferences.

### Self-Hosted Jellyfin Over Plain HTTP on Android
Because Android enforces `<base-config cleartextTrafficPermitted="false">` and Android's XML format does not allow CIDR ranges (`192.168.0.0/16`), raw HTTP LAN IP URLs (such as `http://192.168.1.50:8096`) are blocked by Android OS. Use either:
- **HTTPS** (recommended), or
- A local hostname ending in `.local`, `.lan`, or `.home.arpa` (e.g., `http://jellyfin.local:8096`).

### Gradle Build Cannot Find Android SDK or JDK 21
Set `JAVA_HOME` (OpenJDK 21) and `ANDROID_HOME` (Android SDK 35), or add `sdk.dir=/path/to/Android/Sdk` to an untracked `android/local.properties` file.

### Requested Audio Language Unavailable on Preferred Source
If **Strict Source Locking** (`Selected Source Only`) is active and the locked provider does not carry your requested language for an episode, astroAnime will intentionally notify you instead of silently switching providers or languages. Choose **Select another source for this episode** in the prompt or change **Source Behavior** to **Prefer + Fallback** in Settings.
