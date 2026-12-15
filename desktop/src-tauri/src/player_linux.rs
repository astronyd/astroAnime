//! Linux native video surface: libmpv OpenGL Render API into GtkGLArea under WebKitGTK.
//!
//! Includes framebuffer completeness validation (fixes OpenGL INVALID_FRAMEBUFFER_OPERATION)
//! and runtime GL renderer detection (avoids CUDA / VAAPI VP8 errors on Mesa Nouveau GTX 650).

#[cfg(target_os = "linux")]
mod linux_impl {
    use std::cell::RefCell;
    use std::ffi::{CStr, c_char, c_int, c_uint, c_void};
    use std::rc::Rc;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::{Arc, OnceLock};

    use astro_mpv::{Mpv, RenderContext, RenderCore};
    use gtk::prelude::*;
    use libloading::Library;

    const GL_DRAW_FRAMEBUFFER: c_uint = 0x8CA9;
    const GL_DRAW_FRAMEBUFFER_BINDING: c_uint = 0x8CA6;
    const GL_FRAMEBUFFER_COMPLETE: c_uint = 0x8CD5;
    const GL_VIEWPORT: c_uint = 0x0BA2;
    const GL_VENDOR: c_uint = 0x1F00;
    const GL_RENDERER: c_uint = 0x1F01;
    const GL_VERSION: c_uint = 0x1F02;

    static GL_INFO: OnceLock<String> = OnceLock::new();

