// The base map on the GPU: a tile's fills and lines in one draw, each vertex pointing at its style's row in one table.
// A frame writes that table (only when the zoom changed) and one matrix a tile, nothing else.
use crate::camera::Camera;
use crate::mesh::{Indices, Mesh, Vertex};
use crate::style::table::{ROW, ROWS};
use crate::types::TileId;
use glow::HasContext;

const VERTEX: &str = r#"
layout(location=0) in vec2 a_pos;
layout(location=1) in vec2 a_normal;
layout(location=2) in uvec2 a_data;
layout(std140) uniform Styles { vec4 rows[ROWS_LEN]; };
uniform mat4 u_matrix;
uniform vec4 u_px;      // tile units to a ground pixel, ground pixels to a unit of a_data.x, half the view in pixels
flat out mediump vec4 v_color;
flat out vec4 v_size;   // half the outer width, half the gap, dash (below 0: with round ends), space, in ground pixels
flat out vec3 v_next;   // dash and space of the next zoom level, and how much of it
out vec3 v_at;          // away from the middle (y: past a round cap's), along
out vec2 v_px;          // ground pixels to a pixel of the screen, across and along

// The other way around, for a step that way from a place. A leaned map squeezes a step up the screen more than one to the side.
float squeeze(vec4 at, vec2 way) {
    vec4 to = u_matrix * vec4(way * u_px.x, 0.0, 0.0);
    float w = max(at.w, 1.0);
    return 1.0 / clamp(length((to.xy - at.xy * to.w / w) / w * u_px.zw), 0.01, 100.0);
}

void main() {
    int row = int(a_data.y & 1023u) * ROW_LEN;
    uint side = (a_data.y >> 12u) & 3u;
    bool hair = (a_data.y & 32768u) != 0u;
    v_color = rows[row];
    v_size = rows[row + 1];
    v_next = rows[row + 2].xyz;
    v_at = vec3(0.0);
    v_px = vec2(1.0);
    if (v_color.a <= 0.0) { gl_Position = vec4(0.0, 0.0, 2.0, 1.0); return; }
    vec2 pos = a_pos * 0.25;
    gl_Position = u_matrix * vec4(pos, 0.0, 1.0);
    if (side == 0u) return;
    vec2 way = normalize(a_normal);
    float px = squeeze(gl_Position, way);
    float reach = px;
    float across = side == 1u ? -1.0 : 1.0;
    if (side == 3u || hair) {
        // An area's rim or outline: whole at the edge, gone a pixel from it, wherever the camera is.
        v_at.x = across;
    } else {
        reach = v_size.x + 0.5;
        v_at = vec3(across * reach, (a_data.y & 16384u) != 0u ? reach : 0.0, float(a_data.x) * u_px.y);
        v_px.x = px * (1.0 + rows[row + 2].w);
        if (v_size.z != 0.0) {
            v_px.y = squeeze(gl_Position, vec2(way.y, -way.x));
            vec2 n = a_normal / 4096.0;
            float past = sqrt(max(dot(n, n) - 1.0, 0.0)) * reach;
            if ((a_data.y & 1024u) != 0u) v_at.z += past;
            if ((a_data.y & 2048u) != 0u) v_at.z -= past;
        }
    }
    gl_Position = u_matrix * vec4(pos + a_normal / 4096.0 * reach * u_px.x, 0.0, 1.0);
}
"#;

