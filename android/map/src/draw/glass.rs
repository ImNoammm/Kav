// Liquid glass over the moving map, in the map's own frame: for each pane what was just drawn around it is copied (a large one's
// at half size), blurred in two passes, saturated, bent at the edge by the lens of Kav's liquidPane, tinted, and drawn back as a
// rounded pane exactly under Kav's own. The numbers are those of Kav's glass.cpp. All panes' copies lie side by side in one
// texture, so the map's frame is left and taken up again once, however many panes there are; with none, nothing is done at all.
// The lens is ported from Kyant0's AndroidLiquidGlass (Apache License 2.0, Copyright 2025 Kyant).
use super::base::program;
use crate::camera::Camera;
use glow::HasContext;

// In the map's real pixels, y down. tint: not premultiplied. alpha: how much of it shows.
#[derive(Copy, Clone, Debug, Default, PartialEq)]
pub struct Pane { pub left: f32, pub top: f32, pub right: f32, pub bottom: f32, pub corner: f32, pub tint: [f32; 4], pub saturation: f32, pub alpha: f32, pub id: i32 }

const WHOLE: &str = r#"
void main() { gl_Position = vec4(vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)) * 2.0 - 1.0, 0.0, 1.0); }
"#;

const PAIRS: usize = 24;
// OpenGL ES 3 phones take textures of at least 2048, all today's 4096 and more.
const LARGEST: i32 = 8192;
// One pass of a Gaussian along dir, kept inside the pane's own copy. The middle texel, then those to each side two at a time: read
// between the two, nearer the heavier one, the GPU adds them up itself. pair: how far from the middle, and its weight.
pub(super) const BLUR: &str = r#"
uniform sampler2D u_src;
uniform vec2 u_dir;
uniform int u_pairs;
uniform vec2 u_pair[24];
uniform vec4 u_in;      // the copy's first and last texel, their middles
uniform float u_saturation;
out vec4 color;
void main() {
    vec2 size = vec2(textureSize(u_src, 0));
    vec2 at = gl_FragCoord.xy;
    vec3 c = u_pair[0].y * texture(u_src, at / size).rgb;
    for (int i = 1; i < u_pairs; i++) {
        vec2 off = u_dir * u_pair[i].x;
        c += u_pair[i].y * (texture(u_src, clamp(at + off, u_in.xy, u_in.zw) / size).rgb + texture(u_src, clamp(at - off, u_in.xy, u_in.zw) / size).rgb);
    }
    color = vec4(clamp(vec3(dot(vec3(0.213, 0.715, 0.072) * (1.0 - u_saturation), c)) + c * u_saturation, 0.0, 1.0), 1.0);
}
"#;

// Lens space is the pane at its copy's scale, from its top left, y down.
const LENS: &str = r#"
uniform sampler2D u_src;
uniform float u_height;     // the view's
uniform vec4 u_pane;        // left, top, width, height, in the map's pixels
uniform vec2 u_round;       // the corners, in the map's pixels; the copy's scale
uniform vec4 u_copy;        // where the copy was taken, in the map's pixels; its texels to a pixel
uniform vec4 u_in;
uniform vec2 u_bend;        // how far in from the edge it bends, how much
uniform vec4 u_tint;
uniform float u_alpha;
out vec4 color;

float edge(vec2 at, vec2 half_, float r) {
    vec2 c = abs(at) - (half_ - vec2(r));
    return length(max(c, 0.0)) - r + min(max(c.x, c.y), 0.0);
}
vec2 outward(vec2 at, vec2 half_, float r) {
    vec2 c = abs(at) - (half_ - vec2(r));
    if (c.x >= 0.0 || c.y >= 0.0) return sign(at) * normalize(max(c, 0.0));
    float x = step(c.y, c.x);
    return sign(at) * vec2(x, 1.0 - x);
}
vec3 behind(vec2 c) {
    vec2 q = c / u_round.y + u_pane.xy - u_copy.xy;
    vec2 t = clamp(vec2(u_in.x - 0.5, u_in.w + 0.5) + vec2(q.x, -q.y) * u_copy.zw, u_in.xy, u_in.zw);
    return texture(u_src, t / vec2(textureSize(u_src, 0))).rgb;
}

