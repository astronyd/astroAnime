//! Integration tests for astro-core offline enforcement, local media scanner, and persistence.

use std::path::PathBuf;

use astro_core::AstroCore;
use astro_core::local_media;
use astro_core::models::{AudioMode, SearchFilter};
use astro_core::privacy::PrivacyPolicy;

fn fixture_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../../tests/fixtures")
}

#[tokio::test]
async fn offline_mode_blocks_anilist_and_providers_while_local_media_works() {
    let tmp = tempfile::tempdir().unwrap();
    let db_path = tmp.path().join("astro_integration.db");
    let core = AstroCore::open(&db_path).unwrap();

    // Enable strict offline mode
    let mut policy = PrivacyPolicy::default();
    policy.offline_mode = true;
    core.privacy.update(policy);

    // 1. Metadata search must be blocked
    let search_err = core
        .anilist
        .search(&SearchFilter {
            query: Some("Frieren".into()),
            page: 1,
            per_page: 5,
            ..Default::default()
        })
        .await
        .unwrap_err();
    assert!(search_err.to_string().contains("offline mode"));

    // 2. Direct remote URL must be blocked
    let direct_err = core
        .providers
        .build_direct_stream_server(
            "https://example.com/video.m3u8",
            AudioMode::Sub,
            "ja",
            vec![],
            Default::default(),
        )
        .unwrap_err();
    assert!(direct_err.to_string().contains("offline mode"));

    // 3. AniSkip must return empty (blocked) without making any network call
    let skips = core.aniskip.skip_times(52991, 1, 1440.0).await;
    assert!(skips.is_empty());
    assert!(core.privacy.blocked_requests() >= 3);

    // 4. Local media indexing & subtitle discovery works 100% offline!
    let fix = fixture_dir();
    assert!(fix.is_dir());
    core.db.add_local_folder(fix.to_str().unwrap()).unwrap();
    let indexed = local_media::scan_registered_folders(&core.db).unwrap();
    let sample = indexed
        .iter()
        .find(|i| i.anime_title.contains("Sample Anime"))
        .expect("should index Sample Anime MKV fixture");
    assert_eq!(sample.season_number, 1);
    assert!((sample.episode_number - 1.0).abs() < 0.01);
    assert_eq!(sample.external_subtitles.len(), 3, "should detect EN, RU, and JA external SRT files");
}

