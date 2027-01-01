// A layer drawn by other native code inside this map's frame. It gets what MapLibre's own
// custom layer hands out, so the same layer runs in both maps.
use crate::camera::{Camera, FOV};

// mbgl::style::CustomLayerRenderParameters, field for field.
#[repr(C)]
#[derive(Copy, Clone, Debug, Default)]
pub struct Parameters {
    pub width: f64, pub height: f64, pub latitude: f64, pub longitude: f64, pub zoom: f64, pub bearing: f64, pub pitch: f64, pub field_of_view: f64,
    pub projection: [f64; 16], pub near_clipped: [f64; 16],
}

#[derive(Copy, Clone)]
pub struct Foreign {
    pub context: *mut std::ffi::c_void,
    pub begin: Option<extern "C" fn(*mut std::ffi::c_void)>,
    pub render: Option<extern "C" fn(*mut std::ffi::c_void, *const Parameters)>,
    // The GL context went without a chance to delete anything.
    pub lost: Option<extern "C" fn(*mut std::ffi::c_void)>,
    pub end: Option<extern "C" fn(*mut std::ffi::c_void)>,
}
// Only ever called on the draw thread.
unsafe impl Send for Foreign {}

// MapLibre counts in dp: the world is 512 x 2^zoom of them, and so is the matrix's fourth number, the way from the eye.
pub fn parameters(cam: &Camera) -> Parameters {
    let (m, px, k) = (cam.matrix(), cam.px_per_world(), cam.density.max(0.1) as f64);
    let mut projection = m;
    for r in 0..4 { projection[12 + r] = (m[12 + r] - (m[r] * cam.x + m[4 + r] * cam.y) * px) / k; }
    Parameters {
        width: cam.w as f64 / k, height: cam.h as f64 / k,
        latitude: (std::f64::consts::PI * (1.0 - 2.0 * cam.y)).sinh().atan().to_degrees(), longitude: cam.x * 360.0 - 180.0,
        zoom: cam.style_zoom(), bearing: cam.bearing, pitch: cam.tilt.to_radians(), field_of_view: FOV, projection, near_clipped: projection,
    }
}
