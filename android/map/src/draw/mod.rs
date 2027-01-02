// Everything that is GL, but for the names (text).
pub mod base;
pub mod buildings;
pub mod custom;
pub mod glass;
pub mod overlay;
pub mod raster;
pub mod share;

use glow::HasContext;
use std::ffi::{c_void, CStr};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};

// The context that is current, its functions by name from load. glow has the driver tell each of its extensions by name, 100 to 200 questions
// for every map, and nothing here reads them: it hears there are none.
pub fn calls(load: impl Fn(&CStr) -> *const c_void) -> glow::Context {
    type Integer = unsafe extern "C" fn(u32, *mut i32);
    static REAL: AtomicUsize = AtomicUsize::new(0);
    unsafe extern "C" fn integer(what: u32, to: *mut i32) {
        if what == glow::NUM_EXTENSIONS { *to = 0; } else { std::mem::transmute::<usize, Integer>(REAL.load(Ordering::Relaxed))(what, to); }
    }
    unsafe {
        glow::Context::from_loader_function_cstr(|name| {
            let real = load(name);
            if name != c"glGetIntegerv" || real.is_null() { return real; }
            REAL.store(real as usize, Ordering::Relaxed);
            integer as *const c_void
        })
    }
}

// Whether what was drawn before may be thrown away, which spares the GPU loading it. Adreno 4xx leaves out what is drawn after it (Chromium's
// list of driver faults, 103).
static KEEPS: AtomicBool = AtomicBool::new(false);
pub fn know(gl: &glow::Context) { KEEPS.store(unsafe { gl.get_parameter_string(glow::RENDERER) }.contains("Adreno (TM) 4"), Ordering::Relaxed); }
pub fn discard(gl: &glow::Context, what: &[u32]) { if !KEEPS.load(Ordering::Relaxed) { unsafe { gl.invalidate_framebuffer(glow::FRAMEBUFFER, what); } } }
