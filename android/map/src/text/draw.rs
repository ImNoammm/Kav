// Names on the screen: every frame each shown name's letters are put where the camera has them now, so they go with the ground
// exactly, and drawn in three calls (pictures, all the halos, all the letters).
use super::assets::{Assets, Picture};
use super::collect::{Label, Spot};
use super::glyphs::{GlyphId, EM};
use super::look::{Look, Rules};
use super::place::Placed;
use super::view::{lying, upright, View};
use crate::camera::Camera;
use glow::HasContext;
use std::collections::HashMap;
use std::sync::atomic::Ordering;
use std::sync::Arc;

const IN_S: f32 = 0.24;
const OUT_S: f32 = 0.16;
// How long a name takes to go over to its place in a new tile, where that has it a little elsewhere.
const NUDGE_S: f32 = 0.2;
// New letters sent to the GPU in one frame at most.
const LETTERS_A_FRAME: usize = 48;
const ATLAS: i32 = 1024;

// A letter or a picture: where its name's place is on the screen, which way a step right and a step down go there, its box in those
// steps, its box in the atlas.
#[repr(C)]
#[derive(Copy, Clone, Default)]
struct Quad {
    at: [f32; 2], lie: [f32; 4], rect: [f32; 4], cut: [u16; 4], ink: [u8; 4], halo: [u8; 4],
    // The halo's width and how soft its edge is, in screen pixels; screen pixels to one of the atlas.
    more: [f32; 3],
}

const STRIDE: i32 = std::mem::size_of::<Quad>() as i32;

#[derive(Clone)]
struct Shown {
    // None: on its way out.
    id: Option<u64>,
    label: Arc<Label>, at: f64, side: usize, alpha: f32,
    // Written from its road's end to its start, as that is the way up on the screen.
    turned: bool,
    // Pixels it is still off its place by, from the tile it was on before.
    off: [f32; 2],
    // Its letters' boxes in the atlas; not whole until all are there.
    cuts: Vec<[u16; 4]>,
}

// Letters or pictures packed in rows on one texture.
#[derive(Default)]
struct Rows { x: i32, y: i32, tall: i32 }

impl Rows {
    // Where w x h goes, a pixel kept free after it; None once it's full.
    fn room(&mut self, w: i32, h: i32) -> Option<[i32; 2]> {
        if self.x + w + 1 > ATLAS {
            self.x = 0;
            self.y += self.tall;
            self.tall = 0;
        }
        if w + 1 > ATLAS || self.y + h + 1 > ATLAS { return None; }
        let at = [self.x, self.y];
        self.x += w + 1;
        self.tall = self.tall.max(h + 1);
        Some(at)
    }
}

struct Gl {
    program: glow::Program, array: glow::VertexArray, quads: glow::Buffer, letters: glow::Texture, pictures: glow::Texture,
    view: Option<glow::UniformLocation>, pass: Option<glow::UniformLocation>,
}

pub struct Names {
    gl: Gl, shown: Vec<Shown>,
    letters: HashMap<GlyphId, [u16; 4]>, letter_rows: Rows,
    pictures: HashMap<Arc<str>, (Arc<Picture>, [u16; 4])>, picture_rows: Rows, news: u32,
    // How each kind of name shown looks at the last frame's zoom.
    looks: HashMap<*const Rules, Look>, zoom: f32,
    quads: Vec<Quad>, marks: Vec<Quad>, last: f64,
    // The camera the quads were laid out for, once nothing fades: under the same one they stay on the GPU as they are.
    laid: Option<Camera>,
    // Not on the GPU yet; and how many are there, pictures and letters.
    fresh: bool, there: (i32, i32),
}

impl Names {
    pub fn new(gl: &glow::Context) -> Result<Names, String> {
        Ok(Names {
            gl: Gl::new(gl)?, shown: Vec::new(), letters: HashMap::new(), letter_rows: Rows::default(), pictures: HashMap::new(), picture_rows: Rows::default(), news: 0,
            looks: HashMap::new(), zoom: f32::NAN, quads: Vec::new(), marks: Vec::new(), last: 0.0, laid: None, fresh: false, there: (0, 0),
        })
    }

