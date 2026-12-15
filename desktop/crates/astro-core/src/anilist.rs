//! AniList GraphQL public catalogue & metadata client with SQLite offline caching.

use std::time::Duration;

use reqwest::Client;
use serde_json::{Value, json};
use thiserror::Error;

use crate::db::Database;
use crate::models::{AnimeDetail, AnimeSummary, CharacterInfo, RelatedAnime, SearchFilter};
use crate::privacy::{NetworkFeature, PrivacyError, PrivacyGate};

pub const ANILIST_ENDPOINT: &str = "https://graphql.anilist.co";
const CACHE_TTL_SECS: i64 = 60 * 30; // 30 min fresh, stale allowed when offline

#[derive(Debug, Error)]
pub enum MetadataError {
    #[error(transparent)]
    Privacy(#[from] PrivacyError),
    #[error("HTTP request failed: {0}")]
    Http(#[from] reqwest::Error),
    #[error("API returned status {0}")]
    Status(u16),
    #[error("failed to parse metadata response: {0}")]
    Parse(String),
}

#[derive(Clone)]
pub struct AniListClient {
    http: Client,
    privacy: PrivacyGate,
    db: Database,
}

impl AniListClient {
    pub fn new(privacy: PrivacyGate, db: Database) -> Self {
        let http = Client::builder()
            .user_agent(concat!("astroAnime/", env!("CARGO_PKG_VERSION")))
            .timeout(Duration::from_secs(15))
            .build()
            .expect("reqwest client");
        Self { http, privacy, db }
    }

    async fn query_cached(&self, cache_key: &str, query: &str, variables: Value) -> Result<(Value, bool), MetadataError> {
        // Fresh cache hit avoids repeated requests and respects rate limits.
        if let Ok(Some(cached)) = self.db.cache_get(cache_key, false) {
            if let Ok(val) = serde_json::from_str::<Value>(&cached) {
                return Ok((val, true));
            }
        }

        // Check privacy gate before touching the network.
        if let Err(err) = self.privacy.check(NetworkFeature::Metadata, None, ANILIST_ENDPOINT) {
            // Serve stale cached data when offline if available!
            if let Ok(Some(stale)) = self.db.cache_get(cache_key, true) {
                if let Ok(val) = serde_json::from_str::<Value>(&stale) {
                    return Ok((val, true));
                }
            }
            return Err(MetadataError::Privacy(err));
        }

        let resp = self
            .http
            .post(ANILIST_ENDPOINT)
            .json(&json!({ "query": query, "variables": variables }))
            .send()
            .await;

        match resp {
            Ok(r) if r.status().is_success() => {
                let val: Value = r.json().await?;
                // Avoid caching GraphQL error responses or empty media lists
                let has_errors = val.get("errors").is_some();
                let is_empty_page = val
                    .pointer("/data/Page/media")
                    .and_then(Value::as_array)
                    .is_some_and(Vec::is_empty);
                if !has_errors && !is_empty_page {
                    if let Ok(serialized) = serde_json::to_string(&val) {
                        let _ = self.db.cache_set(cache_key, &serialized, CACHE_TTL_SECS);
                    }
                }
                Ok((val, false))
            }
            Ok(r) => {
                let code = r.status().as_u16();
                if let Ok(Some(stale)) = self.db.cache_get(cache_key, true) {
                    if let Ok(val) = serde_json::from_str::<Value>(&stale) {
                        return Ok((val, true));
                    }
                }
                Err(MetadataError::Status(code))
            }
            Err(e) => {
                if let Ok(Some(stale)) = self.db.cache_get(cache_key, true) {
                    if let Ok(val) = serde_json::from_str::<Value>(&stale) {
                        return Ok((val, true));
                    }
                }
                Err(MetadataError::Http(e))
            }
        }
    }

    pub async fn discover_list(&self, category: &str, page: i32, per_page: i32) -> Result<Vec<AnimeSummary>, MetadataError> {
        let page = page.max(1);
        let per_page = per_page.clamp(1, 30);
        let (sort, status): (&str, Option<&str>) = match category {
            "trending" => ("TRENDING_DESC", None),
            "popular" => ("POPULARITY_DESC", None),
            "top_rated" => ("SCORE_DESC", None),
            "upcoming" => ("POPULARITY_DESC", Some("NOT_YET_RELEASED")),
            "seasonal" | "airing" => ("TRENDING_DESC", Some("RELEASING")),
            _ => ("TRENDING_DESC", None),
        };
        let cache_key = format!("anilist:discover:v2:{category}:{page}:{per_page}");
        let query = r#"
        query ($page: Int, $perPage: Int, $sort: [MediaSort], $status: MediaStatus) {
          Page(page: $page, perPage: $perPage) {
            media(type: ANIME, sort: $sort, status: $status, isAdult: false) {
              id
              idMal
              title { romaji english native }
              synonyms
              coverImage { extraLarge large }
              bannerImage
              format
              status
              episodes
              season
              seasonYear
              averageScore
              genres
              description(asHtml: false)
              nextAiringEpisode { episode airingAt }
            }
          }
        }"#;
        let mut vars = serde_json::Map::new();
        vars.insert("page".into(), json!(page));
        vars.insert("perPage".into(), json!(per_page));
        vars.insert("sort".into(), json!([sort]));
        // Omit optional null variables: AniList filters out all results when `status: null` is sent.
        if let Some(st) = status {
            vars.insert("status".into(), json!(st));
        }
        let (val, _) = self.query_cached(&cache_key, query, Value::Object(vars)).await?;
        Ok(parse_media_list(&val))
    }

    pub async fn search(&self, filter: &SearchFilter) -> Result<Vec<AnimeSummary>, MetadataError> {
        let page = filter.page.max(1);
        let per_page = if filter.per_page <= 0 { 24 } else { filter.per_page.clamp(1, 40) };
        let sort = filter.sort.as_deref().unwrap_or("POPULARITY_DESC");
        if let Some(ref q) = filter.query {
            let _ = self.db.record_search_query(q);
        }

        let cache_key = format!(
            "anilist:search:v2:{}:{}:{}:{}:{}:{}:{}:{}:{}",
            filter.query.as_deref().unwrap_or(""),
            filter.genre.as_deref().unwrap_or(""),
            filter.format.as_deref().unwrap_or(""),
            filter.year.unwrap_or(0),
            filter.season.as_deref().unwrap_or(""),
            filter.status.as_deref().unwrap_or(""),
            sort,
            page,
            per_page
        );

        let query = r#"
        query (
          $page: Int, $perPage: Int, $search: String, $genre: String,
          $format: MediaFormat, $seasonYear: Int, $season: MediaSeason,
          $status: MediaStatus, $sort: [MediaSort]
        ) {
          Page(page: $page, perPage: $perPage) {
            media(
              type: ANIME, isAdult: false, search: $search, genre: $genre,
              format: $format, seasonYear: $seasonYear, season: $season,
              status: $status, sort: $sort
            ) {
              id
              idMal
              title { romaji english native }
              synonyms
              coverImage { extraLarge large }
              bannerImage
              format
              status
              episodes
              season
              seasonYear
              averageScore
              genres
              description(asHtml: false)
              nextAiringEpisode { episode airingAt }
            }
          }
        }"#;

        // Only include non-empty variables; sending explicit nulls causes AniList to return empty results.
        let mut vars = serde_json::Map::new();
        vars.insert("page".into(), json!(page));
        vars.insert("perPage".into(), json!(per_page));
        vars.insert("sort".into(), json!([sort]));
        if let Some(q) = filter.query.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            vars.insert("search".into(), json!(q));
        }
        if let Some(g) = filter.genre.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            vars.insert("genre".into(), json!(g));
        }
        if let Some(f) = filter.format.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            vars.insert("format".into(), json!(f));
        }
        if let Some(y) = filter.year.filter(|y| *y > 1900) {
            vars.insert("seasonYear".into(), json!(y));
        }
        if let Some(se) = filter.season.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            vars.insert("season".into(), json!(se));
        }
        if let Some(st) = filter.status.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            vars.insert("status".into(), json!(st));
        }

        let (val, _) = self.query_cached(&cache_key, query, Value::Object(vars)).await?;
        Ok(parse_media_list(&val))
    }

    pub async fn detail(&self, anilist_id: i64) -> Result<AnimeDetail, MetadataError> {
        let cache_key = format!("anilist:detail:v2:{anilist_id}");
        let query = r#"
        query ($id: Int) {
          Media(id: $id, type: ANIME) {
            id
            idMal
            title { romaji english native }
            synonyms
            coverImage { extraLarge large }
            bannerImage
            format
            status
            episodes
            duration
            season
            seasonYear
            averageScore
            genres
            description(asHtml: false)
            nextAiringEpisode { episode airingAt }
            streamingEpisodes { title }
            studios(isMain: true) { nodes { name } }
            relations {
              edges {
                relationType
                node {
                  id
                  type
                  format
                  title { romaji english }
                  coverImage { large }
                }
              }
            }
            characters(perPage: 10, sort: [ROLE, RELEVANCE]) {
              edges {
                role
                node {
                  name { full native }
                  image { medium }
                }
              }
            }
          }
        }"#;
        let (val, from_cache) = self.query_cached(&cache_key, query, json!({ "id": anilist_id })).await?;
        let media = val
            .pointer("/data/Media")
            .ok_or_else(|| MetadataError::Parse("missing Media object".into()))?;
        let summary = parse_media_summary(media).ok_or_else(|| MetadataError::Parse("invalid Media summary".into()))?;

        let mut episode_titles_en = std::collections::BTreeMap::new();
        if let Some(seps) = media.get("streamingEpisodes").and_then(Value::as_array) {
            for (idx, item) in seps.iter().enumerate() {
                if let Some(raw_title) = item.get("title").and_then(Value::as_str) {
                    let (ep_num, clean_title) = parse_streaming_episode_title(raw_title, (idx + 1) as i32);
                    if !clean_title.is_empty() {
                        episode_titles_en.entry(ep_num).or_insert(clean_title);
                    }
                }
            }
        }

        let studios = media
            .pointer("/studios/nodes")
            .and_then(Value::as_array)
            .map(|arr| {
                arr.iter()
                    .filter_map(|n| n.get("name").and_then(Value::as_str).map(str::to_owned))
                    .collect()
            })
            .unwrap_or_default();

        let relations = media
            .pointer("/relations/edges")
            .and_then(Value::as_array)
            .map(|arr| {
                arr.iter()
                    .filter_map(|e| {
                        let node = e.get("node")?;
                        if node.get("type").and_then(Value::as_str) != Some("ANIME") {
                            return None;
                        }
                        let id = node.get("id")?.as_i64()?;
                        let title = node
                            .pointer("/title/english")
                            .and_then(Value::as_str)
                            .or_else(|| node.pointer("/title/romaji").and_then(Value::as_str))?
                            .to_owned();
                        Some(RelatedAnime {
                            id,
                            relation_type: e
                                .get("relationType")
                                .and_then(Value::as_str)
                                .unwrap_or("RELATED")
                                .to_owned(),
                            title,
                            cover_url: node.pointer("/coverImage/large").and_then(Value::as_str).map(str::to_owned),
                            format: node.get("format").and_then(Value::as_str).map(str::to_owned),
                        })
                    })
                    .collect()
            })
            .unwrap_or_default();

        let characters = media
            .pointer("/characters/edges")
            .and_then(Value::as_array)
            .map(|arr| {
                arr.iter()
                    .filter_map(|e| {
                        let node = e.get("node")?;
                        Some(CharacterInfo {
                            name: node.pointer("/name/full").and_then(Value::as_str)?.to_owned(),
                            native_name: node.pointer("/name/native").and_then(Value::as_str).map(str::to_owned),
                            role: e.get("role").and_then(Value::as_str).unwrap_or("SUPPORTING").to_owned(),
                            image_url: node.pointer("/image/medium").and_then(Value::as_str).map(str::to_owned),
                        })
                    })
                    .collect()
            })
            .unwrap_or_default();

        Ok(AnimeDetail {
            summary,
            studios,
            duration_minutes: media.get("duration").and_then(Value::as_i64).map(|d| d as i32),
            relations,
            characters,
            episode_titles_en,
            from_cache,
        })
    }

    /// Compute simple local genre-affinity recommendations from cached/fetched candidates (100% local, zero cloud).
    pub fn rank_local_recommendations(
        &self,
        candidates: &[AnimeSummary],
        favorite_genres: &[String],
        watched_ids: &[i64],
    ) -> Vec<AnimeSummary> {
        let mut scored: Vec<(i32, AnimeSummary)> = candidates
            .iter()
            .filter(|a| !watched_ids.contains(&a.id))
            .map(|a| {
                let genre_hits = a
                    .genres
                    .iter()
                    .filter(|g| favorite_genres.iter().any(|fg| fg.eq_ignore_ascii_case(g)))
                    .count() as i32;
                let base_score = a.average_score.unwrap_or(65);
                (genre_hits * 25 + base_score, a.clone())
            })
            .collect();
        scored.sort_by(|a, b| b.0.cmp(&a.0));
        scored.into_iter().map(|(_, item)| item).take(12).collect()
    }
}