    pub fn detected_gl_info() -> Option<&'static str> {
        GL_INFO.get().map(String::as_str)
    }

    pub struct LinuxVideoSurface {
        _resolver: Arc<GlResolver>,
        ready: Arc<AtomicBool>,
    }

    impl LinuxVideoSurface {
        pub fn is_ready(&self) -> bool {
            self.ready.load(Ordering::Acquire)
        }
    }

    unsafe impl Send for LinuxVideoSurface {}
    unsafe impl Sync for LinuxVideoSurface {}

    struct GlResolver(Vec<Library>);

    impl GlResolver {
        fn new() -> Result<Self, String> {
            let libs: Vec<Library> = ["libEGL.so.1", "libGL.so.1"]
                .iter()
                .filter_map(|name| unsafe { Library::new(name).ok() })
                .collect();
            if libs.is_empty() {
                return Err("unable to load libEGL.so.1 or libGL.so.1".into());
            }
            Ok(Self(libs))
        }

        fn resolve(&self, name: &CStr) -> *mut c_void {
            type GetProc = unsafe extern "C" fn(*const c_char) -> *mut c_void;
            for lib in &self.0 {
                for sym in [b"eglGetProcAddress\0".as_slice(), b"glXGetProcAddressARB\0".as_slice()] {
                    if let Ok(func) = unsafe { lib.get::<GetProc>(sym) } {
                        let ptr = unsafe { func(name.as_ptr()) };
                        if !ptr.is_null() {
                            return ptr;
                        }
                    }
                }
            }
            std::ptr::null_mut()
        }
    }

    unsafe extern "C" fn mpv_get_proc(ctx: *mut c_void, name: *const c_char) -> *mut c_void {
        let resolver = unsafe { &*ctx.cast::<GlResolver>() };
        resolver.resolve(unsafe { CStr::from_ptr(name) })
    }

    type GlGetIntegerv = unsafe extern "C" fn(c_uint, *mut c_int);
    type GlCheckFramebufferStatus = unsafe extern "C" fn(c_uint) -> c_uint;
    type GlGetString = unsafe extern "C" fn(c_uint) -> *const c_char;

    struct ActiveGlState {
        render: RenderContext,
        get_integer: GlGetIntegerv,
        check_fbo: Option<GlCheckFramebufferStatus>,
    }

    thread_local! {
        static VIDEO_AREA: RefCell<Option<gtk::GLArea>> = const { RefCell::new(None) };
    }

    fn read_gl_info(resolver: &GlResolver) -> Option<String> {
        let p = resolver.resolve(c"glGetString");
        if p.is_null() {
            return None;
        }
        let get_str: GlGetString = unsafe { std::mem::transmute(p) };
        let read = |e: c_uint| -> String {
            let s = unsafe { get_str(e) };
            if s.is_null() {
                "unknown".into()
            } else {
                unsafe { CStr::from_ptr(s).to_string_lossy().into_owned() }
            }
        };
        Some(format!(
            "{} | {} | {}",
            read(GL_VENDOR),
            read(GL_RENDERER),
            read(GL_VERSION)
        ))
    }

    pub fn attach(window: &tauri::WebviewWindow, mpv: &Mpv) -> Result<LinuxVideoSurface, String> {
        let resolver = Arc::new(GlResolver::new()?);
        let ready = Arc::new(AtomicBool::new(false));
        let render_core = mpv.render_core();
        let outcome = Arc::new(std::sync::Mutex::new(None::<Result<(), String>>));

        let res_in = Arc::clone(&resolver);
        let ready_in = Arc::clone(&ready);
        let sink = Arc::clone(&outcome);

        window
            .with_webview(move |platform| {
                let webview_widget: gtk::Widget = platform.inner().upcast();
                let r = install_overlay(webview_widget, &render_core, &res_in, &ready_in);
                *sink.lock().unwrap() = Some(r);
            })
            .map_err(|e| e.to_string())?;

        match outcome.lock().unwrap().take() {
            Some(Ok(())) => Ok(LinuxVideoSurface {
                _resolver: resolver,
                ready,
            }),
            Some(Err(e)) => Err(e),
            None => Err("GTK webview callback did not execute".into()),
        }
    }

    fn install_overlay(
        webview: gtk::Widget,
        core: &RenderCore,
        resolver: &Arc<GlResolver>,
        ready: &Arc<AtomicBool>,
    ) -> Result<(), String> {
        let parent = webview.parent().ok_or("webview has no parent widget")?;
        let container = parent
            .downcast::<gtk::Box>()
            .map_err(|_| "expected GtkBox container around WebKitGTK webview")?;

        let overlay = gtk::Overlay::new();
        let area = gtk::GLArea::new();
        area.set_required_version(3, 3);
        area.set_auto_render(false);
        area.set_hexpand(true);
        area.set_vexpand(true);

        webview.set_hexpand(true);
        webview.set_vexpand(true);
        webview.set_halign(gtk::Align::Fill);
        webview.set_valign(gtk::Align::Fill);

        area.connect_realize(|area| {
            area.make_current();
            if let Some(err) = area.error() {
                tracing::error!(%err, "GtkGLArea failed to initialize GL context");
            }
        });

        let core_clone = core.clone();
        let resolver_clone = Arc::clone(resolver);
        let ready_clone = Arc::clone(ready);
        let gl_state: Rc<RefCell<Option<ActiveGlState>>> = Rc::new(RefCell::new(None));
        let dirty = Arc::new(AtomicBool::new(false));

        let state_render = Rc::clone(&gl_state);
        let dirty_render = Arc::clone(&dirty);

        area.connect_render(move |area, _gl_ctx| {
            dirty_render.store(false, Ordering::Release);
            let step = || -> Result<(), String> {
                if let Some(err) = area.error() {
                    return Err(err.to_string());
                }
                if state_render.borrow().is_none() {
                    let get_int_ptr = resolver_clone.resolve(c"glGetIntegerv");
                    if get_int_ptr.is_null() {
                        return Err("glGetIntegerv unavailable".into());
                    }
                    let get_integer: GlGetIntegerv = unsafe { std::mem::transmute(get_int_ptr) };
                    let check_fbo: Option<GlCheckFramebufferStatus> = {
                        let p = resolver_clone.resolve(c"glCheckFramebufferStatus");
                        if p.is_null() {
                            None
                        } else {
                            Some(unsafe { std::mem::transmute(p) })
                        }
                    };

                    let mut render = unsafe {
                        core_clone
                            .create_gl_context(mpv_get_proc, Arc::as_ptr(&resolver_clone) as *mut c_void)
                            .map_err(|e| e.to_string())?
                    };

                    let dirty_cb = Arc::clone(&dirty_render);
                    render.set_update_callback(move || {
                        if !dirty_cb.swap(true, Ordering::AcqRel) {
                            gtk::glib::idle_add_once(|| {
                                VIDEO_AREA.with(|slot| {
                                    if let Some(ref a) = *slot.borrow() {
                                        a.queue_render();
                                    }
                                });
                            });
                        }
                    });

                    if let Some(info) = read_gl_info(&resolver_clone) {
                        tracing::info!(gl = %info, "astroAnime libmpv GL render context ready");
                        let _ = GL_INFO.set(info);
                    }
                    *state_render.borrow_mut() = Some(ActiveGlState {
                        render,
                        get_integer,
                        check_fbo,
                    });
                    ready_clone.store(true, Ordering::Release);
                }

                let borrow = state_render.borrow();
                let st = borrow.as_ref().ok_or("GL render state absent")?;
                let mut fbo: c_int = 0;
                let mut vp: [c_int; 4] = [0; 4];

                unsafe {
                    // Guard against INVALID_FRAMEBUFFER_OPERATION during window resize/minimize/fullscreen
                    if let Some(check) = st.check_fbo {
                        if check(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE {
                            return Ok(());
                        }
                    }
                    (st.get_integer)(GL_DRAW_FRAMEBUFFER_BINDING, &mut fbo);
                    (st.get_integer)(GL_VIEWPORT, vp.as_mut_ptr());
                    if vp[2] > 0 && vp[3] > 0 {
                        st.render.update();
                        st.render
                            .render_gl(fbo, vp[2], vp[3], true)
                            .map_err(|e| e.to_string())?;
                    }
                }
                Ok(())
            };
            if let Err(err) = step() {
                tracing::warn!(%err, "libmpv frame render skipped");
            }
            gtk::glib::Propagation::Stop
        });

        VIDEO_AREA.with(|slot| *slot.borrow_mut() = Some(area.clone()));

        area.connect_resize(|area, w, h| {
            if w > 0 && h > 0 {
                area.queue_render();
            }
        });
        area.connect_map(|area| {
            area.queue_render();
        });

        let state_unrealize = Rc::clone(&gl_state);
        area.connect_unrealize(move |area| {
            VIDEO_AREA.with(|slot| slot.borrow_mut().take());
            area.make_current();
            drop(state_unrealize.borrow_mut().take());
        });

        container.remove(&webview);
        overlay.add(&area);
        overlay.add_overlay(&webview);
        container.pack_start(&overlay, true, true, 0);
        overlay.show_all();
        area.queue_render();
        Ok(())
    }
}

#[cfg(target_os = "linux")]
pub use linux_impl::{LinuxVideoSurface, attach, detected_gl_info};

#[cfg(not(target_os = "linux"))]
pub struct LinuxVideoSurface;

#[cfg(not(target_os = "linux"))]
impl LinuxVideoSurface {
    pub fn is_ready(&self) -> bool {
        true
    }
}

#[cfg(not(target_os = "linux"))]
pub fn detected_gl_info() -> Option<&'static str> {
    None
}

#[cfg(not(target_os = "linux"))]
pub fn attach(_window: &tauri::WebviewWindow, _mpv: &astro_mpv::Mpv) -> Result<LinuxVideoSurface, String> {
    Ok(LinuxVideoSurface)
}
