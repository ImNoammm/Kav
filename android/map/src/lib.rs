// Kav's map: draws a MapLibre style over an archive of vector tiles with OpenGL ES 3, and what the app puts on the map.
// Kotlin talks to it through api.rs (map/Native.kt); engine.rs does one frame.
//
// A tile is read, sorted by the style and made into triangles once, on worker threads (tiles, mvt, style::pick, mesh), and is
// one draw from then on: each corner names a row of one table (style::table), so a zoom writes the table and no tile. play
// says which tiles show while others are on their way. Names are a layer of their own, placed on a thread (text), and so are
// the app's lines, stops and buses (overlay). The camera and its flights are plain sums (camera, flight, cover).
pub mod archive;
pub mod buildings;
pub mod camera;
pub mod cover;
pub mod draw;
pub mod engine;
pub mod flight;
pub mod geo;
pub mod hit;
pub mod mesh;
pub mod mvt;
pub mod overlay;
pub mod play;
pub mod pmtiles;
pub mod raster;
pub mod style;
pub mod text;
pub mod tiles;
pub mod types;

#[cfg(target_os = "android")]
pub mod api;

#[cfg(target_os = "android")]
pub fn log(text: &str) {
    #[link(name = "log")]
    extern "C" { fn __android_log_write(level: i32, tag: *const libc::c_char, text: *const libc::c_char) -> i32; }
    if let Ok(t) = std::ffi::CString::new(text) { unsafe { __android_log_write(4, c"KavMap".as_ptr(), t.as_ptr()); } }
}

#[cfg(not(target_os = "android"))]
pub fn log(text: &str) { eprintln!("{text}"); }