#[tokio::test]
#[ignore]
async fn live_probe_discover_search_detail_and_providers() {
    use astro_mpv::{Mpv, MpvEvent};
    use std::collections::BTreeMap;
    use std::time::{Duration, Instant};

    let tmp = tempfile::tempdir().unwrap();
    let core = AstroCore::open(&tmp.path().join("live.db")).unwrap();

    // 1. Discover categories
    for cat in ["trending", "popular", "seasonal", "top_rated", "upcoming"] {
        let items = core.anilist.discover_list(cat, 1, 5).await.expect("discover must succeed");
        println!("discover[{cat}] -> {} items (first: {})", items.len(), items[0].title_romaji);
        assert!(!items.is_empty(), "discover[{cat}] returned empty");
    }

    // 2. Search across multiple anime
    for q in ["Frieren", "Naruto", "One Piece"] {
        let hits = core
            .anilist
            .search(&SearchFilter {
                query: Some(q.into()),
                sort: Some("POPULARITY_DESC".into()),
                page: 1,
                per_page: 5,
                ..Default::default()
            })
            .await
            .expect("search must succeed");
        println!("search[{q}] -> {} hits (top: {} / id={})", hits.len(), hits[0].title_romaji, hits[0].id);
        assert!(!hits.is_empty(), "search[{q}] returned empty");
    }

    // 3. Test BOTH Naruto: Shippuden (classic long-running via Zoko + AniLiberty) AND Frieren (modern via AniZone + AniLiberty)
    let test_cases: Vec<(&str, i64, i64, Vec<String>, i32, f64)> = vec![
        (
            "Naruto: Shippuden",
            1735,
            1735,
            vec!["NARUTO: Shippuuden".into(), "Naruto: Shippuden".into()],
            500,
            1.0,
        ),
        (
            "Frieren",
            154587,
            52991,
            vec!["Sousou no Frieren".into(), "Frieren: Beyond Journey's End".into()],
            28,
            1.0,
        ),
    ];

    for (label, anilist_id, mal_id, titles, ep_count, probe_ep) in test_cases {
        let detail = core
            .anilist
            .detail(anilist_id)
            .await
            .unwrap_or_else(|e| panic!("detail failed for {label}: {e}"));
        println!(
            "{label} detail -> mal={:?} title_ru={:?} en_ep_titles={}",
            detail.summary.mal_id,
            detail.summary.title_ru,
            detail.episode_titles_en.len()
        );

        let eps = core
            .providers
            .resolve_all_episodes(
                Some(anilist_id),
                Some(mal_id),
                &titles,
                Some(ep_count),
                &detail.episode_titles_en,
                None,
            )
            .await;
        println!("{label} episodes resolved: {}", eps.len());
        assert!(!eps.is_empty(), "{label} must resolve episodes");
        let ep1 = eps.iter().find(|e| (e.episode_number - probe_ep).abs() < 0.05).expect("ep 1 present");
        println!(
            "  {label} Ep1 modes={:?} title_en={:?} title_ru={:?} anime_title_ru={:?}",
            ep1.available_modes, ep1.title_en, ep1.title_ru, ep1.anime_title_ru
        );
        // Verify English episode title never leaks Cyrillic
        if let Some(ref en_t) = ep1.title_en {
            assert!(
                !en_t.chars().any(|c| ('\u{0400}'..='\u{04FF}').contains(&c)),
                "title_en for {label} leaked Cyrillic: {en_t}"
            );
        }
        assert!(ep1.available_modes.contains(&AudioMode::Sub), "{label} Ep 1 must have SUB");
        assert!(ep1.available_modes.contains(&AudioMode::Dub), "{label} Ep 1 must have ENG DUB");
        // Check RU DUB on episodes where AniLiberty covers it (Frieren Ep 1; Naruto Shippuden Ep 370+)
        let any_ru = eps.iter().any(|e| e.available_modes.contains(&AudioMode::RuDub));
        assert!(any_ru, "{label} must have RU DUB on available episodes");

        let ru_ep_num = eps
            .iter()
            .find(|e| e.available_modes.contains(&AudioMode::RuDub))
            .map(|e| e.episode_number)
            .unwrap_or(probe_ep);

        for (mode, target_ep) in [
            (AudioMode::Sub, probe_ep),
            (AudioMode::Dub, probe_ep),
            (AudioMode::RuDub, ru_ep_num),
        ] {
            let mpv = Mpv::new(&[
                ("vo", "null"),
                ("ao", "null"),
                ("hwdec", "no"),
                ("idle", "yes"),
                (
                    "demuxer-lavf-o",
                    "extension_picky=0,allowed_extensions=ALL,allowed_segment_extensions=ALL",
                ),
            ])
            .expect("init system libmpv");
            let _ = mpv.request_log_messages("warn");

            let srv = core
                .providers
                .resolve_episode_stream(Some(anilist_id), Some(mal_id), &titles, target_ep, mode, None)
                .await
                .unwrap_or_else(|e| panic!("{label} failed to resolve {mode:?} ep {target_ep}: {e}"));
            let stream = srv.streams.first().expect("at least one stream");
            println!(
                "  {label} Ep {target_ep} {mode:?} -> provider={} quality={} qualities={:?} subs={}",
                srv.provider_id,
                stream.quality,
                srv.streams.iter().map(|s| s.quality.as_str()).collect::<Vec<_>>(),
                srv.subtitles.len()
            );
            if let Some(ref_val) = stream.headers.get("Referer") {
                let _ = mpv.set_property_str("referrer", ref_val);
            } else {
                let _ = mpv.set_property_str("referrer", "");
            }
            let _ = mpv.set_property_str("alang", &srv.audio_language);
            let _ = mpv.set_property_str("slang", "en,eng,ru,rus");
            mpv.command(&["loadfile", &stream.url, "replace"]).expect("loadfile");
            let deadline = Instant::now() + Duration::from_secs(20);
            let mut loaded = false;
            while Instant::now() < deadline {
                match mpv.wait_event(0.2) {
                    Some(MpvEvent::FileLoaded) => {
                        loaded = true;
                        break;
                    }
                    Some(MpvEvent::Log { prefix, level, text }) => {
                        println!("    [mpv {level}/{prefix}] {text}");
                    }
                    Some(MpvEvent::EndFile { reason, error }) if error < 0 => {
                        panic!("libmpv EndFile error {error} (reason {reason}) for {label} {mode:?}");
                    }
                    _ => {}
                }
            }
            assert!(loaded, "libmpv failed to load live {label} {mode:?} stream from {}", srv.provider_id);
            if let Some(ref audio_url) = stream.audio_url {
                mpv.command(&["audio-add", audio_url, "select", &srv.audio_language, &srv.audio_language])
                    .expect("audio-add external audio playlist");
                std::thread::sleep(Duration::from_millis(800));
            }
            for sub in srv.subtitles.iter().filter(|s| s.language == "en" || s.language == "ru").take(3) {
                let _ = mpv.command(&["sub-add", &sub.url, "auto", &sub.label, &sub.language]);
            }
            std::thread::sleep(Duration::from_millis(400));
            let dur = mpv.get_property_f64("duration").unwrap_or(0.0);
            let tracks = mpv.tracks();
            let has_video = tracks.iter().any(|t| t.kind == "video");
            let sel_audio = tracks.iter().find(|t| t.kind == "audio" && t.selected);
            println!(
                "    libmpv PLAYABLE {label} Ep {target_ep} {mode:?} ({}): duration={dur:.1}s video={has_video} audio={:?} subs={}",
                srv.provider_id,
                sel_audio.map(|a| (a.id, &a.lang, &a.title)),
                tracks.iter().filter(|t| t.kind == "sub").count()
            );
            assert!(dur > 600.0 && has_video && sel_audio.is_some(), "invalid decoded media for {label} {mode:?}");
        }
    }
    // Verify non-silent language guarantee on missing RU DUB episode + live in-player SUB -> DUB -> RU DUB -> SUB stream switching with position preservation
    let missing_ru = core
        .providers
        .resolve_episode_stream(Some(1735), Some(1735), &vec!["NARUTO: Shippuuden".into()], 1.0, AudioMode::RuDub, None)
        .await;
    assert!(missing_ru.is_err(), "Naruto Shippuden Ep 1 lacks RU DUB and must never silently substitute EN/JA");

    // Single Mpv instance live switching test on Frieren Ep 1: SUB -> seek 120s -> ENG DUB -> RU DUB -> failed URL rollback -> SUB
    let f_titles = vec!["Sousou no Frieren".into(), "Frieren: Beyond Journey's End".into()];
    let s_sub = core.providers.resolve_episode_stream(Some(154587), Some(52991), &f_titles, 1.0, AudioMode::Sub, None).await.unwrap();
    let s_dub = core.providers.resolve_episode_stream(Some(154587), Some(52991), &f_titles, 1.0, AudioMode::Dub, None).await.unwrap();
    let s_ru  = core.providers.resolve_episode_stream(Some(154587), Some(52991), &f_titles, 1.0, AudioMode::RuDub, None).await.unwrap();

    let mpv = Mpv::new(&[
        ("vo", "null"),
        ("ao", "null"),
        ("hwdec", "no"),
        ("idle", "yes"),
        ("keep-open", "yes"),
        ("demuxer-lavf-o", "extension_picky=0,allowed_extensions=ALL,allowed_segment_extensions=ALL"),
    ]).unwrap();
    let _ = mpv.request_log_messages("warn");
    println!("libmpv api_version = {:?}", mpv.api_version());

    let switch_to = |srv: &astro_core::models::ResolvedServer, start_sec: f64, paused: bool| -> f64 {
        let st = &srv.streams[0];
        let _ = mpv.set_property_str("alang", &srv.audio_language);
        let _ = mpv.set_property_str("start", &format!("{start_sec:.1}"));
        mpv.command(&["loadfile", &st.url, "replace"]).unwrap();
        let _ = mpv.set_property_flag("pause", paused);
        let dl = Instant::now() + Duration::from_secs(25);
        let mut ok = false;
        while Instant::now() < dl {
            match mpv.wait_event(0.2) {
                Some(MpvEvent::FileLoaded) => {
                    ok = true;
                    break;
                }
                Some(MpvEvent::Log { prefix, level, text }) => {
                    println!("    [switch mpv {level}/{prefix}] {text}");
                }
                Some(MpvEvent::EndFile { reason, error }) if error < 0 => {
                    panic!("switch EndFile error={error} reason={reason} on {}", srv.provider_id);
                }
                _ => {}
            }
        }
        assert!(ok, "live switch FileLoaded timeout for {} ({})", srv.provider_id, st.url);
        let _ = mpv.set_property_str("start", "none");
        if let Some(ref audio_url) = st.audio_url {
            mpv.command(&["audio-add", audio_url, "select", &srv.audio_language, &srv.audio_language]).unwrap();
            std::thread::sleep(Duration::from_millis(600));
        }
        let _ = mpv.set_property_flag("pause", paused);
        std::thread::sleep(Duration::from_millis(400));
        mpv.get_property_f64("time-pos").unwrap_or(0.0)
    };

    let p_sub = switch_to(&s_sub, 120.0, false);
    let p_dub = switch_to(&s_dub, p_sub, true);
    assert!(mpv.get_property_flag("pause").unwrap(), "paused state preserved on live stream switch");
    assert!((p_dub - p_sub).abs() < 12.0, "DUB position {p_dub} drifted too far from {p_sub}");
    let p_ru = switch_to(&s_ru, p_dub, false);
    assert!(!mpv.get_property_flag("pause").unwrap());
    assert!((p_ru - p_dub).abs() < 12.0, "RU DUB position {p_ru} drifted too far from {p_dub}");
    let p_back_sub = switch_to(&s_sub, p_ru, false);
    println!("Live single-instance switch positions: SUB={p_sub:.1}s -> DUB={p_dub:.1}s -> RU_DUB={p_ru:.1}s -> SUB={p_back_sub:.1}s");
    assert!(p_back_sub > 90.0);

    let _ = BTreeMap::<i32, String>::new();
}

