// Which tiles the camera's view needs.
use crate::camera::Camera;
use crate::types::TileId;

// Under this tilt the whole view is near enough to take one level.
const FAR_TILT: f64 = 25.0;

// The ground a camera shows: what a tile has to touch to be on the screen.
struct View { quad: [(f64, f64); 4], far: [f64; 3], nearest: f64 }

impl View {
    fn new(cam: &Camera) -> View {
        let (quad, far) = (cam.quad(), cam.farness());
        let nearest = quad.iter().map(|(x, y)| far[0] * x + far[1] * y + far[2]).fold(f64::MAX, f64::min);
        View { quad, far, nearest }
    }

    // How far a tile's nearest part on the screen is, 1 at the anchor; None when none of it is on the screen.
    fn tile(&self, t: TileId) -> Option<f64> {
        let (x, y, side) = t.place();
        let q = &self.quad;
        // Both are convex: they are apart only if one's side keeps the whole other out.
        if q.iter().all(|p| p.0 <= x) || q.iter().all(|p| p.0 >= x + side) || q.iter().all(|p| p.1 <= y) || q.iter().all(|p| p.1 >= y + side) { return None; }
        let corners = [(x, y), (x + side, y), (x, y + side), (x + side, y + side)];
        for i in 0..4 {
            let (a, b) = (q[i], q[(i + 1) % 4]);
            if corners.iter().all(|c| (b.0 - a.0) * (c.1 - a.1) - (b.1 - a.1) * (c.0 - a.0) <= 0.0) { return None; }
        }
        let far = |(x, y): (f64, f64)| self.far[0] * x + self.far[1] * y + self.far[2];
        Some(corners.iter().map(|c| far(*c)).fold(f64::MAX, f64::min).max(self.nearest))
    }
}

// The tiles a camera needs, nearest its anchor first, together the whole view and none over another. Each has the level its nearest
// part needs, as the zoom asks at the anchor (style_zoom's own whole number, never finer than that): leaned back, the far part
// takes coarser ones. More than `most` they never are: then the far part gets coarser still, and at last all of them.
pub fn cover(cam: &Camera, (low, high): (u8, u8), most: usize) -> Vec<TileId> {
    let zoom = cam.style_zoom();
    let view = View::new(cam);
    let mut out = Vec::new();
    if !zoom.is_finite() || view.quad.iter().any(|p| !p.0.is_finite() || !p.1.is_finite()) { return out; }
    let mut open = Vec::new();
    let level = zoom.floor().clamp(low as f64, high as f64) as u8;
    for less in 0..=level - low.min(level) + 3 {
        let level = (level + 3).saturating_sub(less).clamp(low, level);
        let steep = if cam.tilt > FAR_TILT { 1.0 + less.min(3) as f64 * 0.5 } else { 0.0 };
        out.clear();
        open.clear();
        open.push(TileId { z: 0, x: 0, y: 0 });
        while let Some(t) = open.pop() {
            let Some(near) = view.tile(t) else { continue };
            let mine = (zoom - near.max(1.0).log2() * steep).floor().clamp(low as f64, level as f64) as u8;
            if t.z >= mine { out.push(t); } else { open.extend(t.children()); }
            if out.len() + open.len() > most * 4 { break; }
        }
        if open.is_empty() && out.len() <= most { break; }
    }
    let far = |t: &TileId| {
        let (x, y, side) = t.place();
        (x + side / 2.0 - cam.x).powi(2) + (y + side / 2.0 - cam.y).powi(2)
    };
    out.sort_by(|a, b| far(a).total_cmp(&far(b)));
    out
}

// How much coarser than the right ones the tiles kept ready are: one is several screens wide.
pub const READY: u8 = 4;

// Coarse tiles kept ready for wherever the camera goes next, as nobody says where that is: two screens around what it shows.
pub fn ready(cam: &Camera, (low, high): (u8, u8)) -> Vec<TileId> {
    let zoom = cam.style_zoom();
    if !zoom.is_finite() { return Vec::new(); }
    let level = (zoom.floor().clamp(low as f64, high as f64) as u8).saturating_sub(READY).max(low);
    cover(&Camera { w: cam.w * 5.0, h: cam.h * 5.0, ax: cam.ax + cam.w * 2.0, ay: cam.ay + cam.h * 2.0, ..*cam }, (low, level), 12)
}