// How much of a pixel is painted: MapLibre's rule. A line ends half a ground pixel outside its edge and fades over one pixel of the
// screen from there inwards, so where the map leans away thin lines get fainter, not closer to each other.
const FRAGMENT: &str = r#"
flat in mediump vec4 v_color;
flat in vec4 v_size;
flat in vec3 v_next;
in vec3 v_at;
in vec2 v_px;
out mediump vec4 color;
float dashes(vec2 d) {
    float dash = abs(d.x), period = dash + d.y;
    // Past the end of the nearest dash.
    float off = abs(mod(v_at.z - 0.5 * dash + 0.5 * period, period) - 0.5 * period) - 0.5 * dash;
    float a = d.x > 0.0 ? 0.5 - off / v_px.y : (v_size.x + 0.5 - length(vec2(max(off, 0.0), v_at.x))) / v_px.x;
    // Far away, where a dash is no longer a pixel long: all of them as one even tone, or they would shimmer.
    return mix(dash / period, clamp(a, 0.0, 1.0), clamp(period / v_px.y - 1.0, 0.0, 1.0));
}
void main() {
    float d = length(v_at.xy);
    float a = (v_size.x + 0.5 - d) / v_px.x;
    if (v_size.y > 0.0) a = min(a, (d - v_size.y - 0.5) / v_px.x + 1.0);
    a = clamp(a, 0.0, 1.0);
    if (v_size.z != 0.0) a *= v_next.z > 0.0 ? mix(dashes(v_size.zw), dashes(v_next.xy), v_next.z) : dashes(v_size.zw);
    color = v_color * a;
}
"#;

const SQUARE_VERTEX: &str = r#"
layout(location=0) in vec2 a_pos;
uniform mat4 u_matrix;
uniform float u_edge;
void main() { gl_Position = u_matrix * vec4(a_pos * 4096.0 + (a_pos * 2.0 - 1.0) * u_edge, 0.0, 1.0); }
"#;
const SQUARE_FRAGMENT: &str = "out vec4 color; void main() { color = vec4(0.0); }";
// A tile coming in takes more and more pixels, evenly spread, and the one under it keeps the others: what both show stays as it is,
// where two half see-through pictures over each other would let the ground through.
const SOME_FRAGMENT: &str = r#"
uniform float u_fade;
out vec4 color;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy) & 3, q = p >> 1; p &= 1;
    int at = ((p.x ^ p.y) * 2 + p.y) * 4 + (q.x ^ q.y) * 2 + q.y;
    if (float(at) + 0.5 > u_fade * 16.0) discard;
    color = vec4(0.0);
}
"#;

pub fn program(gl: &glow::Context, vertex: &str, fragment: &str) -> Result<glow::Program, String> {
    let head = "#version 300 es\nprecision highp float;\nprecision highp int;\n";
    unsafe {
        let p = gl.create_program()?;
        let mut made = Vec::new();
        for (kind, text) in [(glow::VERTEX_SHADER, vertex), (glow::FRAGMENT_SHADER, fragment)] {
            let s = gl.create_shader(kind)?;
            let text = text.replace("ROWS_LEN", &(ROWS * ROW).to_string()).replace("ROW_LEN", &ROW.to_string());
            gl.shader_source(s, &format!("{head}{text}"));
            gl.compile_shader(s);
            gl.attach_shader(p, s);
            made.push(s);
        }
        gl.link_program(p);
        // Only what doesn't link is asked why: a shader's own answer is one more wait for the driver.
        if !gl.get_program_link_status(p) {
            let wrong = made.into_iter().find(|s| !gl.get_shader_compile_status(*s));
            return Err(wrong.map_or_else(|| gl.get_program_info_log(p), |s| gl.get_shader_info_log(s)));
        }
        for s in made { gl.detach_shader(p, s); gl.delete_shader(s); }
        Ok(p)
    }
}

fn bytes<T: Copy>(v: &[T]) -> &[u8] {
    unsafe { std::slice::from_raw_parts(v.as_ptr() as *const u8, std::mem::size_of_val(v)) }
}

fn indices(m: &Mesh) -> &[u8] { match &m.indices { Indices::Short(i) => bytes(i), Indices::Long(i) => bytes(i) } }

// A tile's triangles on the GPU.
pub struct GpuMesh { vao: glow::VertexArray, vbo: glow::Buffer, ibo: glow::Buffer, count: i32, kind: u32, pub bytes: usize }

