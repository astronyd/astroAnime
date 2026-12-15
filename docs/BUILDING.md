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
cargo test --locked --manifest-path desktop/Cargo.toml

# 4. Typecheck and build the production React UI
npm --prefix desktop run typecheck
npm --prefix desktop run build

# 5. Build a native Fedora x86_64 RPM with remapped build paths and NEVRA verification
./scripts/build-desktop-rpm.sh

# 6. Run the automated source & binary privacy audit
./scripts/privacy-audit.sh
```

`scripts/build-desktop-rpm.sh` automatically:
- Cleans stale RPMs from `desktop/target/release/bundle/rpm` before bundling.
- Applies `--remap-path-prefix` for `CARGO_HOME`, the repository root, and `$HOME` so local filesystem paths are not embedded inside the ELF executable.
- Verifies that exactly one RPM was produced, checks exact `NAME-VERSION-RELEASE.ARCH`, and confirms zero `$HOME` path occurrences in the packaged payload.

---

## 2. Android Mobile, Tablet & Android TV

### Prerequisites
- **JDK 21** (`JAVA_HOME` pointing to OpenJDK 21 or `java` on `PATH`)
- **Android SDK** (`compileSdk 35`, `build-tools 35.0.0`, `platform-tools`)
- Set `ANDROID_HOME` (or `ANDROID_SDK_ROOT`), or create an untracked `android/local.properties`:
  ```properties
  sdk.dir=/path/to/your/Android/Sdk
  ```

The Gradle wrapper (`android/gradle/wrapper/gradle-wrapper.properties`) pins Gradle `8.11.1` with its official `distributionSha256Sum` (`f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6`), verified automatically before execution.

### Unit Tests, Lint & Unsigned Builds

Contributors do **not** need private signing keys to compile debug or unsigned release variants:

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

### Independent Contributor Self-Signing (Optional)

`scripts/sign-android-release.sh` separates first-time key creation from release signing and never auto-generates a key during signing:

```bash
# 1. One-time creation of your own contributor keystore (interactive TTY password prompt)
./scripts/sign-android-release.sh \
  --init-keystore \
  --keystore "$HOME/.local/share/astroanime-dev-signing/contributor.p12" \
  --alias "contributor-key"

# 2. Sign your own non-official builds (outputs *-selfsigned.apk)
./scripts/sign-android-release.sh \
  --keystore "$HOME/.local/share/astroanime-dev-signing/contributor.p12" \
  --alias "contributor-key" \
  --contributor-self-sign
```

Official maintainer builds use `--official` (which verifies both Mobile and TV APKs against the published official certificate SHA-256 fingerprint before writing outputs and aborts on any mismatch). Passwords are always entered directly via `keytool`/`apksigner` interactive terminal prompts—never via CLI flags or environment variables.
