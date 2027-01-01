// The camera and its matrices, with MapLibre's own numbers so both maps show the same place the same way: a field of view of
// 0.6435 rad, the eye 1.5 heights of the view above the ground, the anchor kept where it is on the screen.
use crate::types::{TileId, EXTENT};

pub const FOV: f64 = 0.6435011087932844;
const FARTHEST: f64 = 30.0;

#[derive(Copy, Clone, PartialEq, Debug, Default)]
pub struct Camera {
    // The world place (0..1) under the anchor.
    pub x: f64, pub y: f64,
    // Kav's zoom: 256 real pixels x 2^zoom to the whole world.
    pub zoom: f64,
    // Degrees: the direction that points up, and how far it leans back.
    pub bearing: f64, pub tilt: f64,
    // The view in real pixels, and the place on it the camera turns about.
    pub w: f32, pub h: f32, pub ax: f32, pub ay: f32,
    pub density: f32,
}

pub type Mat = [f64; 16];

impl Camera {
    pub fn px_per_world(&self) -> f64 { 256.0 * self.zoom.exp2() }

    // The zoom as the style JSON counts it.
    pub fn style_zoom(&self) -> f64 { self.zoom - 1.0 - (self.density as f64).log2() }

    // From the eye to the ground at the anchor, in pixels; a clip w of this much is where a ground pixel is a screen pixel.
    pub fn eye_distance(&self) -> f64 { self.h as f64 * 0.5 / (FOV / 2.0).tan() }

    // From world pixels about the camera's place (x right, y down, z up) to clip space, column by column.
    pub fn matrix(&self) -> Mat {
        let (w, h, d) = (self.w.max(1.0) as f64, self.h.max(1.0) as f64, self.eye_distance());
        let (sin, cos) = (-self.bearing.to_radians()).sin_cos();
        let (ts, tc) = self.tilt.to_radians().sin_cos();
        let (near, far) = (d / 50.0, d * 20.0);
        let (ox, oy) = (2.0 * self.ax as f64 / w - 1.0, 1.0 - 2.0 * self.ay as f64 / h);
        let mut m = [0.0; 16];
        for (i, v) in [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]].iter().enumerate() {
            // Turned, then leaned back about the anchor's own line; y up from here on.
            let (x, y) = (v[0] * cos - v[1] * sin, -(v[0] * sin + v[1] * cos));
            let (y, z) = (y * tc + v[2] * ts, -y * ts + v[2] * tc);
            // Up the screen is away from the eye.
            let away = -z;
            m[i * 4] = x * 2.0 * d / w + ox * away;
            m[i * 4 + 1] = y * 2.0 * d / h + oy * away;
            m[i * 4 + 2] = away * (far + near) / (far - near);
            m[i * 4 + 3] = away;
        }
        m[12] = ox * d;
        m[13] = oy * d;
        m[14] = d * (far + near) / (far - near) - 2.0 * far * near / (far - near);
        m[15] = d;
        m
    }

    // Tile units to clip space.
    pub fn tile_matrix(&self, t: TileId) -> [f32; 16] {
        let (x, y, side) = t.place();
        let px = self.px_per_world();
        self.placed((x - self.x) * px, (y - self.y) * px, side * px / EXTENT)
    }

    // Something with its own zero at (x, y), pixels from the camera's place, and scale pixels to its unit.
    pub fn placed(&self, x: f64, y: f64, scale: f64) -> [f32; 16] {
        let m = self.matrix();
        let mut out = [0f32; 16];
        for r in 0..4 {
            out[r] = (m[r] * scale) as f32;
            out[4 + r] = (m[4 + r] * scale) as f32;
            out[8 + r] = (m[8 + r] * scale) as f32;
            out[12 + r] = (m[r] * x + m[4 + r] * y + m[12 + r]) as f32;
        }
        out
    }

    // A world place in clip space.
    pub fn clip(&self, x: f64, y: f64) -> [f64; 4] {
        let (m, px) = (self.matrix(), self.px_per_world());
        let (x, y) = ((x - self.x) * px, (y - self.y) * px);
        std::array::from_fn(|r| m[r] * x + m[4 + r] * y + m[12 + r])
    }

    // A world place on the screen, in pixels; None behind the eye.
    pub fn to_screen(&self, x: f64, y: f64) -> Option<(f32, f32)> {
        let c = self.clip(x, y);
        (c[3] > 0.0).then(|| (((c[0] / c[3] + 1.0) * 0.5 * self.w as f64) as f32, ((1.0 - c[1] / c[3]) * 0.5 * self.h as f64) as f32))
    }

    // The world place under a pixel; None above the horizon.
    pub fn to_world(&self, sx: f32, sy: f32) -> Option<(f64, f64)> {
        let d = self.eye_distance();
        let (vx, vy) = ((sx - self.ax) as f64, (self.ay - sy) as f64);
        let (ts, tc) = self.tilt.to_radians().sin_cos();
        // A ray (vx, vy, -d) from the eye d above the anchor, met with the leaned ground.
        let k = tc * d - vy * ts;
        if k <= 0.0 { return None; }
        let (gx, gy) = (vx * d * tc / k, -(vy * d / k));
        let (sin, cos) = self.bearing.to_radians().sin_cos();
        let px = self.px_per_world();
        Some((self.x + (gx * cos - gy * sin) / px, self.y + (gx * sin + gy * cos) / px))
    }

    // The ground the view shows, world places of its top left, top right, bottom right and bottom left corner. Leaned back so
    // far that the horizon comes into view, it ends where the ground is FARTHEST times as far as at the anchor.
    pub fn quad(&self) -> [(f64, f64); 4] {
        let d = self.eye_distance();
        let (ts, tc) = self.tilt.to_radians().sin_cos();
        // The highest line of the screen whose ground is no farther than that.
        let top = if ts > 1e-6 { (self.ay as f64 - d * tc * (1.0 - 1.0 / FARTHEST) / ts).max(0.0) as f32 } else { 0.0 };
        [(0.0, top), (self.w, top), (self.w, self.h.max(top)), (0.0, self.h.max(top))].map(|(x, y)| self.to_world(x, y).unwrap_or((self.x, self.y)))
    }

    // How far the ground at a place is from the eye, 1 at the anchor: x, y and the constant of a sum that is straight in the place.
    pub fn farness(&self) -> [f64; 3] {
        let (m, k) = (self.matrix(), self.px_per_world() / self.eye_distance());
        [m[3] * k, m[7] * k, 1.0 - (m[3] * self.x + m[7] * self.y) * k]
    }
}
