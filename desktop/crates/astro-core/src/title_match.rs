//! Shared strict anime title & sequel-boundary matcher.
//! Prevents OG vs sequel/spinoff contamination (e.g., Naruto 2002 vs Naruto Shippuden 2007,
//! JJK S1 vs S2, Frieren S1 vs S2/OVA/Movie).

use std::collections::BTreeSet;

use regex::Regex;

const MARKER_ALIASES: &[(&str, &str)] = &[
    ("shippuuden", "shippuuden"),
    ("shippuden", "shippuuden"),
    ("ураганные хроники", "shippuuden"),
    ("2nd season", "season_2"),
    ("season 2", "season_2"),
    ("s2", "season_2"),
    ("второй сезон", "season_2"),
    ("2 сезон", "season_2"),
    ("ii", "season_2"),
    ("3rd season", "season_3"),
    ("season 3", "season_3"),
    ("s3", "season_3"),
    ("третий сезон", "season_3"),
    ("3 сезон", "season_3"),
    ("iii", "season_3"),
    ("4th season", "season_4"),
    ("season 4", "season_4"),
    ("s4", "season_4"),
    ("четвертый сезон", "season_4"),
    ("4 сезон", "season_4"),
    ("iv", "season_4"),
    ("5th season", "season_5"),
    ("season 5", "season_5"),
    ("s5", "season_5"),
    ("part 2", "part_2"),
    ("cour 2", "part_2"),
    ("часть 2", "part_2"),
    ("part 3", "part_3"),
    ("cour 3", "part_3"),
    ("ova", "ova"),
    ("ова", "ova"),
    ("oad", "ova"),
    ("ona", "ona"),
    ("movie", "movie"),
    ("film", "movie"),
    ("фильм", "movie"),
    ("special", "special"),
    ("спецвыпуск", "special"),
    ("recap", "recap"),
    ("boruto", "boruto"),
    ("brotherhood", "brotherhood"),
    ("after story", "after_story"),
    ("final season", "final_season"),
    ("thousand year blood war", "tybw"),
    ("next generations", "next_gen"),
];

pub fn normalize_title_strict(raw: &str) -> String {
    let bracket_re = Regex::new(r"\[[^\]]*]").expect("valid bracket regex");
    let stripped = bracket_re.replace_all(raw, " ");
    stripped
        .chars()
        .map(|c| {
            let c = if c == 'ё' || c == 'Ё' { 'е' } else { c };
            if c.is_alphanumeric() || c.is_whitespace() {
                c
            } else {
                ' '
            }
        })
        .collect::<String>()
        .to_lowercase()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

fn extract_markers(normalized: &str) -> BTreeSet<&'static str> {
    let padded = format!(" {normalized} ");
    MARKER_ALIASES
        .iter()
        .filter_map(|(needle, canonical)| {
            if padded.contains(&format!(" {needle} ")) {
                Some(*canonical)
            } else {
                None
            }
        })
        .collect()
}

pub fn has_compatible_sequel_markers(candidate_names: &[String], target_titles: &[String]) -> bool {
    let norm_targets: Vec<String> = target_titles
        .iter()
        .map(|t| normalize_title_strict(t))
        .filter(|t| t.chars().count() >= 2)
        .collect();
    let mut target_markers: BTreeSet<&'static str> = BTreeSet::new();
    for t in &norm_targets {
        target_markers.extend(extract_markers(t));
    }

    let mut cand_markers: BTreeSet<&'static str> = BTreeSet::new();
    for c in candidate_names {
        let nc = normalize_title_strict(c);
        if nc.chars().count() >= 2 {
            cand_markers.extend(extract_markers(&nc));
        }
    }

    if cand_markers.iter().any(|m| !target_markers.contains(m)) {
        return false;
    }

    let explicit_sequel_targets: Vec<&str> = target_markers
        .iter()
        .copied()
        .filter(|m| {
            m.starts_with("season_")
                || m.starts_with("part_")
                || *m == "shippuuden"
                || *m == "final_season"
        })
        .collect();
    if !explicit_sequel_targets.is_empty()
        && explicit_sequel_targets
            .iter()
            .all(|m| !cand_markers.contains(m))
    {
        return false;
    }

    true
}