    // What the placing thread has decided: names it no longer has fade out where they are, new ones fade in. turns: those of another
    // look, in the place of all there are, at once.
    pub fn take(&mut self, placed: Vec<Placed>, view: &View, turns: bool) {
        self.laid = None;
        if turns { self.shown.clear(); }
        let mut by: HashMap<u64, Placed> = placed.into_iter().map(|p| (p.id, p)).collect();
        for s in &mut self.shown {
            let Some(id) = s.id else { continue };
            let Some(p) = by.remove(&id) else { s.id = None; continue };
            if Arc::ptr_eq(&s.label, &p.label) { continue; }
            if let (Some((a, _)), Some((b, _))) = (view.screen(s.label.place(s.at)), view.screen(p.label.place(p.at))) {
                s.off = [s.off[0] + a[0] - b[0], s.off[1] + a[1] - b[1]];
            }
            // The new road may have been drawn the other way round.
            if let (Spot::Road(a), Spot::Road(b)) = (&s.label.spot, &p.label.spot) {
                let (u, v) = (a.at(s.at).1, b.at(p.at).1);
                if u[0] * v[0] + u[1] * v[1] < 0.0 { s.turned = !s.turned; }
            }
            (s.label, s.at, s.side) = (p.label, p.at, p.side);
            // The letters the GPU has already, at once: the name must not miss a frame.
            s.cuts = cuts(&self.letters, &s.label);
        }
        for p in by.into_values() {
            let mut s = Shown { id: Some(p.id), turned: is_turned(view, &p.label, p.at, None), cuts: cuts(&self.letters, &p.label), label: p.label, at: p.at, side: p.side, alpha: 0.0, off: [0.0; 2] };
            if turns && ready(&s, &self.pictures) { s.alpha = 1.0; }
            self.shown.push(s);
        }
        self.looks.clear();
    }

    // The quads of this frame. True while something still fades or waits for its letters.
    pub fn step(&mut self, cam: &Camera, view: &View, now: f64) -> bool {
        let dt = if self.last > 0.0 { (now - self.last).clamp(0.0, 0.05) as f32 } else { 0.0 };
        self.last = now;
        if self.laid == Some(*cam) { return false; }
        self.fresh = true;
        self.quads.clear();
        self.marks.clear();
        if self.zoom != view.zoom {
            self.zoom = view.zoom;
            self.looks.clear();
        }
        let mut over = Vec::new();
        let mut busy = false;
        for s in &mut self.shown {
            // As the map turns a road's name over, the one way up fades into the other.
            let turned = is_turned(view, &s.label, s.at, Some(s.turned));
            if turned != s.turned {
                if s.id.is_some() && s.alpha > 0.0 {
                    over.push(Shown { id: None, ..s.clone() });
                    s.alpha = 0.0;
                }
                if s.id.is_some() { s.turned = turned; }
            }
            let ready = ready(s, &self.pictures);
            if s.id.is_none() { s.alpha -= dt / OUT_S; } else if ready { s.alpha = (s.alpha + dt / IN_S).min(1.0); }
            busy |= s.id.is_none() || !ready || s.alpha < 1.0 || s.off != [0.0; 2];
            let left = (1.0 - dt / NUDGE_S * 2.5).max(0.0);
            s.off = s.off.map(|v| if v.abs() < 0.25 { 0.0 } else { v * left });
        }
        self.shown.append(&mut over);
        self.shown.retain(|s| s.id.is_some() || s.alpha > 0.0);
        for s in &self.shown {
            if s.alpha <= 0.0 { continue; }
            let look = *self.looks.entry(Arc::as_ptr(&s.label.rules)).or_insert_with(|| s.label.rules.at(view.zoom));
            if let Some((p, cut)) = s.label.icon.as_ref().and_then(|i| self.pictures.get(&i.name)) { picture(s, view, &look, p, *cut, &mut self.marks); }
            letters(s, view, &look, &mut self.quads);
        }
        self.laid = (!busy).then_some(*cam);
        busy
    }