void main() {
    vec2 p = vec2(gl_FragCoord.x, u_height - gl_FragCoord.y) - u_pane.xy;
    float cover = clamp(0.5 - edge(p - u_pane.zw * 0.5, u_pane.zw * 0.5, u_round.x), 0.0, 1.0);
    if (cover <= 0.0) discard;
    float s = u_round.y;
    vec2 half_ = u_pane.zw * s * 0.5;
    vec2 at = p * s;
    vec2 from = at - half_;
    float r = u_round.x * s;
    float d = edge(from, half_, r);
    vec3 lens;
    if (-d >= u_bend.x) {
        lens = behind(at);
    } else {
        float in_ = 1.0 + min(d, 0.0) / u_bend.x;
        vec2 way = normalize(outward(from, half_, min(r * 1.5, min(half_.x, half_.y))) + normalize(from));
        vec2 bent = (1.0 - sqrt(1.0 - in_ * in_)) * u_bend.y * way;
        vec2 apart = bent * 0.25 * (from.x * from.y) / (half_.x * half_.y);
        at += bent;
        vec3 red = behind(at + apart), orange = behind(at + apart * (2.0 / 3.0)), yellow = behind(at + apart / 3.0), green = behind(at),
            cyan = behind(at - apart / 3.0), blue = behind(at - apart * (2.0 / 3.0)), purple = behind(at - apart);
        lens = vec3((red.r + orange.r + yellow.r) / 3.5 + purple.r / 7.0, orange.g / 7.0 + (yellow.g + green.g + cyan.g) / 3.5, (cyan.b + blue.b + purple.b) / 3.0);
    }
    color = vec4(mix(lens, u_tint.rgb, u_tint.a), 1.0) * (cover * u_alpha);
}
"#;

// A pane's copy: what was taken of the view (y down, the pane and what its blur reads around it) and where it lies in the texture.
#[derive(Copy, Clone, Debug, PartialEq)]
struct Copy { x0: i32, y0: i32, x1: i32, y1: i32, scale: f32, x: i32, y: i32, w: i32, h: i32 }

impl Copy {
    // unseen: one that doesn't show, too.
    fn of(p: &Pane, dp: f32, w: i32, h: i32, unseen: bool) -> Option<Copy> {
        if w < 2 || h < 2 { return None; }
        let pad = 14.0 * dp;
        let (x0, y0) = (((p.left - pad).floor() as i32).max(0), ((p.top - pad).floor() as i32).max(0));
        let (x1, y1) = (((p.right + pad).ceil() as i32).min(w), ((p.bottom + pad).ceil() as i32).min(h));
        if !((p.alpha > 0.0 || unseen) && dp > 0.0) || p.right <= p.left || p.bottom <= p.top || x1 - x0 < 2 || y1 - y0 < 2 { return None; }
        let scale = if (p.right - p.left).min(p.bottom - p.top) >= 120.0 * dp { 0.5 } else { 1.0 };
        let small = |n: i32| (n as f32 * scale).ceil() as i32;
        Some(Copy { x0, y0, x1, y1, scale, x: 0, y: 0, w: small(x1 - x0), h: small(y1 - y0) })
    }

    fn inside(&self) -> [f32; 4] { [self.x as f32 + 0.5, self.y as f32 + 0.5, (self.x + self.w) as f32 - 0.5, (self.y + self.h) as f32 - 0.5] }
}

// Side by side in rows no wider than the view; how large a texture that takes.
fn lay(copies: &mut [Copy], widest: i32) -> (i32, i32) {
    let (mut x, mut y, mut row, mut w) = (0, 0, 0, 0);
    for c in copies {
        if x > 0 && x + c.w > widest { (x, y, row) = (0, y + row, 0); }
        (c.x, c.y) = (x, y);
        x += c.w;
        row = row.max(c.h);
        w = w.max(x);
    }
    (w, y + row)
}

