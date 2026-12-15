//! Safe dynamic wrapper around system `libmpv` (API 2.x) for astroAnime.

pub mod ffi;

use std::ffi::{CStr, CString, c_int, c_void};
use std::path::PathBuf;
use std::ptr;
use std::sync::Arc;

use libloading::Library;
use serde::{Deserialize, Serialize};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum MpvError {
    #[error("failed to load libmpv shared library: {0}")]
    LoadFailed(String),
    #[error("unsupported libmpv API version {major}.{minor} (need 2.x)")]
    UnsupportedApi { major: u32, minor: u32 },
    #[error("mpv_create returned null")]
    CreateFailed,
    #[error("invalid string containing NUL byte")]
    InteriorNul,
    #[error("mpv error ({code}): {message}")]
    MpvCode { code: i32, message: String },
}

pub type Result<T> = std::result::Result<T, MpvError>;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HwdecMode {
    AutoSafe,
    Software,
    VaapiCopy,
}

impl HwdecMode {
    /// Decide safe default hwdec for Linux GPUs (avoids CUDA/VAAPI VP8 init errors on Mesa Nouveau).
    pub fn recommend_for_gl_renderer(renderer: Option<&str>) -> (&'static str, Option<&'static str>) {
        if let Some(r) = renderer {
            let lower = r.to_ascii_lowercase();
            // Mesa Nouveau / Kepler (GTX 650) or software llvmpipe: avoid CUDA and VP8 VAAPI probes
            if lower.contains("nouveau")
                || lower.contains("nv") && lower.contains("mesa")
                || lower.contains("llvmpipe")
                || lower.contains("softpipe")
            {
                return ("no", None);
            }
            if lower.contains("intel") || lower.contains("amd") || lower.contains("radeon") {
                return ("vaapi-copy", Some("h264,hevc,mpeg2video"));
            }
        }
        ("no", None)
    }

