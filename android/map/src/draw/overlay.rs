// Paints what the app put on the map (overlay/). Lines, dots and marks are drawn from small records, one a point or a thing,
// that the shaders make into shapes: nothing is cut into triangles but the extensions' areas. At rest a frame sends nothing.
use crate::camera::Camera;
use crate::draw::base::program;
use crate::overlay::lines::{far, level, Box4, Lines, Point, Row, Run, BLOCK};
use crate::overlay::road::{place, STEP};
use crate::overlay::{ease_back, Group, Scene, MARK_IN, STOP_IN};
use glow::HasContext;
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex, MutexGuard};

use crate::overlay::Put;

// Places come as whole numbers and the camera's place is taken off before they are made fractions: exact however far they go.
const HEAD: &str = r#"
uniform mat4 u_matrix;     // ground pixels about the camera's place to clip space
uniform ivec2 u_at;        // the camera's place, whole units
uniform vec4 u_view;       // ground pixels to a unit, the eye's distance, 2 / width, 2 / height
uniform vec2 u_rest;       // what's left of the camera's place, in ground pixels
uniform float u_density;
uniform float u_far;       // how much of a place's move far out there is, in ground pixels to a step of it
vec2 ground(uvec2 p) { return vec2(ivec2(p) - u_at) * u_view.x - u_rest; }
// The same with its move, in the upper half of a number.
vec2 ground(uvec2 p, uint by) { return ground(p) + vec2(int(by) << 8 >> 24, int(by) >> 24) * u_far; }
"#;

// How much a thing shows: its own fade, how near the camera is, how far the route has drawn itself.
const SHOWN: &str = r#"
uniform vec4 u_time;       // now, a fade's 1 / seconds, the route's now, 1 / how long a thing takes to come in behind it
uniform float u_show;      // the group's
uniform float u_size;
float shown(uint flags, float since, float reach) {
    float k = clamp((u_time.x - since) * u_time.y, 0.0, 1.0);
    uint kind = flags & 3u;
    if (kind == 1u) k = 1.0 - k;
    if (kind == 2u) k = k < 1.0 ? 1.0 : 0.0;
    return k * clamp((u_time.z - reach) * u_time.w, 0.0, 1.0) * u_show;
}
vec2 corner() { return vec2(float(gl_VertexID & 1) * 2.0 - 1.0, float(gl_VertexID >> 1) * 2.0 - 1.0); }
const vec4 NOWHERE = vec4(0.0, 0.0, 2.0, 1.0);
"#;

// A segment of a line: a..b, with the points before and after it, so neighbors share the pixels at a bend between them
// (each pixel belongs to the segment nearest to it) and a see-through line is as light there as everywhere.
const LINE_VERTEX: &str = r#"
layout(location=0) in uvec4 a_prev;
layout(location=1) in uvec4 a_from;
layout(location=2) in uvec4 a_to;
layout(location=3) in uvec4 a_next;
layout(std140) uniform Rows { vec4 rows[1024]; };
uniform int u_shift;
uniform int u_pass;        // dashed casings, dashes, casings, lines
flat out vec4 v_color;
flat out vec2 v_ab;
flat out vec3 v_prev;      // from a, and whether there is one
flat out vec3 v_next;
flat out vec4 v_size;      // half the width, dash and space, pixels; how far along a is, pixels
out vec3 v_at;             // from a, ground pixels; how much smaller the ground is here
uint line(uvec4 a) { return a.w & 0xffffu; }
vec2 at(uvec4 a) { return ground(a.xy, a.w); }
void main() {
    gl_Position = vec4(0.0, 0.0, 2.0, 1.0);
    if (line(a_from) != line(a_to) || line(a_from) == 0xffffu) return;
    int row = (int(line(a_from)) + u_shift) * 4;
    vec4 size = rows[row + 2];
    vec4 part = rows[row + 3];
    bool cased = (u_pass & 1) == 0;
    v_color = rows[cased ? row + 1 : row];
    float half_ = (cased ? size.y : size.x) * u_density;
    if ((size.z > 0.0) != (u_pass < 2) || half_ <= 0.0 || v_color.a <= 0.0) return;
    // Cut to the part that shows.
    uint first = uint(part.x) * 65536u + uint(part.y), last = uint(part.z) * 65536u + uint(part.w);
    if (first >= a_to.z || last <= a_from.z) return;
    float all = float(a_to.z - a_from.z);
    float t0 = first > a_from.z ? float(first - a_from.z) / all : 0.0;
    float t1 = last < a_to.z ? float(last - a_from.z) / all : 1.0;
    vec2 a0 = at(a_from), b0 = at(a_to);
    vec2 a = mix(a0, b0, t0), b = mix(a0, b0, t1);
    vec2 ab = b - a;
    float len = length(ab);
    if (len < 1e-4) return;
    vec2 dir = ab / len;
    float eye = u_view.y;
    float far_a = max((u_matrix * vec4(a, 0.0, 1.0)).w / eye, 0.1), far_b = max((u_matrix * vec4(b, 0.0, 1.0)).w / eye, 0.1);
    float reach = half_ + max(far_a, far_b);
    vec2 c = vec2((gl_VertexID & 1) == 0 ? -reach : len + reach, (gl_VertexID >> 1) == 0 ? -reach : reach);
    vec2 p = dir * c.x + vec2(-dir.y, dir.x) * c.y;
    vec4 clip = u_matrix * vec4(a + p, 0.0, 1.0);
    gl_Position = clip;
    v_at = vec3(p, clip.w / eye);
    v_ab = ab;
    v_prev = vec3(at(a_prev) - a, line(a_prev) == line(a_from) && t0 == 0.0 ? 1.0 : 0.0);
    v_next = vec3(at(a_next) - a, line(a_next) == line(a_to) && t1 == 1.0 ? 1.0 : 0.0);
    v_size = vec4(half_, size.zw * u_density, (float(a_from.z) + all * t0) * u_view.x);
}
"#;