    // Draws what step laid out, over the map, the names' letters sent first.
    pub fn draw(&mut self, gl: &glow::Context, size: [f32; 2], assets: &Assets) {
        self.send(gl, assets);
        let fresh = std::mem::take(&mut self.fresh);
        if fresh {
            self.there = (self.marks.len() as i32, self.quads.len() as i32);
            self.marks.extend_from_slice(&self.quads);
        }
        let (marks, letters) = self.there;
        if marks + letters == 0 { return; }
        let g = &self.gl;
        unsafe {
            gl.use_program(Some(g.program));
            gl.bind_vertex_array(Some(g.array));
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(g.quads));
            if fresh {
                let bytes = std::slice::from_raw_parts(self.marks.as_ptr() as *const u8, std::mem::size_of_val(&self.marks[..]));
                gl.buffer_data_u8_slice(glow::ARRAY_BUFFER, bytes, glow::STREAM_DRAW);
            }
            gl.active_texture(glow::TEXTURE1);
            gl.bind_texture(glow::TEXTURE_2D, Some(g.pictures));
            gl.active_texture(glow::TEXTURE0);
            gl.bind_texture(glow::TEXTURE_2D, Some(g.letters));
            gl.uniform_2_f32(g.view.as_ref(), size[0], size[1]);
            if marks > 0 {
                gl.uniform_1_i32(g.pass.as_ref(), 0);
                attributes(gl, 0);
                gl.draw_arrays_instanced(glow::TRIANGLE_STRIP, 0, 4, marks);
            }
            if letters > 0 {
                attributes(gl, marks);
                for pass in [1, 2] {
                    gl.uniform_1_i32(g.pass.as_ref(), pass);
                    gl.draw_arrays_instanced(glow::TRIANGLE_STRIP, 0, 4, letters);
                }
            }
            gl.bind_vertex_array(None);
            gl.bind_buffer(glow::ARRAY_BUFFER, None);
        }
    }

    // The letters and pictures the shown names still lack, some each frame. A full atlas starts over with what's shown now.
    fn send(&mut self, gl: &glow::Context, assets: &Assets) {
        let news = assets.news.load(Ordering::Relaxed);
        if news != self.news {
            (self.news, self.laid) = (news, None);
            self.pictures.retain(|name, (p, _)| assets.picture(name).is_some_and(|q| Arc::ptr_eq(p, &q)));
        }
        let mut left = LETTERS_A_FRAME;
        let (mut full, mut full_pictures) = (false, false);
        'names: for s in &mut self.shown {
            if let Some(icon) = s.label.icon.as_ref().filter(|i| !self.pictures.contains_key(&i.name)) {
                if let Some(p) = assets.picture(&icon.name) {
                    let (w, h) = (p.w as i32, p.h as i32);
                    match self.picture_rows.room(w, h) {
                        Some([x, y]) => {
                            upload(gl, self.gl.pictures, glow::RGBA, &p.rgba, [x, y, w, h]);
                            self.pictures.insert(icon.name.clone(), (p, [x, y, w, h].map(|v| v as u16)));
                        }
                        None => full_pictures = true,
                    }
                }
            }
            let Some(text) = &s.label.text else { continue };
            for l in &text.letters[s.cuts.len().min(text.letters.len())..] {
                if let Some(cut) = self.letters.get(&l.id) { s.cuts.push(*cut); continue; }
                if left == 0 { break 'names; }
                let Some((_, glyph)) = assets.letters.glyph(l.id.font, l.id.ch) else { continue 'names };
                let (w, h) = (l.w as i32, l.h as i32);
                let Some([x, y]) = self.letter_rows.room(w, h) else { full = true; break 'names };
                left -= 1;
                upload(gl, self.gl.letters, glow::RED, &glyph.field, [x, y, w, h]);
                let cut = [x, y, w, h].map(|v| v as u16);
                self.letters.insert(l.id, cut);
                s.cuts.push(cut);
            }
        }
        if full || full_pictures { self.laid = None; }
        if full {
            self.letters.clear();
            self.letter_rows = Rows::default();
            self.shown.iter_mut().for_each(|s| s.cuts.clear());
        }
        if full_pictures {
            self.pictures.clear();
            self.picture_rows = Rows::default();
        }
    }

    // The GL context went, and all it had with it.
    // Other letters and pictures from here on, in the same room on the GPU.
    pub fn restart(&mut self) {
        self.shown.clear();
        self.empty();
    }

    pub fn lost(&mut self, gl: &glow::Context) -> Result<(), String> {
        self.gl = Gl::new(gl)?;
        self.empty();
        Ok(())
    }

    fn empty(&mut self) {
        self.laid = None;
        self.letters.clear();
        self.letter_rows = Rows::default();
        self.pictures.clear();
        self.picture_rows = Rows::default();
        self.shown.iter_mut().for_each(|s| s.cuts.clear());
    }
}

// The letters of a name the GPU has already, up to the first it lacks.
fn cuts(letters: &HashMap<GlyphId, [u16; 4]>, label: &Label) -> Vec<[u16; 4]> {
    label.text.as_ref().map_or_else(Vec::new, |t| t.letters.iter().map_while(|l| letters.get(&l.id).copied()).collect())
}

// Whether the GPU has all of a name.
fn ready(s: &Shown, pictures: &HashMap<Arc<str>, (Arc<Picture>, [u16; 4])>) -> bool {
    s.cuts.len() == s.label.text.as_ref().map_or(0, |t| t.letters.len()) && s.label.icon.as_ref().is_none_or(|i| pictures.contains_key(&i.name))
}

// Whether a name along a road is written against the way the road was drawn. was: how it is now, kept until the road has clearly
// turned over, or a road straight up the screen would turn its name back and forth.
fn is_turned(view: &View, label: &Label, at: f64, was: Option<bool>) -> bool {
    let Spot::Road(road) = &label.spot else { return false };
    if !label.flat || label.text.is_none() { return false; }
    let d = 20.0 / view.scale;
    let (Some((a, _)), Some((b, _))) = (view.screen(road.at(at - d).0), view.screen(road.at(at + d).0)) else { return was.unwrap_or(false) };
    let (x, y) = (b[0] - a[0], b[1] - a[1]);
    let slack = 0.12 * x.hypot(y);
    match was {
        Some(true) => x < slack,
        Some(false) => x < -slack,
        // A road straight up is read from below.
        None => x < 0.0 || (x == 0.0 && y > 0.0),
    }
}

fn faded(c: [f32; 4], a: f32) -> [u8; 4] { c.map(|v| (v * a * 255.0).round() as u8) }

fn letters(s: &Shown, view: &View, look: &Look, out: &mut Vec<Quad>) {
    let Some(text) = &s.label.text else { return };
    if s.cuts.len() != text.letters.len() { return; }
    let alpha = s.alpha * s.alpha * (3.0 - 2.0 * s.alpha) * look.opacity;
    let Some((c, near)) = view.screen(s.label.place(s.at)) else { return };
    let size = look.size * view.density / EM;
    let k = size * upright(near);
    let b = text.bounds;
    let far = (b[2] - b[0]).max(b[3] - b[1]) * k + 40.0;
    if alpha <= 0.004 || c[0] < -far || c[1] < -far || c[0] > view.size[0] + far || c[1] > view.size[1] + far { return; }
    let (ink, halo) = (faded(look.ink, alpha), faded(look.halo, alpha));
    // MapLibre's edges: 0.84 of a pixel to each side, more where a halo is blurred.
    let more = |scale: f32| [look.halo_width * view.density, 0.84 + look.halo_blur * 1.19 * view.density, scale];
    match &s.label.spot {
        Spot::Road(road) if s.label.flat => {
            let way = if s.turned { -1.0 } else { 1.0 };
            // World lengths to one pixel of a letter's.
            let k = size as f64 * lying(near) / view.scale;
            for (l, cut) in text.letters.iter().zip(&s.cuts) {
                // A letter stands on the straight line between where it begins and where it ends, so it leans into a bend.
                let (from, to) = ((l.x + super::glyphs::ROOM as f32) as f64, (l.x + l.w - super::glyphs::ROOM as f32) as f64);
                let (a, b) = (road.at(s.at + from * k * way).0, road.at(s.at + to * k * way).0);
                let (dx, dy) = (b[0] - a[0], b[1] - a[1]);
                let long = dx.hypot(dy);
                if !(long > 0.0) { continue; }
                let Some((at, lie)) = on_ground(view, [(a[0] + b[0]) / 2.0, (a[1] + b[1]) / 2.0], [dx / long, dy / long], k) else { continue };
                out.push(Quad { at: [at[0] + s.off[0], at[1] + s.off[1]], lie, rect: [-l.w / 2.0, l.y, l.w, l.h], cut: *cut, ink, halo, more: more(lie[0].hypot(lie[1])) });
            }
        }
        _ => {
            let side = s.label.sides.get(s.side).copied().unwrap_or_default();
            let by = side.off(k, look.pad * view.density);
            let at = [c[0] + s.off[0] + by[0], c[1] + s.off[1] + by[1]];
            for (l, cut) in text.letters.iter().zip(&s.cuts) {
                out.push(Quad { at, lie: [k, 0.0, 0.0, k], rect: [l.x + side.line(l.free), l.y, l.w, l.h], cut: *cut, ink, halo, more: more(k) });
            }
        }
    }
}

// A letter lying on the ground at p, written along d: where p is on the screen, and where a step right and a step down go.
fn on_ground(view: &View, p: [f64; 2], d: [f64; 2], k: f64) -> Option<([f32; 2], [f32; 4])> {
    let e = k * 6.0;
    let (at, _) = view.screen(p)?;
    let (r, _) = view.screen([p[0] + d[0] * e, p[1] + d[1] * e])?;
    let (b, _) = view.screen([p[0] - d[1] * e, p[1] + d[0] * e])?;
    Some((at, [(r[0] - at[0]) / 6.0, (r[1] - at[1]) / 6.0, (b[0] - at[0]) / 6.0, (b[1] - at[1]) / 6.0]))
}

fn picture(s: &Shown, view: &View, look: &Look, p: &Picture, cut: [u16; 4], out: &mut Vec<Quad>) {
    let (Some(icon), Some((c, near))) = (&s.label.icon, view.screen(s.label.place(s.at))) else { return };
    let alpha = s.alpha * look.icon_opacity;
    let (w, h) = (p.w as f32 / p.density * look.icon_size, p.h as f32 / p.density * look.icon_size);
    let far = w.max(h) * view.density * 2.0;
    if alpha <= 0.004 || c[0] < -far || c[1] < -far || c[0] > view.size[0] + far || c[1] > view.size[1] + far { return; }
    let (sin, cos) = icon.turn.to_radians().sin_cos();
    let turned = |[a, b, c, d]: [f32; 4]| [a * cos + c * sin, b * cos + d * sin, c * cos - a * sin, d * cos - b * sin];
    let mut at = [c[0] + s.off[0], c[1] + s.off[1]];
    let lie = match &s.label.spot {
        // An arrow on its road.
        Spot::Road(road) if s.label.flat => {
            let (p, d) = road.at(s.at);
            let Some((_, lie)) = on_ground(view, p, d, view.density as f64 * lying(near) / view.scale) else { return };
            turned(lie)
        }
        _ => {
            let k = view.density * upright(near);
            // On whole pixels a sign's thin frame stays sharp.
            if icon.turn == 0.0 { at = [(at[0] - w * k / 2.0).round() + w * k / 2.0, (at[1] - h * k / 2.0).round() + h * k / 2.0]; }
            turned([k, 0.0, 0.0, k])
        }
    };
    out.push(Quad { at, lie, rect: [-w / 2.0, -h / 2.0, w, h], cut, ink: faded([1.0; 4], alpha), halo: [0; 4], more: [0.0; 3] });
}

fn upload(gl: &glow::Context, texture: glow::Texture, format: u32, bytes: &[u8], [x, y, w, h]: [i32; 4]) {
    unsafe {
        gl.pixel_store_i32(glow::UNPACK_ALIGNMENT, 1);
        gl.active_texture(glow::TEXTURE0);
        gl.bind_texture(glow::TEXTURE_2D, Some(texture));
        gl.tex_sub_image_2d(glow::TEXTURE_2D, 0, x, y, w, h, format, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(Some(bytes)));
    }
}

const VERTEX: &str = "layout(location=0) in vec2 corner;
layout(location=1) in vec2 at;
layout(location=2) in vec4 lie;
layout(location=3) in vec4 rect;
layout(location=4) in vec4 cut;
layout(location=5) in vec4 ink;
layout(location=6) in vec4 halo;
layout(location=7) in vec3 more;
uniform vec2 view;
uniform int pass;
out vec2 uv;
flat out vec4 color;
flat out vec3 edge;
void main() {
    vec2 p = rect.xy + corner * rect.zw;
    vec2 s = at + lie.xy * p.x + lie.zw * p.y;
    gl_Position = vec4(s.x / view.x * 2.0 - 1.0, 1.0 - s.y / view.y * 2.0, 0.0, 1.0);
    uv = (cut.xy + corner * cut.zw) / 1024.0;
    color = pass == 1 ? halo : ink;
    // How far out to fill, how soft, and screen pixels to the whole of a letter's field, which is 8 of its own pixels.
    edge = vec3(pass == 1 ? more.x : 0.0, pass == 1 ? more.y : 0.84, more.z * 8.0);
}";

const FRAGMENT: &str = "in highp vec2 uv;
flat in vec4 color;
flat in vec3 edge;
uniform int pass;
uniform sampler2D letters;
uniform sampler2D pictures;
out vec4 o;
void main() {
    if (pass == 0) { o = texture(pictures, uv) * color.a; return; }
    float inside = (texture(letters, uv).r - 0.75) * edge.z + edge.x;
    o = color * smoothstep(-edge.y, edge.y, inside);
}";

impl Gl {
    fn new(gl: &glow::Context) -> Result<Gl, String> {
        let program = crate::draw::base::program(gl, VERTEX, FRAGMENT)?;
        unsafe {
            gl.use_program(Some(program));
            gl.uniform_1_i32(gl.get_uniform_location(program, "letters").as_ref(), 0);
            gl.uniform_1_i32(gl.get_uniform_location(program, "pictures").as_ref(), 1);
            let texture = |kind: u32| -> Result<glow::Texture, String> {
                let t = gl.create_texture()?;
                gl.bind_texture(glow::TEXTURE_2D, Some(t));
                gl.tex_storage_2d(glow::TEXTURE_2D, 1, kind, ATLAS, ATLAS);
                for (k, v) in [(glow::TEXTURE_MIN_FILTER, glow::LINEAR), (glow::TEXTURE_MAG_FILTER, glow::LINEAR),
                    (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE), (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE)] { gl.tex_parameter_i32(glow::TEXTURE_2D, k, v as i32); }
                Ok(t)
            };
            gl.active_texture(glow::TEXTURE0);
            let (letters, pictures) = (texture(glow::R8)?, texture(glow::RGBA8)?);
            let array = gl.create_vertex_array()?;
            gl.bind_vertex_array(Some(array));
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(gl.create_buffer()?));
            gl.buffer_data_u8_slice(glow::ARRAY_BUFFER, &[0, 0, 1, 0, 0, 1, 1, 1], glow::STATIC_DRAW);
            gl.enable_vertex_attrib_array(0);
            gl.vertex_attrib_pointer_f32(0, 2, glow::UNSIGNED_BYTE, false, 2, 0);
            let quads = gl.create_buffer()?;
            for i in 1..=7 {
                gl.enable_vertex_attrib_array(i);
                gl.vertex_attrib_divisor(i, 1);
            }
            gl.bind_vertex_array(None);
            let at = |n| gl.get_uniform_location(program, n);
            Ok(Gl { view: at("view"), pass: at("pass"), program, array, quads, letters, pictures })
        }
    }
}

// GLES 3.0 has no first instance to draw from: the attributes start there instead.
unsafe fn attributes(gl: &glow::Context, first: i32) {
    let from = first * STRIDE;
    let floats = [(1, 2, 0), (2, 4, 8), (3, 4, 24), (7, 3, 56)];
    for (i, n, at) in floats { gl.vertex_attrib_pointer_f32(i, n, glow::FLOAT, false, STRIDE, from + at); }
    gl.vertex_attrib_pointer_f32(4, 4, glow::UNSIGNED_SHORT, false, STRIDE, from + 40);
    gl.vertex_attrib_pointer_f32(5, 4, glow::UNSIGNED_BYTE, true, STRIDE, from + 48);
    gl.vertex_attrib_pointer_f32(6, 4, glow::UNSIGNED_BYTE, true, STRIDE, from + 52);
}
