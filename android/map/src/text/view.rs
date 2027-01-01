// Where places of the world are on the screen, for one camera, worked out as cheaply as can be: names ask for thousands a frame.
use crate::camera::{Camera, Mat};

pub struct View { m: Mat, x: f64, y: f64, away: f64, pub size: [f32; 2], pub zoom: f32, pub density: f32, pub scale: f64 }

impl View {
    pub fn new(c: &Camera) -> View {
        View { m: c.matrix(), x: c.x, y: c.y, away: c.eye_distance(), size: [c.w, c.h], zoom: c.style_zoom() as f32, density: c.density.max(0.1), scale: c.px_per_world() }
    }

    // Its pixels, and how much nearer (over 1) or farther (under 1) than the camera's own place it is; None behind the eye.
    pub fn screen(&self, p: [f64; 2]) -> Option<([f32; 2], f32)> {
        let (m, x, y) = (&self.m, (p[0] - self.x) * self.scale, (p[1] - self.y) * self.scale);
        let w = m[3] * x + m[7] * y + m[15];
        if w < self.away * 0.05 { return None; }
        let (cx, cy) = (m[0] * x + m[4] * y + m[12], m[1] * x + m[5] * y + m[13]);
        Some(([((cx / w + 1.0) * 0.5) as f32 * self.size[0], ((1.0 - cy / w) * 0.5) as f32 * self.size[1]], (self.away / w) as f32))
    }
}

// Upright names shrink with distance only half as much as the ground does, and names lying on it likewise (as MapLibre's).
pub fn upright(near: f32) -> f32 { (0.5 + 0.5 * near).clamp(0.0, 4.0) }
pub fn lying(near: f32) -> f64 { (0.5 + 0.5 / near.max(0.05) as f64).clamp(0.0, 4.0) }