// A Gaussian of sigma to three of it as BLUR reads it, the weights adding up to 1; how many pairs that takes, the middle one of them.
pub(super) fn pairs(sigma: f32) -> (usize, [f32; PAIRS * 2]) {
    let reach = (sigma * 3.0).ceil() as i32;
    let weight = |i: i32| if i > reach { 0.0 } else { (-((i * i) as f32) / (2.0 * sigma * sigma)).exp() };
    let mut pair = [0.0; PAIRS * 2];
    pair[1] = 1.0;
    let (mut n, mut total) = (1, 1.0);
    for i in (1..=reach).step_by(2).take(PAIRS - 1) {
        let w = weight(i) + weight(i + 1);
        pair[n * 2] = i as f32 + weight(i + 1) / w;
        pair[n * 2 + 1] = w;
        total += 2.0 * w;
        n += 1;
    }
    for i in 0..n { pair[i * 2 + 1] /= total; }
    (n, pair)
}

pub(super) struct Program<const N: usize> { pub name: glow::Program, pub at: [Option<glow::UniformLocation>; N] }

pub(super) fn with<const N: usize>(gl: &glow::Context, fragment: &str, names: [&str; N]) -> Result<Program<N>, String> {
    let name = program(gl, WHOLE, fragment)?;
    Ok(Program { name, at: names.map(|n| unsafe { gl.get_uniform_location(name, n) }) })
}

pub struct Glass {
    blur: Program<5>, lens: Program<8>, vao: glow::VertexArray,
    textures: Option<([(glow::Texture, glow::Framebuffer); 2], i32, i32)>, copies: Vec<Copy>, shown: Vec<Pane>,
    pixels: Option<glow::Buffer>, reading: Option<Reading>,
}

// The copies on their way from the GPU, before they are blurred, for one who asked for the map under the panes. They are fetched at a
// later frame, once the GPU is done with them, so that no frame waits. number: the last command that frame had in it.
struct Reading { done: glow::Fence, number: i64, copies: Vec<(i32, Copy)>, wide: i32, high: i32 }

impl Glass {
    pub fn new(gl: &glow::Context) -> Result<Glass, String> {
        Ok(Glass {
            blur: with(gl, BLUR, ["u_dir", "u_pairs", "u_pair", "u_in", "u_saturation"])?,
            lens: with(gl, LENS, ["u_height", "u_pane", "u_round", "u_copy", "u_in", "u_bend", "u_tint", "u_alpha"])?,
            vao: unsafe { gl.create_vertex_array()? }, textures: None, copies: Vec::new(), shown: Vec::new(),
            pixels: None, reading: None,
        })
    }