const LINE_FRAGMENT: &str = r#"
flat in vec4 v_color;
flat in vec2 v_ab;
flat in vec3 v_prev;
flat in vec3 v_next;
flat in vec4 v_size;
in vec3 v_at;
uniform vec2 u_dash;       // a dash's stretch at this zoom, and how much of the next zoom's dashes there is already
out vec4 color;
float along(vec2 p, vec2 a, vec2 ab) { return clamp(dot(p - a, ab) / max(dot(ab, ab), 1e-9), 0.0, 1.0); }
float away(vec2 p, vec2 a, vec2 ab) { return length(p - a - ab * along(p, a, ab)); }
float band(float h, float d) { return clamp(h - d + 0.5, 0.0, 1.0) - clamp(-h - d + 0.5, 0.0, 1.0); }
// Dashes with round ends. Between two whole zooms they grow with the ground, ends and all, so none slides along the line.
float dashes(float at, float d, float far, float stretch) {
    float on = v_size.y * stretch, all = on + v_size.z * stretch;
    float x = mod(at, all);
    float past = min(max(x - on, 0.0), all - x) / stretch;
    return band(v_size.x / far, length(vec2(past, d)) / far);
}
void main() {
    vec2 p = v_at.xy;
    float t = along(p, vec2(0.0), v_ab);
    float d = length(p - v_ab * t);
    if (v_prev.z > 0.0) {
        float q = away(p, v_prev.xy, -v_prev.xy);
        if (q < d - 0.002 || q <= d + 0.002 && dot(p, normalize(v_ab) + normalize(-v_prev.xy)) < 0.0) discard;
    }
    if (v_next.z > 0.0) {
        vec2 on = v_next.xy - v_ab;
        float q = away(p, v_ab, on);
        if (q < d - 0.002 || q <= d + 0.002 && dot(p - v_ab, normalize(v_ab) + normalize(on)) >= 0.0) discard;
    }
    float a, far = max(v_at.z, 0.02);
    if (v_size.y > 0.0) {
        float at = v_size.w + length(v_ab) * t;
        a = dashes(at, d, far, u_dash.x);
        if (u_dash.y > 0.0) a = mix(a, dashes(at, d, far, u_dash.x * 0.5), u_dash.y);
    } else a = band(v_size.x / far, d / far);
    color = v_color * a;
}
"#;

const DOT_VERTEX: &str = r#"
layout(location=0) in uvec2 a_place;
layout(location=1) in vec4 a_color;
layout(location=2) in vec4 a_ring;
layout(location=3) in uvec2 a_size;    // radius and ring, 64ths of a dp
layout(location=4) in vec2 a_when;     // when its fade began, when the route gets here
layout(location=5) in uint a_flags;
flat out vec4 v_color;
flat out vec4 v_ring;
flat out vec2 v_size;
out vec2 v_at;
void main() {
    gl_Position = NOWHERE;
    float a = shown(a_flags, a_when.x, a_when.y);
    vec4 clip = u_matrix * vec4(ground(a_place, a_flags), 0.0, 1.0);
    if (a <= 0.0 || clip.w <= 0.0) return;
    vec2 size = vec2(a_size) / 64.0;
    // It faces the screen, and is smaller where the ground is.
    float px = u_density * u_view.y / clip.w;
    v_size = vec2(size.x * u_size, size.x * u_size + size.y) * px;
    v_color = a_color * a;
    v_ring = size.y > 0.0 ? a_ring * a : v_color;
    v_at = corner() * (v_size.y + 1.0);
    clip.xy += v_at * u_view.zw * clip.w;
    gl_Position = clip;
}
"#;
const DOT_FRAGMENT: &str = r#"
flat in vec4 v_color;
flat in vec4 v_ring;
flat in vec2 v_size;
in vec2 v_at;
out vec4 color;
void main() {
    float d = length(v_at);
    color = mix(v_ring, v_color, clamp(v_size.x - d + 0.5, 0.0, 1.0)) * clamp(v_size.y - d + 0.5, 0.0, 1.0);
}
"#;