fn parse_media_list(val: &Value) -> Vec<AnimeSummary> {
    val.pointer("/data/Page/media")
        .and_then(Value::as_array)
        .map(|arr| arr.iter().filter_map(parse_media_summary).collect())
        .unwrap_or_default()
}

fn contains_cyrillic(s: &str) -> bool {
    s.chars().any(|c| ('\u{0400}'..='\u{04FF}').contains(&c))
}

fn parse_streaming_episode_title(raw: &str, fallback_num: i32) -> (i32, String) {
    // Typical AniList streamingEpisodes format: "Episode 1 - The End of the Journey"
    let trimmed = raw.trim();
    if let Some(rest) = trimmed.strip_prefix("Episode ") {
        if let Some((num_part, title_part)) = rest.split_once(" - ") {
            if let Ok(n) = num_part.trim().parse::<i32>() {
                return (n, title_part.trim().to_owned());
            }
        }
    }
    (fallback_num, trimmed.to_owned())
}

fn parse_media_summary(m: &Value) -> Option<AnimeSummary> {
    let id = m.get("id")?.as_i64()?;
    let romaji = m
        .pointer("/title/romaji")
        .and_then(Value::as_str)
        .or_else(|| m.pointer("/title/english").and_then(Value::as_str))
        .unwrap_or("Untitled")
        .to_owned();
    let synonyms: Vec<String> = m
        .get("synonyms")
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(|v| v.as_str().map(str::to_owned)).collect())
        .unwrap_or_default();
    let title_ru = synonyms.iter().find(|s| contains_cyrillic(s)).cloned();
    Some(AnimeSummary {
        id,
        mal_id: m.get("idMal").and_then(Value::as_i64),
        title_romaji: romaji,
        title_english: m.pointer("/title/english").and_then(Value::as_str).map(str::to_owned),
        title_native: m.pointer("/title/native").and_then(Value::as_str).map(str::to_owned),
        title_ru,
        synonyms,
        cover_url: m
            .pointer("/coverImage/extraLarge")
            .and_then(Value::as_str)
            .or_else(|| m.pointer("/coverImage/large").and_then(Value::as_str))
            .map(str::to_owned),
        banner_url: m.get("bannerImage").and_then(Value::as_str).map(str::to_owned),
        format: m.get("format").and_then(Value::as_str).map(str::to_owned),
        status: m.get("status").and_then(Value::as_str).map(str::to_owned),
        episodes: m.get("episodes").and_then(Value::as_i64).map(|v| v as i32),
        season: m.get("season").and_then(Value::as_str).map(str::to_owned),
        season_year: m.get("seasonYear").and_then(Value::as_i64).map(|v| v as i32),
        average_score: m.get("averageScore").and_then(Value::as_i64).map(|v| v as i32),
        genres: m
            .get("genres")
            .and_then(Value::as_array)
            .map(|a| a.iter().filter_map(|v| v.as_str().map(str::to_owned)).collect())
            .unwrap_or_default(),
        description: m
            .get("description")
            .and_then(Value::as_str)
            .map(|s| s.replace("<br>", "\n").replace("<i>", "").replace("</i>", "")),
        next_airing_episode: m
            .pointer("/nextAiringEpisode/episode")
            .and_then(Value::as_i64)
            .map(|v| v as i32),
        next_airing_at: m.pointer("/nextAiringEpisode/airingAt").and_then(Value::as_i64),
    })
}
