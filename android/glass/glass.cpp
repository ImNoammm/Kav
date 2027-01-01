// Kav's Liquid glass over a map, drawn inside the map itself: a MapLibre custom layer at the top of its style
// (ui/MapGlass.kt). For each glass pane over the map it copies what the map has drawn around it, shrinks a large one to
// half size, blurs it in two passes, saturates it, bends its edge with the same lens as liquidPane (ui/Liquid.kt), tints it
// and draws it back as a rounded pane exactly under Kav's own. Nothing outside the map is copied, and the glass is of the
// same frame as the map, so it never trails behind it.
// OpenGL ES 3 only, which Kav's maps are drawn with: MapLibre's Vulkan custom layer has no way to read what the map drew.
// The lens is ported from Kyant0's AndroidLiquidGlass (Apache License 2.0, Copyright 2025 Kyant), as in Liquid.kt.
// The headers in include/ are MapLibre Native's own (BSD 2-Clause), from android-v13.7.1.
#include <mln/style/layers/custom_layer_host.hpp>

#include <GLES3/gl3.h>
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <iterator>
#include <memory>
#include <mutex>
#include <unordered_map>
#include <vector>

namespace {

// A pane as Kav last said it, in the map's own pixels from its top-left.
struct Pane { float l, t, r, b, radius, tint[4], saturation, dp, alpha, id; };
constexpr int VALUES = 13;

// One map's panes, which Kav's thread writes and the map's draws. ready: the layer can draw them.
struct Slot {
    std::mutex lock;
    std::vector<Pane> panes;
    bool ready = false;
    // How many times Kav has asked for the map under the panes, without their glass, and the last answer (BARE).
    jint asked = 0;
    std::vector<jint> bare;
};
// An answer: which asking it's for, then for each pane its id, its box on the map (l, t, r, b), the picture's size and
// the picture, RGBA from the top.
constexpr int BARE = 7;
std::mutex slotsLock;
std::unordered_map<jlong, std::shared_ptr<Slot>> slots;
jlong lastSlot = 0;

std::shared_ptr<Slot> slotOf(jlong id) {
    std::lock_guard<std::mutex> g(slotsLock);
    auto it = slots.find(id);
    return it == slots.end() ? nullptr : it->second;
}

const char* VERTEX = R"(#version 300 es
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
})";

// One pass of a Gaussian blur along dir, in texels of the half-size copy, kept inside the copied box (as the blur's
// CLAMP edge does). The second pass also saturates, as liquidPane's color filter does. The middle texel, then the texels to
// each side two at a time: read between the two, nearer the heavier one, the GPU adds them up itself. pair: how far from
// the middle, and its weight (blurPairs).
const char* BLUR = R"(#version 300 es
precision highp float;
uniform sampler2D src;
uniform vec2 dir;
uniform int pairs;
uniform vec2 pair[24];
uniform vec2 lo;
uniform vec2 hi;
uniform float saturation;
out vec4 color;
void main() {
    vec2 size = vec2(textureSize(src, 0));
    vec2 at = gl_FragCoord.xy;
    vec3 c = pair[0].y * texture(src, at / size).rgb;
    for (int i = 1; i < pairs; i++) {
        vec2 off = dir * pair[i].x;
        c += pair[i].y * (texture(src, clamp(at + off, lo, hi) / size).rgb + texture(src, clamp(at - off, lo, hi) / size).rgb);
    }
    float inv = 1.0 - saturation;
    vec3 k = vec3(0.213, 0.715, 0.072) * inv;
    float g = dot(k, c);
    c = clamp(vec3(g) + c * saturation, 0.0, 1.0);
    color = vec4(c, 1.0);
})";
constexpr int PAIRS = 24;

// The pane: liquidPane's lens over the blurred copy, then liquidTint over it, inside the card's rounded box.
// Layer space is liquidPane's: the padded box at half size, y down.
const char* PANE = R"(#version 300 es
precision highp float;
uniform sampler2D src;
uniform float fbH;
uniform vec2 paneAt;      // the card's top-left, in map pixels, y down
uniform vec2 paneSize;    // in map pixels
uniform float radius;     // in map pixels
uniform float s;          // layer scale
uniform vec2 copyAt;      // the copied box's top-left, in map pixels, y down
uniform vec2 copyScale;   // copied texels a map pixel
uniform vec2 lo;
uniform vec2 hi;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float chromaticAberration;
uniform vec4 tint;
uniform float alpha;       // how much of the pane shows
out vec4 color;