const MARK_VERTEX: &str = r#"
layout(location=0) in uvec2 a_place;
layout(location=1) in uvec4 a_part;    // of the sheet, pixels
layout(location=2) in vec4 a_look;     // away from its place in dp, how far it's turned, how much of it shows
layout(location=3) in vec3 a_when;     // when its fade began, when the route gets here; its own scale
layout(location=4) in uint a_flags;    // 8: turns with the map, 16: stands on its place
uniform float u_sheet;
flat out float v_shown;
out vec2 v_at;
void main() {
    gl_Position = NOWHERE;
    v_shown = shown(a_flags, a_when.x, a_when.y) * a_look.w;
    vec2 at = ground(a_place, a_flags);
    vec4 clip = u_matrix * vec4(at, 0.0, 1.0);
    if (v_shown <= 0.0 || clip.w <= 0.0 || a_part.z == 0u) return;
    // A pixel more all around, which the sheet leaves clear.
    vec2 size = vec2(a_part.zw), c = corner() * (size * 0.5 + 1.0);
    v_at = (vec2(a_part.xy) + size * 0.5 + c) / u_sheet;
    vec2 p = c + a_look.xy * u_density;
    if ((a_flags & 16u) != 0u) p.y -= size.y * 0.5;
    p *= u_size * a_when.z;
    float s = sin(a_look.z), k = cos(a_look.z);
    p = vec2(p.x * k - p.y * s, p.x * s + p.y * k);
    // MapLibre's rule: only half as much smaller with the distance as the ground is.
    if ((a_flags & 8u) != 0u) clip = u_matrix * vec4(at + p * (0.5 + 0.5 * clip.w / u_view.y), 0.0, 1.0);
    else clip.xy += vec2(p.x, -p.y) * (0.5 + 0.5 * u_view.y / clip.w) * u_view.zw * clip.w;
    gl_Position = clip;
}
"#;
const MARK_FRAGMENT: &str = r#"
uniform sampler2D u_image;
flat in float v_shown;
in vec2 v_at;
out vec4 color;
void main() { color = texture(u_image, v_at) * v_shown; }
"#;

const AREA_VERTEX: &str = r#"
layout(location=0) in uvec2 a_place;
layout(location=1) in vec4 a_color;
uniform float u_show;
flat out vec4 v_color;
void main() { v_color = a_color * u_show; gl_Position = u_matrix * vec4(ground(a_place), 0.0, 1.0); }
"#;
const AREA_FRAGMENT: &str = "flat in vec4 v_color; out vec4 color; void main() { color = v_color; }";

#[repr(C)]
#[derive(Copy, Clone)]
struct DotRecord { place: [u32; 2], color: [u8; 4], ring: [u8; 4], size: [u16; 2], when: [f32; 2], flags: u32 }
#[repr(C)]
#[derive(Copy, Clone)]
struct MarkRecord { place: [u32; 2], part: [u16; 4], look: [f32; 4], when: [f32; 3], flags: u32 }
#[repr(C)]
#[derive(Copy, Clone)]
struct AreaRecord { place: [u32; 2], color: [u8; 4] }

const ALWAYS: f32 = -1e6;

fn ink(c: [f32; 4]) -> [u8; 4] {
    let a = c[3].clamp(0.0, 1.0);
    [c[0] * a, c[1] * a, c[2] * a, a].map(|v| (v.clamp(0.0, 1.0) * 255.0).round() as u8)
}

fn bytes<T: Copy>(v: &[T]) -> &[u8] { unsafe { std::slice::from_raw_parts(v.as_ptr() as *const u8, std::mem::size_of_val(v)) } }

struct Program {
    it: glow::Program,
    matrix: Option<glow::UniformLocation>, at: Option<glow::UniformLocation>, rest: Option<glow::UniformLocation>, view: Option<glow::UniformLocation>,
    density: Option<glow::UniformLocation>, time: Option<glow::UniformLocation>, show: Option<glow::UniformLocation>, size: Option<glow::UniformLocation>,
    shift: Option<glow::UniformLocation>, pass: Option<glow::UniformLocation>, dash: Option<glow::UniformLocation>, far: Option<glow::UniformLocation>, sheet: Option<glow::UniformLocation>,
}

