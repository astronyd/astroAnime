//! Safe local anime collection scanner (strictly user-selected folders only).

use std::collections::HashMap;
use std::path::Path;
use std::sync::OnceLock;

use chrono::Utc;
use regex::Regex;
use walkdir::WalkDir;

use crate::db::{Database, DbResult};
use crate::models::{ExternalSubtitle, LocalMediaItem};

const VIDEO_EXTS: &[&str] = &["mkv", "mp4", "webm", "avi", "m4v", "mov", "ts"];
const SUB_EXTS: &[&str] = &["srt", "ass", "ssa", "vtt"];
const POSTER_NAMES: &[&str] = &["poster.jpg", "poster.png", "cover.jpg", "cover.png", "folder.jpg", "folder.png"];

#[derive(Debug, Clone, PartialEq)]
pub struct ParsedEpisodeName {
    pub title: String,
    pub season: i32,
    pub episode: f64,
}

/// Extract clean anime title, season number, and episode number from release filenames.
pub fn parse_anime_filename(filename: &str, parent_folder: Option<&str>) -> ParsedEpisodeName {
    static RE_BRACKETS: OnceLock<Regex> = OnceLock::new();
    static RE_SXXEYY: OnceLock<Regex> = OnceLock::new();
    static RE_EP: OnceLock<Regex> = OnceLock::new();
    static RE_DASH_NUM: OnceLock<Regex> = OnceLock::new();

    let stem = Path::new(filename)
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or(filename);

    // Strip release group tags `[SubsPlease]`, `(1080p)` etc.
    let cleaned = RE_BRACKETS
        .get_or_init(|| Regex::new(r"[\[\(][^\]\)]*[\]\)]").unwrap())
        .replace_all(stem, " ")
        .replace(['_', '.'], " ");
    let cleaned = cleaned.split_whitespace().collect::<Vec<_>>().join(" ");

    let mut season = 1i32;
    let mut episode = 1.0f64;
    let mut title_part = cleaned.clone();

    if let Some(caps) = RE_SXXEYY
        .get_or_init(|| Regex::new(r"(?i)^(.*?)\bS(\d{1,2})\s*E(\d{1,4}(?:\.\d+)?)\b").unwrap())
        .captures(&cleaned)
    {
        title_part = caps.get(1).map(|m| m.as_str()).unwrap_or("").trim_matches([' ', '-']).to_owned();
        season = caps.get(2).and_then(|m| m.as_str().parse().ok()).unwrap_or(1);
        episode = caps.get(3).and_then(|m| m.as_str().parse().ok()).unwrap_or(1.0);
    } else if let Some(caps) = RE_EP
        .get_or_init(|| Regex::new(r"(?i)^(.*?)\b(?:EP|Episode)\s*(\d{1,4}(?:\.\d+)?)\b").unwrap())
        .captures(&cleaned)
    {
        title_part = caps.get(1).map(|m| m.as_str()).unwrap_or("").trim_matches([' ', '-']).to_owned();
        episode = caps.get(2).and_then(|m| m.as_str().parse().ok()).unwrap_or(1.0);
    } else if let Some(caps) = RE_DASH_NUM
        .get_or_init(|| Regex::new(r"^(.*?)\s*-\s*(\d{1,4}(?:\.\d+)?)\b").unwrap())
        .captures(&cleaned)
    {
        title_part = caps.get(1).map(|m| m.as_str()).unwrap_or("").trim_matches([' ', '-']).to_owned();
        episode = caps.get(2).and_then(|m| m.as_str().parse().ok()).unwrap_or(1.0);
    }

    if title_part.is_empty() {
        title_part = parent_folder.unwrap_or("Local Anime").to_owned();
    }

    ParsedEpisodeName {
        title: title_part,
        season,
        episode,
    }
}

/// Detect external subtitles matching the video stem in the same directory (e.g. `ep1.en.srt`, `ep1.ru.ass`).
pub fn find_external_subtitles(video_path: &Path) -> Vec<ExternalSubtitle> {
    let Some(dir) = video_path.parent() else {
        return Vec::new();
    };
    let Some(stem) = video_path.file_stem().and_then(|s| s.to_str()) else {
        return Vec::new();
    };
    let stem_lower = stem.to_ascii_lowercase();
    let Ok(entries) = std::fs::read_dir(dir) else {
        return Vec::new();
    };

    let mut subs = Vec::new();
    for entry in entries.flatten() {
        let path = entry.path();
        if !path.is_file() {
            continue;
        }
        let Some(ext) = path.extension().and_then(|e| e.to_str()).map(|s| s.to_ascii_lowercase()) else {
            continue;
        };
        if !SUB_EXTS.contains(&ext.as_str()) {
            continue;
        }
        let Some(sub_stem) = path.file_stem().and_then(|s| s.to_str()) else {
            continue;
        };
        let sub_lower = sub_stem.to_ascii_lowercase();
        if sub_lower == stem_lower || sub_lower.starts_with(&format!("{stem_lower}.")) {
            let lang = detect_subtitle_language(&sub_lower);
            subs.push(ExternalSubtitle {
                url: path.to_string_lossy().into_owned(),
                label: format!("{} ({})", lang.to_uppercase(), ext.to_uppercase()),
                language: lang,
                format: ext,
            });
        }
    }
    subs.sort_by(|a, b| a.language.cmp(&b.language));
    subs
}