impl GpuMesh {
    // With everything in it, or only the room for it (fill).
    pub fn new(gl: &glow::Context, m: &Mesh, whole: bool) -> Result<Option<GpuMesh>, String> {
        if m.indices.is_empty() { return Ok(None); }
        unsafe {
            let vao = gl.create_vertex_array()?;
            let vbo = gl.create_buffer()?;
            let ibo = gl.create_buffer()?;
            gl.bind_vertex_array(Some(vao));
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(vbo));
            let put = |kind, all: &[u8]| if whole { gl.buffer_data_u8_slice(kind, all, glow::STATIC_DRAW) } else { gl.buffer_data_size(kind, all.len() as i32, glow::STATIC_DRAW) };
            put(glow::ARRAY_BUFFER, bytes(&m.vertices));
            gl.bind_buffer(glow::ELEMENT_ARRAY_BUFFER, Some(ibo));
            put(glow::ELEMENT_ARRAY_BUFFER, indices(m));
            let kind = match &m.indices { Indices::Short(_) => glow::UNSIGNED_SHORT, Indices::Long(_) => glow::UNSIGNED_INT };
            let size = std::mem::size_of::<Vertex>() as i32;
            gl.enable_vertex_attrib_array(0);
            gl.vertex_attrib_pointer_f32(0, 2, glow::SHORT, false, size, 0);
            gl.enable_vertex_attrib_array(1);
            gl.vertex_attrib_pointer_f32(1, 2, glow::SHORT, false, size, 4);
            gl.enable_vertex_attrib_array(2);
            gl.vertex_attrib_pointer_i32(2, 2, glow::UNSIGNED_SHORT, size, 8);
            gl.bind_vertex_array(None);
            Ok(Some(GpuMesh { vao, vbo, ibo, count: m.indices.len() as i32, kind, bytes: m.bytes() }))
        }
    }

    // The next bytes of a mesh, at most so many: how many there are now. It is drawn once that is all of them.
    pub fn fill(&self, gl: &glow::Context, m: &Mesh, from: usize, most: usize) -> usize {
        let (vertices, all) = (bytes(&m.vertices), indices(m));
        let to = (from + most).min(vertices.len() + all.len());
        unsafe {
            // Not into the element buffer of whatever is bound.
            gl.bind_vertex_array(None);
            let put = |buffer, part: &[u8], start: usize| {
                let (a, b) = (from.saturating_sub(start).min(part.len()), to.saturating_sub(start).min(part.len()));
                if a >= b { return; }
                gl.bind_buffer(glow::ARRAY_BUFFER, Some(buffer));
                gl.buffer_sub_data_u8_slice(glow::ARRAY_BUFFER, a as i32, &part[a..b]);
            };
            put(self.vbo, vertices, 0);
            put(self.ibo, all, vertices.len());
        }
        to
    }

    pub fn delete(self, gl: &glow::Context) {
        unsafe {
            gl.delete_vertex_array(self.vao);
            gl.delete_buffer(self.vbo);
            gl.delete_buffer(self.ibo);
        }
    }
}

// One tile to draw: how much of it shows (1 whole; less while it comes in over its stand-in).
pub struct Shown<'a> { pub id: TileId, pub mesh: Option<&'a GpuMesh>, pub fade: f32 }

struct Square { program: glow::Program, matrix: Option<glow::UniformLocation>, edge: Option<glow::UniformLocation> }

impl Square {
    fn new(gl: &glow::Context, fragment: &str) -> Result<Square, String> {
        let program = program(gl, SQUARE_VERTEX, fragment)?;
        Ok(unsafe { Square { matrix: gl.get_uniform_location(program, "u_matrix"), edge: gl.get_uniform_location(program, "u_edge"), program } })
    }
}

pub struct Base {
    map: glow::Program, matrix: Option<glow::UniformLocation>, px: Option<glow::UniformLocation>,
    // The square a tile draws in: whole, or some of its pixels while it comes in.
    square: Square, some: Square, fade: Option<glow::UniformLocation>,
    square_vao: glow::VertexArray, table: glow::Buffer, rows: Vec<[f32; 4]>,
}