impl Program {
    fn new(gl: &glow::Context, vertex: &str, fragment: &str) -> Result<Program, String> {
        let it = program(gl, vertex, fragment)?;
        let u = |n: &str| unsafe { gl.get_uniform_location(it, n) };
        Ok(Program {
            matrix: u("u_matrix"), at: u("u_at"), rest: u("u_rest"), view: u("u_view"), density: u("u_density"), time: u("u_time"), show: u("u_show"),
            size: u("u_size"), shift: u("u_shift"), pass: u("u_pass"), dash: u("u_dash"), far: u("u_far"), sheet: u("u_sheet"), it,
        })
    }
}

// Where the camera is, as the shaders read it.
struct Eye { matrix: [f32; 16], at: [i32; 2], rest: [f32; 2], view: [f32; 4], density: f32, far: f32 }

impl Eye {
    fn new(cam: &Camera) -> Eye {
        const WORLD: f64 = 4294967296.0;
        let px = cam.px_per_world() / WORLD;
        let (x, y) = (cam.x * WORLD, cam.y * WORLD);
        Eye {
            matrix: cam.placed(0.0, 0.0, 1.0), at: [x.floor() as i64 as i32, y.floor() as i64 as i32],
            rest: [((x - x.floor()) * px) as f32, ((y - y.floor()) * px) as f32],
            view: [px as f32, cam.eye_distance() as f32, 2.0 / cam.w, 2.0 / cam.h], density: cam.density, far: (STEP * px) as f32 * far(cam.zoom),
        }
    }
}

// The box around the ground the camera sees, and so many dp more.
fn in_view(cam: &Camera, more: f32) -> Box4 {
    let (q, room) = (cam.quad(), ((more + 1.0) * cam.density) as f64 / cam.px_per_world());
    let [w, n, e, s] = q.iter().fold([1.0, 1.0, 0.0, 0.0], |b: [f64; 4], p| [b[0].min(p.0), b[1].min(p.1), b[2].max(p.0), b[3].max(p.1)]);
    let ([w, n], [e, s]) = (place(w - room, n - room), place(e + room, s + room));
    [w, n, e, s]
}

// Records on the GPU. Handed over again, only the ones that are different are sent.
#[derive(Default)]
struct Stream { vao: Option<glow::VertexArray>, buffer: Option<glow::Buffer>, sent: Vec<u8>, room: usize, turn: u64, count: i32 }

impl Stream {
    fn send<T: Copy>(&mut self, gl: &glow::Context, records: &[T], turn: u64, layout: impl Fn(&glow::Context)) -> Result<usize, String> {
        self.turn = turn;
        self.count = records.len() as i32;
        let (new, one) = (bytes(records), std::mem::size_of::<T>());
        if new == self.sent.as_slice() { return Ok(0); }
        let mut sent = 0;
        unsafe {
            let buffer = match self.buffer { Some(b) => b, None => *self.buffer.insert(gl.create_buffer()?) };
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(buffer));
            if self.vao.is_none() {
                self.vao = Some(gl.create_vertex_array()?);
                gl.bind_vertex_array(self.vao);
                layout(gl);
                gl.bind_vertex_array(None);
            }
            // The stretches that differ; ones closer than a few records go together.
            let mut spans: Vec<(usize, usize)> = Vec::new();
            for (i, r) in new.chunks(one).enumerate() {
                if self.sent.get(i * one..(i + 1) * one) == Some(r) { continue; }
                match spans.last_mut() { Some(s) if i < s.1 + 8 => s.1 = i + 1, _ => spans.push((i, i + 1)) }
            }
            let differs: usize = spans.iter().map(|s| (s.1 - s.0) * one).sum();
            if new.len() > self.room || differs > new.len() / 2 && new.len() > 1024 {
                // A buffer of its own, so nothing waits for the frame still drawing from the last one.
                self.room = new.len().next_power_of_two();
                gl.buffer_data_size(glow::ARRAY_BUFFER, self.room as i32, glow::DYNAMIC_DRAW);
                gl.buffer_sub_data_u8_slice(glow::ARRAY_BUFFER, 0, new);
                sent = new.len();
            } else {
                for (a, b) in spans {
                    gl.buffer_sub_data_u8_slice(glow::ARRAY_BUFFER, (a * one) as i32, &new[a * one..b * one]);
                    sent += (b - a) * one;
                }
            }
        }
        self.sent.clear();
        self.sent.extend_from_slice(new);
        Ok(sent)
    }
}