float sdRoundedRect(vec2 coord, vec2 halfSize, float radius) {
    vec2 cornerCoord = abs(coord) - (halfSize - vec2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}
vec2 gradSdRoundedRect(vec2 coord, vec2 halfSize, float radius) {
    vec2 cornerCoord = abs(coord) - (halfSize - vec2(radius));
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        return sign(coord) * normalize(max(cornerCoord, 0.0));
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * vec2(gradX, 1.0 - gradX);
    }
}
float circleMap(float x) { return 1.0 - sqrt(1.0 - x * x); }

// The blurred copy at a point of pane space scaled by s (from the card's top-left, y down).
vec4 content(vec2 c) {
    vec2 q = c / s + paneAt - copyAt;
    vec2 t = clamp(vec2(q.x, -q.y) * copyScale + vec2(0.0, hi.y + 0.5), lo, hi);
    return texture(src, t / vec2(textureSize(src, 0)));
}

void main() {
    vec2 p = vec2(gl_FragCoord.x, fbH - gl_FragCoord.y) - paneAt;
    float edge = sdRoundedRect(p - paneSize * 0.5, paneSize * 0.5, radius);
    float cover = clamp(0.5 - edge, 0.0, 1.0);
    if (cover <= 0.0) discard;

    vec2 size = paneSize * s;
    vec2 halfSize = size * 0.5;
    vec2 coord = p * s;
    vec2 centeredCoord = coord - halfSize;
    float r = radius * s;
    float sd = sdRoundedRect(centeredCoord, halfSize, r);
    vec4 lens;
    if (-sd >= refractionHeight) {
        lens = content(coord);
    } else {
        sd = min(sd, 0.0);
        float d = circleMap(1.0 - -sd / refractionHeight) * refractionAmount;
        float gradRadius = min(r * 1.5, min(halfSize.x, halfSize.y));
        vec2 grad = normalize(gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * normalize(centeredCoord));
        vec2 refractedCoord = coord + d * grad;
        float dispersionIntensity = chromaticAberration * ((centeredCoord.x * centeredCoord.y) / (halfSize.x * halfSize.y));
        vec2 dispersedCoord = d * grad * dispersionIntensity;
        vec4 c = vec4(0.0);
        vec4 red = content(refractedCoord + dispersedCoord);
        c.r += red.r / 3.5;
        vec4 orange = content(refractedCoord + dispersedCoord * (2.0 / 3.0));
        c.r += orange.r / 3.5; c.g += orange.g / 7.0;
        vec4 yellow = content(refractedCoord + dispersedCoord * (1.0 / 3.0));
        c.r += yellow.r / 3.5; c.g += yellow.g / 3.5;
        vec4 green = content(refractedCoord);
        c.g += green.g / 3.5;
        vec4 cyan = content(refractedCoord - dispersedCoord * (1.0 / 3.0));
        c.g += cyan.g / 3.5; c.b += cyan.b / 3.0;
        vec4 blue = content(refractedCoord - dispersedCoord * (2.0 / 3.0));
        c.b += blue.b / 3.0;
        vec4 purple = content(refractedCoord - dispersedCoord);
        c.r += purple.r / 7.0; c.b += purple.b / 3.0;
        lens = vec4(c.rgb, 1.0);
    }
    vec3 rgb = mix(lens.rgb, tint.rgb, tint.a);
    color = vec4(rgb, cover * alpha);
})";

GLuint compile(GLenum type, const char* src) {
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, nullptr);
    glCompileShader(s);
    return s;
}

// 0 when this phone's driver won't take it.
GLuint program(const char* fragment) {
    GLuint p = glCreateProgram();
    GLuint v = compile(GL_VERTEX_SHADER, VERTEX), f = compile(GL_FRAGMENT_SHADER, fragment);
    glAttachShader(p, v);
    glAttachShader(p, f);
    glLinkProgram(p);
    glDeleteShader(v);
    glDeleteShader(f);
    GLint ok = 0;
    glGetProgramiv(p, GL_LINK_STATUS, &ok);
    if (!ok) { glDeleteProgram(p); return 0; }
    return p;
}

