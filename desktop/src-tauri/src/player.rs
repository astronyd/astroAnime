//! Desktop libmpv playback controller and event emitter.

use std::collections::BTreeMap;
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use astro_core::AstroCore;
use astro_core::models::{ExternalSubtitle, SkipInterval};
use astro_core::preferences::{matches_canonical, normalize_audio_language};
use astro_core::privacy::{NetworkFeature, redact_url};
use astro_mpv::{Mpv, MpvEvent, PropertyValue, SubtitleAppearance, TrackInfo, ffi};
use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter};

use crate::player_linux::{LinuxVideoSurface, detected_gl_info};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PlaybackLoadRequest {
    pub media_key: String,
    pub title: String,
    pub cover_url: Option<String>,
    pub episode_number: f64,
    pub episode_title: Option<String>,
    pub source_kind: String, // "local", "anizone", "aniliberty", "jellyfin", "direct_url"
    pub target: String,      // local file path or authorized http(s) URL
    #[serde(default)]
    pub external_audio_url: Option<String>,
    pub headers: BTreeMap<String, String>,
    pub external_subtitles: Vec<ExternalSubtitle>,
    pub skip_intervals: Vec<SkipInterval>,
    pub start_seconds: Option<f64>,
    pub preferred_audio: Option<String>,
    pub preferred_subtitle: Option<String>,
    #[serde(default)]
    pub start_paused: Option<bool>,
    #[serde(default)]
    pub preserve_speed: Option<f64>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct PlayerSnapshot {
    pub active: bool,
    pub media_key: Option<String>,
    pub title: Option<String>,
    pub episode_number: Option<f64>,
    pub episode_title: Option<String>,
    pub source_kind: Option<String>,
    pub paused: bool,
    pub buffering: bool,
    pub media_ready: bool,
    pub load_generation: u64,
    pub position: f64,
    pub duration: f64,
    pub volume: f64,
    pub muted: bool,
    pub speed: f64,
    pub aspect_mode: String,
    pub hwdec_current: String,
    pub tracks: Vec<TrackInfo>,
    pub skip_intervals: Vec<SkipInterval>,
    pub video_height: Option<i64>,
    pub desired_audio_language: Option<String>,
    pub actual_audio_language: Option<String>,
    pub audio_mismatch_warning: Option<String>,
    pub last_error: Option<String>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(tag = "action", rename_all = "snake_case")]
pub enum PlayerAction {
    TogglePause,
    SetPause { paused: bool },
    SeekAbsolute { seconds: f64 },
    SeekRelative { seconds: f64 },
    SetVolume { volume: f64 },
    SetMute { muted: bool },
    SetSpeed { speed: f64 },
    SetAudioTrack { id: String },
    SetSubtitleTrack { id: String },
    SetSecondarySubtitleTrack { id: String },
    AddExternalSubtitle { path: String },
    SetAudioDelay { seconds: f64 },
    SetSubDelay { seconds: f64 },
    SetAspectMode { mode: String },
    Screenshot { directory: String },
    Stop,
}

#[derive(Debug, Clone, Serialize)]
pub struct PlayerDiagnostics {
    pub libmpv_api: String,
    pub gl_renderer: Option<String>,
    pub video_surface_ready: bool,
    pub hwdec_active: String,
}

struct ActiveMeta {
    media_key: String,
    title: String,
    cover_url: Option<String>,
    episode_number: f64,
    episode_title: Option<String>,
    source_kind: String,
    source_ref: String,
    desired_audio_lang: Option<String>,
    pending_audio: Option<(String, String)>,
    pending_subtitles: Vec<ExternalSubtitle>,
    preferred_subtitle: String,
    start_paused: bool,
    preserve_speed: Option<f64>,
    last_saved_at: Instant,
}

pub struct DesktopPlayer {
    mpv: Mpv,
    surface: Mutex<Option<LinuxVideoSurface>>,
    snapshot: Arc<Mutex<PlayerSnapshot>>,
    active_meta: Arc<Mutex<Option<ActiveMeta>>>,
    load_gen: AtomicU64,
    core: AstroCore,
}

impl DesktopPlayer {
    pub fn new(app: AppHandle, core: AstroCore) -> Result<Arc<Self>, String> {
        let settings = core.db.get_settings().unwrap_or_default();
        let (hwdec_opt, hwdec_codecs) = settings.hwdec.as_mpv_option(detected_gl_info());
        let vol_str = format!("{:.0}", settings.volume.clamp(0.0, 150.0));

        let mut opts: Vec<(&str, &str)> = vec![
            ("vo", "libmpv"),
            ("hwdec", hwdec_opt),
            ("volume", &vol_str),
            ("keep-open", "yes"),
            ("idle", "yes"),
            ("osc", "no"),
            ("osd-level", "0"),
            ("sub-auto", "fuzzy"),
            ("audio-client-name", "astroAnime"),
            ("ytdl", "no"),
            // Allow extensionless signed HLS manifests/segments (e.g. Settlar/ani.pm) in FFmpeg 7+
            (
                "demuxer-lavf-o",
                "extension_picky=0,allowed_extensions=ALL,allowed_segment_extensions=ALL",
            ),
        ];
        if let Some(codecs) = hwdec_codecs {
            opts.push(("hwdec-codecs", codecs));
        }

        let mpv = Mpv::new(&opts).map_err(|e| e.to_string())?;
        mpv.apply_subtitle_appearance(&settings.subtitles);
        let _ = mpv.request_log_messages("warn");

        for (i, (prop, fmt)) in [
            ("pause", ffi::MPV_FORMAT_FLAG),
            ("paused-for-cache", ffi::MPV_FORMAT_FLAG),
            ("time-pos", ffi::MPV_FORMAT_DOUBLE),
            ("duration", ffi::MPV_FORMAT_DOUBLE),
            ("volume", ffi::MPV_FORMAT_DOUBLE),
            ("mute", ffi::MPV_FORMAT_FLAG),
            ("speed", ffi::MPV_FORMAT_DOUBLE),
            ("hwdec-current", ffi::MPV_FORMAT_STRING),
            ("track-list", ffi::MPV_FORMAT_STRING),
            ("height", ffi::MPV_FORMAT_INT64),
        ]
        .into_iter()
        .enumerate()
        {
            let _ = mpv.observe_property((i + 1) as u64, prop, fmt);
        }

        let snapshot = Arc::new(Mutex::new(PlayerSnapshot {
            volume: settings.volume,
            speed: settings.playback_speed,
            aspect_mode: "fit".into(),
            ..Default::default()
        }));
        let active_meta: Arc<Mutex<Option<ActiveMeta>>> = Arc::new(Mutex::new(None));

        let player = Arc::new(Self {
            mpv,
            surface: Mutex::new(None),
            snapshot,
            active_meta,
            load_gen: AtomicU64::new(0),
            core,
        });

        Self::spawn_event_loop(Arc::clone(&player), app);
        Ok(player)
    }

    pub fn attach_to_window(&self, window: &tauri::WebviewWindow) -> Result<(), String> {
        let surface = crate::player_linux::attach(window, &self.mpv)?;
        *self.surface.lock().unwrap() = Some(surface);
        Ok(())
    }

    pub fn diagnostics(&self) -> PlayerDiagnostics {
        let (maj, min) = self.mpv.api_version();
        let ready = self
            .surface
            .lock()
            .unwrap()
            .as_ref()
            .is_some_and(LinuxVideoSurface::is_ready);
        PlayerDiagnostics {
            libmpv_api: format!("{maj}.{min}"),
            gl_renderer: detected_gl_info().map(str::to_owned),
            video_surface_ready: ready,
            hwdec_active: self
                .mpv
                .get_property_str("hwdec-current")
                .unwrap_or_else(|_| "no".into()),
        }
    }

    pub fn snapshot(&self) -> PlayerSnapshot {
        self.snapshot.lock().unwrap().clone()
    }

    pub fn tracks(&self) -> Vec<TrackInfo> {
        self.mpv.tracks()
    }

    pub fn apply_subtitles(&self, style: &SubtitleAppearance) {
        self.mpv.apply_subtitle_appearance(style);
    }

    pub fn load(&self, req: PlaybackLoadRequest) -> Result<PlayerSnapshot, String> {
        // Enforce privacy gate on all remote URLs!
        let is_remote = req.target.starts_with("http://") || req.target.starts_with("https://");
        if is_remote {
            let pid = if req.source_kind == "local" {
                None
            } else {
                Some(req.source_kind.as_str())
            };
            self.core
                .privacy
                .check(NetworkFeature::Streaming, pid, &req.target)
                .map_err(|e| e.to_string())?;
            tracing::info!(
                source = %req.source_kind,
                url = %redact_url(&req.target),
                "loading remote stream into libmpv"
            );
        } else {
            // Verify local file exists and prevent option injection via leading `-`
            let p = Path::new(&req.target);
            if !p.is_file() {
                return Err(format!("Local media file not found: {}", req.target));
            }
        }

        // Apply custom HTTP headers (e.g., Referer / Jellyfin token) without leaking them to logs
        if !req.headers.is_empty() {
            if let Some(referer) = req
                .headers
                .iter()
                .find(|(k, _)| k.eq_ignore_ascii_case("referer"))
                .map(|(_, v)| v.as_str())
            {
                let _ = self.mpv.set_property_str("referrer", referer);
            } else {
                let _ = self.mpv.set_property_str("referrer", "");
            }
            let header_fields = req
                .headers
                .iter()
                .filter(|(k, _)| !k.eq_ignore_ascii_case("referer"))
                .map(|(k, v)| format!("{k}: {v}"))
                .collect::<Vec<_>>()
                .join(",");
            let _ = self.mpv.set_property_str("http-header-fields", &header_fields);
        } else {
            let _ = self.mpv.set_property_str("referrer", "");
            let _ = self.mpv.set_property_str("http-header-fields", "");
        }

        let desired_lang = normalize_audio_language(req.preferred_audio.as_deref());
        if let Some(ref alang) = desired_lang {
            let _ = self.mpv.set_property_str("alang", &canonical_alang_list(alang));
        } else if let Some(ref raw) = req.preferred_audio {
            let _ = self.mpv.set_property_str("alang", raw);
        }
        let pref_sub = req.preferred_subtitle.clone().unwrap_or_else(|| "en".into());
        if pref_sub.eq_ignore_ascii_case("no") || pref_sub.eq_ignore_ascii_case("off") {
            let _ = self.mpv.set_property_str("sid", "no");
            let _ = self.mpv.set_property_str("slang", "");
        } else {
            let _ = self.mpv.set_property_str("sid", "auto");
            let _ = self.mpv.set_property_str("slang", &pref_sub);
        }

        let generation = self.load_gen.fetch_add(1, Ordering::AcqRel) + 1;
        let target_paused = req.start_paused.unwrap_or(false);
        let target_speed = req.preserve_speed.map(|s| s.clamp(0.25, 4.0));

        if let Some(s) = req.start_seconds.filter(|s| *s > 0.25) {
            let _ = self.mpv.set_property_str("start", &format!("{s:.1}"));
        } else {
            let _ = self.mpv.set_property_str("start", "none");
        }

        // Use explicit path/url argument safely
        let target_arg = if !is_remote && req.target.starts_with('-') {
            format!("./{}", req.target)
        } else {
            req.target.clone()
        };

        self.mpv
            .command(&["loadfile", &target_arg, "replace"])
            .map_err(|e| e.to_string())?;

        let _ = self.mpv.set_property_flag("pause", target_paused);
        if let Some(sp) = target_speed {
            let _ = self.mpv.set_property_f64("speed", sp);
        }

        let pending_audio = req.external_audio_url.and_then(|audio_url| {
            if self
                .core
                .privacy
                .check(NetworkFeature::Streaming, Some(req.source_kind.as_str()), &audio_url)
                .is_ok()
            {
                Some((audio_url, req.preferred_audio.clone().unwrap_or_else(|| "ja".into())))
            } else {
                None
            }
        });

        let mut pending_subtitles: Vec<ExternalSubtitle> = req
            .external_subtitles
            .iter()
            .filter(|s| {
                s.language.eq_ignore_ascii_case(&pref_sub)
                    || s.language == "en"
                    || s.language == "ru"
                    || s.language == "ja"
                    || s.language == "und"
            })
            .take(6)
            .cloned()
            .collect();
        if pending_subtitles.is_empty() {
            pending_subtitles = req.external_subtitles.iter().take(4).cloned().collect();
        }

        *self.active_meta.lock().unwrap() = Some(ActiveMeta {
            media_key: req.media_key.clone(),
            title: req.title.clone(),
            cover_url: req.cover_url.clone(),
            episode_number: req.episode_number,
            episode_title: req.episode_title.clone(),
            source_kind: req.source_kind.clone(),
            source_ref: req.target.clone(),
            pending_audio,
            pending_subtitles,
            desired_audio_lang: desired_lang.clone(),
            preferred_subtitle: pref_sub,
            start_paused: target_paused,
            preserve_speed: target_speed,
            last_saved_at: Instant::now(),
        });

        let mut snap = self.snapshot.lock().unwrap();
        snap.active = true;
        snap.media_key = Some(req.media_key);
        snap.title = Some(req.title);
        snap.episode_number = Some(req.episode_number);
        snap.episode_title = req.episode_title;
        snap.source_kind = Some(req.source_kind);
        snap.paused = target_paused;
        snap.buffering = true;
        snap.media_ready = false;
        snap.load_generation = generation;
        if let Some(sp) = target_speed {
            snap.speed = sp;
        }
        if let Some(pos) = req.start_seconds {
            snap.position = pos;
        } else {
            snap.position = 0.0;
        }
        snap.tracks.clear();
        snap.skip_intervals = req.skip_intervals;
        snap.video_height = None;
        snap.desired_audio_language = desired_lang;
        snap.actual_audio_language = None;
        snap.audio_mismatch_warning = None;
        snap.last_error = None;
        Ok(snap.clone())
    }

    pub fn control(&self, action: PlayerAction) -> Result<PlayerSnapshot, String> {
        match action {
            PlayerAction::TogglePause => {
                let paused = self.mpv.get_property_flag("pause").unwrap_or(false);
                self.mpv.set_property_flag("pause", !paused).map_err(|e| e.to_string())?;
                self.persist_progress_now();
            }
            PlayerAction::SetPause { paused } => {
                self.mpv.set_property_flag("pause", paused).map_err(|e| e.to_string())?;
                if paused {
                    self.persist_progress_now();
                }
            }
            PlayerAction::SeekAbsolute { seconds } => {
                let s = format!("{:.2}", seconds.max(0.0));
                self.mpv.command(&["seek", &s, "absolute"]).map_err(|e| e.to_string())?;
                self.persist_progress_now();
            }
            PlayerAction::SeekRelative { seconds } => {
                let s = format!("{seconds:.2}");
                self.mpv.command(&["seek", &s, "relative"]).map_err(|e| e.to_string())?;
            }
            PlayerAction::SetVolume { volume } => {
                let v = volume.clamp(0.0, 150.0);
                self.mpv.set_property_f64("volume", v).map_err(|e| e.to_string())?;
                if let Ok(mut st) = self.core.db.get_settings() {
                    st.volume = v;
                    let _ = self.core.db.save_settings(&st);
                }
            }
            PlayerAction::SetMute { muted } => {
                self.mpv.set_property_flag("mute", muted).map_err(|e| e.to_string())?;
            }
            PlayerAction::SetSpeed { speed } => {
                let sp = speed.clamp(0.25, 4.0);
                self.mpv.set_property_f64("speed", sp).map_err(|e| e.to_string())?;
            }
            PlayerAction::SetAudioTrack { id } => {
                self.mpv.set_property_str("aid", &id).map_err(|e| e.to_string())?;
                if let Ok(track_id) = id.parse::<i64>() {
                    let tracks = self.mpv.tracks();
                    let next_lang = tracks
                        .iter()
                        .find(|t| t.kind == "audio" && t.id == track_id)
                        .and_then(|t| {
                            normalize_audio_language(t.lang.as_deref())
                                .or_else(|| normalize_audio_language(t.title.as_deref()))
                        });
                    if let Some(ref lang) = next_lang {
                        if let Some(ref mut meta) = *self.active_meta.lock().unwrap() {
                            meta.desired_audio_lang = Some(lang.clone());
                        }
                        let mut snap = self.snapshot.lock().unwrap();
                        snap.desired_audio_language = Some(lang.clone());
                        snap.actual_audio_language = Some(lang.clone());
                        snap.audio_mismatch_warning = None;
                    }
                }
            }
            PlayerAction::SetSubtitleTrack { id } => {
                self.mpv.set_property_str("sid", &id).map_err(|e| e.to_string())?;
            }
            PlayerAction::SetSecondarySubtitleTrack { id } => {
                // Used by optional language-learning simultaneous dual subtitles
                self.mpv.set_property_str("secondary-sid", &id).map_err(|e| e.to_string())?;
            }
            PlayerAction::AddExternalSubtitle { path } => {
                self.mpv.command(&["sub-add", &path, "select"]).map_err(|e| e.to_string())?;
            }
            PlayerAction::SetAudioDelay { seconds } => {
                self.mpv
                    .set_property_f64("audio-delay", seconds.clamp(-10.0, 10.0))
                    .map_err(|e| e.to_string())?;
            }
            PlayerAction::SetSubDelay { seconds } => {
                self.mpv
                    .set_property_f64("sub-delay", seconds.clamp(-60.0, 60.0))
                    .map_err(|e| e.to_string())?;
            }
            PlayerAction::SetAspectMode { mode } => {
                match mode.as_str() {
                    "fill" => {
                        let _ = self.mpv.set_property_flag("keepaspect", true);
                        let _ = self.mpv.set_property_f64("panscan", 1.0);
                    }
                    "stretch" => {
                        let _ = self.mpv.set_property_flag("keepaspect", false);
                        let _ = self.mpv.set_property_f64("panscan", 0.0);
                    }
                    _ => {
                        let _ = self.mpv.set_property_flag("keepaspect", true);
                        let _ = self.mpv.set_property_f64("panscan", 0.0);
                    }
                }
                self.snapshot.lock().unwrap().aspect_mode = mode;
            }
            PlayerAction::Screenshot { directory } => {
                let _ = self.mpv.set_property_str("screenshot-directory", &directory);
                self.mpv
                    .command(&["screenshot", "subtitles"])
                    .map_err(|e| e.to_string())?;
            }
            PlayerAction::Stop => {
                self.persist_progress_now();
                let _ = self.mpv.set_property_str("start", "none");
                let _ = self.mpv.command(&["stop"]);
                *self.active_meta.lock().unwrap() = None;
                let mut snap = self.snapshot.lock().unwrap();
                snap.active = false;
                snap.media_ready = false;
                snap.last_error = None;
                snap.video_height = None;
                snap.desired_audio_language = None;
                snap.actual_audio_language = None;
                snap.audio_mismatch_warning = None;
                snap.position = 0.0;
                snap.duration = 0.0;
                snap.tracks.clear();
            }
        }
        Ok(self.snapshot())
    }

    pub fn persist_progress_now(&self) {
        let snap = self.snapshot.lock().unwrap().clone();
        if !snap.active || !snap.media_ready || snap.position < 1.0 {
            return;
        }
        let mut meta_guard = self.active_meta.lock().unwrap();
        let Some(ref mut meta) = *meta_guard else {
            return;
        };
        let selected_audio = snap
            .actual_audio_language
            .as_deref()
            .or_else(|| {
                snap.tracks
                    .iter()
                    .find(|t| t.kind == "audio" && t.selected)
                    .and_then(|t| t.lang.as_deref())
            })
            .or(meta.desired_audio_lang.as_deref());
        let selected_sub = snap
            .tracks
            .iter()
            .find(|t| t.kind == "sub" && t.selected)
            .and_then(|t| t.lang.as_deref());
        let _ = self.core.db.record_watch_progress(
            &meta.media_key,
            &meta.title,
            meta.cover_url.as_deref(),
            meta.episode_number,
            meta.episode_title.as_deref(),
            &meta.source_kind,
            &meta.source_ref,
            snap.position,
            snap.duration,
            selected_audio,
            selected_sub,
        );
        meta.last_saved_at = Instant::now();
    }

    fn spawn_event_loop(player: Arc<Self>, app: AppHandle) {
        std::thread::Builder::new()
            .name("astro-mpv-events".into())
            .spawn(move || {
                let mut last_emit = Instant::now();
                loop {
                    let Some(ev) = player.mpv.wait_event(0.25) else {
                        continue;
                    };
                    let mut should_emit = false;
                    match ev {
                        MpvEvent::Shutdown => break,
                        MpvEvent::FileLoaded => {
                            let _ = player.mpv.set_property_str("start", "none");
                            let (pending_audio, pending_subs, pref_sub, desired_lang, start_paused, preserve_speed) = {
                                let mut guard = player.active_meta.lock().unwrap();
                                if let Some(ref mut meta) = *guard {
                                    (
                                        meta.pending_audio.take(),
                                        std::mem::take(&mut meta.pending_subtitles),
                                        meta.preferred_subtitle.clone(),
                                        meta.desired_audio_lang.clone(),
                                        meta.start_paused,
                                        meta.preserve_speed,
                                    )
                                } else {
                                    (None, Vec::new(), "en".into(), None, false, None)
                                }
                            };
                            if let Some((audio_url, lang)) = pending_audio {
                                let _ = player
                                    .mpv
                                    .command(&["audio-add", &audio_url, "select", &lang, &lang]);
                            }
                            let disable_subs = pref_sub.eq_ignore_ascii_case("no") || pref_sub.eq_ignore_ascii_case("off");
                            let mut selected_sub = false;
                            for sub in pending_subs {
                                let mode = if !disable_subs && !selected_sub && sub.language.eq_ignore_ascii_case(&pref_sub) {
                                    selected_sub = true;
                                    "select"
                                } else {
                                    "auto"
                                };
                                let _ = player
                                    .mpv
                                    .command(&["sub-add", &sub.url, mode, &sub.label, &sub.language]);
                            }
                            if disable_subs {
                                let _ = player.mpv.set_property_str("sid", "no");
                            }
                            let _ = player.mpv.set_property_flag("pause", start_paused);
                            if let Some(sp) = preserve_speed {
                                let _ = player.mpv.set_property_f64("speed", sp);
                            }
                            let (tracks, actual_lang, mismatch_warn) =
                                reconcile_audio_tracks(&player.mpv, desired_lang.as_deref());
                            let mut s = player.snapshot.lock().unwrap();
                            s.tracks = tracks;
                            s.buffering = false;
                            s.media_ready = true;
                            s.paused = start_paused;
                            s.actual_audio_language = actual_lang;
                            s.audio_mismatch_warning = mismatch_warn;
                            should_emit = true;
                        }
                        MpvEvent::EndFile { reason, error } => {
                            player.persist_progress_now();
                            if error < 0 {
                                player.snapshot.lock().unwrap().last_error =
                                    Some(format!("Playback error (code {error}, reason {reason})"));
                            }
                            should_emit = true;
                        }
                        MpvEvent::PropertyChange { name, value } => {
                            let mut s = player.snapshot.lock().unwrap();
                            match (name.as_str(), value) {
                                ("pause", PropertyValue::Flag(b)) => {
                                    s.paused = b;
                                    should_emit = true;
                                }
                                ("paused-for-cache", PropertyValue::Flag(b)) => {
                                    s.buffering = b;
                                    should_emit = true;
                                }
                                ("time-pos", PropertyValue::Double(t)) => {
                                    s.position = t;
                                    if last_emit.elapsed().as_millis() >= 250 {
                                        should_emit = true;
                                    }
                                }
                                ("duration", PropertyValue::Double(d)) => {
                                    s.duration = d;
                                    should_emit = true;
                                }
                                ("volume", PropertyValue::Double(v)) => {
                                    s.volume = v;
                                    should_emit = true;
                                }
                                ("mute", PropertyValue::Flag(m)) => {
                                    s.muted = m;
                                    should_emit = true;
                                }
                                ("speed", PropertyValue::Double(sp)) => {
                                    s.speed = sp;
                                    should_emit = true;
                                }
                                ("hwdec-current", PropertyValue::String(h)) => {
                                    s.hwdec_current = h;
                                    should_emit = true;
                                }
                                ("height", PropertyValue::Int64(h)) if h > 0 => {
                                    s.video_height = Some(h);
                                    should_emit = true;
                                }
                                ("track-list", _) => {
                                    drop(s);
                                    let desired = player
                                        .active_meta
                                        .lock()
                                        .unwrap()
                                        .as_ref()
                                        .and_then(|m| m.desired_audio_lang.clone());
                                    let (tracks, actual_lang, mismatch_warn) =
                                        reconcile_audio_tracks(&player.mpv, desired.as_deref());
                                    let mut s = player.snapshot.lock().unwrap();
                                    s.tracks = tracks;
                                    s.actual_audio_language = actual_lang;
                                    if s.media_ready {
                                        s.audio_mismatch_warning = mismatch_warn;
                                    }
                                    should_emit = true;
                                }
                                _ => {}
                            }
                        }
                        MpvEvent::Log { prefix, level, text } => {
                            if level == "error" || level == "fatal" {
                                tracing::warn!(mpv_prefix = %prefix, %text, "mpv");
                            }
                        }
                        _ => {}
                    }

                    // Periodic persistence every 5 seconds while actively playing
                    let due_save = player
                        .active_meta
                        .lock()
                        .unwrap()
                        .as_ref()
                        .is_some_and(|m| m.last_saved_at.elapsed().as_secs() >= 5);
                    if due_save {
                        player.persist_progress_now();
                    }

                    if should_emit {
                        last_emit = Instant::now();
                        let snap = player.snapshot();
                        let _ = app.emit("player:state", &snap);
                    }
                }
            })
            .expect("spawn mpv event thread");
    }
}

fn canonical_alang_list(canonical: &str) -> String {
    match canonical {
        "ja" => "ja,jpn,jp,japanese".into(),
        "en" => "en,eng,english".into(),
        "ru" => "ru,rus,russian".into(),
        other => other.into(),
    }
}

fn track_canonical_lang(track: &TrackInfo) -> Option<String> {
    normalize_audio_language(track.lang.as_deref())
        .or_else(|| normalize_audio_language(track.title.as_deref()))
}

/// Ensure libmpv has the requested audio track selected when present, avoiding track-0 defaults
/// that conflict with `desired_canonical`. Never alters track selection when compatible.
fn reconcile_audio_tracks(
    mpv: &Mpv,
    desired_canonical: Option<&str>,
) -> (Vec<TrackInfo>, Option<String>, Option<String>) {
    let mut tracks = mpv.tracks();
    let audio_tracks: Vec<&TrackInfo> = tracks.iter().filter(|t| t.kind == "audio").collect();
    if audio_tracks.is_empty() {
        return (tracks, None, None);
    }

    let selected = audio_tracks.iter().copied().find(|t| t.selected);
    let selected_lang = selected.and_then(track_canonical_lang);

    if let Some(desired) = desired_canonical {
        let already_matches = selected_lang
            .as_deref()
            .is_some_and(|sl| matches_canonical(Some(sl), Some(desired)));
        if !already_matches {
            if let Some(target_track) = audio_tracks.iter().copied().find(|t| {
                track_canonical_lang(t)
                    .as_deref()
                    .is_some_and(|l| matches_canonical(Some(l), Some(desired)))
            }) {
                let _ = mpv.set_property_str("aid", &target_track.id.to_string());
                tracks = mpv.tracks();
                let verified_lang = tracks
                    .iter()
                    .find(|t| t.kind == "audio" && t.selected)
                    .and_then(track_canonical_lang)
                    .or_else(|| Some(desired.to_owned()));
                return (tracks, verified_lang, None);
            }
            if let Some(ref actual) = selected_lang {
                if !matches_canonical(Some(actual), Some(desired)) {
                    let warn = Some(format!(
                        "Requested audio '{}' unavailable; playing '{}' track instead.",
                        desired.to_uppercase(),
                        actual.to_uppercase()
                    ));
                    return (tracks, Some(actual.clone()), warn);
                }
            }
        }
    }

    (tracks, selected_lang, None)
}