impl Base {
    pub fn new(gl: &glow::Context) -> Result<Base, String> {
        unsafe {
            let map = program(gl, VERTEX, FRAGMENT)?;
            let (square, some) = (Square::new(gl, SQUARE_FRAGMENT)?, Square::new(gl, SOME_FRAGMENT)?);
            if let Some(i) = gl.get_uniform_block_index(map, "Styles") { gl.uniform_block_binding(map, i, 0); }
            let table = gl.create_buffer()?;
            gl.bind_buffer(glow::UNIFORM_BUFFER, Some(table));
            gl.buffer_data_size(glow::UNIFORM_BUFFER, (ROWS * ROW * 16) as i32, glow::DYNAMIC_DRAW);
            let square_vao = gl.create_vertex_array()?;
            gl.bind_vertex_array(Some(square_vao));
            let corners = gl.create_buffer()?;
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(corners));
            gl.buffer_data_u8_slice(glow::ARRAY_BUFFER, bytes(&[0f32, 0., 1., 0., 0., 1., 1., 1.]), glow::STATIC_DRAW);
            gl.enable_vertex_attrib_array(0);
            gl.vertex_attrib_pointer_f32(0, 2, glow::FLOAT, false, 8, 0);
            gl.bind_vertex_array(None);
            Ok(Base {
                matrix: gl.get_uniform_location(map, "u_matrix"), px: gl.get_uniform_location(map, "u_px"),
                map, fade: gl.get_uniform_location(some.program, "u_fade"), square, some,
                square_vao, table, rows: Vec::new(),
            })
        }
    }

    // The styles for this frame's zoom; rows as StyleTable wrote them, sent only when they changed.
    pub fn styles(&mut self, gl: &glow::Context, rows: &[[f32; 4]]) {
        if rows == self.rows || rows.is_empty() { return; }
        unsafe {
            gl.bind_buffer(glow::UNIFORM_BUFFER, Some(self.table));
            // The whole buffer anew, so the GPU never waits for the frame still reading the old one.
            gl.buffer_data_size(glow::UNIFORM_BUFFER, (ROWS * ROW * 16) as i32, glow::DYNAMIC_DRAW);
            gl.buffer_sub_data_u8_slice(glow::UNIFORM_BUFFER, 0, bytes(&rows[..rows.len().min(ROWS * ROW)]));
        }
        self.rows.clear();
        self.rows.extend_from_slice(rows);
    }

    // Each tile takes its square from those before it, and draws where it is still its own at the end: no pixel is painted by two tiles.
    pub fn draw(&self, gl: &glow::Context, cam: &Camera, tiles: &[Shown]) {
        // Eight bits of stencil: more squares than that are never on a screen, and the last ones are the right ones.
        let tiles = &tiles[tiles.len().saturating_sub(255)..];
        unsafe {
            gl.enable(glow::STENCIL_TEST);
            gl.bind_vertex_array(Some(self.square_vao));
            gl.color_mask(false, false, false, false);
            gl.stencil_op(glow::KEEP, glow::KEEP, glow::REPLACE);
            let mut some = None;
            for (i, t) in tiles.iter().enumerate() {
                let square = if t.fade < 1.0 { &self.some } else { &self.square };
                if some != Some(t.fade < 1.0) { gl.use_program(Some(square.program)); some = Some(t.fade < 1.0); }
                if t.fade < 1.0 { gl.uniform_1_f32(self.fade.as_ref(), t.fade); }
                gl.stencil_func(glow::ALWAYS, 1 + i as i32, 255);
                gl.uniform_matrix_4_f32_slice(square.matrix.as_ref(), false, &cam.tile_matrix(t.id));
                // Half a pixel over its neighbors, so no line of bare ground shows between two.
                gl.uniform_1_f32(square.edge.as_ref(), 0.5 * units_per_px(cam, t.id));
                gl.draw_arrays(glow::TRIANGLE_STRIP, 0, 4);
            }
            gl.color_mask(true, true, true, true);
            gl.stencil_op(glow::KEEP, glow::KEEP, glow::KEEP);
            gl.bind_buffer_base(glow::UNIFORM_BUFFER, 0, Some(self.table));
            gl.use_program(Some(self.map));
            for (i, t) in tiles.iter().enumerate() {
                let Some(m) = t.mesh else { continue };
                gl.stencil_func(glow::EQUAL, 1 + i as i32, 255);
                let units = units_per_px(cam, t.id);
                gl.uniform_matrix_4_f32_slice(self.matrix.as_ref(), false, &cam.tile_matrix(t.id));
                gl.uniform_4_f32(self.px.as_ref(), units, 0.5 / units, cam.w * 0.5, cam.h * 0.5);
                gl.bind_vertex_array(Some(m.vao));
                gl.draw_elements(glow::TRIANGLES, m.count, m.kind, 0);
            }
            gl.bind_vertex_array(None);
            gl.disable(glow::STENCIL_TEST);
        }
    }

    // Whether the driver draws what it is told: two tiles side by side, each with a color from another end of the table and reaching over the
    // other's square, off the screen. A shader that compiles and still draws nothing, or something else, would leave Kav without a map.
    pub fn draws(&mut self, gl: &glow::Context) -> Result<bool, String> {
        const SIDE: i32 = 32;
        let ids = [0, 1].map(|x| TileId { z: 1, x, y: 0 });
        let (first, last) = ([1.0, 0.0, 0.0, 1.0], [0.0, 0.0, 1.0, 1.0]);
        let mut rows = vec![[0.0; 4]; ROWS * ROW];
        for (at, color) in [(2, first), (ROWS - 1, last)] { (rows[at * ROW], rows[at * ROW + 1]) = (color, [1.0, 0.0, 0.0, 0.0]); }
        self.styles(gl, &rows);
        let mesh = |style: u16| Mesh {
            vertices: [[-16384, 0], [32767, 0], [-16384, 16384], [32767, 16384]].map(|pos| Vertex { pos, style, ..Vertex::default() }).into(),
            indices: Indices::Short(vec![0, 1, 2, 2, 1, 3]),
        };
        let meshes = [GpuMesh::new(gl, &mesh(2), true)?, GpuMesh::new(gl, &mesh(ROWS as u16 - 1), true)?];
        let half = SIDE as f32 / 2.0;
        let cam = Camera { x: 0.5, y: 0.25, zoom: (SIDE as f64 / 256.0).log2(), w: SIDE as f32, h: half, ax: half, ay: half / 2.0, density: 1.0, ..Camera::default() };
        let mut seen = [[0u8; 4]; 2];
        unsafe {
            let before = gl.get_parameter_framebuffer(glow::DRAW_FRAMEBUFFER_BINDING);
            let (to, color, stencil) = (gl.create_framebuffer()?, gl.create_renderbuffer()?, gl.create_renderbuffer()?);
            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(to));
            for (b, kind, at) in [(color, glow::RGBA8, glow::COLOR_ATTACHMENT0), (stencil, glow::DEPTH24_STENCIL8, glow::DEPTH_STENCIL_ATTACHMENT)] {
                gl.bind_renderbuffer(glow::RENDERBUFFER, Some(b));
                gl.renderbuffer_storage(glow::RENDERBUFFER, kind, SIDE, SIDE / 2);
                gl.framebuffer_renderbuffer(glow::FRAMEBUFFER, at, glow::RENDERBUFFER, Some(b));
            }
            gl.viewport(0, 0, SIDE, SIDE / 2);
            gl.clear_color(0.0, 0.0, 0.0, 0.0);
            gl.clear(glow::COLOR_BUFFER_BIT | glow::STENCIL_BUFFER_BIT);
            gl.disable(glow::BLEND);
            gl.disable(glow::CULL_FACE);
            self.draw(gl, &cam, &[0, 1].map(|i| Shown { id: ids[i], mesh: meshes[i].as_ref(), fade: 1.0 }));
            for (i, p) in seen.iter_mut().enumerate() { gl.read_pixels(SIDE / 4 + i as i32 * SIDE / 2, SIDE / 4, 1, 1, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelPackData::Slice(Some(p))); }
            gl.bind_framebuffer(glow::FRAMEBUFFER, before);
            gl.delete_framebuffer(to);
            gl.delete_renderbuffer(color);
            gl.delete_renderbuffer(stencil);
        }
        for m in meshes.into_iter().flatten() { m.delete(gl); }
        Ok([first, last].iter().zip(seen).all(|(want, got)| want.iter().zip(got).all(|(w, g)| (w * 255.0 - g as f32).abs() < 64.0)))
    }
}

fn units_per_px(cam: &Camera, id: TileId) -> f32 {
    (4096.0 * (id.z as f64).exp2() / cam.px_per_world()) as f32
}
