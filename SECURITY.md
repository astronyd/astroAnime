# Security Policy

## Supported Versions

| Version | Supported |
|---|---|
| `0.1.4` | Yes (current release candidate) |
| `< 0.1.4` | No |

---

## Reporting a Vulnerability

Please **do not** open a public GitHub issue for security vulnerabilities, privacy bypasses, credential leaks, or transport-security regressions.

- **Preferred Channel:** Use **GitHub Private Vulnerability Reporting** (`Security -> Advisories -> Report a vulnerability`) on the repository once enabled upon public release.
- **Fallback:** If Private Vulnerability Reporting is not yet enabled on the repository, open a minimal public issue titled `[Security] Requesting private security contact` **without** disclosing exploit details, tokens, or reproduction payloads, and wait for a private coordination channel.

Please include:
- Affected platform (`Desktop Linux`, `Android Mobile/Tablet`, or `Android TV`) and version
- Clear description of the vulnerability and potential impact
- Minimal reproduction steps using sanitized/synthetic test inputs

### Sensitive Information Handling
Never attach or paste:
- Passwords or Jellyfin access tokens
- Private signing keystores (`.p12`, `.jks`) or passphrases
- Signed or expiring media URLs containing tokens
- Personal watch history or local SQLite/Room database files

---

## Release & Signing Verification

Official release builds are distributed with verified `SHA256SUMS.txt` checksums.

### Verifying Package Checksums
```bash
sha256sum -c SHA256SUMS.txt
```

### Verifying Android Release APK Signatures
Official Android Mobile (`io.github.astronyd.astroanime`) and Android TV (`io.github.astronyd.astroanime.tv`) release APKs share a single `RSA 4096` production certificate signed with APK Signature Schemes v2 and v3:

```bash
apksigner verify --verbose --print-certs astroAnime-Mobile-<version>-release.apk
apksigner verify --verbose --print-certs astroAnime-TV-<version>-release.apk
```

Expected certificate fingerprint:
- **Subject DN:** `CN=astroAnime Release, O=Justin, C=UZ`
- **Certificate SHA-256:** `9c93a3008c3d5805e2043f9c885a548a13b1a02a5ba796507a54540689d100cf`
- **Public Key SHA-256:** `0397788130149cbf263356e9ce687f862f5dbd39631377df3a8b481409ef9506`

Do not install any APK claiming to be an official astroAnime release if its certificate SHA-256 digest does not match the fingerprint above.
