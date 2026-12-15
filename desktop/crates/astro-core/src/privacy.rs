//! Centralized privacy enforcement and offline network gate.
//!
//! Zero telemetry, zero analytics, zero tracking identifiers, zero silent background traffic.

use std::collections::BTreeMap;
use std::sync::{Arc, RwLock};

use serde::{Deserialize, Serialize};
use thiserror::Error;
use url::Url;

#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum PrivacyError {
    #[error("network request blocked: offline mode is enabled")]
    OfflineModeActive,
    #[error("network request blocked: feature '{0}' is disabled in Privacy & Network settings")]
    FeatureDisabled(String),
    #[error("network request blocked: provider '{0}' is disabled in Provider settings")]
    ProviderDisabled(String),
    #[error("invalid or disallowed URL scheme: '{0}'")]
    InvalidUrl(String),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NetworkFeature {
    Metadata,
    Streaming,
    SkipTimes,
    RemoteArtwork,
    Downloads,
}

impl NetworkFeature {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Metadata => "metadata",
            Self::Streaming => "streaming",
            Self::SkipTimes => "skip_times",
            Self::RemoteArtwork => "remote_artwork",
            Self::Downloads => "downloads",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct PrivacyPolicy {
    pub offline_mode: bool,
    pub allow_metadata: bool,
    pub allow_streaming: bool,
    pub allow_skip_times: bool,
    pub allow_remote_artwork: bool,
    pub allow_downloads: bool,
    pub enabled_providers: BTreeMap<String, bool>,
}

impl Default for PrivacyPolicy {
    fn default() -> Self {
        let mut enabled_providers = BTreeMap::new();
        enabled_providers.insert("anizone".into(), true);
        enabled_providers.insert("zoko".into(), true);
        enabled_providers.insert("aniliberty".into(), true);
        enabled_providers.insert("animevost".into(), true);
        enabled_providers.insert("jellyfin".into(), true);
        enabled_providers.insert("direct_url".into(), true);
        enabled_providers.insert("local".into(), true);
        Self {
            offline_mode: false,
            allow_metadata: true,
            allow_streaming: true,
            allow_skip_times: true,
            allow_remote_artwork: true,
            allow_downloads: true,
            enabled_providers,
        }
    }
}

/// Thread-safe gate consulted before any outbound network call.
#[derive(Clone)]
pub struct PrivacyGate {
    policy: Arc<RwLock<PrivacyPolicy>>,
    /// Counter of blocked requests for local privacy diagnostics (never leaves the device).
    blocked_count: Arc<std::sync::atomic::AtomicU64>,
}

impl Default for PrivacyGate {
    fn default() -> Self {
        Self::new(PrivacyPolicy::default())
    }
}

impl PrivacyGate {
    pub fn new(policy: PrivacyPolicy) -> Self {
        Self {
            policy: Arc::new(RwLock::new(policy)),
            blocked_count: Arc::new(std::sync::atomic::AtomicU64::new(0)),
        }
    }

    pub fn policy(&self) -> PrivacyPolicy {
        self.policy.read().unwrap().clone()
    }

    pub fn update(&self, policy: PrivacyPolicy) {
        *self.policy.write().unwrap() = policy;
    }

    pub fn blocked_requests(&self) -> u64 {
        self.blocked_count.load(std::sync::atomic::Ordering::Relaxed)
    }