fn float(gl: &glow::Context, at: u32, n: i32, kind: u32, norm: bool, size: usize, from: i32, each: u32) {
    unsafe { gl.enable_vertex_attrib_array(at); gl.vertex_attrib_pointer_f32(at, n, kind, norm, size as i32, from); gl.vertex_attrib_divisor(at, each); }
}
fn whole(gl: &glow::Context, at: u32, n: i32, kind: u32, size: usize, from: i32, each: u32) {
    unsafe { gl.enable_vertex_attrib_array(at); gl.vertex_attrib_pointer_i32(at, n, kind, size as i32, from); gl.vertex_attrib_divisor(at, each); }
}

struct GpuPiece { uid: u64, vao: glow::VertexArray, buffer: glow::Buffer }

#[derive(Default)]
struct GpuLines { pieces: Vec<GpuPiece>, table: Option<glow::Buffer>, sent: Vec<Row>, rows: Vec<Row>, runs: Vec<Run> }

impl GpuLines {
    fn take(&mut self, gl: &glow::Context, l: &Lines, now: f32, lasts: f32, opacity: f32, drawn: f32, cam: &Camera) -> Result<usize, String> {
        let mut sent = 0;
        unsafe {
            self.pieces.retain(|p| {
                let stays = l.pieces.iter().any(|x| x.uid == p.uid);
                if !stays { gl.delete_vertex_array(p.vao); gl.delete_buffer(p.buffer); }
                stays
            });
            for p in &l.pieces {
                if self.pieces.iter().any(|x| x.uid == p.uid) { continue; }
                let (vao, buffer) = (gl.create_vertex_array()?, gl.create_buffer()?);
                gl.bind_buffer(glow::ARRAY_BUFFER, Some(buffer));
                gl.buffer_data_u8_slice(glow::ARRAY_BUFFER, bytes(&p.points), glow::STATIC_DRAW);
                sent += std::mem::size_of_val(p.points.as_slice());
                self.pieces.push(GpuPiece { uid: p.uid, vao, buffer });
            }
            self.pieces.sort_by_key(|p| p.uid);
        }
        l.rows(now, lasts, opacity, drawn, &mut self.rows);
        let widest = self.rows.iter().fold(0f32, |w, r| w.max(r.size[0]).max(r.size[1]));
        l.runs(level(cam.zoom), &self.rows, &in_view(cam, widest), &mut self.runs);
        if self.rows != self.sent && !self.rows.is_empty() {
            unsafe {
                let table = match self.table { Some(t) => t, None => *self.table.insert(gl.create_buffer()?) };
                gl.bind_buffer(glow::UNIFORM_BUFFER, Some(table));
                gl.buffer_data_size(glow::UNIFORM_BUFFER, (self.rows.len().div_ceil(BLOCK) * BLOCK * std::mem::size_of::<Row>()) as i32, glow::DYNAMIC_DRAW);
                gl.buffer_sub_data_u8_slice(glow::UNIFORM_BUFFER, 0, bytes(&self.rows));
            }
            sent += std::mem::size_of_val(self.rows.as_slice());
            std::mem::swap(&mut self.rows, &mut self.sent);
        }
        Ok(sent)
    }

    // Kav's order: dashes under all solid lines, and every line over all casings.
    fn draw(&self, gl: &glow::Context, p: &Program) -> usize {
        let mut draws = 0;
        unsafe {
            for pass in 0..4 {
                let takes = |r: &Run| if pass < 2 { r.dashed && (pass == 1 || r.cased) } else { r.solid && (pass == 3 || r.cased) };
                for r in self.runs.iter().filter(|r| takes(r)) {
                    let Some(piece) = self.pieces.get(r.piece) else { continue };
                    gl.uniform_1_i32(p.pass.as_ref(), pass);
                    gl.uniform_1_i32(p.shift.as_ref(), r.shift - (r.block * BLOCK) as i32);
                    let block = (BLOCK * std::mem::size_of::<Row>()) as i32;
                    gl.bind_buffer_range(glow::UNIFORM_BUFFER, 0, self.table, r.block as i32 * block, block);
                    gl.bind_vertex_array(Some(piece.vao));
                    gl.bind_buffer(glow::ARRAY_BUFFER, Some(piece.buffer));
                    // Each segment reads four points in a row; before a line's first and after its last lies another's or none.
                    let one = std::mem::size_of::<Point>();
                    for i in 0..4 { whole(gl, i, 4, glow::UNSIGNED_INT, one, ((r.first - 1 + i) as usize * one) as i32, 1); }
                    gl.draw_arrays_instanced(glow::TRIANGLE_STRIP, 0, 4, r.count as i32 - 1);
                    draws += 1;
                }
            }
        }
        draws
    }