class GlassHost final : public mln::style::CustomLayerHost {
public:
    explicit GlassHost(std::shared_ptr<Slot> s) : slot(std::move(s)) {}

    void initialize(const mln::style::CustomLayerInitParameters&) override {
        blur = program(BLUR);
        lens = program(PANE);
        glGenVertexArrays(1, &vao);
        if (blur && lens) {
            pairsAt = glGetUniformLocation(blur, "pairs");
            pairAt = glGetUniformLocation(blur, "pair");
            blurLo = glGetUniformLocation(blur, "lo");
            blurHi = glGetUniformLocation(blur, "hi");
            dirAt = glGetUniformLocation(blur, "dir");
            saturationAt = glGetUniformLocation(blur, "saturation");
        }
        ready(blur && lens);
    }

    void render(const mln::style::CustomLayerRenderParameters&) override {
        if (!blur || !lens) return;
        jint asked;
        {
            std::lock_guard<std::mutex> g(slot->lock);
            panes = slot->panes;
            asked = slot->asked;
        }
        if (fence) answer();
        const bool read = !fence && asked != answered;
        if (panes.empty() && !read) return;
        GLint fb = 0, view[4], program = 0;
        glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &fb);
        glGetIntegerv(GL_VIEWPORT, view);
        glGetIntegerv(GL_CURRENT_PROGRAM, &program);
        if (view[2] <= 0 || view[3] <= 0) return;
        if (!probed) probe();
        int w = 1, h = 1;
        size_t bytes = 0;
        if (read) reads.clear();
        for (const Pane& p : panes) if (p.alpha > 0 || read) {
            const Box b = boxOf(p, view[2], view[3]);
            if (read && b.x1 - b.x0 >= 2 && b.y1 - b.y0 >= 2) {
                reads.push_back({(jint)p.id, b, bytes});
                bytes += (size_t)b.cw() * b.ch() * 4;
            }
            w = std::max(w, multisampled ? b.x1 - b.x0 : b.cw());
            h = std::max(h, multisampled ? b.y1 - b.y0 : b.ch());
        }
        if (!sized(w, h)) { ready(false); return; }

        glDisable(GL_DEPTH_TEST);
        glDisable(GL_STENCIL_TEST);
        glDisable(GL_CULL_FACE);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        glActiveTexture(GL_TEXTURE0);
        glBindVertexArray(vao);
        if (read) {
            if (!pbo) glGenBuffers(1, &pbo);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
            glBufferData(GL_PIXEL_PACK_BUFFER, (GLsizeiptr)std::max<size_t>(bytes, 4), nullptr, GL_STREAM_READ);
            glPixelStorei(GL_PACK_ALIGNMENT, 4);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        }
        for (const Pane& p : panes) if (p.alpha > 0 || read) draw(p, fb, view, read);
        glBindFramebuffer(GL_FRAMEBUFFER, fb);
        if (read) {
            fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            answering = asked;
        }
        glDisable(GL_BLEND);
        glDisable(GL_SCISSOR_TEST);
        glBindVertexArray(0);
        // MapLibre takes the program it last used to be there still, though not the rest: with none, whatever it drew last
        // before this and first in the next frame was gone (the rider's arrow outside the maps' area, the only thing there).
        glUseProgram(program);
    }

    void contextLost() override { forget(); }

    void deinitialize() override {
        if (blur) glDeleteProgram(blur);
        if (lens) glDeleteProgram(lens);
        if (vao) glDeleteVertexArrays(1, &vao);
        if (texW) { glDeleteTextures(3, tex); glDeleteFramebuffers(3, fbo); }
        if (pbo) glDeleteBuffers(1, &pbo);
        if (fence) glDeleteSync(fence);
        forget();
    }

