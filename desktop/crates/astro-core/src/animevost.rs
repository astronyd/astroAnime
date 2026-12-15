//! AnimeVost Public API v1 provider for Russian-dubbed anime (`ru_dub`).
//! Zero Cloudflare, fast search/playlist REST API, MP4 (`480p`/`720p`) streams
//! with HEAD verification pruning dead `720p` links on legacy episodes.

use std::collections::BTreeMap;

use regex::Regex;
use reqwest::Client;
use serde_json::Value;

use crate::models::{AudioMode, EpisodeStream, ProviderEpisode, ResolvedServer};
use crate::privacy::{NetworkFeature, PrivacyGate};
use crate::title_match::{is_non_regular_episode_label, score_candidate_match};

pub const ANIMEVOST_BASE: &str = "https://api.animevost.org/v1";

#[derive(Debug, Clone)]
pub struct AnimeVostSeries {
    pub id: i64,
    pub title: String,
}

#[derive(Clone)]
pub struct AnimeVostClient {
    http: Client,
    privacy: PrivacyGate,
}

impl AnimeVostClient {
    pub fn new(http: Client, privacy: PrivacyGate) -> Self {
        Self { http, privacy }
    }

    pub async fn search_series(&self, titles: &[String]) -> Option<AnimeVostSeries> {
        let clean_titles: Vec<String> = titles
            .iter()
            .map(|t| t.trim().to_owned())
            .filter(|t| t.chars().count() >= 2)
            .take(4)
            .collect();
        if clean_titles.is_empty() {
            return None;
        }
        let search_url = format!("{ANIMEVOST_BASE}/search");
        self.privacy
            .check(NetworkFeature::Streaming, Some("animevost"), &search_url)
            .ok()?;

        for query in clean_titles.iter().take(3) {
            let encoded = url::form_urlencoded::Serializer::new(String::new())
                .append_pair("name", query)
                .finish();
            let Ok(resp) = self
                .http
                .post(&search_url)
                .header(reqwest::header::CONTENT_TYPE, "application/x-www-form-urlencoded")
                .body(encoded)
                .send()
                .await
            else {
                continue;
            };
            if !resp.status().is_success() {
                continue;
            }
            let Ok(val) = resp.json::<Value>().await else {
                continue;
            };
            if let Some(m) = pick_best_animevost_series(&val, &clean_titles) {
                return Some(m);
            }
        }
        None
    }

    pub async fn fetch_playlist(&self, series: &AnimeVostSeries) -> Vec<ProviderEpisode> {
        let playlist_url = format!("{ANIMEVOST_BASE}/playlist");
        if self
            .privacy
            .check(NetworkFeature::Streaming, Some("animevost"), &playlist_url)
            .is_err()
        {
            return Vec::new();
        }
        let id_str = series.id.to_string();
        let encoded = url::form_urlencoded::Serializer::new(String::new())
            .append_pair("id", &id_str)
            .finish();
        let Ok(resp) = self
            .http
            .post(&playlist_url)
            .header(reqwest::header::CONTENT_TYPE, "application/x-www-form-urlencoded")
            .body(encoded)
            .send()
            .await
        else {
            return Vec::new();
        };
        if !resp.status().is_success() {
            return Vec::new();
        }
        let Ok(val) = resp.json::<Value>().await else {
            return Vec::new();
        };
        parse_animevost_playlist(series, &val)
    }

    /// Older AnimeVost entries sometimes return HTTP 404 on `hd` (`720p`) while `std` (`480p`) works.
    /// Probe with bounded `HEAD` requests on playback selection and prune unreachable URLs.
    pub async fn verify_reachable_streams(&self, streams: &[EpisodeStream]) -> Vec<EpisodeStream> {
        if streams.len() <= 1 {
            return streams.to_vec();
        }
        let mut verified = Vec::new();
        for s in streams {
            if self
                .privacy
                .check(NetworkFeature::Streaming, Some("animevost"), &s.url)
                .is_err()
            {
                continue;
            }
            match self.http.head(&s.url).send().await {
                Ok(resp) if resp.status().as_u16() < 400 => verified.push(s.clone()),
                _ => {}
            }
        }
        if verified.is_empty() {
            streams.to_vec()
        } else {
            verified
        }
    }
}