    fn delete(self, gl: &glow::Context) {
        unsafe {
            for p in self.pieces { gl.delete_vertex_array(p.vao); gl.delete_buffer(p.buffer); }
            if let Some(t) = self.table { gl.delete_buffer(t); }
        }
    }
}

#[derive(Default)]
struct GpuGroup { areas: Stream, edges: GpuLines, lines: GpuLines, dots: Stream, marks: Stream }

struct Gpu { line: Program, dot: Program, mark: Program, area: Program, sheet: glow::Texture, side: u32, groups: BTreeMap<i32, GpuGroup> }

impl Gpu {
    fn new(gl: &glow::Context) -> Result<Gpu, String> {
        let thing = format!("{HEAD}{SHOWN}");
        let line = Program::new(gl, &format!("{HEAD}{LINE_VERTEX}"), LINE_FRAGMENT)?;
        unsafe {
            if let Some(i) = gl.get_uniform_block_index(line.it, "Rows") { gl.uniform_block_binding(line.it, i, 0); }
            let sheet = gl.create_texture()?;
            gl.bind_texture(glow::TEXTURE_2D, Some(sheet));
            for (k, v) in [(glow::TEXTURE_MIN_FILTER, glow::LINEAR), (glow::TEXTURE_MAG_FILTER, glow::LINEAR), (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE), (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE)] {
                gl.tex_parameter_i32(glow::TEXTURE_2D, k, v as i32);
            }
            Ok(Gpu {
                line, dot: Program::new(gl, &format!("{thing}{DOT_VERTEX}"), DOT_FRAGMENT)?, mark: Program::new(gl, &format!("{thing}{MARK_VERTEX}"), MARK_FRAGMENT)?,
                area: Program::new(gl, &format!("{HEAD}{AREA_VERTEX}"), AREA_FRAGMENT)?, sheet, side: 0, groups: BTreeMap::new(),
            })
        }
    }

    // What changed in the scene, onto the GPU. The bytes sent.
    fn take(&mut self, gl: &glow::Context, scene: &mut Scene, cam: &Camera) -> Result<usize, String> {
        let mut sent = 0;
        let images = &mut scene.images;
        if images.whole || self.side == 0 || !images.fresh.is_empty() {
            unsafe {
                gl.bind_texture(glow::TEXTURE_2D, Some(self.sheet));
                gl.pixel_store_i32(glow::UNPACK_ALIGNMENT, 4);
                let all = images.whole || self.side == 0;
                let some = |p: &crate::overlay::images::Image| {
                    let Some(at) = p.at else { return 0 };
                    gl.tex_sub_image_2d(glow::TEXTURE_2D, 0, at[0] as i32, at[1] as i32, p.width as i32, p.height as i32, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(Some(&p.rgba)));
                    p.rgba.len()
                };
                if all {
                    // Nothing to put on it yet: no sheet at all.
                    if images.placed().next().is_some() {
                        self.side = images.side;
                        let clear = vec![0u8; (self.side * self.side * 4) as usize];
                        gl.tex_image_2d(glow::TEXTURE_2D, 0, glow::RGBA8 as i32, self.side as i32, self.side as i32, 0, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(Some(&clear)));
                        for p in images.placed() { sent += some(p); }
                        images.whole = false;
                    }
                } else { for n in &images.fresh { if let Some(p) = images.get(n) { sent += some(p); } } }
                images.fresh.clear();
            }
        }
        let scene = &*scene;
        let drawn = scene.drawn().0;
        for (id, g) in &scene.groups {
            if g.empty() && !self.groups.contains_key(id) { continue; }
            let to = self.groups.entry(*id).or_default();
            let opacity = g.shown(scene.now);
            sent += to.edges.take(gl, &g.edges, 0.0, 0.0, opacity, drawn, cam)?;
            sent += to.lines.take(gl, &g.lines, g.lines_hand.now(scene.now), g.lines_hand.lasts, opacity, drawn, cam)?;
            if to.areas.turn != g.areas_turn {
                let r: Vec<AreaRecord> = g.areas.iter().flat_map(|a| a.triangles.iter().map(|&place| AreaRecord { place, color: ink(a.color) })).collect();
                sent += to.areas.send(gl, &r, g.areas_turn, |gl| { whole(gl, 0, 2, glow::UNSIGNED_INT, 12, 0, 0); float(gl, 1, 4, glow::UNSIGNED_BYTE, true, 12, 8, 0); })?;
            }
            if to.dots.turn != g.dots_hand.turn {
                sent += to.dots.send(gl, &dots(g, scene), g.dots_hand.turn, |gl| {
                    let n = std::mem::size_of::<DotRecord>();
                    whole(gl, 0, 2, glow::UNSIGNED_INT, n, 0, 1);
                    float(gl, 1, 4, glow::UNSIGNED_BYTE, true, n, 8, 1);
                    float(gl, 2, 4, glow::UNSIGNED_BYTE, true, n, 12, 1);
                    whole(gl, 3, 2, glow::UNSIGNED_SHORT, n, 16, 1);
                    float(gl, 4, 2, glow::FLOAT, false, n, 20, 1);
                    whole(gl, 5, 1, glow::UNSIGNED_INT, n, 28, 1);
                })?;
            }
            if to.marks.turn != g.marks_hand.turn {
                sent += to.marks.send(gl, &marks(g, scene), g.marks_hand.turn, |gl| {
                    let n = std::mem::size_of::<MarkRecord>();
                    whole(gl, 0, 2, glow::UNSIGNED_INT, n, 0, 1);
                    whole(gl, 1, 4, glow::UNSIGNED_SHORT, n, 8, 1);
                    float(gl, 2, 4, glow::FLOAT, false, n, 16, 1);
                    float(gl, 3, 3, glow::FLOAT, false, n, 32, 1);
                    whole(gl, 4, 1, glow::UNSIGNED_INT, n, 44, 1);
                })?;
            }
        }
        Ok(sent)
    }