private:
    std::shared_ptr<Slot> slot;
    std::vector<Pane> panes;
    GLuint blur = 0, lens = 0, vao = 0, tex[3] = {}, fbo[3] = {};
    GLint pairsAt = -1, pairAt = -1, blurLo = -1, blurHi = -1, dirAt = -1, saturationAt = -1;
    int texW = 0, texH = 0;
    bool probed = false, multisampled = false;
    GLenum copyFormat = GL_RGBA8;
    // What's copied for a pane: its box and what the blur reads around it, kept on the map; y down here, y up in GL.
    struct Box {
        int x0, y0, x1, y1;
        float s;
        int cw() const { return std::max(1, (int)std::ceil((x1 - x0) * s)); }
        int ch() const { return std::max(1, (int)std::ceil((y1 - y0) * s)); }
    };
    // The map under the panes, on its way out of the GPU into a buffer: read once the GPU is done with it, at a later
    // frame, so that no frame waits for it.
    struct Read { jint id; Box box; size_t at; };
    std::vector<Read> reads;
    GLuint pbo = 0;
    GLsync fence = nullptr;
    jint answering = 0, answered = 0;

    void ready(bool yes) {
        std::lock_guard<std::mutex> g(slot->lock);
        slot->ready = yes;
    }

    void forget() {
        blur = lens = vao = 0;
        texW = texH = 0;
        probed = false;
        pbo = 0;
        fence = nullptr;
        ready(false);
    }

    void answer() {
        if (glClientWaitSync(fence, GL_SYNC_FLUSH_COMMANDS_BIT, 0) == GL_TIMEOUT_EXPIRED) return;
        glDeleteSync(fence);
        fence = nullptr;
        answered = answering;
        std::vector<jint> out{answered};
        glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
        for (const Read& r : reads) {
            const int w = r.box.cw(), h = r.box.ch();
            const size_t from = out.size() + BARE;
            out.insert(out.end(), {r.id, r.box.x0, r.box.y0, r.box.x1, r.box.y1, w, h});
            out.resize(from + (size_t)w * h);
            const auto* p = static_cast<const jint*>(glMapBufferRange(GL_PIXEL_PACK_BUFFER, (GLintptr)r.at, (GLsizeiptr)w * h * 4, GL_MAP_READ_BIT));
            if (!p) { out.resize(from - BARE); continue; }
            for (int y = 0; y < h; y++) std::memcpy(&out[from + (size_t)y * w], p + (size_t)(h - 1 - y) * w, (size_t)w * 4);
            glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
        }
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        std::lock_guard<std::mutex> g(slot->lock);
        slot->bare.swap(out);
    }

    static Box boxOf(const Pane& p, int fbW, int fbH) {
        const float pad = 4 * p.dp * 3 + 2 * p.dp;
        return { std::max(0, (int)std::floor(p.l - pad)), std::max(0, (int)std::floor(p.t - pad)),
                 std::min(fbW, (int)std::ceil(p.r + pad)), std::min(fbH, (int)std::ceil(p.b + pad)),
                 std::min(p.r - p.l, p.b - p.t) >= 120 * p.dp ? .5f : 1.f };
    }

    // A Gaussian of sigma to three of it as BLUR reads it, the weights adding up to 1; how many pairs that takes, the
    // middle counted as one.
    static int blurPairs(float sigma, float (&pair)[PAIRS * 2]) {
        const int reach = (int)std::ceil(sigma * 3);
        const auto weight = [&](int i) { return i > reach ? 0.f : std::exp(-float(i * i) / (2 * sigma * sigma)); };
        std::fill(std::begin(pair), std::end(pair), 0.f);
        pair[1] = 1;
        float total = 1;
        int n = 1;
        for (int i = 1; i <= reach && n < PAIRS; i += 2, n++) {
            const float w = weight(i) + weight(i + 1);
            pair[n * 2] = i + weight(i + 1) / w;
            pair[n * 2 + 1] = w;
            total += 2 * w;
        }
        for (int i = 0; i < n; i++) pair[i * 2 + 1] /= total;
        return n;
    }

    void draw(const Pane& pane, GLint fb, const GLint* view, bool read) {
        const int fbW = view[2], fbH = view[3];
        // liquidPane's numbers, in map pixels.
        const float w = pane.r - pane.l, h = pane.b - pane.t, minDim = std::min(w, h), dp = pane.dp;
        const float blurPx = 4 * dp;
        const float band = std::clamp(minDim * .3f, 24 * dp, 48 * dp);
        const float reach = std::clamp(minDim * .65f, 52 * dp, 110 * dp);
        const float radius = std::min(pane.radius, minDim / 2);

        const Box box = boxOf(pane, fbW, fbH);
        const int x0 = box.x0, y0 = box.y0, x1 = box.x1, y1 = box.y1;
        if (x1 - x0 < 2 || y1 - y0 < 2) return;
        const float s = box.s;
        const int gy0 = fbH - y1, gy1 = fbH - y0;
        const int cw = box.cw(), ch = box.ch();

        // 1. What the map has drawn there, at layer size.
        glDisable(GL_BLEND);
        glDisable(GL_SCISSOR_TEST);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, fb);
        if (multisampled) {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo[2]);
            glBlitFramebuffer(x0, gy0, x1, gy1, 0, 0, x1 - x0, gy1 - gy0, GL_COLOR_BUFFER_BIT, GL_NEAREST);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo[2]);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo[0]);
            glBlitFramebuffer(0, 0, x1 - x0, gy1 - gy0, 0, 0, cw, ch, GL_COLOR_BUFFER_BIT, GL_LINEAR);
        } else {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo[0]);
            glBlitFramebuffer(x0, gy0, x1, gy1, 0, 0, cw, ch, GL_COLOR_BUFFER_BIT, GL_LINEAR);
        }

        if (read) for (const Read& r : reads) if (r.id == (jint)pane.id) {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo[0]);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
            glReadPixels(0, 0, cw, ch, GL_RGBA, GL_UNSIGNED_BYTE, reinterpret_cast<void*>(r.at));
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        }
        if (pane.alpha <= 0) return;

        // 2. Blurred across, then down and saturated: tex[0] -> tex[1] -> tex[0].
        const float sigma = .57735f * blurPx * s + .5f;
        glUseProgram(blur);
        float pair[PAIRS * 2];
        glUniform1i(pairsAt, blurPairs(sigma, pair));
        glUniform2fv(pairAt, PAIRS, pair);
        glUniform2f(blurLo, .5f, .5f);
        glUniform2f(blurHi, cw - .5f, ch - .5f);
        glViewport(0, 0, cw, ch);
        glEnable(GL_SCISSOR_TEST);
        glScissor(0, 0, cw, ch);
        for (int pass = 0; pass < 2; pass++) {
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[1 - pass]);
            glBindTexture(GL_TEXTURE_2D, tex[pass]);
            glUniform2f(dirAt, pass == 0 ? 1.f : 0.f, pass == 0 ? 0.f : 1.f);
            glUniform1f(saturationAt, pass == 0 ? 1.f : pane.saturation);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }

        // 3. The pane, back on the map.
        glBindFramebuffer(GL_FRAMEBUFFER, fb);
        glViewport(view[0], view[1], view[2], view[3]);
        glScissor(std::max(0, (int)std::floor(pane.l)), std::max(0, (int)std::floor(fbH - pane.b)),
                  (int)std::ceil(w) + 1, (int)std::ceil(h) + 1);
        glEnable(GL_BLEND);
        glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        glUseProgram(lens);
        glBindTexture(GL_TEXTURE_2D, tex[0]);
        const auto at = [this](const char* name) { return glGetUniformLocation(lens, name); };
        glUniform1f(at("fbH"), (float)fbH);
        glUniform2f(at("paneAt"), pane.l, pane.t);
        glUniform2f(at("paneSize"), w, h);
        glUniform1f(at("radius"), radius);
        glUniform1f(at("s"), s);
        glUniform2f(at("copyAt"), (float)x0, (float)y0);
        glUniform2f(at("copyScale"), (float)cw / (x1 - x0), (float)ch / (y1 - y0));
        glUniform2f(at("lo"), .5f, .5f);
        glUniform2f(at("hi"), cw - .5f, ch - .5f);
        glUniform1f(at("refractionHeight"), band * s);
        glUniform1f(at("refractionAmount"), -reach * s);
        glUniform1f(at("depthEffect"), 1.f);
        glUniform1f(at("chromaticAberration"), .25f);
        glUniform4f(at("tint"), pane.tint[0], pane.tint[1], pane.tint[2], pane.tint[3]);
        glUniform1f(at("alpha"), pane.alpha);
        glDrawArrays(GL_TRIANGLES, 0, 3);
    }

    // What the map draws into: multisampled or not, with or without alpha.
    void probe() {
        probed = true;
        GLint alpha = 0, buffers = 0, samples = 0;
        glGetIntegerv(GL_SAMPLES, &samples);
        glGetIntegerv(GL_SAMPLE_BUFFERS, &buffers);
        glGetIntegerv(GL_ALPHA_BITS, &alpha);
        multisampled = buffers > 0 && samples > 0;
        copyFormat = alpha > 0 ? GL_RGBA8 : GL_RGB8;
    }

    // The copies as large as the largest pane has needed so far: at the map's own size they took 20 MB for each map.
    bool sized(int w, int h) {
        if (texW >= w && texH >= h) return true;
        // In steps, so a pane growing frame by frame doesn't have them made again at each.
        w = std::max(texW, (w + 127) / 128 * 128);
        h = std::max(texH, (h + 127) / 128 * 128);
        if (texW) { glDeleteTextures(3, tex); glDeleteFramebuffers(3, fbo); }
        GLint fb = 0;
        glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &fb);
        texW = w;
        texH = h;
        glGenTextures(3, tex);
        glGenFramebuffers(3, fbo);
        bool ok = true;
        for (int i = 0; i < 3; i++) {
            glBindTexture(GL_TEXTURE_2D, tex[i]);
            // tex[2] is the full-size copy a multisampled map is resolved into; the others are for the blur.
            const bool full = i < 2 || multisampled;
            glTexStorage2D(GL_TEXTURE_2D, 1, i == 2 ? copyFormat : GL_RGBA8, full ? w : 1, full ? h : 1);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[i]);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex[i], 0);
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) ok = false;
        }
        glBindFramebuffer(GL_FRAMEBUFFER, fb);
        return ok;
    }
};

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_uk_noammm_kav_ui_GlassLayer_open(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> g(slotsLock);
    slots[++lastSlot] = std::make_shared<Slot>();
    return lastSlot;
}