pub fn score_candidate_match(
    candidate_names: &[String],
    target_titles: &[String],
    expected_mal_id: Option<i64>,
    candidate_mal_id: Option<i64>,
    expected_year: Option<i32>,
    candidate_year: Option<i32>,
) -> usize {
    if let (Some(exp), Some(cand)) = (expected_mal_id, candidate_mal_id) {
        return if exp == cand { 200 } else { 0 };
    }
    if !has_compatible_sequel_markers(candidate_names, target_titles) {
        return 0;
    }
    if let (Some(ey), Some(cy)) = (expected_year, candidate_year) {
        if (cy - ey).abs() > 1 {
            return 0;
        }
    }

    let norm_targets: Vec<String> = target_titles
        .iter()
        .map(|t| normalize_title_strict(t))
        .filter(|t| t.chars().count() >= 2)
        .collect();
    if norm_targets.is_empty() {
        return 0;
    }

    let mut best = 0usize;
    for raw in candidate_names {
        let nn = normalize_title_strict(raw);
        let n_chars = nn.chars().count();
        if n_chars < 2 {
            continue;
        }
        for t in &norm_targets {
            let t_chars = t.chars().count();
            if nn == *t {
                best = best.max(100);
            } else if nn.contains(t.as_str()) || t.contains(nn.as_str()) {
                let shorter = n_chars.min(t_chars) as f64;
                let longer = n_chars.max(t_chars) as f64;
                if shorter / longer >= 0.45 {
                    let len_diff = n_chars.abs_diff(t_chars);
                    best = best.max(82usize.saturating_sub(len_diff.min(35)));
                }
            }
        }
    }
    if best > 0 {
        if let (Some(ey), Some(cy)) = (expected_year, candidate_year) {
            if (cy - ey).abs() <= 1 {
                best += 15;
            }
        }
    }
    best
}

pub fn is_non_regular_episode_label(label: &str) -> bool {
    let lower = label.trim().to_ascii_lowercase();
    if lower.is_empty() {
        return false;
    }
    let re = Regex::new(
        r"(?i)(?:^|[^[:alpha:]])(ova|oad|ona|special|sp|movie|film|recap|pv|teaser|trailer|анонс|трейлер|фильм|спецвыпуск|ова)(?:$|[^[:alpha:]])",
    )
    .expect("valid regex");
    re.is_match(&lower)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn prevents_naruto_vs_shippuden_and_sequel_contamination() {
        // Naruto (2002, MAL 20) vs Naruto: Shippuuden (2007, MAL 1735)
        let s_shippuden = score_candidate_match(
            &["Наруто Ураганные хроники".into(), "Naruto: Shippuuden".into()],
            &["NARUTO".into(), "Naruto".into()],
            Some(20),
            Some(1735),
            Some(2002),
            Some(2007),
        );
        assert_eq!(s_shippuden, 0);

        // Even WITHOUT MAL ID or Year, sequel token "Shippuuden" must reject OG Naruto
        let s_no_mal = score_candidate_match(
            &["Naruto: Shippuuden".into()],
            &["Naruto".into()],
            None,
            None,
            None,
            None,
        );
        assert_eq!(s_no_mal, 0);

        // Requesting Naruto: Shippuden must NOT accidentally match OG Naruto or Boruto
        let s_wrong_og = score_candidate_match(
            &["Naruto [1-220]".into()],
            &["Naruto: Shippuuden".into()],
            None,
            None,
            None,
            None,
        );
        assert_eq!(s_wrong_og, 0);

        // JJK S1 vs JJK 2nd Season
        assert_eq!(
            score_candidate_match(
                &["Jujutsu Kaisen 2nd Season".into()],
                &["Jujutsu Kaisen".into()],
                None,
                None,
                None,
                None,
            ),
            0
        );
        // Special / OVA label detection
        assert!(is_non_regular_episode_label("OVA 1"));
        assert!(is_non_regular_episode_label("Спецвыпуск 1"));
        assert!(!is_non_regular_episode_label("1 серия"));
    }
}
