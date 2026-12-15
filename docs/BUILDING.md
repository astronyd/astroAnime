# Building astroAnime from Source

This guide explains how to build and test **astroAnime** on a clean development environment without any private keys, pre-existing databases, or machine-specific paths.

---

## 1. Fedora Linux Desktop

### Prerequisites (Fedora 40+)

```bash
sudo dnf install -y \
  gcc gcc-c++ pkg-config rpm-build \
  gtk3-devel webkit2gtk4.1-devel libsoup3-devel \
  openssl-devel dbus-devel mesa-libEGL-devel \
  mpv-libs nodejs npm ffmpeg
```

Install Rust (Edition 2024 / Cargo `>= 1.85`):

```bash
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh
```

### Build & Test Commands

```bash
# 1. Install frontend dependencies deterministically from package-lock.json
npm --prefix desktop ci

# 2. (Optional) Generate controlled multi-audio / multi-subtitle MKV fixtures
./scripts/generate-test-media.sh

# 3. Run Rust unit, offline privacy, and libmpv integration tests
cargo test --manifest-path desktop/Cargo.toml

# 4. Typecheck and build the production React UI
npm --prefix desktop run typecheck
npm --prefix desktop run build

# 5. Build a native Fedora x86_64 RPM with remapped build paths
./scripts/build-desktop-rpm.sh

# 6. Run the automated source & binary privacy audit
./scripts/privacy-audit.sh
```

The generated RPM is written to `releases/<version>/linux/astroAnime-<version>-x86_64.rpm` (or `$ASTROANIME_RPM_OUT_DIR` if set).

> **Note on Reproducible Path Remapping:** `scripts/build-desktop-rpm.sh` sets `--remap-path-prefix` for `CARGO_HOME`, the repository root, and `$HOME` so local filesystem paths are not embedded inside the compiled ELF executable.

---

## 2. Android Mobile, Tablet & Android TV

### Prerequisites
- **JDK 21** (`JAVA_HOME` pointing to OpenJDK 21 or `java` on `PATH`)
- **Android SDK** (`compileSdk 35`, `build-tools 35.0.0`, `platform-tools`)
- Set `ANDROID_HOME` (or `ANDROID_SDK_ROOT`), or create an untracked `android/local.properties`:
  ```properties
  sdk.dir=/path/to/your/Android/Sdk
  ```

The Gradle wrapper (`android/gradle/wrapper/gradle-wrapper.properties`) pins Gradle `8.11.1` with its official `distributionSha256Sum` so Gradle verifies the distribution automatically before executing.

### Unit Tests, Lint & Unsigned Builds

Contributors do **not** need production signing keys to compile debug or unsigned release builds:

```bash
# Run Android JVM unit tests (:core and :providers)
./scripts/test-android.sh

# Run Android Lint and assemble debug + unsigned release APKs
cd android
./gradlew \
  :mobile:lintDebug :tv:lintDebug \
  :mobile:assembleDebug :tv:assembleDebug \
  :mobile:assembleRelease :tv:assembleRelease \
  --no-daemon
```

Or use the convenience wrapper to run tests and build debug APKs:

```bash
./scripts/build-android-apks.sh
```

### Local Release Signing (Optional, Maintainers / Personal Builds)

If you want to sign your own release APKs locally with your own keystore:

```bash
./scripts/sign-android-release.sh \
  --keystore "$HOME/.local/share/astroanime-signing/release.p12" \
  --alias "astroanime-release"
```

`keytool` and `apksigner` prompt directly on your interactive terminal for the keystore password—no passwords are read from environment variables or CLI flags. Never commit `.p12`, `.jks`, or `.keystore` files to Git.