    fn eye(&self, gl: &glow::Context, p: &Program, e: &Eye) {
        unsafe {
            gl.use_program(Some(p.it));
            gl.uniform_matrix_4_f32_slice(p.matrix.as_ref(), false, &e.matrix);
            gl.uniform_2_i32(p.at.as_ref(), e.at[0], e.at[1]);
            gl.uniform_2_f32(p.rest.as_ref(), e.rest[0], e.rest[1]);
            gl.uniform_4_f32_slice(p.view.as_ref(), &e.view);
            gl.uniform_1_f32(p.density.as_ref(), e.density);
            gl.uniform_1_f32(p.far.as_ref(), e.far);
        }
    }

    fn draw(&self, gl: &glow::Context, scene: &Scene, e: &Eye, style_zoom: f64, groups: std::ops::Range<i32>) -> usize {
        let mut draws = 0;
        let (share, time) = scene.drawn();
        for (id, g) in scene.groups.range(groups) {
            let Some(on) = self.groups.get(id) else { continue };
            let opacity = g.shown(scene.now);
            if opacity <= 0.0 { continue; }
            let things = |s: &Stream, p: &Program, now: f32, lasts: f32, route: [f32; 2]| unsafe {
                self.eye(gl, p, e);
                gl.uniform_4_f32(p.time.as_ref(), now, if lasts > 0.0 { 1.0 / lasts } else { 1e6 }, route[0], 1.0 / route[1]);
                gl.uniform_1_f32(p.show.as_ref(), opacity);
                gl.uniform_1_f32(p.size.as_ref(), scene.size(g));
                gl.bind_vertex_array(s.vao);
                gl.draw_arrays_instanced(glow::TRIANGLE_STRIP, 0, 4, s.count);
            };
            unsafe {
                if on.areas.count > 0 {
                    self.eye(gl, &self.area, e);
                    gl.uniform_1_f32(self.area.show.as_ref(), opacity);
                    gl.bind_vertex_array(on.areas.vao);
                    gl.draw_arrays(glow::TRIANGLES, 0, on.areas.count);
                    draws += 1;
                }
                for l in [&on.edges, &on.lines] {
                    if l.runs.is_empty() { continue; }
                    self.eye(gl, &self.line, e);
                    // MapLibre's dashes: right at a whole zoom, twice as long just before the next, where every one becomes two.
                    let part = style_zoom.rem_euclid(1.0);
                    gl.uniform_2_f32(self.line.dash.as_ref(), part.exp2() as f32, ((part - 0.85) / 0.15).clamp(0.0, 1.0) as f32);
                    draws += l.draw(gl, &self.line);
                }
                if on.dots.count > 0 { things(&on.dots, &self.dot, g.dots_hand.now(scene.now), g.dots_hand.lasts, [time, STOP_IN]); draws += 1; }
                if on.marks.count > 0 && self.side > 0 {
                    gl.active_texture(glow::TEXTURE0);
                    gl.bind_texture(glow::TEXTURE_2D, Some(self.sheet));
                    gl.use_program(Some(self.mark.it));
                    gl.uniform_1_f32(self.mark.sheet.as_ref(), self.side as f32);
                    things(&on.marks, &self.mark, g.marks_hand.now(scene.now), g.marks_hand.lasts, [share, MARK_IN]);
                    draws += 1;
                }
                gl.bind_vertex_array(None);
            }
        }
        draws
    }
}