pub fn pick_best_animevost_series(val: &Value, targets: &[String]) -> Option<AnimeVostSeries> {
    let data = val.get("data").and_then(Value::as_array)?;
    let bracket_re = Regex::new(r"\[[^\]]*]").expect("valid regex");
    let mut best: Option<(usize, AnimeVostSeries)> = None;
    for item in data {
        let Some(id) = item.get("id").and_then(Value::as_i64) else {
            continue;
        };
        let Some(title) = item.get("title").and_then(Value::as_str) else {
            continue;
        };
        let cand_year = item
            .get("year")
            .and_then(|v| v.as_i64().or_else(|| v.as_str().and_then(|s| s.parse().ok())))
            .map(|y| y as i32);
        let cleaned = bracket_re.replace_all(title, " ");
        let parts: Vec<String> = cleaned
            .split('/')
            .map(|p| p.trim().to_owned())
            .filter(|p| p.chars().count() >= 2)
            .collect();
        let cand_names = if parts.is_empty() {
            vec![cleaned.trim().to_owned()]
        } else {
            parts.clone()
        };
        let score = score_candidate_match(&cand_names, targets, None, None, None, cand_year);
        if score >= 55 && best.as_ref().is_none_or(|(bs, _)| score > *bs) {
            let display_ru = parts
                .first()
                .cloned()
                .unwrap_or_else(|| title.split('/').next().unwrap_or(title).trim().to_owned());
            best = Some((
                score,
                AnimeVostSeries {
                    id,
                    title: display_ru,
                },
            ));
        }
    }
    best.map(|(_, m)| m)
}

fn upgrade_animevost_url(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if !trimmed.starts_with("http://") && !trimmed.starts_with("https://") {
        return None;
    }
    if trimmed.len() > 7
        && trimmed[..7].eq_ignore_ascii_case("http://")
        && trimmed.to_ascii_lowercase().contains("animetop.info")
    {
        return Some(format!("https://{}", &trimmed[7..]));
    }
    Some(trimmed.to_owned())
}

pub fn parse_animevost_playlist(series: &AnimeVostSeries, val: &Value) -> Vec<ProviderEpisode> {
    let Some(arr) = val.as_array() else {
        return Vec::new();
    };
    let ep_re = Regex::new(r"(\d+(?:\.\d+)?)").expect("valid ep regex");
    let mut episodes = Vec::new();
    let mut seen_keys = std::collections::BTreeSet::new();
    for item in arr {
        let raw_name = item.get("name").and_then(Value::as_str).unwrap_or("").trim();
        if is_non_regular_episode_label(raw_name) {
            continue;
        }
        let ep_num = ep_re
            .captures(raw_name)
            .and_then(|c| c.get(1))
            .and_then(|m| m.as_str().parse::<f64>().ok())
            .unwrap_or((episodes.len() + 1) as f64);
        let dedup_key = (ep_num * 100.0).round() as i64;
        if !seen_keys.insert(dedup_key) {
            continue;
        }

        let mut streams = Vec::new();
        for (field, label, height) in [("hd", "720p", 720u32), ("std", "480p", 480u32)] {
            if let Some(u) = item.get(field).and_then(Value::as_str).and_then(upgrade_animevost_url) {
                streams.push(EpisodeStream {
                    url: u,
                    format: "mp4".into(),
                    quality: label.into(),
                    height: Some(height),
                    headers: BTreeMap::new(),
                    audio_url: None,
                });
            }
        }
        if streams.is_empty() {
            continue;
        }
        let server = ResolvedServer {
            provider_id: "animevost".into(),
            provider_name: "AnimeVost".into(),
            server_name: "AnimeVost MP4 (RU DUB)".into(),
            audio_mode: AudioMode::RuDub,
            audio_language: "ru".into(),
            dub_studio: Some("AnimeVost".into()),
            streams,
            subtitles: Vec::new(),
            skip_intervals: Vec::new(),
            downloadable: true,
        };
        let ru_title = if raw_name.is_empty() {
            None
        } else {
            Some(raw_name.to_owned())
        };
        episodes.push(ProviderEpisode {
            provider_id: "animevost".into(),
            provider_release_id: series.id.to_string(),
            episode_number: ep_num,
            title: ru_title.clone(),
            title_en: None,
            title_ru: ru_title,
            anime_title_ru: Some(series.title.clone()),
            duration_seconds: None,
            available_modes: vec![AudioMode::RuDub],
            dub_studios: vec!["AnimeVost".into()],
            servers: vec![server],
        });
    }
    episodes
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_animevost_search_and_playlist() {
        let search_json = serde_json::json!({
            "data": [
                { "id": 15, "title": "Наруто Ураганные хроники / Naruto: Shippuuden [1-500]" }
            ]
        });
        let matched = pick_best_animevost_series(&search_json, &["Naruto: Shippuuden".into()]).unwrap();
        assert_eq!(matched.id, 15);
        assert!(matched.title.contains("Наруто"));

        let playlist_json = serde_json::json!([
            {
                "name": "1 серия",
                "hd": "https://video.example.invalid/1-hd.mp4",
                "std": "https://video.example.invalid/1-std.mp4"
            }
        ]);
        let eps = parse_animevost_playlist(&matched, &playlist_json);
        assert_eq!(eps.len(), 1);
        assert_eq!(eps[0].episode_number, 1.0);
        assert_eq!(eps[0].available_modes, vec![AudioMode::RuDub]);
        assert_eq!(eps[0].servers[0].streams[0].quality, "720p");
        assert_eq!(eps[0].servers[0].streams[1].quality, "480p");
    }
}
