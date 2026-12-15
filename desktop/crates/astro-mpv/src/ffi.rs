//! Raw C ABI declarations for libmpv client API 2.x and OpenGL render API.
#![allow(non_camel_case_types, dead_code)]

use std::ffi::{c_char, c_double, c_int, c_ulong, c_void};

pub enum mpv_handle {}
pub enum mpv_render_context {}

pub type mpv_format = c_int;
pub const MPV_FORMAT_NONE: mpv_format = 0;
pub const MPV_FORMAT_STRING: mpv_format = 1;
pub const MPV_FORMAT_OSD_STRING: mpv_format = 2;
pub const MPV_FORMAT_FLAG: mpv_format = 3;
pub const MPV_FORMAT_INT64: mpv_format = 4;
pub const MPV_FORMAT_DOUBLE: mpv_format = 5;

pub type mpv_event_id = c_int;
pub const MPV_EVENT_NONE: mpv_event_id = 0;
pub const MPV_EVENT_SHUTDOWN: mpv_event_id = 1;
pub const MPV_EVENT_LOG_MESSAGE: mpv_event_id = 2;
pub const MPV_EVENT_START_FILE: mpv_event_id = 6;
pub const MPV_EVENT_END_FILE: mpv_event_id = 7;
pub const MPV_EVENT_FILE_LOADED: mpv_event_id = 8;
pub const MPV_EVENT_IDLE: mpv_event_id = 11;
pub const MPV_EVENT_SEEK: mpv_event_id = 20;
pub const MPV_EVENT_PLAYBACK_RESTART: mpv_event_id = 21;
pub const MPV_EVENT_PROPERTY_CHANGE: mpv_event_id = 22;

pub type mpv_render_param_type = c_int;
pub const MPV_RENDER_PARAM_INVALID: mpv_render_param_type = 0;
pub const MPV_RENDER_PARAM_API_TYPE: mpv_render_param_type = 1;
pub const MPV_RENDER_PARAM_OPENGL_INIT_PARAMS: mpv_render_param_type = 2;
pub const MPV_RENDER_PARAM_OPENGL_FBO: mpv_render_param_type = 3;
pub const MPV_RENDER_PARAM_FLIP_Y: mpv_render_param_type = 4;
pub const MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME: mpv_render_param_type = 8;

pub const MPV_RENDER_API_TYPE_OPENGL: &[u8] = b"opengl\0";
pub const MPV_RENDER_UPDATE_FRAME: u64 = 1;

#[repr(C)]
pub struct mpv_event {
    pub event_id: mpv_event_id,
    pub error: c_int,
    pub reply_userdata: u64,
    pub data: *mut c_void,
}

#[repr(C)]
pub struct mpv_event_property {
    pub name: *const c_char,
    pub format: mpv_format,
    pub data: *mut c_void,
}

#[repr(C)]
pub struct mpv_event_end_file {
    pub reason: c_int,
    pub error: c_int,
    pub playlist_entry_id: i64,
    pub playlist_insert_id: i64,
    pub playlist_insert_num_entries: c_int,
}

#[repr(C)]
pub struct mpv_event_log_message {
    pub prefix: *const c_char,
    pub level: *const c_char,
    pub text: *const c_char,
    pub log_level: c_int,
}

#[repr(C)]
pub struct mpv_render_param {
    pub param_type: mpv_render_param_type,
    pub data: *mut c_void,
}

pub type GetProcAddressFn = unsafe extern "C" fn(ctx: *mut c_void, name: *const c_char) -> *mut c_void;
pub type RenderUpdateCallbackFn = unsafe extern "C" fn(cb_ctx: *mut c_void);

#[repr(C)]
pub struct mpv_opengl_init_params {
    pub get_proc_address: GetProcAddressFn,
    pub get_proc_address_ctx: *mut c_void,
}

#[repr(C)]
pub struct mpv_opengl_fbo {
    pub fbo: c_int,
    pub w: c_int,
    pub h: c_int,
    pub internal_format: c_int,
}

