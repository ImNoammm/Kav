// The map for the glass in Kav's own window, which stands in for the map's as a pane moves over it (a card swiped, a sheet pulled): each
// frame as a small blurred picture, without the glass the map draws itself, in a buffer the window draws from the GPU. Nothing is copied
// off it, so that glass shows the map of a frame ago, however fast the two move.
use super::glass::{pairs, with, Program, BLUR};
use crate::camera::Camera;
use glow::HasContext;
use std::collections::VecDeque;

// Its pictures are a quarter as wide and as high as the map: under the blur nobody tells.
pub const SMALL: i32 = 4;

type Place = (glow::Texture, glow::Framebuffer);

pub struct Share {
    blur: Program<5>, vao: glow::VertexArray,
    // The map at half and at a quarter of its size, that once blurred across, and the buffers in turn.
    half: Place, small: [Place; 2], into: Vec<Place>,
    w: i32, h: i32, waits: VecDeque<(glow::Fence, usize)>,
    // Those the window may be drawing, a bit each: left alone.
    pub busy: u32,
}

impl Share {
    // buffers: textures of w x h that the window reads too.
    pub fn new(gl: &glow::Context, buffers: &[glow::Texture], w: i32, h: i32) -> Result<Share, String> {
        let place = |t: glow::Texture| -> Result<Place, String> {
            unsafe {
                let f = gl.create_framebuffer()?;
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(f));
                gl.framebuffer_texture_2d(glow::FRAMEBUFFER, glow::COLOR_ATTACHMENT0, glow::TEXTURE_2D, Some(t), 0);
                if gl.check_framebuffer_status(glow::FRAMEBUFFER) == glow::FRAMEBUFFER_COMPLETE { Ok((t, f)) } else { Err("a shared picture".into()) }
            }
        };
        let plain = |w: i32, h: i32| unsafe {
            let t = gl.create_texture()?;
            gl.bind_texture(glow::TEXTURE_2D, Some(t));
            gl.tex_storage_2d(glow::TEXTURE_2D, 1, glow::RGBA8, w, h);
            for (key, value) in [(glow::TEXTURE_MIN_FILTER, glow::LINEAR), (glow::TEXTURE_MAG_FILTER, glow::LINEAR), (glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE), (glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE)] {
                gl.tex_parameter_i32(glow::TEXTURE_2D, key, value as i32);
            }
            place(t)
        };
        unsafe {
            let map = gl.get_parameter_framebuffer(glow::DRAW_FRAMEBUFFER_BINDING);
            let made = (|| Ok(Share {
                blur: with(gl, BLUR, ["u_dir", "u_pairs", "u_pair", "u_in", "u_saturation"])?, vao: gl.create_vertex_array()?,
                half: plain(w * 2, h * 2)?, small: [plain(w, h)?, plain(w, h)?], into: buffers.iter().map(|t| place(*t)).collect::<Result<_, String>>()?,
                w, h, waits: VecDeque::new(), busy: 0,
            }))();
            gl.bind_framebuffer(glow::FRAMEBUFFER, map);
            made
        }
    }

    // After everything of the frame but the map's own glass, from the framebuffer that is bound, which stays bound.
    pub fn draw(&mut self, gl: &glow::Context, cam: &Camera) {
        let (w, h) = (self.w, self.h);
        // With two on their way the GPU is behind, and another would only add to it.
        if self.waits.len() > 1 { return; }
        let Some(next) = (0..self.into.len()).find(|&i| self.busy >> i & 1 == 0 && self.waits.iter().all(|w| w.1 != i)) else { return };
        unsafe {
            let map = gl.get_parameter_framebuffer(glow::DRAW_FRAMEBUFFER_BINDING);
            gl.disable(glow::BLEND);
            // Halved twice, so that each pixel counts, and turned over: the window's pictures begin at the top.
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, map);
            gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, Some(self.half.1));
            gl.blit_framebuffer(0, 0, cam.w as i32, cam.h as i32, 0, h * 2, w * 2, 0, glow::COLOR_BUFFER_BIT, glow::LINEAR);
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, Some(self.half.1));
            gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, Some(self.small[0].1));
            gl.blit_framebuffer(0, 0, w * 2, h * 2, 0, 0, w, h, glow::COLOR_BUFFER_BIT, glow::LINEAR);

            // As blurred as the map's own glass (Glass::draw), less what the smaller picture is softer by itself.
            let own = (0.57735 * 4.0 * cam.density + 0.5) / SMALL as f32;
            let (n, pair) = pairs((own * own - 0.25).max(0.25).sqrt());
            gl.bind_vertex_array(Some(self.vao));
            gl.use_program(Some(self.blur.name));
            gl.active_texture(glow::TEXTURE0);
            gl.viewport(0, 0, w, h);
            let at = &self.blur.at;
            gl.uniform_1_i32(at[1].as_ref(), n as i32);
            gl.uniform_2_f32_slice(at[2].as_ref(), &pair);
            gl.uniform_4_f32(at[3].as_ref(), 0.5, 0.5, w as f32 - 0.5, h as f32 - 0.5);
            gl.uniform_1_f32(at[4].as_ref(), 1.0);
            for (pass, to) in [self.small[1].1, self.into[next].1].into_iter().enumerate() {
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(to));
                super::discard(gl, &[glow::COLOR_ATTACHMENT0]);
                gl.bind_texture(glow::TEXTURE_2D, Some(self.small[pass].0));
                gl.uniform_2_f32(at[0].as_ref(), 1.0 - pass as f32, pass as f32);
                gl.draw_arrays(glow::TRIANGLES, 0, 3);
            }
            if let Ok(done) = gl.fence_sync(glow::SYNC_GPU_COMMANDS_COMPLETE, 0) { self.waits.push_back((done, next)); }
            gl.bind_vertex_array(None);
            gl.bind_framebuffer(glow::FRAMEBUFFER, map);
            gl.viewport(0, 0, cam.w as i32, cam.h as i32);
            gl.enable(glow::BLEND);
        }
    }

    // The newest buffer the GPU is done with since the last time asked, and whether another is on its way.
    pub fn done(&mut self, gl: &glow::Context) -> (Option<usize>, bool) {
        let mut newest = None;
        while let Some((fence, i)) = self.waits.front().copied() {
            unsafe {
                if gl.client_wait_sync(fence, glow::SYNC_FLUSH_COMMANDS_BIT, 0) == glow::TIMEOUT_EXPIRED { break; }
                gl.delete_sync(fence);
            }
            newest = Some(i);
            self.waits.pop_front();
        }
        (newest, !self.waits.is_empty())
    }

    pub fn clear(self, gl: &glow::Context) {
        unsafe {
            for (fence, _) in self.waits { gl.delete_sync(fence); }
            for (t, f) in self.into.into_iter().chain(self.small).chain([self.half]) { gl.delete_framebuffer(f); gl.delete_texture(t); }
            gl.delete_program(self.blur.name);
            gl.delete_vertex_array(self.vao);
        }
    }
}