JNIEXPORT void JNICALL Java_uk_noammm_kav_ui_GlassLayer_close(JNIEnv*, jobject, jlong id) {
    std::lock_guard<std::mutex> g(slotsLock);
    slots.erase(id);
}

// MapLibre owns the host from here and deletes it with its layer.
JNIEXPORT jlong JNICALL Java_uk_noammm_kav_ui_GlassLayer_host(JNIEnv*, jobject, jlong id) {
    auto slot = slotOf(id);
    return slot ? reinterpret_cast<jlong>(new GlassHost(std::move(slot))) : 0;
}

JNIEXPORT jboolean JNICALL Java_uk_noammm_kav_ui_GlassLayer_ready(JNIEnv*, jobject, jlong id) {
    auto slot = slotOf(id);
    if (!slot) return JNI_FALSE;
    std::lock_guard<std::mutex> g(slot->lock);
    return slot->ready;
}

JNIEXPORT void JNICALL Java_uk_noammm_kav_ui_GlassLayer_panes(JNIEnv* env, jobject, jlong id, jfloatArray values) {
    auto slot = slotOf(id);
    if (!slot) return;
    std::vector<float> v(env->GetArrayLength(values));
    env->GetFloatArrayRegion(values, 0, (jsize)v.size(), v.data());
    std::vector<Pane> panes;
    for (size_t i = 0; i + VALUES <= v.size(); i += VALUES) {
        const float* p = &v[i];
        panes.push_back({p[0], p[1], p[2], p[3], p[4], {p[5], p[6], p[7], p[8]}, p[9], p[10], p[11], p[12]});
    }
    std::lock_guard<std::mutex> g(slot->lock);
    slot->panes.swap(panes);
}

// Asks for the map under the panes as they were last said; the answer (bare) starts with the number given here.
JNIEXPORT jint JNICALL Java_uk_noammm_kav_ui_GlassLayer_ask(JNIEnv*, jobject, jlong id) {
    auto slot = slotOf(id);
    if (!slot) return 0;
    std::lock_guard<std::mutex> g(slot->lock);
    return ++slot->asked;
}

// The answer, once; null while there is none.
JNIEXPORT jintArray JNICALL Java_uk_noammm_kav_ui_GlassLayer_bare(JNIEnv* env, jobject, jlong id) {
    auto slot = slotOf(id);
    if (!slot) return nullptr;
    std::vector<jint> v;
    {
        std::lock_guard<std::mutex> g(slot->lock);
        v.swap(slot->bare);
    }
    if (v.empty()) return nullptr;
    jintArray out = env->NewIntArray((jsize)v.size());
    if (out) env->SetIntArrayRegion(out, 0, (jsize)v.size(), v.data());
    return out;
}

}
