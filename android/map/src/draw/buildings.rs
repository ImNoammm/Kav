// The standing buildings' own draw: one a tile, with depth, over the flat map.
use super::base::program;
use crate::buildings::{Look, Mesh, Vertex, AROUND, ROOF};
use crate::camera::Camera;
use crate::geo;
use crate::mesh::Indices;
use crate::types::{TileId, EXTENT};
use glow::HasContext;

// Around the equator, in meters.
const EARTH: f64 = 40_075_016.68;
// MapLibre's light, for every style there is: 1.15 strong, from 210 degrees around the screen and 30 down from straight above.
const LIGHT: (f64, f64, f64) = (1.15, 210.0, 30.0);

// The numbers are MapLibre's (fill_extrusion's shader) with its default light: white, 0.5 strong.
const VERTEX: &str = r#"
layout(location=0) in vec2 a_pos;
layout(location=1) in float a_height;
layout(location=2) in uvec2 a_side;
uniform mat4 u_matrix;
uniform vec4 u_light;   // where it comes from; tile units to a tenth of a meter
uniform vec4 u_color;
flat out lowp float v_alpha;
out lowp vec3 v_color;
void main() {
    gl_Position = u_matrix * vec4(a_pos * 0.25, a_height * u_light.w, 1.0);
    float a = float(a_side.x) * TURN;
    float lit = clamp(a_side.x == ROOFu ? u_light.z : dot(vec2(cos(a), sin(a)), u_light.xy), 0.0, 1.0);
    float bright = dot(u_color.rgb, vec3(0.2126, 0.7152, 0.0722));
    lit = mix(0.5, max(1.5 - bright, 1.0), lit) * float(a_side.y) / 255.0;
    v_color = clamp((u_color.rgb + 0.03) * lit, 0.0, 1.0) * u_color.a;
    v_alpha = u_color.a;
}
"#;
const FRAGMENT: &str = r#"
flat in lowp float v_alpha;
in lowp vec3 v_color;
out lowp vec4 color;
void main() { color = vec4(v_color, v_alpha); }
"#;

pub struct GpuBuildings { vao: glow::VertexArray, vbo: glow::Buffer, ibo: glow::Buffer, count: i32, kind: u32, pub bytes: usize }

fn bytes<T: Copy>(v: &[T]) -> &[u8] { unsafe { std::slice::from_raw_parts(v.as_ptr() as *const u8, std::mem::size_of_val(v)) } }

impl GpuBuildings {
    pub fn new(gl: &glow::Context, m: &Mesh) -> Result<Option<GpuBuildings>, String> {
        if m.indices.is_empty() { return Ok(None); }
        unsafe {
            let (vao, vbo, ibo) = (gl.create_vertex_array()?, gl.create_buffer()?, gl.create_buffer()?);
            gl.bind_vertex_array(Some(vao));
            gl.bind_buffer(glow::ARRAY_BUFFER, Some(vbo));
            gl.buffer_data_u8_slice(glow::ARRAY_BUFFER, bytes(&m.vertices), glow::STATIC_DRAW);
            gl.bind_buffer(glow::ELEMENT_ARRAY_BUFFER, Some(ibo));
            let (all, kind) = match &m.indices { Indices::Short(i) => (bytes(i), glow::UNSIGNED_SHORT), Indices::Long(i) => (bytes(i), glow::UNSIGNED_INT) };
            gl.buffer_data_u8_slice(glow::ELEMENT_ARRAY_BUFFER, all, glow::STATIC_DRAW);
            let size = std::mem::size_of::<Vertex>() as i32;
            for i in 0..3 { gl.enable_vertex_attrib_array(i); }
            gl.vertex_attrib_pointer_f32(0, 2, glow::SHORT, false, size, 0);
            gl.vertex_attrib_pointer_f32(1, 1, glow::UNSIGNED_SHORT, false, size, 4);
            gl.vertex_attrib_pointer_i32(2, 2, glow::UNSIGNED_BYTE, size, 6);
            gl.bind_vertex_array(None);
            Ok(Some(GpuBuildings { vao, vbo, ibo, count: m.indices.len() as i32, kind, bytes: m.bytes() }))
        }
    }