    pub fn as_mpv_option(self, gl_renderer: Option<&str>) -> (&'static str, Option<&'static str>) {
        match self {
            HwdecMode::AutoSafe => Self::recommend_for_gl_renderer(gl_renderer),
            HwdecMode::Software => ("no", None),
            HwdecMode::VaapiCopy => ("vaapi-copy", Some("h264,hevc,mpeg2video")),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SubtitleAppearance {
    pub font: String,
    pub font_size: i64,
    pub color: String,
    pub outline_color: String,
    pub outline_thickness: f64,
    pub background_opacity: f64,
    pub margin_y: i64,
    pub margin_x: i64,
    pub timing_offset: f64,
}

impl Default for SubtitleAppearance {
    fn default() -> Self {
        Self {
            font: "sans-serif".into(),
            font_size: 46,
            color: "#FFFFFF".into(),
            outline_color: "#000000".into(),
            outline_thickness: 2.2,
            background_opacity: 0.0,
            margin_y: 36,
            margin_x: 24,
            timing_offset: 0.0,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TrackInfo {
    pub id: i64,
    #[serde(rename = "type")]
    pub kind: String,
    pub title: Option<String>,
    pub lang: Option<String>,
    pub codec: Option<String>,
    pub selected: bool,
    pub external: bool,
}

#[derive(Debug, Clone)]
pub enum MpvEvent {
    Shutdown,
    StartFile,
    FileLoaded,
    EndFile { reason: i32, error: i32 },
    Seek,
    PlaybackRestart,
    Idle,
    PropertyChange { name: String, value: PropertyValue },
    Log { prefix: String, level: String, text: String },
}

#[derive(Debug, Clone)]
pub enum PropertyValue {
    None,
    String(String),
    Flag(bool),
    Int64(i64),
    Double(f64),
}

struct MpvCore {
    _library: Library,
    api: ffi::MpvSymbols,
    handle: *mut ffi::mpv_handle,
}

// SAFETY: libmpv client API is thread-safe for concurrent property/command calls.
unsafe impl Send for MpvCore {}
unsafe impl Sync for MpvCore {}

impl Drop for MpvCore {
    fn drop(&mut self) {
        if !self.handle.is_null() {
            unsafe {
                (self.api.terminate_destroy)(self.handle);
            }
            self.handle = ptr::null_mut();
        }
    }
}

/// Shared handle to an initialized libmpv instance.
#[derive(Clone)]
pub struct Mpv {
    core: Arc<MpvCore>,
    api_major: u32,
    api_minor: u32,
}

/// Handle passed to the GTK/OpenGL thread to create a `RenderContext`.
#[derive(Clone)]
pub struct RenderCore {
    core: Arc<MpvCore>,
}

/// Active OpenGL render context bound to a `GtkGLArea`.
pub struct RenderContext {
    core: Arc<MpvCore>,
    ctx: *mut ffi::mpv_render_context,
    // Keep boxed update callback alive until context is freed.
    _update_box: Option<*mut Box<dyn Fn() + Send + Sync>>,
}

impl Drop for RenderContext {
    fn drop(&mut self) {
        unsafe {
            (self.core.api.render_context_set_update_callback)(self.ctx, None, ptr::null_mut());
            (self.core.api.render_context_free)(self.ctx);
            if let Some(raw) = self._update_box.take() {
                drop(Box::from_raw(raw));
            }
        }
    }
}

impl RenderContext {
    /// Register callback invoked by mpv when a new video frame is ready.
    pub fn set_update_callback<F>(&mut self, cb: F)
    where
        F: Fn() + Send + Sync + 'static,
    {
        if let Some(old) = self._update_box.take() {
            unsafe {
                (self.core.api.render_context_set_update_callback)(self.ctx, None, ptr::null_mut());
                drop(Box::from_raw(old));
            }
        }
        let boxed: Box<Box<dyn Fn() + Send + Sync>> = Box::new(Box::new(cb));
        let raw = Box::into_raw(boxed);
        unsafe extern "C" fn trampoline(data: *mut c_void) {
            if !data.is_null() {
                let func = unsafe { &*(data as *const Box<dyn Fn() + Send + Sync>) };
                func();
            }
        }
        unsafe {
            (self.core.api.render_context_set_update_callback)(self.ctx, Some(trampoline), raw.cast());
        }
        self._update_box = Some(raw);
    }

    pub fn update(&self) -> u64 {
        unsafe { (self.core.api.render_context_update)(self.ctx) }
    }

    /// Render the current video frame into the given OpenGL FBO.
    ///
    /// # Safety
    /// Caller must ensure a valid OpenGL context is current and `fbo` is framebuffer-complete.
    pub unsafe fn render_gl(&self, fbo: i32, width: i32, height: i32, flip_y: bool) -> Result<()> {
        let mut opengl_fbo = ffi::mpv_opengl_fbo {
            fbo,
            w: width,
            h: height,
            internal_format: 0,
        };
        let mut flip: c_int = if flip_y { 1 } else { 0 };
        let mut block: c_int = 0;
        let mut params = [
            ffi::mpv_render_param {
                param_type: ffi::MPV_RENDER_PARAM_OPENGL_FBO,
                data: ptr::from_mut(&mut opengl_fbo).cast(),
            },
            ffi::mpv_render_param {
                param_type: ffi::MPV_RENDER_PARAM_FLIP_Y,
                data: ptr::from_mut(&mut flip).cast(),
            },
            ffi::mpv_render_param {
                param_type: ffi::MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME,
                data: ptr::from_mut(&mut block).cast(),
            },
            ffi::mpv_render_param {
                param_type: ffi::MPV_RENDER_PARAM_INVALID,
                data: ptr::null_mut(),
            },
        ];
        let code = unsafe { (self.core.api.render_context_render)(self.ctx, params.as_mut_ptr()) };
        check_code(&self.core.api, code)
    }
}

impl RenderCore {
    /// Create an OpenGL render context while the target GL context is current.
    ///
    /// # Safety
    /// Must be called on the thread where the OpenGL context is current.
    pub unsafe fn create_gl_context(
        &self,
        get_proc_address: ffi::GetProcAddressFn,
        proc_ctx: *mut c_void,
    ) -> Result<RenderContext> {
        let mut gl_init = ffi::mpv_opengl_init_params {
            get_proc_address,
            get_proc_address_ctx: proc_ctx,
        };
        let mut params = [
            ffi::mpv_render_param {
                param_type: ffi::MPV_RENDER_PARAM_API_TYPE,
                data: ffi::MPV_RENDER_API_TYPE_OPENGL.as_ptr() as *mut c_void,
            },
            ffi::mpv_render_param {
                param_type: ffi::MPV_RENDER_PARAM_OPENGL_INIT_PARAMS,
                data: ptr::from_mut(&mut gl_init).cast(),
            },
            ffi::mpv_render_param {
                param_type: ffi::MPV_RENDER_PARAM_INVALID,
                data: ptr::null_mut(),
            },
        ];
        let mut ctx: *mut ffi::mpv_render_context = ptr::null_mut();
        let code = unsafe {
            (self.core.api.render_context_create)(&mut ctx, self.core.handle, params.as_mut_ptr())
        };
        check_code(&self.core.api, code)?;
        Ok(RenderContext {
            core: Arc::clone(&self.core),
            ctx,
            _update_box: None,
        })
    }
}

/// Candidate shared library names for system libmpv across platforms.
pub fn default_library_candidates() -> Vec<PathBuf> {
    #[cfg(target_os = "linux")]
    {
        vec![
            PathBuf::from("/usr/lib64/libmpv.so.2"),
            PathBuf::from("/usr/lib/libmpv.so.2"),
            PathBuf::from("libmpv.so.2"),
            PathBuf::from("libmpv.so"),
        ]
    }
    #[cfg(target_os = "windows")]
    {
        vec![PathBuf::from("libmpv-2.dll"), PathBuf::from("mpv-2.dll")]
    }
    #[cfg(target_os = "macos")]
    {
        vec![PathBuf::from("libmpv.2.dylib"), PathBuf::from("/opt/homebrew/lib/libmpv.2.dylib")]
    }
}

fn load_system_libmpv() -> Result<Library> {
    let mut errors = Vec::new();
    for candidate in default_library_candidates() {
        match unsafe { Library::new(&candidate) } {
            Ok(lib) => return Ok(lib),
            Err(e) => errors.push(format!("{}: {}", candidate.display(), e)),
        }
    }
    Err(MpvError::LoadFailed(errors.join("; ")))
}

fn check_code(api: &ffi::MpvSymbols, code: c_int) -> Result<()> {
    if code >= 0 {
        return Ok(());
    }
    let msg = unsafe {
        let p = (api.error_string)(code);
        if p.is_null() {
            "unknown mpv error".to_owned()
        } else {
            CStr::from_ptr(p).to_string_lossy().into_owned()
        }
    };
    Err(MpvError::MpvCode { code, message: msg })
}

impl Mpv {
    /// Load system libmpv, apply pre-init options, and initialize the player core.
    pub fn new(options: &[(&str, &str)]) -> Result<Self> {
        let library = load_system_libmpv()?;
        let api = unsafe { ffi::MpvSymbols::load(&library) }
            .map_err(|e| MpvError::LoadFailed(e.to_string()))?;

        let raw_ver = unsafe { (api.client_api_version)() };
        let major = ((raw_ver >> 16) & 0xFFFF) as u32;
        let minor = (raw_ver & 0xFFFF) as u32;
        if major != 2 {
            return Err(MpvError::UnsupportedApi { major, minor });
        }

        // GTK sets LC_ALL to the user locale during Tauri startup, but libmpv requires
        // LC_NUMERIC = "C" or mpv_create() returns NULL.
        #[cfg(unix)]
        unsafe {
            libc::setlocale(libc::LC_NUMERIC, c"C".as_ptr());
        }

        let handle = unsafe { (api.create)() };
        if handle.is_null() {
            return Err(MpvError::CreateFailed);
        }

        for (name, val) in options {
            let c_name = CString::new(*name).map_err(|_| MpvError::InteriorNul)?;
            let c_val = CString::new(*val).map_err(|_| MpvError::InteriorNul)?;
            let code = unsafe { (api.set_option_string)(handle, c_name.as_ptr(), c_val.as_ptr()) };
            if code < 0 {
                tracing::warn!(option = %name, value = %val, code, "ignoring unsupported pre-init mpv option");
            }
        }

        let init_code = unsafe { (api.initialize)(handle) };
        if let Err(e) = check_code(&api, init_code) {
            unsafe { (api.terminate_destroy)(handle) };
            return Err(e);
        }

        Ok(Self {
            core: Arc::new(MpvCore {
                _library: library,
                api,
                handle,
            }),
            api_major: major,
            api_minor: minor,
        })
    }

    pub fn api_version(&self) -> (u32, u32) {
        (self.api_major, self.api_minor)
    }

    pub fn render_core(&self) -> RenderCore {
        RenderCore {
            core: Arc::clone(&self.core),
        }
    }

    pub fn request_log_messages(&self, level: &str) -> Result<()> {
        let c = CString::new(level).map_err(|_| MpvError::InteriorNul)?;
        let code = unsafe { (self.core.api.request_log_messages)(self.core.handle, c.as_ptr()) };
        check_code(&self.core.api, code)
    }

    pub fn observe_property(&self, userdata: u64, name: &str, format: ffi::mpv_format) -> Result<()> {
        let c = CString::new(name).map_err(|_| MpvError::InteriorNul)?;
        let code = unsafe {
            (self.core.api.observe_property)(self.core.handle, userdata, c.as_ptr(), format)
        };
        check_code(&self.core.api, code)
    }

    pub fn set_property_str(&self, name: &str, value: &str) -> Result<()> {
        let c_name = CString::new(name).map_err(|_| MpvError::InteriorNul)?;
        let c_val = CString::new(value).map_err(|_| MpvError::InteriorNul)?;
        let code = unsafe {
            (self.core.api.set_property_string)(self.core.handle, c_name.as_ptr(), c_val.as_ptr())
        };
        check_code(&self.core.api, code)
    }

    pub fn set_property_flag(&self, name: &str, value: bool) -> Result<()> {
        let c_name = CString::new(name).map_err(|_| MpvError::InteriorNul)?;
        let mut flag: c_int = if value { 1 } else { 0 };
        let code = unsafe {
            (self.core.api.set_property)(
                self.core.handle,
                c_name.as_ptr(),
                ffi::MPV_FORMAT_FLAG,
                ptr::from_mut(&mut flag).cast(),
            )
        };
        check_code(&self.core.api, code)
    }

    pub fn set_property_i64(&self, name: &str, mut value: i64) -> Result<()> {
        let c_name = CString::new(name).map_err(|_| MpvError::InteriorNul)?;
        let code = unsafe {
            (self.core.api.set_property)(
                self.core.handle,
                c_name.as_ptr(),
                ffi::MPV_FORMAT_INT64,
                ptr::from_mut(&mut value).cast(),
            )
        };
        check_code(&self.core.api, code)
    }

    pub fn set_property_f64(&self, name: &str, mut value: f64) -> Result<()> {
        let c_name = CString::new(name).map_err(|_| MpvError::InteriorNul)?;
        let code = unsafe {
            (self.core.api.set_property)(
                self.core.handle,
                c_name.as_ptr(),
                ffi::MPV_FORMAT_DOUBLE,
                ptr::from_mut(&mut value).cast(),
            )
        };
        check_code(&self.core.api, code)
    }

    pub fn get_property_str(&self, name: &str) -> Result<String> {
        let c_name = CString::new(name).map_err(|_| MpvError::InteriorNul)?;
        let raw = unsafe { (self.core.api.get_property_string)(self.core.handle, c_name.as_ptr()) };
        if raw.is_null() {
            return Err(MpvError::MpvCode {
                code: -8,
                message: format!("property unavailable: {name}"),
            });
        }
        let s = unsafe { CStr::from_ptr(raw).to_string_lossy().into_owned() };
        unsafe { (self.core.api.free)(raw.cast()) };
        Ok(s)
    }

    pub fn get_property_f64(&self, name: &str) -> Result<f64> {
        let c_name = CString::new(name).map_err(|_| MpvError::InteriorNul)?;
        let mut out: f64 = 0.0;
        let code = unsafe {
            (self.core.api.get_property)(
                self.core.handle,
                c_name.as_ptr(),
                ffi::MPV_FORMAT_DOUBLE,
                ptr::from_mut(&mut out).cast(),
            )
        };
        check_code(&self.core.api, code)?;
        Ok(out)
    }

    pub fn get_property_flag(&self, name: &str) -> Result<bool> {
        let c_name = CString::new(name).map_err(|_| MpvError::InteriorNul)?;
        let mut out: c_int = 0;
        let code = unsafe {
            (self.core.api.get_property)(
                self.core.handle,
                c_name.as_ptr(),
                ffi::MPV_FORMAT_FLAG,
                ptr::from_mut(&mut out).cast(),
            )
        };
        check_code(&self.core.api, code)?;
        Ok(out != 0)
    }

    pub fn command(&self, args: &[&str]) -> Result<()> {
        let c_args: Vec<CString> = args
            .iter()
            .map(|s| CString::new(*s).map_err(|_| MpvError::InteriorNul))
            .collect::<Result<_>>()?;
        let mut ptrs: Vec<*const std::ffi::c_char> = c_args.iter().map(|s| s.as_ptr()).collect();
        ptrs.push(ptr::null());
        let code = unsafe { (self.core.api.command)(self.core.handle, ptrs.as_mut_ptr()) };
        check_code(&self.core.api, code)
    }

    /// Apply clamped subtitle customization safely (prevents `sub-margin-x` range errors).
    pub fn apply_subtitle_appearance(&self, style: &SubtitleAppearance) {
        let safe_margin_x = style.margin_x.clamp(0, 300);
        let safe_margin_y = style.margin_y.clamp(0, 600);
        let safe_size = style.font_size.clamp(16, 120);
        let safe_outline = style.outline_thickness.clamp(0.0, 8.0);
        let safe_delay = style.timing_offset.clamp(-60.0, 60.0);

        let _ = self.set_property_str("sub-font", &style.font);
        let _ = self.set_property_i64("sub-font-size", safe_size);
        let _ = self.set_property_str("sub-color", &style.color);
        let _ = self.set_property_str("sub-border-color", &style.outline_color);
        let _ = self.set_property_f64("sub-border-size", safe_outline);
        let _ = self.set_property_i64("sub-margin-y", safe_margin_y);
        let _ = self.set_property_i64("sub-margin-x", safe_margin_x);
        let _ = self.set_property_f64("sub-delay", safe_delay);

        let alpha = (style.background_opacity.clamp(0.0, 1.0) * 255.0).round() as u8;
        let bg_hex = format!("#{alpha:02X}000000");
        let _ = self.set_property_str("sub-back-color", &bg_hex);
    }

    /// Parse current `track-list` JSON from libmpv.
    pub fn tracks(&self) -> Vec<TrackInfo> {
        let Ok(json) = self.get_property_str("track-list") else {
            return Vec::new();
        };
        let Ok(arr) = serde_json::from_str::<Vec<serde_json::Value>>(&json) else {
            return Vec::new();
        };
        arr.into_iter()
            .filter_map(|v| {
                Some(TrackInfo {
                    id: v.get("id")?.as_i64()?,
                    kind: v.get("type")?.as_str()?.to_owned(),
                    title: v.get("title").and_then(|s| s.as_str()).map(str::to_owned),
                    lang: v.get("lang").and_then(|s| s.as_str()).map(str::to_owned),
                    codec: v.get("codec").and_then(|s| s.as_str()).map(str::to_owned),
                    selected: v.get("selected").and_then(|b| b.as_bool()).unwrap_or(false),
                    external: v.get("external").and_then(|b| b.as_bool()).unwrap_or(false),
                })
            })
            .collect()
    }

    pub fn wakeup(&self) {
        unsafe { (self.core.api.wakeup)(self.core.handle) };
    }

    pub fn wait_event(&self, timeout_secs: f64) -> Option<MpvEvent> {
        let ev = unsafe { (self.core.api.wait_event)(self.core.handle, timeout_secs) };
        if ev.is_null() {
            return None;
        }
        let ev = unsafe { &*ev };
        match ev.event_id {
            ffi::MPV_EVENT_NONE => None,
            ffi::MPV_EVENT_SHUTDOWN => Some(MpvEvent::Shutdown),
            ffi::MPV_EVENT_START_FILE => Some(MpvEvent::StartFile),
            ffi::MPV_EVENT_FILE_LOADED => Some(MpvEvent::FileLoaded),
            ffi::MPV_EVENT_SEEK => Some(MpvEvent::Seek),
            ffi::MPV_EVENT_PLAYBACK_RESTART => Some(MpvEvent::PlaybackRestart),
            ffi::MPV_EVENT_IDLE => Some(MpvEvent::Idle),
            ffi::MPV_EVENT_END_FILE if !ev.data.is_null() => {
                let ef = unsafe { &*(ev.data as *const ffi::mpv_event_end_file) };
                Some(MpvEvent::EndFile {
                    reason: ef.reason,
                    error: ef.error,
                })
            }
            ffi::MPV_EVENT_PROPERTY_CHANGE if !ev.data.is_null() => {
                let prop = unsafe { &*(ev.data as *const ffi::mpv_event_property) };
                let name = if prop.name.is_null() {
                    String::new()
                } else {
                    unsafe { CStr::from_ptr(prop.name).to_string_lossy().into_owned() }
                };
                let value = unsafe { read_property_value(prop.format, prop.data) };
                Some(MpvEvent::PropertyChange { name, value })
            }
            ffi::MPV_EVENT_LOG_MESSAGE if !ev.data.is_null() => {
                let msg = unsafe { &*(ev.data as *const ffi::mpv_event_log_message) };
                let prefix = unsafe { CStr::from_ptr(msg.prefix).to_string_lossy().into_owned() };
                let level = unsafe { CStr::from_ptr(msg.level).to_string_lossy().into_owned() };
                let text = unsafe { CStr::from_ptr(msg.text).to_string_lossy().trim().to_owned() };
                Some(MpvEvent::Log { prefix, level, text })
            }
            _ => None,
        }
    }
}

unsafe fn read_property_value(format: ffi::mpv_format, data: *mut c_void) -> PropertyValue {
    if data.is_null() {
        return PropertyValue::None;
    }
    match format {
        ffi::MPV_FORMAT_FLAG => PropertyValue::Flag(unsafe { *(data as *const c_int) } != 0),
        ffi::MPV_FORMAT_INT64 => PropertyValue::Int64(unsafe { *(data as *const i64) }),
        ffi::MPV_FORMAT_DOUBLE => PropertyValue::Double(unsafe { *(data as *const f64) }),
        ffi::MPV_FORMAT_STRING | ffi::MPV_FORMAT_OSD_STRING => {
            let p = unsafe { *(data as *const *const std::ffi::c_char) };
            if p.is_null() {
                PropertyValue::None
            } else {
                PropertyValue::String(unsafe { CStr::from_ptr(p).to_string_lossy().into_owned() })
            }
        }
        _ => PropertyValue::None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hwdec_avoids_cuda_and_vaapi_on_nouveau() {
        assert_eq!(
            HwdecMode::recommend_for_gl_renderer(Some("NVE7 / Mesa Nouveau")),
            ("no", None)
        );
        assert_eq!(
            HwdecMode::recommend_for_gl_renderer(Some("llvmpipe (LLVM 19.1)")),
            ("no", None)
        );
        assert_eq!(
            HwdecMode::recommend_for_gl_renderer(Some("Mesa Intel(R) Iris(R) Xe")),
            ("vaapi-copy", Some("h264,hevc,mpeg2video"))
        );
    }

    #[test]
    fn loads_system_libmpv_after_non_c_locale_and_applies_safe_subtitle_properties() {
        // Simulate GTK initializing the process locale to a non-C locale before mpv_create()
        #[cfg(unix)]
        unsafe {
            libc::setlocale(libc::LC_ALL, c"".as_ptr());
        }

        let mpv = Mpv::new(&[("vo", "null"), ("ao", "null"), ("hwdec", "no")])
            .expect("system libmpv.so.2 must load on Fedora even after GTK sets locale");
        let (major, _minor) = mpv.api_version();
        assert_eq!(major, 2);

        // Extreme values must be clamped cleanly without erroring
        let extreme = SubtitleAppearance {
            margin_x: 9999,
            margin_y: -50,
            font_size: 200,
            ..Default::default()
        };
        mpv.apply_subtitle_appearance(&extreme);
        let speed = mpv.get_property_f64("speed").unwrap();
        assert!((speed - 1.0).abs() < 0.01);
    }
}