// What a thing's own number has besides its flags: how far it moves far out.
fn aside(scene: &Scene, x: f64, y: f64) -> u32 { let [dx, dy] = scene.by(x, y); (dx as u8 as u32) << 16 | (dy as u8 as u32) << 24 }

fn dots(g: &Group, scene: &Scene) -> Vec<DotRecord> {
    let size = |dp: f32| (dp * 64.0).clamp(0.0, 65535.0) as u16;
    g.dots.iter().map(|k| {
        let d = &k.thing;
        DotRecord {
            place: place(d.x, d.y), color: ink(d.color), ring: ink(d.ring_color), size: [size(d.radius), size(d.ring)],
            when: [k.fade.since, d.reach.map_or(ALWAYS, ease_back)], flags: k.fade.kind as u32 | aside(scene, d.x, d.y),
        }
    }).collect()
}

fn marks(g: &Group, scene: &Scene) -> Vec<MarkRecord> {
    g.marks.iter().map(|k| {
        let m = &k.thing;
        let part = scene.images.get(&m.icon).and_then(|i| i.at.map(|a| [a[0] as u16, a[1] as u16, i.width as u16, i.height as u16]));
        MarkRecord {
            place: place(m.x, m.y), part: part.unwrap_or_default(), look: [m.offset[0], m.offset[1], (m.rotation % 360.0).to_radians(), m.alpha.clamp(0.0, 1.0)],
            when: [k.fade.since, m.reach.unwrap_or(ALWAYS), m.scale], flags: k.fade.kind as u32 | (m.turns as u32) << 3 | (m.bottom as u32) << 4 | aside(scene, m.x, m.y),
        }
    }).collect()
}

fn lock(s: &Mutex<Scene>) -> MutexGuard<'_, Scene> { s.lock().unwrap_or_else(|e| e.into_inner()) }

// What the last frame cost.
#[derive(Copy, Clone, Debug, Default, PartialEq)]
pub struct Cost { pub draws: usize, pub sent: usize }

// The scene is shared: a tap is answered from it on the app's own thread (hit.rs).
pub struct Overlay { scene: Arc<Mutex<Scene>>, asked: Vec<Put>, gpu: Gpu, pub cost: Cost }

impl Overlay {
    pub fn new(gl: &glow::Context, scene: Arc<Mutex<Scene>>) -> Result<Overlay, String> {
        lock(&scene).images.most = unsafe { gl.get_parameter_i32(glow::MAX_TEXTURE_SIZE) }.clamp(2048, 4096) as u32;
        Ok(Overlay { scene, asked: Vec::new(), gpu: Gpu::new(gl)?, cost: Cost::default() })
    }

    // Done at the next frame, whose time it counts from.
    pub fn put(&mut self, p: Put) { self.asked.push(p); }

    // Once a frame, before draw: on to this time, and what changed onto the GPU. When the next frame is wanted, None at rest.
    pub fn frame(&mut self, gl: &glow::Context, cam: &Camera, now: f64) -> Option<f64> {
        let mut scene = lock(&self.scene);
        let next = scene.step(now, self.asked.drain(..));
        self.cost = Cost::default();
        match self.gpu.take(gl, &mut scene, cam) {
            Ok(sent) => self.cost.sent = sent,
            // No memory for a buffer: the rest of the map goes on.
            Err(e) => crate::log(&format!("overlay: {e}")),
        }
        next
    }

    // Groups from..to only, so a foreign layer can go between two of them.
    pub fn draw(&mut self, gl: &glow::Context, cam: &Camera, groups: std::ops::Range<i32>) {
        if cam.w >= 1.0 && cam.h >= 1.0 { self.cost.draws += self.gpu.draw(gl, &lock(&self.scene), &Eye::new(cam), cam.style_zoom(), groups); }
    }

    // The context went with all it had; the scene goes up again with the next frame.
    pub fn lost(&mut self, gl: &glow::Context) -> Result<(), String> { self.gpu = Gpu::new(gl)?; Ok(()) }

    // A group that isn't needed any more, with its buffers.
    pub fn drop_group(&mut self, gl: &glow::Context, group: i32) {
        let mut scene = lock(&self.scene);
        scene.groups.remove(&group);
        scene.new_lines = true;
        let Some(g) = self.gpu.groups.remove(&group) else { return };
        for s in [g.areas, g.dots, g.marks] { unsafe {
            if let Some(v) = s.vao { gl.delete_vertex_array(v); }
            if let Some(b) = s.buffer { gl.delete_buffer(b); }
        } }
        g.edges.delete(gl);
        g.lines.delete(gl);
    }
}