    pub fn check(
        &self,
        feature: NetworkFeature,
        provider_id: Option<&str>,
        target_url: &str,
    ) -> Result<Url, PrivacyError> {
        let parsed = Url::parse(target_url).map_err(|_| PrivacyError::InvalidUrl(redact_url(target_url)))?;
        if parsed.scheme() != "https" && parsed.scheme() != "http" {
            return Err(PrivacyError::InvalidUrl(parsed.scheme().to_owned()));
        }
        if parsed.scheme() == "http" {
            let host = parsed.host_str().unwrap_or("");
            let local_allowed = is_allowed_local_cleartext_host(host)
                && matches!(provider_id, None | Some("jellyfin") | Some("direct_url"));
            if !local_allowed {
                self.blocked_count.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                return Err(PrivacyError::InvalidUrl(format!("cleartext http blocked for non-local host: {host}")));
            }
        }

        let policy = self.policy.read().unwrap();
        if policy.offline_mode {
            self.blocked_count.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            return Err(PrivacyError::OfflineModeActive);
        }

        let feature_allowed = match feature {
            NetworkFeature::Metadata => policy.allow_metadata,
            NetworkFeature::Streaming => policy.allow_streaming,
            NetworkFeature::SkipTimes => policy.allow_skip_times,
            NetworkFeature::RemoteArtwork => policy.allow_remote_artwork,
            NetworkFeature::Downloads => policy.allow_downloads,
        };
        if !feature_allowed {
            self.blocked_count.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            return Err(PrivacyError::FeatureDisabled(feature.as_str().to_owned()));
        }

        if let Some(pid) = provider_id {
            if !policy.enabled_providers.get(pid).copied().unwrap_or(false) {
                self.blocked_count.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                return Err(PrivacyError::ProviderDisabled(pid.to_owned()));
            }
        }

        Ok(parsed)
    }
}

/// Allow cleartext HTTP ONLY on loopback, mDNS `.local`/`.lan`/`.home.arpa`, or RFC1918 LAN IPs.
pub fn is_allowed_local_cleartext_host(host: &str) -> bool {
    let h = host.trim().trim_matches(['[', ']']).to_ascii_lowercase();
    if h.is_empty() {
        return false;
    }
    if matches!(h.as_str(), "localhost" | "127.0.0.1" | "::1" | "10.0.2.2" | "local" | "lan" | "home.arpa")
        || h.ends_with(".local")
        || h.ends_with(".lan")
        || h.ends_with(".home.arpa")
    {
        return true;
    }
    if let Ok(ip) = h.parse::<std::net::Ipv4Addr>() {
        return ip.is_loopback() || ip.is_private() || ip.is_link_local();
    }
    false
}

/// Redact sensitive query parameters (tokens, api keys, passwords) from URLs before logging.
pub fn redact_url(raw: &str) -> String {
    let Ok(mut parsed) = Url::parse(raw) else {
        return "<invalid-url>".to_owned();
    };
    if parsed.password().is_some() {
        let _ = parsed.set_password(Some("REDACTED"));
    }
    if parsed.query().is_some() {
        let pairs: Vec<(String, String)> = parsed
            .query_pairs()
            .map(|(k, v)| {
                let kl = k.to_ascii_lowercase();
                if kl.contains("token")
                    || kl.contains("key")
                    || kl.contains("auth")
                    || kl.contains("pass")
                    || kl.contains("secret")
                    || kl.contains("sig")
                {
                    (k.into_owned(), "REDACTED".to_owned())
                } else {
                    (k.into_owned(), v.into_owned())
                }
            })
            .collect();
        parsed.query_pairs_mut().clear().extend_pairs(pairs);
    }
    parsed.to_string()
}

/// Redact sensitive HTTP header values before logging.
pub fn redact_header_value(name: &str, value: &str) -> String {
    let lower = name.to_ascii_lowercase();
    if lower.contains("authorization")
        || lower.contains("token")
        || lower.contains("cookie")
        || lower.contains("api-key")
        || lower.contains("x-emby")
        || lower.contains("x-mediabrowser")
    {
        "<REDACTED>".to_owned()
    } else {
        value.to_owned()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn offline_mode_blocks_every_feature() {
        let mut policy = PrivacyPolicy::default();
        policy.offline_mode = true;
        let gate = PrivacyGate::new(policy);

        assert_eq!(
            gate.check(NetworkFeature::Metadata, None, "https://graphql.anilist.co"),
            Err(PrivacyError::OfflineModeActive)
        );
        assert_eq!(
            gate.check(NetworkFeature::Streaming, Some("aniliberty"), "https://aniliberty.top/api/v1/anime/releases/9542"),
            Err(PrivacyError::OfflineModeActive)
        );
        assert_eq!(gate.blocked_requests(), 2);
    }

    #[test]
    fn disables_individual_provider_and_redacts_secrets() {
        let mut policy = PrivacyPolicy::default();
        policy.enabled_providers.insert("aniliberty".into(), false);
        let gate = PrivacyGate::new(policy);

        assert_eq!(
            gate.check(NetworkFeature::Streaming, Some("aniliberty"), "https://aniliberty.top/api/v1"),
            Err(PrivacyError::ProviderDisabled("aniliberty".into()))
        );

        let redacted = redact_url("https://user:pass@jf.local:8096/Videos/1/stream?api_key=abc123&quality=1080");
        assert!(!redacted.contains("abc123"));
        assert!(!redacted.contains(":pass@"));
        assert!(redacted.contains("REDACTED"));
        assert_eq!(redact_header_value("X-Emby-Token", "secret-val"), "<REDACTED>");
        assert_eq!(redact_header_value("Authorization", "Bearer xyz"), "<REDACTED>");
        assert_eq!(redact_header_value("Accept", "application/json"), "application/json");
    }

    #[test]
    fn enforces_default_deny_cleartext_and_allows_local_jellyfin() {
        let gate = PrivacyGate::default();
        assert!(matches!(
            gate.check(NetworkFeature::Streaming, Some("direct_url"), "file:///etc/passwd"),
            Err(PrivacyError::InvalidUrl(_))
        ));
        assert!(matches!(
            gate.check(NetworkFeature::Streaming, Some("aniliberty"), "http://public.example.com/feed.m3u8"),
            Err(PrivacyError::InvalidUrl(_))
        ));
        assert!(gate
            .check(NetworkFeature::Streaming, Some("jellyfin"), "http://192.168.1.50:8096/Shows/1/Episodes")
            .is_ok());
        assert!(gate
            .check(NetworkFeature::Streaming, Some("jellyfin"), "http://jellyfin.local:8096/Users/AuthenticateByName")
            .is_ok());
        assert!(gate
            .check(NetworkFeature::Streaming, Some("jellyfin"), "http://evil-wan.example.com:8096/Users/AuthenticateByName")
            .is_err());
    }
}