pub struct MpvSymbols {
    pub client_api_version: unsafe extern "C" fn() -> c_ulong,
    pub error_string: unsafe extern "C" fn(c_int) -> *const c_char,
    pub free: unsafe extern "C" fn(*mut c_void),
    pub create: unsafe extern "C" fn() -> *mut mpv_handle,
    pub initialize: unsafe extern "C" fn(*mut mpv_handle) -> c_int,
    pub terminate_destroy: unsafe extern "C" fn(*mut mpv_handle),
    pub set_option_string: unsafe extern "C" fn(*mut mpv_handle, *const c_char, *const c_char) -> c_int,
    pub set_property: unsafe extern "C" fn(*mut mpv_handle, *const c_char, mpv_format, *mut c_void) -> c_int,
    pub set_property_string: unsafe extern "C" fn(*mut mpv_handle, *const c_char, *const c_char) -> c_int,
    pub get_property: unsafe extern "C" fn(*mut mpv_handle, *const c_char, mpv_format, *mut c_void) -> c_int,
    pub get_property_string: unsafe extern "C" fn(*mut mpv_handle, *const c_char) -> *mut c_char,
    pub observe_property: unsafe extern "C" fn(*mut mpv_handle, u64, *const c_char, mpv_format) -> c_int,
    pub command: unsafe extern "C" fn(*mut mpv_handle, *mut *const c_char) -> c_int,
    pub wait_event: unsafe extern "C" fn(*mut mpv_handle, c_double) -> *mut mpv_event,
    pub wakeup: unsafe extern "C" fn(*mut mpv_handle),
    pub request_log_messages: unsafe extern "C" fn(*mut mpv_handle, *const c_char) -> c_int,
    pub render_context_create:
        unsafe extern "C" fn(*mut *mut mpv_render_context, *mut mpv_handle, *mut mpv_render_param) -> c_int,
    pub render_context_set_update_callback:
        unsafe extern "C" fn(*mut mpv_render_context, Option<RenderUpdateCallbackFn>, *mut c_void),
    pub render_context_update: unsafe extern "C" fn(*mut mpv_render_context) -> u64,
    pub render_context_render: unsafe extern "C" fn(*mut mpv_render_context, *mut mpv_render_param) -> c_int,
    pub render_context_free: unsafe extern "C" fn(*mut mpv_render_context),
}

impl MpvSymbols {
    /// Resolve required libmpv 2.x symbols from a loaded shared library.
    ///
    /// # Safety
    /// Caller must ensure `lib` outlives every function pointer in `MpvSymbols`.
    pub unsafe fn load(lib: &libloading::Library) -> Result<Self, libloading::Error> {
        unsafe {
            Ok(Self {
                client_api_version: *lib.get(b"mpv_client_api_version\0")?,
                error_string: *lib.get(b"mpv_error_string\0")?,
                free: *lib.get(b"mpv_free\0")?,
                create: *lib.get(b"mpv_create\0")?,
                initialize: *lib.get(b"mpv_initialize\0")?,
                terminate_destroy: *lib.get(b"mpv_terminate_destroy\0")?,
                set_option_string: *lib.get(b"mpv_set_option_string\0")?,
                set_property: *lib.get(b"mpv_set_property\0")?,
                set_property_string: *lib.get(b"mpv_set_property_string\0")?,
                get_property: *lib.get(b"mpv_get_property\0")?,
                get_property_string: *lib.get(b"mpv_get_property_string\0")?,
                observe_property: *lib.get(b"mpv_observe_property\0")?,
                command: *lib.get(b"mpv_command\0")?,
                wait_event: *lib.get(b"mpv_wait_event\0")?,
                wakeup: *lib.get(b"mpv_wakeup\0")?,
                request_log_messages: *lib.get(b"mpv_request_log_messages\0")?,
                render_context_create: *lib.get(b"mpv_render_context_create\0")?,
                render_context_set_update_callback: *lib.get(b"mpv_render_context_set_update_callback\0")?,
                render_context_update: *lib.get(b"mpv_render_context_update\0")?,
                render_context_render: *lib.get(b"mpv_render_context_render\0")?,
                render_context_free: *lib.get(b"mpv_render_context_free\0")?,
            })
        }
    }
}
