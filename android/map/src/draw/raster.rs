// Picture tiles on the GPU: satellite and GovMap, right over the ground and under everything else. One quad a square of the
// view, its picture mixed with the one before while it comes in (raster.rs says which).
use super::base::program;
use crate::camera::Camera;
use crate::raster::{part, Answered, Picture, Pyramid, Source, Square, Want};
use crate::types::TileId;
use glow::HasContext;

// Bytes of pictures that go to the GPU in one frame, at most: four of 256 x 256.
const UPLOAD: usize = 1 << 20;
// What each source keeps on the GPU: about ten screens.
const BUDGET: usize = 48 << 20;
// Textures kept to be filled again, instead of made anew.
const SPARE: usize = 24;

// The corners come worked out whole in 64 bits: two tiles side by side have the very same points, so no line of ground shows.
const VERTEX: &str = r#"
uniform vec4 u_corners[4];
uniform vec3 u_low_at;
uniform vec3 u_top_at;
out vec2 v_low;
out vec2 v_top;
void main() {
    vec2 at = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    v_low = u_low_at.xy + at * u_low_at.z;
    v_top = u_top_at.xy + at * u_top_at.z;
    gl_Position = u_corners[gl_VertexID];
}
"#;
const FRAGMENT: &str = r#"
in vec2 v_low;
in vec2 v_top;
uniform sampler2D u_low;
uniform sampler2D u_top;
uniform vec3 u_much;    // whether there is one before, how much of the new one shows, how much of both
out vec4 color;
void main() {
    vec4 top = texture(u_top, v_top);
    if (u_much.y < 1.0) top = mix(u_much.x > 0.0 ? texture(u_low, v_low) : vec4(0.0), top, u_much.y);
    color = top * u_much.z;
}
"#;

pub struct Texture { name: glow::Texture, width: u32, height: u32 }

pub struct Raster {
    program: glow::Program, at: [Option<glow::UniformLocation>; 4],
    sources: Vec<Pyramid<Texture>>, spare: Vec<Texture>, draws: Vec<Square>,
    number: u64, told: Vec<u64>, last: f64,
}

impl Raster {
    pub fn new(gl: &glow::Context) -> Result<Raster, String> {
        unsafe {
            let p = program(gl, VERTEX, FRAGMENT)?;
            gl.use_program(Some(p));
            gl.uniform_1_i32(gl.get_uniform_location(p, "u_low").as_ref(), 1);
            gl.uniform_1_i32(gl.get_uniform_location(p, "u_top").as_ref(), 0);
            Ok(Raster {
                at: ["u_corners", "u_low_at", "u_top_at", "u_much"].map(|n| gl.get_uniform_location(p, n)), program: p,
                sources: Vec::new(), spare: Vec::new(), draws: Vec::new(), number: 0, told: Vec::new(), last: 0.0,
            })
        }
    }

    // The pictures of a style, the lowest first. The same ones go on as they were.
    pub fn look(&mut self, gl: &glow::Context, sources: &[Source]) {
        if self.sources.iter().map(|p| &p.source).eq(sources) { return; }
        self.clear(gl);
        self.sources = sources.iter().map(|s| Pyramid::new(s.clone())).collect();
    }

    // The context went, and gl is the new one: every picture is asked for again.
    pub fn lost(&mut self, gl: &glow::Context) -> Result<(), String> {
        let fresh = Raster::new(gl)?;
        let old = std::mem::replace(self, fresh);
        self.sources = old.sources;
        for p in &mut self.sources { p.clear(|_| {}); }
        (self.number, self.last) = (old.number, old.last);
        Ok(())
    }

    // Before the context goes, or when the pictures are others.
    pub fn clear(&mut self, gl: &glow::Context) {
        for mut p in self.sources.drain(..) { p.clear(|t| self.spare.push(t)); }
        for t in self.spare.drain(..) { unsafe { gl.delete_texture(t.name); } }
    }

    // What the app fetched for a number of `wants`.
    pub fn answer(&mut self, number: u64, answer: Answered) {
        let mut answer = answer;
        for p in &mut self.sources { if p.answer(number, &mut answer) { return; } }
    }

    // What to fetch now, soonest first, when that is another list than the last one told. What isn't on it is no longer needed.
    pub fn wants(&mut self) -> Option<Vec<Want>> {
        let now = || self.sources.iter().flat_map(|p| p.wanted.iter().map(move |(n, t)| (*n, p, *t)));
        if now().map(|w| w.0).eq(self.told.iter().copied()) { return None; }
        let list: Vec<Want> = now().map(|(number, p, t)| Want { number, url: p.source.address(t) }).collect();
        self.told = list.iter().map(|w| w.number).collect();
        Some(list)
    }

