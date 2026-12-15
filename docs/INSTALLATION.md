# Installing astroAnime

## 1. Verify Downloads Before Installing

Verify the SHA-256 checksum of any downloaded package against the release `SHA256SUMS.txt`:

```bash
sha256sum -c --ignore-missing SHA256SUMS.txt
```

For Android APKs, also verify the production signing certificate fingerprint documented in [SECURITY.md](../SECURITY.md):

```bash
apksigner verify --verbose --print-certs astroAnime-Mobile-0.1.4-release.apk
apksigner verify --verbose --print-certs astroAnime-TV-0.1.4-release.apk
```

Expected shared certificate SHA-256:
`9c93a3008c3d5805e2043f9c885a548a13b1a02a5ba796507a54540689d100cf`

---

## 2. Fedora Linux Desktop (`x86_64`)

### Fresh Install
```bash
sudo dnf install ./astroAnime-0.1.4-2.fc45.x86_64.rpm
```

### Upgrading an Existing Installation
```bash
sudo dnf upgrade ./astroAnime-0.1.4-2.fc45.x86_64.rpm
```

- Requires system `mpv-libs` (pulled automatically by `dnf` if RPM Fusion or Fedora `mpv-libs` is enabled).
- Your local database (`~/.local/share/io.github.astronyd.astroanime/astroanime.db`), library, watch history, and settings are preserved across upgrades.
- Launch via your application launcher (`astroAnime`) or terminal (`astroanime-desktop`).

---

## 3. Android Phone & Tablet

- **Package ID:** `io.github.astronyd.astroanime`
- **Minimum OS:** Android 8.0 (API 26)
- **File:** `astroAnime-Mobile-0.1.4-release.apk`

1. Transfer the verified APK to your phone or tablet.
2. Open the APK from your file manager and allow installation from that source if prompted, or install via ADB:
   ```bash
   adb install -r astroAnime-Mobile-0.1.4-release.apk
   ```
3. All future official releases signed with the same certificate will upgrade in place without losing local library data.

---

## 4. Android TV & Google TV

- **Package ID:** `io.github.astronyd.astroanime.tv`
- **Minimum OS:** Android 8.0 (API 26)
- **File:** `astroAnime-TV-0.1.4-release.apk`

1. Sideload over your local network using ADB or transfer via USB/file manager:
   ```bash
   adb connect <tv-ip>:5555
   adb install -r astroAnime-TV-0.1.4-release.apk
   ```
2. Launch **astroAnime TV** from the Android TV / Google TV home launcher (`LEANBACK_LAUNCHER`). No mouse or touchscreen is required.

---

## 5. Migrating from an Earlier Debug Build (Android)

Android blocks installing a release-signed APK directly over a debug-signed APK (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). To preserve your library and watch history:
1. Open **Settings -> Local Backup & Restore (JSON) -> Export Backup (JSON)** (on Android TV, **Quick Save Downloads** writes to `Download/astroAnime/` so it survives uninstallation).
2. Uninstall the debug APK.
3. Install the official release APK and use **Import Backup (JSON)** to restore your Favorites, Library, Watch History, Playback Progress, and Settings.
