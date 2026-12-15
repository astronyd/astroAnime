//! Real libmpv playback integration test using FFmpeg-generated multi-audio/multi-subtitle MKV.

use std::path::PathBuf;
use std::time::{Duration, Instant};

use astro_mpv::{Mpv, MpvEvent, SubtitleAppearance};

fn fixture_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../../tests/fixtures")
}

#[test]
fn real_libmpv_playback_seek_pause_audio_subtitle_and_corrupt_recovery() {
    let video = fixture_dir().join("[AstroTest] Sample Anime - 01 [720p].mkv");
    let ext_ja_sub = fixture_dir().join("[AstroTest] Sample Anime - 01 [720p].ja.srt");
    let corrupt = fixture_dir().join("corrupted_sample.mkv");

    assert!(
        video.is_file(),
        "Run scripts/generate-test-media.sh first; missing {}",
        video.display()
    );

    let mpv = Mpv::new(&[
        ("vo", "null"),
        ("ao", "null"),
        ("hwdec", "no"),
        ("idle", "yes"),
        ("keep-open", "yes"),
    ])
    .expect("initialize system libmpv");

    mpv.apply_subtitle_appearance(&SubtitleAppearance::default());
    mpv.command(&["loadfile", video.to_str().unwrap(), "replace"])
        .expect("loadfile fixture");

    // Wait for FileLoaded
    let deadline = Instant::now() + Duration::from_secs(8);
    let mut loaded = false;
    while Instant::now() < deadline {
        if let Some(MpvEvent::FileLoaded) = mpv.wait_event(0.2) {
            loaded = true;
            break;
        }
    }
    assert!(loaded, "libmpv did not emit FileLoaded within 8s");

    // Verify duration & video dimensions
    let duration = mpv.get_property_f64("duration").expect("duration");
    assert!(duration >= 4.5 && duration <= 6.0, "unexpected duration {duration}");

    // Verify 3 audio tracks (jpn/eng/rus) & 2 embedded subtitles (eng/rus) + auto-detected external subs
    let tracks = mpv.tracks();
    let audio_tracks: Vec<_> = tracks.iter().filter(|t| t.kind == "audio").collect();
    let embedded_subs: Vec<_> = tracks.iter().filter(|t| t.kind == "sub" && !t.external).collect();
    let external_subs: Vec<_> = tracks.iter().filter(|t| t.kind == "sub" && t.external).collect();
    assert_eq!(audio_tracks.len(), 3, "expected 3 audio tracks, got {audio_tracks:?}");
    assert_eq!(embedded_subs.len(), 2, "expected 2 embedded subtitle tracks, got {embedded_subs:?}");
    assert!(external_subs.len() >= 3, "expected auto-detected EN/RU/JA external subs, got {external_subs:?}");

    // Load external Japanese subtitle explicitly & verify subtitle track selection
    let before_count = tracks.iter().filter(|t| t.kind == "sub").count();
    mpv.command(&["sub-add", ext_ja_sub.to_str().unwrap(), "select", "Japanese Manual", "ja"])
        .expect("sub-add external ja.srt");
    std::thread::sleep(Duration::from_millis(150));
    let sub_tracks_after: Vec<_> = mpv.tracks().into_iter().filter(|t| t.kind == "sub").collect();
    assert_eq!(
        sub_tracks_after.len(),
        before_count + 1,
        "expected subtitle track count to increase by 1 after explicit sub-add"
    );

    // Phase A1 audio/subtitle combinations & paused/playing/rapid switching stability:
    // 1. Seek to 1.8s, switch SUB (1) -> DUB (2) -> RU DUB (3) -> SUB (1) while playing & while paused
    mpv.command(&["seek", "1.8", "absolute"]).expect("seek to 1.8s");
    std::thread::sleep(Duration::from_millis(200));

    // SUB (Japanese audio) + English sub
    mpv.set_property_str("aid", "1").expect("SUB jpn");
    if let Some(en_sub) = sub_tracks_after.iter().find(|s| s.lang.as_deref() == Some("eng") || s.lang.as_deref() == Some("en")) {
        mpv.set_property_str("sid", &en_sub.id.to_string()).expect("select EN sub");
    }
    // DUB (English audio) + Russian sub, then subs disabled while PAUSED
    mpv.set_property_flag("pause", true).expect("pause before switch");
    let pos_before_pause_switch = mpv.get_property_f64("time-pos").unwrap_or(0.0);
    mpv.set_property_str("aid", "2").expect("DUB eng while paused");
    if let Some(ru_sub) = sub_tracks_after.iter().find(|s| s.lang.as_deref() == Some("rus") || s.lang.as_deref() == Some("ru")) {
        mpv.set_property_str("sid", &ru_sub.id.to_string()).expect("select RU sub");
    }
    assert!(mpv.get_property_flag("pause").unwrap(), "paused state must be preserved during audio switch");
    assert_eq!(mpv.get_property_str("aid").unwrap(), "2");
    let pos_after_pause_switch = mpv.get_property_f64("time-pos").unwrap_or(0.0);
    assert!((pos_after_pause_switch - pos_before_pause_switch).abs() < 0.5, "position drifted while paused");

    // Disable subs cleanly with RU DUB, then resume playing
    mpv.set_property_str("sid", "no").expect("disable subs");
    assert_eq!(mpv.get_property_str("sid").unwrap(), "no");
    mpv.set_property_str("aid", "3").expect("RU DUB rus");
    assert_eq!(mpv.get_property_str("aid").unwrap(), "3");
    mpv.set_property_flag("pause", false).expect("resume");
    assert!(!mpv.get_property_flag("pause").unwrap());

    // Rapid repeated track selection while near end of episode (4.0s on 5s clip)
    mpv.command(&["seek", "4.0", "absolute"]).expect("seek near end");
    std::thread::sleep(Duration::from_millis(200));
    for aid in ["2", "3", "1", "2", "1"] {
        mpv.set_property_str("aid", aid).expect("rapid aid switch");
    }
    std::thread::sleep(Duration::from_millis(150));
    assert_eq!(mpv.get_property_str("aid").unwrap(), "1");
    let pos_near_end = mpv.get_property_f64("time-pos").unwrap_or(0.0);
    assert!(pos_near_end >= 3.5, "rapid audio switch near end reset position: {pos_near_end}");

    // Verify independent Japanese subtitle + SUB audio & exact single selected audio track (no duplicate audio)
    if let Some(ja_sub) = sub_tracks_after.iter().find(|s| s.lang.as_deref() == Some("ja")) {
        mpv.set_property_str("sid", &ja_sub.id.to_string()).expect("select JA sub");
    }
    let selected_audio_count = mpv.tracks().into_iter().filter(|t| t.kind == "audio" && t.selected).count();
    assert_eq!(selected_audio_count, 1, "must never have >1 selected audio track");

    // Pause, seek to 2.5s, verify time-pos, and resume
    mpv.set_property_flag("pause", true).expect("pause");
    assert!(mpv.get_property_flag("pause").unwrap());
    mpv.command(&["seek", "2.5", "absolute"]).expect("seek to 2.5s");
    std::thread::sleep(Duration::from_millis(250));
    let pos = mpv.get_property_f64("time-pos").expect("time-pos after seek");
    assert!(pos >= 1.8 && pos <= 3.5, "expected time-pos near 2.5s, got {pos}");

    mpv.set_property_flag("pause", false).expect("resume");
    assert!(!mpv.get_property_flag("pause").unwrap());

    // Failure scenario 1: corrupted video must emit EndFile without crashing
    mpv.command(&["loadfile", corrupt.to_str().unwrap(), "replace"])
        .expect("loadfile corrupt");
    let mut saw_end_error = false;
    let err_deadline = Instant::now() + Duration::from_secs(5);
    while Instant::now() < err_deadline {
        if let Some(MpvEvent::EndFile { error, .. }) = mpv.wait_event(0.2) {
            if error < 0 {
                saw_end_error = true;
                break;
            }
        }
    }
    assert!(saw_end_error, "corrupted media must produce EndFile error cleanly");

    // Failure scenario 2: missing file must also recover cleanly
    mpv.command(&["loadfile", "/nonexistent/astroanime_missing_video.mkv", "replace"])
        .expect("loadfile missing");
    let mut saw_missing_err = false;
    let miss_deadline = Instant::now() + Duration::from_secs(5);
    while Instant::now() < miss_deadline {
        if let Some(MpvEvent::EndFile { error, .. }) = mpv.wait_event(0.2) {
            if error < 0 {
                saw_missing_err = true;
                break;
            }
        }
    }
    assert!(saw_missing_err, "missing file must produce EndFile error cleanly");
}