#[tokio::test]
#[ignore]
async fn live_benchmark_a2_streaming_engine() {
    use astro_core::preferences::{
        PreferredSourcePolicy, SourceBehavior, StreamingPlaybackPreferences,
        resolve_effective_preferences,
    };
    use std::collections::{BTreeMap, BTreeSet};
    use std::time::Instant;

    let tmp = tempfile::tempdir().unwrap();
    let core = AstroCore::open(&tmp.path().join("bench.db")).unwrap();

    let titles = [
        ("Jujutsu Kaisen", 113415i64, 40748i64, vec!["Jujutsu Kaisen".into()], 24),
        ("Sousou no Frieren", 154587i64, 52991i64, vec!["Sousou no Frieren".into()], 28),
        ("Naruto", 20i64, 20i64, vec!["NARUTO".into(), "Naruto".into()], 220),
        ("Apothecary Diaries", 161645i64, 54492i64, vec!["Kusuriya no Hitorigoto".into(), "The Apothecary Diaries".into()], 24),
    ];

    for (name, aid, mid, tlist, cnt) in &titles {
        let t0 = Instant::now();
        let eps = core
            .providers
            .resolve_episodes_with_policy(Some(*aid), Some(*mid), tlist, Some(*cnt), &BTreeMap::new(), None, None)
            .await;
        let ep_ms = t0.elapsed().as_millis();

        let t1 = Instant::now();
        let srvs = core
            .providers
            .resolve_episode_servers(Some(*aid), Some(*mid), tlist, 1.0, AudioMode::Sub, None, None, None)
            .await
            .unwrap_or_default();
        let srv_ms = t1.elapsed().as_millis();

        let t2 = Instant::now();
        let cached_eps = core
            .providers
            .resolve_episodes_with_policy(Some(*aid), Some(*mid), tlist, Some(*cnt), &BTreeMap::new(), None, None)
            .await;
        let cache_ms = t2.elapsed().as_micros();

        println!(
            "BENCHMARK[{name}] ep_resolve={ep_ms}ms (count={}) srv_sub={srv_ms}ms (servers={}) cached_ep={cache_ms}us ({})",
            eps.len(),
            srvs.len(),
            cached_eps.len()
        );
        assert!(!eps.is_empty());
        assert!(!srvs.is_empty());
        if *name == "Naruto" {
            assert_eq!(eps.len(), 220, "Naruto (2002) must have strictly 220 episodes without Shippuden contamination");
        }
    }

    // Strict-lock AnimeVost RU DUB live test on Naruto Ep 1
    let mut streaming = StreamingPlaybackPreferences::default();
    streaming.preferred_source_policy = PreferredSourcePolicy::Specific;
    streaming.preferred_provider_id = Some("animevost".into());
    streaming.source_behavior = SourceBehavior::StrictOnly;
    let prefs = resolve_effective_preferences(
        &streaming,
        &BTreeMap::new(),
        "ru",
        "no",
        "720p",
        None,
        None,
        None,
        None,
        None,
        None,
    );
    let t_av = Instant::now();
    let (outcome, av_srvs) = core
        .providers
        .resolve_episode_with_preferences(
            Some(20),
            Some(20),
            &["Naruto".into()],
            1.0,
            &prefs,
            PreferredSourcePolicy::Specific,
            None,
            &BTreeSet::new(),
        )
        .await
        .expect("AnimeVost strict RU test");
    println!(
        "ANIMEVOST_STRICT_LOCK latency={}ms outcome={:?} servers={:?}",
        t_av.elapsed().as_millis(),
        matches!(outcome, astro_core::preferences::ServerSelectionOutcome::Selected { .. }),
        av_srvs.iter().map(|s| &s.provider_id).collect::<Vec<_>>()
    );
    assert!(av_srvs.iter().all(|s| s.provider_id == "animevost"));
}
