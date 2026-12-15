//! AniSkip v2 public community intro/ending skip-time client.

use std::time::Duration;

use reqwest::Client;
use serde_json::Value;

use crate::models::SkipInterval;
use crate::privacy::{NetworkFeature, PrivacyGate};

#[derive(Clone)]
pub struct AniSkipClient {
    http: Client,
    privacy: PrivacyGate,
}

impl AniSkipClient {
    pub fn new(privacy: PrivacyGate) -> Self {
        let http = Client::builder()
            .user_agent(concat!("astroAnime/", env!("CARGO_PKG_VERSION")))
            .timeout(Duration::from_secs(8))
            .build()
            .expect("reqwest client");
        Self { http, privacy }
    }

    pub async fn skip_times(&self, mal_id: i64, episode: i32, episode_length: f64) -> Vec<SkipInterval> {
        let url = format!(
            "https://api.aniskip.com/v2/skip-times/{mal_id}/{episode}?types=op&types=ed&episodeLength={episode_length:.0}"
        );
        if self.privacy.check(NetworkFeature::SkipTimes, None, &url).is_err() {
            return Vec::new();
        }
        let Ok(resp) = self.http.get(&url).send().await else {
            return Vec::new();
        };
        if !resp.status().is_success() {
            return Vec::new();
        }
        let Ok(val) = resp.json::<Value>().await else {
            return Vec::new();
        };
        parse_aniskip_response(&val)
    }
}

pub fn parse_aniskip_response(val: &Value) -> Vec<SkipInterval> {
    if !val.get("found").and_then(Value::as_bool).unwrap_or(false) {
        return Vec::new();
    }
    val.get("results")
        .and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .filter_map(|item| {
                    let kind = item.get("skipType")?.as_str()?.to_owned();
                    let start = item.pointer("/interval/startTime")?.as_f64()?;
                    let end = item.pointer("/interval/endTime")?.as_f64()?;
                    if end > start {
                        Some(SkipInterval {
                            kind,
                            start_seconds: start,
                            end_seconds: end,
                        })
                    } else {
                        None
                    }
                })
                .collect()
        })
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_aniskip_op_and_ed() {
        let sample = serde_json::json!({
            "found": true,
            "results": [
                {"skipType": "op", "interval": {"startTime": 3.2, "endTime": 93.2}},
                {"skipType": "ed", "interval": {"startTime": 1417.1, "endTime": 1507.1}}
            ]
        });
        let items = parse_aniskip_response(&sample);
        assert_eq!(items.len(), 2);
        assert_eq!(items[0].kind, "op");
        assert!((items[1].end_seconds - 1507.1).abs() < 0.01);
    }
}