    pub fn delete(self, gl: &glow::Context) {
        unsafe {
            gl.delete_vertex_array(self.vao);
            gl.delete_buffer(self.vbo);
            gl.delete_buffer(self.ibo);
        }
    }
}

pub struct Buildings { program: glow::Program, matrix: Option<glow::UniformLocation>, light: Option<glow::UniformLocation>, color: Option<glow::UniformLocation> }

impl Buildings {
    pub fn new(gl: &glow::Context) -> Result<Buildings, String> {
        let vertex = VERTEX.replace("TURN", &format!("{:.9}", std::f64::consts::TAU / AROUND)).replace("ROOF", &ROOF.to_string());
        let p = program(gl, &vertex, FRAGMENT)?;
        unsafe {
            Ok(Buildings { matrix: gl.get_uniform_location(p, "u_matrix"), light: gl.get_uniform_location(p, "u_light"), color: gl.get_uniform_location(p, "u_color"), program: p })
        }
    }

    // Each tile's as high as they stand (1 whole). Needs an empty depth buffer; see-through ones take the stencil too.
    pub fn draw(&self, gl: &glow::Context, cam: &Camera, tiles: &[(TileId, f32, &GpuBuildings)], look: &Look) {
        if tiles.is_empty() { return; }
        let [r, g, b] = look.color;
        let (x, y, z) = light(cam.bearing);
        // Meters to world pixels, at the camera's latitude for all of the view.
        let across = EARTH * geo::lat(cam.y).to_radians().cos();
        let all = |gl: &glow::Context| for (id, up, m) in tiles {
            unsafe {
                let tenth = EXTENT * (id.z as f64).exp2() / across * 0.1 * *up as f64;
                gl.uniform_matrix_4_f32_slice(self.matrix.as_ref(), false, &cam.tile_matrix(*id));
                gl.uniform_4_f32(self.light.as_ref(), x, y, z, tenth as f32);
                gl.bind_vertex_array(Some(m.vao));
                gl.draw_elements(glow::TRIANGLES, m.count, m.kind, 0);
            }
        };
        unsafe {
            gl.use_program(Some(self.program));
            gl.uniform_4_f32(self.color.as_ref(), r, g, b, look.opacity);
            gl.enable(glow::DEPTH_TEST);
            gl.depth_func(glow::LEQUAL);
            gl.depth_mask(true);
            gl.enable(glow::CULL_FACE);
            gl.cull_face(glow::BACK);
            gl.front_face(glow::CCW);
            if look.opacity >= 1.0 {
                gl.disable(glow::BLEND);
                all(gl);
                gl.enable(glow::BLEND);
            } else {
                // First only how near they are, then the nearest of each pixel, once: the ground shows through, not the walls behind.
                gl.color_mask(false, false, false, false);
                all(gl);
                gl.color_mask(true, true, true, true);
                gl.clear(glow::STENCIL_BUFFER_BIT);
                gl.enable(glow::STENCIL_TEST);
                gl.stencil_func(glow::EQUAL, 0, 255);
                gl.stencil_op(glow::KEEP, glow::KEEP, glow::INCR);
                all(gl);
                gl.stencil_op(glow::KEEP, glow::KEEP, glow::KEEP);
                gl.disable(glow::STENCIL_TEST);
            }
            gl.disable(glow::CULL_FACE);
            gl.disable(glow::DEPTH_TEST);
            gl.bind_vertex_array(None);
        }
    }
}

// Where the light comes from on the map (x east, y south, z up): it stays where it is on the screen as the map turns.
fn light(bearing: f64) -> (f32, f32, f32) {
    let (strong, around, down) = LIGHT;
    // MapLibre's walls are told by their inner side, so this points away from it.
    let (s, c) = (around + 90.0 + bearing).to_radians().sin_cos();
    let (flat, up) = down.to_radians().sin_cos();
    ((strong * c * flat) as f32, (strong * s * flat) as f32, (strong * up) as f32)
}