    // One frame's work, before draw. going: where a flight ends. True while more frames are needed.
    pub fn frame(&mut self, gl: &glow::Context, cam: &Camera, going: Option<&Camera>, now: f64) -> bool {
        let dt = if self.last == 0.0 { 0.0 } else { (now - self.last).clamp(0.0, 0.05) };
        self.last = now;
        let Raster { sources, spare, number, .. } = self;
        let (mut left, mut again) = (UPLOAD, false);
        for p in sources {
            again |= p.upload(&mut left, |picture| fill(gl, spare, picture));
            again |= p.step(cam, going, dt, number);
            p.evict(BUDGET, |t| if spare.len() < SPARE { spare.push(t) } else { unsafe { gl.delete_texture(t.name) } });
        }
        again
    }

    // Every square on the screen has its own picture, or there is none for it.
    pub fn whole(&self) -> bool { self.sources.iter().all(|p| p.whole()) }

    pub fn bytes(&self) -> usize { self.sources.iter().map(|p| p.bytes).sum() }

    // How many draws it took.
    pub fn draw(&mut self, gl: &glow::Context, cam: &Camera) -> usize {
        if self.sources.is_empty() { return 0; }
        let mut count = 0;
        unsafe {
            gl.use_program(Some(self.program));
            for p in &self.sources {
                p.draws(&mut self.draws);
                let finest = self.draws.iter().map(|s| s.id.z).max().unwrap_or(0);
                for s in &self.draws {
                    let Some((top, t)) = s.top.and_then(|t| Some((p.picture(t)?, t))) else { continue };
                    let low = s.low.and_then(|t| Some((p.picture(t)?, t)));
                    gl.uniform_4_f32_slice(self.at[0].as_ref(), &corners(cam, s.id, s.id.z < finest));
                    if let (Some((l, of)), true) = (low, s.shows < 1.0) {
                        gl.active_texture(glow::TEXTURE1);
                        gl.bind_texture(glow::TEXTURE_2D, Some(l.name));
                        gl.active_texture(glow::TEXTURE0);
                        gl.uniform_3_f32_slice(self.at[1].as_ref(), &part(s.id, of));
                    }
                    gl.bind_texture(glow::TEXTURE_2D, Some(top.name));
                    gl.uniform_3_f32_slice(self.at[2].as_ref(), &part(s.id, t));
                    gl.uniform_3_f32(self.at[3].as_ref(), if low.is_some() { 1.0 } else { 0.0 }, s.shows, s.alpha);
                    gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
                    count += 1;
                }
            }
        }
        count
    }
}

// A picture into a spare texture of its size, or a new one.
fn fill(gl: &glow::Context, spare: &mut Vec<Texture>, p: &Picture) -> Option<Texture> {
    unsafe {
        let t = match spare.iter().position(|t| (t.width, t.height) == (p.width, p.height)) {
            Some(i) => { let t = spare.swap_remove(i); gl.bind_texture(glow::TEXTURE_2D, Some(t.name)); t }
            None => {
                let name = gl.create_texture().ok()?;
                gl.bind_texture(glow::TEXTURE_2D, Some(name));
                gl.tex_storage_2d(glow::TEXTURE_2D, 1, glow::RGBA8, p.width as i32, p.height as i32);
                for (key, value) in [(glow::TEXTURE_MIN_FILTER, glow::LINEAR), (glow::TEXTURE_MAG_FILTER, glow::LINEAR), (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE), (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE)] {
                    gl.tex_parameter_i32(glow::TEXTURE_2D, key, value as i32);
                }
                Texture { name, width: p.width, height: p.height }
            }
        };
        gl.pixel_store_i32(glow::UNPACK_ALIGNMENT, 4);
        gl.tex_sub_image_2d(glow::TEXTURE_2D, 0, 0, 0, p.width as i32, p.height as i32, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(Some(&p.rgba)));
        Some(t)
    }
}

// A tile's four corners in clip space. wide: half a pixel past its edges, under the finer ones beside it, whose corners lie on
// its sides only as near as the GPU counts.
fn corners(cam: &Camera, t: TileId, wide: bool) -> [f32; 16] {
    let n = (t.z as f64).exp2();
    let more = if wide { 0.5 / cam.px_per_world() } else { 0.0 };
    let mut out = [0.0; 16];
    for i in 0..4 {
        let (x, y) = ((i & 1) as u32, (i >> 1) as u32);
        let c = cam.clip((t.x + x) as f64 / n + more * (x as f64 * 2.0 - 1.0), (t.y + y) as f64 / n + more * (y as f64 * 2.0 - 1.0));
        for (o, c) in out[i * 4..].iter_mut().zip(c) { *o = c as f32; }
    }
    out
}