    // What was asked for last, if it's here by now: the number, then for each pane its id, its box on the map (left, top, right, bottom),
    // the picture's width and height, and the picture, R, G, B, A from the top.
    pub fn read(&mut self, gl: &glow::Context) -> Option<Vec<i32>> {
        let r = self.reading.take()?;
        unsafe {
            if gl.client_wait_sync(r.done, glow::SYNC_FLUSH_COMMANDS_BIT, 0) == glow::TIMEOUT_EXPIRED { self.reading = Some(r); return None; }
            gl.delete_sync(r.done);
            let mut out = vec![r.number as i32];
            if r.copies.is_empty() { return Some(out); }
            let size = r.wide as usize * r.high as usize;
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, self.pixels);
            let at = gl.map_buffer_range(glow::PIXEL_PACK_BUFFER, 0, size as i32 * 4, glow::MAP_READ_BIT) as *const i32;
            if !at.is_null() {
                let all = std::slice::from_raw_parts(at, size);
                for (id, c) in &r.copies {
                    out.extend([*id, c.x0, c.y0, c.x1, c.y1, c.w, c.h]);
                    for y in (c.y..c.y + c.h).rev() { let from = (y * r.wide + c.x) as usize; out.extend_from_slice(&all[from..from + c.w as usize]); }
                }
                gl.unmap_buffer(glow::PIXEL_PACK_BUFFER);
            }
            gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
            Some(out)
        }
    }
    pub fn reads(&self) -> bool { self.reading.is_some() }

    // After everything else of the frame, into the same framebuffer. asked: the map under the panes is wanted, too (read).
    pub fn draw(&mut self, gl: &glow::Context, cam: &Camera, panes: &[Pane], asked: Option<i64>) {
        let (w, h, dp) = (cam.w as i32, cam.h as i32, cam.density);
        // No phone's view is larger, and a texture may not be.
        if w > LARGEST || h > LARGEST { return; }
        self.copies.clear();
        self.shown.clear();
        for p in panes { if let Some(c) = Copy::of(p, dp, w, h, asked.is_some()) { self.copies.push(c); self.shown.push(*p); } }
        if self.copies.is_empty() {
            if let Some(number) = asked { self.reading = unsafe { gl.fence_sync(glow::SYNC_GPU_COMMANDS_COMPLETE, 0) }.ok().map(|done| Reading { done, number, copies: Vec::new(), wide: 0, high: 0 }); }
            return;
        }
        let (wide, high) = lay(&mut self.copies, w);
        if high > LARGEST { return; }
        unsafe {
            let map = gl.get_parameter_framebuffer(glow::DRAW_FRAMEBUFFER_BINDING);
            if !self.sized(gl, wide, high) { gl.bind_framebuffer(glow::FRAMEBUFFER, map); return; }
            let Some((t, _, _)) = &self.textures else { return };
            gl.disable(glow::BLEND);

            // 1. What the map has drawn there.
            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(t[0].1));
            super::discard(gl, &[glow::COLOR_ATTACHMENT0]);
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, map);
            for c in &self.copies {
                gl.blit_framebuffer(c.x0, h - c.y1, c.x1, h - c.y0, c.x, c.y, c.x + c.w, c.y + c.h, glow::COLOR_BUFFER_BIT, glow::LINEAR);
            }

            if let Some(number) = asked {
                if self.pixels.is_none() { self.pixels = gl.create_buffer().ok(); }
                gl.bind_framebuffer(glow::READ_FRAMEBUFFER, Some(t[0].1));
                gl.bind_buffer(glow::PIXEL_PACK_BUFFER, self.pixels);
                gl.buffer_data_size(glow::PIXEL_PACK_BUFFER, wide * high * 4, glow::STREAM_READ);
                gl.read_pixels(0, 0, wide, high, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelPackData::BufferOffset(0));
                gl.bind_buffer(glow::PIXEL_PACK_BUFFER, None);
                let copies = self.shown.iter().zip(&self.copies).map(|(p, c)| (p.id, *c)).collect();
                self.reading = gl.fence_sync(glow::SYNC_GPU_COMMANDS_COMPLETE, 0).ok().map(|done| Reading { done, number, copies, wide, high });
            }

            // 2. Blurred across, then down and saturated.
            gl.bind_vertex_array(Some(self.vao));
            gl.use_program(Some(self.blur.name));
            let at = &self.blur.at;
            for pass in 0..2 {
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(t[1 - pass].1));
                super::discard(gl, &[glow::COLOR_ATTACHMENT0]);
                gl.bind_texture(glow::TEXTURE_2D, Some(t[pass].0));
                gl.uniform_2_f32(at[0].as_ref(), 1.0 - pass as f32, pass as f32);
                let mut scale = 0.0;
                for (c, p) in self.copies.iter().zip(&self.shown) {
                    if c.scale != scale {
                        scale = c.scale;
                        let (n, pair) = pairs(0.57735 * 4.0 * dp * scale + 0.5);
                        gl.uniform_1_i32(at[1].as_ref(), n as i32);
                        gl.uniform_2_f32_slice(at[2].as_ref(), &pair);
                    }
                    gl.uniform_4_f32_slice(at[3].as_ref(), &c.inside());
                    gl.uniform_1_f32(at[4].as_ref(), if pass == 0 { 1.0 } else { p.saturation });
                    gl.viewport(c.x, c.y, c.w, c.h);
                    gl.draw_arrays(glow::TRIANGLES, 0, 3);
                }
            }

            // 3. The panes, back on the map.
            gl.bind_framebuffer(glow::FRAMEBUFFER, map);
            gl.viewport(0, 0, w, h);
            gl.enable(glow::BLEND);
            gl.enable(glow::SCISSOR_TEST);
            gl.use_program(Some(self.lens.name));
            gl.bind_texture(glow::TEXTURE_2D, Some(t[0].0));
            let at = &self.lens.at;
            gl.uniform_1_f32(at[0].as_ref(), h as f32);
            for (c, p) in self.copies.iter().zip(&self.shown) {
                let (pw, ph) = (p.right - p.left, p.bottom - p.top);
                let least = pw.min(ph);
                gl.scissor((p.left.floor() as i32).max(0), ((h as f32 - p.bottom).floor() as i32).max(0), pw.min(w as f32).ceil() as i32 + 1, ph.min(h as f32).ceil() as i32 + 1);
                gl.uniform_4_f32(at[1].as_ref(), p.left, p.top, pw, ph);
                gl.uniform_2_f32(at[2].as_ref(), p.corner.min(least / 2.0), c.scale);
                gl.uniform_4_f32(at[3].as_ref(), c.x0 as f32, c.y0 as f32, c.w as f32 / (c.x1 - c.x0) as f32, c.h as f32 / (c.y1 - c.y0) as f32);
                gl.uniform_4_f32_slice(at[4].as_ref(), &c.inside());
                gl.uniform_2_f32(at[5].as_ref(), (least * 0.3).clamp(24.0 * dp, 48.0 * dp) * c.scale, -(least * 0.65).clamp(52.0 * dp, 110.0 * dp) * c.scale);
                gl.uniform_4_f32_slice(at[6].as_ref(), &p.tint);
                gl.uniform_1_f32(at[7].as_ref(), p.alpha);
                gl.draw_arrays(glow::TRIANGLES, 0, 3);
            }
            gl.disable(glow::SCISSOR_TEST);
            gl.bind_vertex_array(None);
        }
    }

    // Two textures as large as the panes have needed so far, in steps, so a pane growing frame by frame doesn't have them made again
    // at each. False when this phone won't have them.
    fn sized(&mut self, gl: &glow::Context, w: i32, h: i32) -> bool {
        let (had_w, had_h) = self.textures.as_ref().map_or((0, 0), |t| (t.1, t.2));
        if had_w >= w && had_h >= h { return true; }
        let up = |n: i32, had: i32| ((n + 127) / 128 * 128).max(had);
        let (w, h) = (up(w, had_w), up(h, had_h));
        unsafe {
            if let Some((old, _, _)) = self.textures.take() { for (t, f) in old { gl.delete_framebuffer(f); gl.delete_texture(t); } }
            let one = || -> Result<(glow::Texture, glow::Framebuffer), String> {
                let (t, f) = (gl.create_texture()?, gl.create_framebuffer()?);
                gl.bind_texture(glow::TEXTURE_2D, Some(t));
                gl.tex_storage_2d(glow::TEXTURE_2D, 1, glow::RGBA8, w, h);
                for (key, value) in [(glow::TEXTURE_MIN_FILTER, glow::LINEAR), (glow::TEXTURE_MAG_FILTER, glow::LINEAR), (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE), (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE)] {
                    gl.tex_parameter_i32(glow::TEXTURE_2D, key, value as i32);
                }
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(f));
                gl.framebuffer_texture_2d(glow::FRAMEBUFFER, glow::COLOR_ATTACHMENT0, glow::TEXTURE_2D, Some(t), 0);
                if gl.check_framebuffer_status(glow::FRAMEBUFFER) == glow::FRAMEBUFFER_COMPLETE { return Ok((t, f)); }
                gl.delete_framebuffer(f);
                gl.delete_texture(t);
                Err("glass".into())
            };
            let (Ok(a), Ok(b)) = (one(), one()) else { return false };
            self.textures = Some(([a, b], w, h));
        }
        true
    }
}