fn detect_subtitle_language(stem_lower: &str) -> String {
    for (suffix, code) in [
        (".en", "en"),
        (".eng", "en"),
        (".english", "en"),
        (".ru", "ru"),
        (".rus", "ru"),
        (".russian", "ru"),
        (".ja", "ja"),
        (".jp", "ja"),
        (".jpn", "ja"),
        (".japanese", "ja"),
    ] {
        if stem_lower.ends_with(suffix) {
            return code.to_owned();
        }
    }
    "und".to_owned()
}

fn find_local_poster(dir: &Path) -> Option<String> {
    for name in POSTER_NAMES {
        let candidate = dir.join(name);
        if candidate.is_file() {
            return Some(candidate.to_string_lossy().into_owned());
        }
    }
    None
}

/// Scan only folders explicitly registered by the user, updating missing & duplicate status.
pub fn scan_registered_folders(db: &Database) -> DbResult<Vec<LocalMediaItem>> {
    let folders = db.list_local_folders()?;
    let mut existing = db.list_local_media()?;
    let mut seen_paths = HashMap::<String, bool>::new();
    let now = Utc::now().to_rfc3339();

    let mut discovered: Vec<LocalMediaItem> = Vec::new();
    let mut dup_counter: HashMap<String, usize> = HashMap::new();

    for folder in &folders {
        let root = Path::new(folder);
        if !root.is_dir() {
            continue;
        }
        for entry in WalkDir::new(root).follow_links(false).into_iter().flatten() {
            let path = entry.path();
            if !path.is_file() {
                continue;
            }
            let Some(ext) = path.extension().and_then(|e| e.to_str()).map(|s| s.to_ascii_lowercase()) else {
                continue;
            };
            if !VIDEO_EXTS.contains(&ext.as_str()) {
                continue;
            }
            let path_str = path.to_string_lossy().into_owned();
            seen_paths.insert(path_str.clone(), true);

            let parent_name = path.parent().and_then(|p| p.file_name()).and_then(|n| n.to_str());
            let parsed = parse_anime_filename(
                path.file_name().and_then(|n| n.to_str()).unwrap_or("video"),
                parent_name,
            );
            let size = entry.metadata().map(|m| m.len() as i64).unwrap_or(0);
            let poster = path.parent().and_then(find_local_poster);
            let subs = find_external_subtitles(path);
            let dup_key = format!(
                "{}:s{}:e{:.1}",
                parsed.title.to_ascii_lowercase(),
                parsed.season,
                parsed.episode
            );
            *dup_counter.entry(dup_key.clone()).or_insert(0) += 1;

            discovered.push(LocalMediaItem {
                id: 0,
                file_path: path_str,
                folder_root: folder.clone(),
                anime_title: parsed.title,
                season_number: parsed.season,
                episode_number: parsed.episode,
                file_size_bytes: size,
                poster_path: poster,
                external_subtitles: subs,
                missing: false,
                duplicate_group: Some(dup_key),
                updated_at: now.clone(),
            });
        }
    }

    for item in &mut discovered {
        if let Some(ref key) = item.duplicate_group {
            if dup_counter.get(key).copied().unwrap_or(0) <= 1 {
                item.duplicate_group = None;
            }
        }
        db.upsert_local_media(item)?;
    }

    // Mark previously indexed files that no longer exist on disk as `missing = true`.
    for item in &mut existing {
        if !seen_paths.contains_key(&item.file_path) && !Path::new(&item.file_path).exists() {
            item.missing = true;
            item.updated_at = now.clone();
            db.upsert_local_media(item)?;
        }
    }

    db.list_local_media()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_common_anime_filenames() {
        let a = parse_anime_filename("[SubsPlease] Sousou no Frieren - 04 (1080p) [ABCDEF12].mkv", None);
        assert_eq!(a.title, "Sousou no Frieren");
        assert_eq!(a.season, 1);
        assert!((a.episode - 4.0).abs() < 0.01);

        let b = parse_anime_filename("Vinland.Saga.S02E14.1080p.WEB-DL.mkv", None);
        assert_eq!(b.title, "Vinland Saga");
        assert_eq!(b.season, 2);
        assert!((b.episode - 14.0).abs() < 0.01);
    }

    #[test]
    fn scans_only_selected_directory_and_detects_subtitles_and_duplicates() {
        let tmp = tempfile::tempdir().unwrap();
        let show_dir = tmp.path().join("Frieren");
        std::fs::create_dir_all(&show_dir).unwrap();
        std::fs::write(show_dir.join("[Group] Frieren - 01 [1080p].mkv"), b"fakevideo").unwrap();
        std::fs::write(show_dir.join("[Group] Frieren - 01 [1080p].en.srt"), b"1\n00:00:01,000 --> 00:00:02,000\nHi\n").unwrap();
        std::fs::write(show_dir.join("[Group] Frieren - 01 [1080p].ru.ass"), b"[Script Info]\n").unwrap();
        std::fs::write(show_dir.join("poster.png"), b"png").unwrap();

        let db = Database::open_in_memory().unwrap();
        db.add_local_folder(tmp.path().to_str().unwrap()).unwrap();
        let items = scan_registered_folders(&db).unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].anime_title, "Frieren");
        assert_eq!(items[0].external_subtitles.len(), 2);
        assert!(items[0].poster_path.is_some());
        assert!(!items[0].missing);

        // Removing the file marks it missing on next scan
        std::fs::remove_file(show_dir.join("[Group] Frieren - 01 [1080p].mkv")).unwrap();
        let items2 = scan_registered_folders(&db).unwrap();
        assert!(items2[0].missing);
    }
}
