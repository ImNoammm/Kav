// The JNI side of Native.kt. A map is one Box behind a number. What is marked "draw thread" is only ever called on the thread
// that has the map's GL context; everything else from any thread, and only leaves a command for the next frame.
use crate::camera::Camera;
use crate::draw::custom::Foreign;
use crate::draw::glass::Pane;
use crate::engine::{Command, Engine, Shared};
use crate::flight::{Flight, Goal, Room};
use crate::archive::online::{Fetch, Online};
use crate::overlay::{Area, Dot, Line, Mark, Put, Road, Route, Swap, Way};
use crate::pmtiles::{Archive, Piece, PmTiles};
use crate::raster::{NoTiles, Picture};
use crate::style::Style;
use crate::text::Assets;
use jni::objects::{GlobalRef, JByteArray, JClass, JDoubleArray, JFloatArray, JIntArray, JLongArray, JObject, JObjectArray, JString};
use jni::sys::{jboolean, jdoubleArray, jint, jintArray, jlong, jobjectArray, jstring};
use jni::{JNIEnv, JavaVM};
use std::cell::UnsafeCell;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};

type Wake = Arc<dyn Fn() + Send + Sync>;

struct Map { shared: Arc<Shared>, engine: UnsafeCell<Option<Engine>>, budget: usize,
    // Asks the app for a frame; none once the map is closed.
    wake: Mutex<Option<Wake>>,
    // The map file open now, by its path: another look over the same one keeps its tiles.
    file: Mutex<Option<(String, Arc<dyn Archive>)>>,
    // The one read over the network, while it is that.
    online: Mutex<Option<Arc<Online>>>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> { m.lock().unwrap_or_else(|e| e.into_inner()) }

fn map<'a>(at: jlong) -> Option<&'a Map> { unsafe { (at as *const Map).as_ref() } }

// No panic goes on into the app; what broke is in the log and the call gives its default.
fn safe<T: Default>(what: impl FnOnce() -> T) -> T { catch_unwind(AssertUnwindSafe(what)).unwrap_or_else(|_| { crate::log("a call panicked"); T::default() }) }

// The command's number: a frame says the number of the last one it had in it.
fn put(at: jlong, c: Command) -> jlong {
    let Some(m) = map(at) else { return 0 };
    let number = m.shared.put(c);
    let wake = lock(&m.wake).clone();
    if let Some(w) = wake { w(); }
    number
}

// What is put from on to off comes to the map in one frame.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_hold(_: JNIEnv, _: JClass, at: jlong, on: jboolean) {
    safe(|| if let Some(m) = map(at) {
        m.shared.hold(on != 0);
        let wake = lock(&m.wake).clone();
        if let (0, Some(w)) = (on, wake) { w(); }
    })
}

#[link(name = "EGL")]
extern "C" { fn eglGetProcAddress(name: *const libc::c_char) -> *const libc::c_void; }
fn gl() -> glow::Context { crate::draw::calls(|n| unsafe { eglGetProcAddress(n.as_ptr()) }) }

// A buffer of the app's (android.hardware.HardwareBuffer) as a texture of the context that is current.
fn buffer(env: &JNIEnv, gl: &glow::Context, b: &JObject) -> Result<glow::Texture, String> {
    use glow::HasContext;
    use libc::c_void;
    #[link(name = "android")]
    extern "C" { fn AHardwareBuffer_fromHardwareBuffer(env: *mut jni::sys::JNIEnv, b: jni::sys::jobject) -> *mut c_void; }
    #[link(name = "EGL")]
    extern "C" { fn eglGetCurrentDisplay() -> *mut c_void; }
    type Client = unsafe extern "C" fn(*const c_void) -> *mut c_void;
    type Create = unsafe extern "C" fn(*mut c_void, *mut c_void, u32, *mut c_void, *const i32) -> *mut c_void;
    type Destroy = unsafe extern "C" fn(*mut c_void, *mut c_void) -> u32;
    type Target = unsafe extern "C" fn(u32, *mut c_void);
    const NATIVE_BUFFER: u32 = 0x3140;
    const PRESERVED: i32 = 0x30D2;
    const NONE: i32 = 0x3038;
    unsafe {
        let find = |name: &std::ffi::CStr| { let f = eglGetProcAddress(name.as_ptr()); if f.is_null() { Err(format!("no {name:?}")) } else { Ok(f) } };
        let client: Client = std::mem::transmute(find(c"eglGetNativeClientBufferANDROID")?);
        let create: Create = std::mem::transmute(find(c"eglCreateImageKHR")?);
        let destroy: Destroy = std::mem::transmute(find(c"eglDestroyImageKHR")?);
        let target: Target = std::mem::transmute(find(c"glEGLImageTargetTexture2DOES")?);
        let native = AHardwareBuffer_fromHardwareBuffer(env.get_raw(), b.as_raw());
        if native.is_null() { return Err("no buffer".into()); }
        let display = eglGetCurrentDisplay();
        let image = create(display, std::ptr::null_mut(), NATIVE_BUFFER, client(native), [PRESERVED, 1, NONE].as_ptr());
        if image.is_null() { return Err("a buffer the map can't draw in".into()); }
        let t = gl.create_texture()?;
        gl.bind_texture(glow::TEXTURE_2D, Some(t));
        target(glow::TEXTURE_2D, image);
        // The texture keeps what it needs of it.
        destroy(display, image);
        Ok(t)
    }
}

fn doubles(env: &JNIEnv, a: &JDoubleArray) -> Vec<f64> {
    let mut v = vec![0.0; env.get_array_length(a).unwrap_or(0).max(0) as usize];
    if env.get_double_array_region(a, 0, &mut v).is_err() { v.clear(); }
    v
}
fn floats(env: &JNIEnv, a: &JFloatArray) -> Vec<f32> {
    let mut v = vec![0.0; env.get_array_length(a).unwrap_or(0).max(0) as usize];
    if env.get_float_array_region(a, 0, &mut v).is_err() { v.clear(); }
    v
}
fn ints(env: &JNIEnv, a: &JIntArray) -> Vec<i32> {
    let mut v = vec![0; env.get_array_length(a).unwrap_or(0).max(0) as usize];
    if env.get_int_array_region(a, 0, &mut v).is_err() { v.clear(); }
    v
}
fn text(env: &mut JNIEnv, s: &JString) -> Option<String> { if s.is_null() { None } else { env.get_string(s).ok().map(Into::into) } }
fn texts(env: &mut JNIEnv, a: &JObjectArray) -> Vec<Option<String>> {
    (0..env.get_array_length(a).unwrap_or(0)).map(|i| {
        let s: JString = env.get_object_array_element(a, i).ok()?.into();
        let t = text(env, &s);
        let _ = env.delete_local_ref(s);
        t
    }).collect()
}

// x, y, zoom, bearing, tilt, width, height, anchor x, anchor y, density
fn camera(v: &[f64]) -> Option<Camera> {
    (v.len() >= 10 && v.iter().all(|x| x.is_finite())).then(|| Camera {
        x: v[0], y: v[1], zoom: v[2], bearing: v[3], tilt: v[4], w: v[5] as f32, h: v[6] as f32, ax: v[7] as f32, ay: v[8] as f32, density: v[9] as f32,
    })
}
fn numbers(c: &Camera) -> [f64; 10] {
    [c.x, c.y, c.zoom, c.bearing, c.tilt, c.w as f64, c.h as f64, c.ax as f64, c.ay as f64, c.density as f64]
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_create(env: JNIEnv, _: JClass, wake: JObject, budget: jint) -> jlong {
    safe(|| {
        let (Ok(vm), Ok(wake)) = (env.get_java_vm(), env.new_global_ref(wake)) else { return 0 };
        let wake: Wake = Arc::new(waker(vm, wake));
        Box::into_raw(Box::new(Map { shared: Arc::default(), wake: Mutex::new(Some(wake)), engine: UnsafeCell::new(None), budget: budget.max(1 << 20) as usize, file: Mutex::default(), online: Mutex::default() })) as jlong
    })
}

fn waker(vm: JavaVM, wake: GlobalRef) -> impl Fn() + Send + Sync {
    move || {
        if let Ok(mut env) = vm.attach_current_thread_permanently() {
            if env.call_method(&wake, "run", "()V", &[]).is_err() { let _ = env.exception_clear(); }
        }
    }
}

// Reads one of the app's map files by its path under assets/map (Native.Files.read), on whichever thread needs it.
fn reader(vm: JavaVM, files: GlobalRef) -> impl Fn(&str) -> Option<Vec<u8>> + Send + Sync {
    move |path| {
        let mut env = vm.attach_current_thread_permanently().ok()?;
        env.with_local_frame(4, |env| -> jni::errors::Result<Option<Vec<u8>>> {
            let path = env.new_string(path)?;
            let bytes = env.call_method(&files, "read", "(Ljava/lang/String;)[B", &[(&path).into()])?.l()?;
            if bytes.is_null() { return Ok(None); }
            env.convert_byte_array(JByteArray::from(bytes)).map(Some)
        }).unwrap_or_else(|_| { let _ = env.exception_clear(); None })
    }
}

// The map file's pieces over the network (Native.Pieces.get), on the archive's own threads.
struct Pieces { vm: JavaVM, get: GlobalRef }
impl Fetch for Pieces {
    fn get(&self, p: Piece) -> std::io::Result<Vec<u8>> {
        let mut env = self.vm.attach_current_thread_permanently().map_err(std::io::Error::other)?;
        let bytes = env.with_local_frame(4, |env| -> jni::errors::Result<Option<Vec<u8>>> {
            let bytes = env.call_method(&self.get, "get", "(JI)[B", &[(p.at as i64).into(), (p.len as i32).into()])?.l()?;
            if bytes.is_null() { return Ok(None); }
            env.convert_byte_array(JByteArray::from(bytes)).map(Some)
        }).unwrap_or_else(|_| { let _ = env.exception_clear(); None });
        bytes.ok_or_else(|| std::io::Error::other("the piece didn't come"))
    }
}

// Draw thread, with a context current: the first, or a new one after the old was lost.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_start(env: JNIEnv, _: JClass, at: jlong, files: JObject) -> jboolean {
    safe(|| {
        let Some(m) = map(at) else { return 0 };
        let engine = unsafe { &mut *m.engine.get() };
        let made = match engine {
            Some(e) => e.lost(gl()),
            None => {
                // The driver is the same for all maps: one that drew right once isn't asked again, which would wait for the GPU.
                static DRAWS: AtomicBool = AtomicBool::new(false);
                let (Ok(vm), Ok(files), Some(wake)) = (env.get_java_vm(), env.new_global_ref(files), lock(&m.wake).clone()) else { return 0 };
                Engine::new(gl(), m.shared.clone(), Assets::new(Arc::new(reader(vm, files))), m.budget, wake).and_then(|mut e| {
                    if !DRAWS.load(Ordering::Relaxed) { e.draws()?; DRAWS.store(true, Ordering::Relaxed); }
                    *engine = Some(e);
                    Ok(())
                })
            }
        };
        if let Err(e) = &made { crate::log(&format!("no map: {e}")); }
        made.is_ok() as jboolean
    })
}

// Draw thread. The frame seen at this time; false when it broke, and the map is of no more use. into: AGAIN, WHOLE, FLYING and WANTS as bits,
// the number of the last command in it, how many tiles were drawn, the bytes on the GPU, how many tiles in view couldn't be read,
// and in how many nanoseconds it wants the next frame when not at once (0: it doesn't).
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_frame(env: JNIEnv, _: JClass, at: jlong, ns: jlong, into: JLongArray) -> jboolean {
    let Some(m) = map(at) else { return 0 };
    let Some(e) = (unsafe { &mut *m.engine.get() }) else { return 0 };
    let Ok(f) = catch_unwind(AssertUnwindSafe(|| e.frame(ns as f64 / 1e9))) else { crate::log("a frame panicked"); return 0 };
    let bits = f.again as i64 | (f.whole as i64) << 1 | (f.flying as i64) << 2 | (f.wants as i64) << 3;
    let _ = env.set_long_array_region(&into, 0, &[bits, f.seen, f.tiles as i64, f.bytes as i64, f.failed as i64, f.wait.map_or(0, |w| (w * 1e9) as i64)]);
    1
}

// Asks again for the tiles that couldn't be read, over the network too: it is back.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_retry(_: JNIEnv, _: JClass, at: jlong) -> jlong {
    safe(|| {
        if let Some(o) = map(at).and_then(|m| m.online.lock().unwrap_or_else(|e| e.into_inner()).clone()) { o.again(); }
        put(at, Command::Retry)
    })
}

// Draw thread, before its context goes for good, or without one. The few bytes of the map itself stay, so a call that comes late finds an
// ended map and not freed memory; what it held of the app and the map file goes.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_close(_: JNIEnv, _: JClass, at: jlong) {
    safe(|| {
        let Some(m) = map(at) else { return };
        *lock(&m.wake) = None;
        match unsafe { &mut *m.engine.get() }.take() { Some(e) => e.close(), None => m.shared.close() }
        *lock(&m.file) = None;
        *lock(&m.online) = None;
    })
}

// Reads a style and opens its map file, or with pieces reads that over the network, off the draw thread; what went wrong, or null.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_look(env: JNIEnv, _: JClass, at: jlong, json: JString, file: JString, pieces: JObject) -> jstring {
    let mut env = env;
    let wrong = safe(|| {
        let (Some(json), Some(file)) = (text(&mut env, &json), text(&mut env, &file)) else { return Some("no style".to_string()) };
        let style = match Style::parse(&json) { Ok(s) => s, Err(e) => return Some(e) };
        // GovMap's maps are pictures alone: they need no map file, which may not be on the phone.
        if style.layers.iter().all(|l| l.source_layer.is_empty()) { put(at, Command::Look { style: Arc::new(style), archive: Arc::new(NoTiles) }); return None; }
        let m = map(at)?;
        let mut open = lock(&m.file);
        let mut online = lock(&m.online);
        // Closed meanwhile.
        if lock(&m.wake).is_none() { return None; }
        let far = !pieces.is_null();
        if online.is_some() != far || open.as_ref().is_none_or(|(path, _)| *path != file) {
            *online = None;
            let archive: Arc<dyn Archive> = if far {
                let (Ok(vm), Ok(get)) = (env.get_java_vm(), env.new_global_ref(&pieces)) else { return Some("no Java".to_string()) };
                let o = Arc::new(Online::new(Arc::new(Pieces { vm, get }), (0, style.deepest)));
                *online = Some(o.clone());
                o
            } else { match PmTiles::open(file.as_ref()) { Ok(a) => Arc::new(a), Err(e) => return Some(e.to_string()) } };
            *open = Some((file, archive));
        }
        let archive = open.as_ref()?.1.clone();
        put(at, Command::Look { style: Arc::new(style), archive });
        None
    });
    wrong.and_then(|w| env.new_string(w).ok()).map_or(std::ptr::null_mut(), |s| s.into_raw())
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_camera(env: JNIEnv, _: JClass, at: jlong, to: JDoubleArray) -> jlong {
    safe(|| camera(&doubles(&env, &to)).map_or(0, |c| put(at, Command::Camera(c))))
}

// to: a camera, then the middle, width and height of the part of the screen that shows the map. ms: 0 for as long as it takes. pace: the
// phone's animation speed setting.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_fly(env: JNIEnv, _: JClass, at: jlong, to: JDoubleArray, ms: jint, pace: f32) -> jlong {
    safe(|| goal(&doubles(&env, &to), ms, pace).map_or(0, |g| put(at, Command::Fly { to: g.to, ms: ms as f32, room: Some(g.room), pace })))
}

fn goal(v: &[f64], ms: jint, pace: f32) -> Option<Goal> {
    let to = camera(v)?;
    let room = match v.get(10..14) { Some(r) if r[2] > 0.0 && r[3] > 0.0 => Room { x: r[0] as f32, y: r[1] as f32, w: r[2] as f32, h: r[3] as f32 }, _ => Room::whole(&to) };
    Some(Goal { to, lasts: ms.max(0) as f64 / 1000.0, room, pace: pace as f64 })
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_stop(_: JNIEnv, _: JClass, at: jlong) -> jlong { safe(|| put(at, Command::Stop)) }

// The camera of the last frame drawn, as camera() takes it.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_current(env: JNIEnv, _: JClass, at: jlong, into: JDoubleArray) {
    safe(|| if let Some(m) = map(at) {
        let c = *m.shared.camera.lock().unwrap_or_else(|e| e.into_inner());
        let _ = env.set_double_array_region(&into, 0, &numbers(&c));
    })
}

// A flight's own way for a map that is not this one (to play it in MapLibre): so many cameras, evenly in time, and at the end how
// many seconds it takes.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_way(env: JNIEnv, _: JClass, from: JDoubleArray, to: JDoubleArray, ms: jint, count: jint) -> jdoubleArray {
    safe(|| {
        let (from, goal) = (camera(&doubles(&env, &from))?, goal(&doubles(&env, &to), ms, 1.0)?);
        let f = Flight::start(from, goal, 0.0);
        let (n, lasts) = (count.clamp(2, 5000), f.lasts());
        let mut all: Vec<f64> = (0..n).flat_map(|i| numbers(&f.at(lasts * i as f64 / (n - 1) as f64).0)).collect();
        all.push(lasts);
        let out = env.new_double_array(all.len() as i32).ok()?;
        env.set_double_array_region(&out, 0, &all).ok()?;
        Some(out.into_raw() as usize)
    }).map_or(std::ptr::null_mut(), |p| p as jdoubleArray)
}

fn ink(argb: i32) -> [f32; 4] { [16, 8, 0, 24].map(|s| ((argb >> s) & 255) as f32 / 255.0) }

// The way of a route that draws itself, as handed over last.
fn way(m: &Map) -> Option<Arc<Way>> { m.shared.way.lock().unwrap_or_else(|e| e.into_inner()).clone() }

// So many points of all of them after each other, for each count.
fn roads(m: &Map, points: &[f64], counts: impl Iterator<Item = i32>) -> Vec<Arc<Road>> {
    let mut rest = points.chunks_exact(2).map(|p| (p[0], p[1]));
    counts.map(|n| m.shared.roads.get(&rest.by_ref().take(n.max(0) as usize).collect::<Vec<_>>())).collect()
}

// The roads of the way a route is drawn along, in their order, before its lines, dots and marks. points: x, y of all of them.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_roads(env: JNIEnv, _: JClass, at: jlong, points: JDoubleArray, counts: JIntArray) {
    safe(|| {
        let Some(m) = map(at) else { return };
        let all = roads(m, &doubles(&env, &points), ints(&env, &counts).into_iter());
        *m.shared.way.lock().unwrap_or_else(|e| e.into_inner()) = (!all.is_empty()).then(|| Arc::new(Way::new(all)));
    })
}

// points: x, y of all lines after each other. each line: ints [count, color, casing color, fades, which of the way's roads it is
// or is a piece of (-1 none)], sizes [width, casing, dash, space]. after: the old ones go before the new ones come.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_lines(env: JNIEnv, _: JClass, at: jlong, group: jint, points: JDoubleArray, each: JIntArray, sizes: JFloatArray, ids: JObjectArray, ms: jint, after: jboolean) -> jlong {
    let mut env = env;
    safe(|| {
        let Some(m) = map(at) else { return 0 };
        let (p, e, s, ids, way) = (doubles(&env, &points), ints(&env, &each), floats(&env, &sizes), texts(&mut env, &ids), way(m));
        let roads = roads(m, &p, e.chunks_exact(5).map(|e| e[0]));
        let lines = e.chunks_exact(5).zip(s.chunks_exact(4)).zip(ids).zip(roads).map(|(((e, s), id), road)| Line {
            id: id.unwrap_or_default(), span: usize::try_from(e[4]).ok().and_then(|leg| way.as_ref()?.span(leg, &road)), road,
            color: ink(e[1]), casing_color: ink(e[2]), fades: e[3] != 0, width: s[0], casing: s[1], dash: [s[2], s[3]],
        }).collect::<Vec<_>>();
        let ready = m.shared.handed.ready(group, &lines);
        put(at, Command::Put(Put::Lines { group, lines, ready, swap: if after != 0 { Swap::OutIn } else { Swap::InOut }, ms: ms as f32 }))
    })
}

// each dot: places x, y; ints [color, ring color, 1 when it comes as the way gets to it]; sizes [radius, ring].
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_dots(env: JNIEnv, _: JClass, at: jlong, group: jint, places: JDoubleArray, each: JIntArray, sizes: JFloatArray, ids: JObjectArray, ms: jint) -> jlong {
    let mut env = env;
    safe(|| {
        let (p, e, s, ids, way) = (doubles(&env, &places), ints(&env, &each), floats(&env, &sizes), texts(&mut env, &ids), map(at).and_then(way));
        let dots = p.chunks_exact(2).zip(e.chunks_exact(3)).zip(s.chunks_exact(2)).zip(ids).map(|(((p, e), s), id)| Dot {
            id: id.unwrap_or_default(), x: p[0], y: p[1], color: ink(e[0]), ring_color: ink(e[1]), radius: s[0], ring: s[1],
            reach: way.as_ref().filter(|_| e[2] != 0).map(|w| w.reach(p[0], p[1])),
        }).collect();
        put(at, Command::Put(Put::Dots { group, dots, swap: Swap::Cross, ms: ms as f32 }))
    })
}

// each mark: places x, y; flags 1 turns with the map, 2 stands on its place, 4 comes as the way gets to it;
// sizes [rotation, offset x, offset y, alpha, scale]. after: the old ones go before the new ones come.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_marks(env: JNIEnv, _: JClass, at: jlong, group: jint, places: JDoubleArray, flags: JIntArray, sizes: JFloatArray, icons: JObjectArray, ids: JObjectArray, ms: jint, after: jboolean) -> jlong {
    let mut env = env;
    safe(|| {
        let (p, f, s, way) = (doubles(&env, &places), ints(&env, &flags), floats(&env, &sizes), map(at).and_then(way));
        let (icons, ids) = (texts(&mut env, &icons), texts(&mut env, &ids));
        let marks = p.chunks_exact(2).zip(f).zip(s.chunks_exact(5)).zip(icons).zip(ids).map(|((((p, f), s), icon), id)| Mark {
            id: id.unwrap_or_default(), x: p[0], y: p[1], icon: icon.unwrap_or_default(), rotation: s[0], turns: f & 1 != 0, bottom: f & 2 != 0, offset: [s[1], s[2]],
            alpha: s[3], scale: s[4], reach: way.as_ref().filter(|_| f & 4 != 0).map(|w| w.reach(p[0], p[1])),
        }).collect();
        put(at, Command::Put(Put::Marks { group, marks, swap: if after != 0 { Swap::OutIn } else { Swap::Cross }, ms: ms as f32 }))
    })
}

// points: x, y of all areas after each other. each area: ints [count, color, outline (0 none)].
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_areas(env: JNIEnv, _: JClass, at: jlong, group: jint, points: JDoubleArray, each: JIntArray, ids: JObjectArray) -> jlong {
    let mut env = env;
    safe(|| {
        let (p, e, ids) = (doubles(&env, &points), ints(&env, &each), texts(&mut env, &ids));
        let mut rest = p.chunks_exact(2).map(|p| (p[0], p[1]));
        let areas = e.chunks_exact(3).zip(ids).map(|(e, id)| Area::new(id.unwrap_or_default(), rest.by_ref().take(e[0].max(0) as usize).collect::<Vec<_>>(), ink(e[1]), ink(e[2]))).collect();
        put(at, Command::Put(Put::Areas { group, areas }))
    })
}

// What a call with an id asks for.
fn of(env: JNIEnv, at: jlong, id: JString, what: impl FnOnce(String) -> Put) -> jlong {
    let mut env = env;
    safe(|| text(&mut env, &id).map_or(0, |id| put(at, Command::Put(what(id)))))
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_top(env: JNIEnv, _: JClass, at: jlong, group: jint, ids: JObjectArray) -> jlong {
    let mut env = env;
    safe(|| { let ids = texts(&mut env, &ids).into_iter().flatten().collect(); put(at, Command::Put(Put::Top { group, ids })) })
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_cut(env: JNIEnv, _: JClass, at: jlong, group: jint, id: JString, from: f64, to: f64, ms: jint) -> jlong {
    of(env, at, id, |id| Put::Cut { group, id, from, to, ms: ms as f32 })
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_turn(env: JNIEnv, _: JClass, at: jlong, group: jint, id: JString, rotation: f32) -> jlong {
    of(env, at, id, |id| Put::Turn { group, id, rotation })
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_glide(env: JNIEnv, _: JClass, at: jlong, group: jint, id: JString, path: JDoubleArray, ms: jint) -> jlong {
    let path = safe(|| Some(Road::new(doubles(&env, &path).chunks_exact(2).map(|p| (p[0], p[1]))))).unwrap_or_default();
    of(env, at, id, |id| Put::Glide { group, id, path, ms: ms as f32 })
}

// 0: nothing of the route yet, 1: it draws itself, 2: all of it is there.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_route(_: JNIEnv, _: JClass, at: jlong, how: jint, ms: jint) -> jlong {
    safe(|| put(at, Command::Put(Put::Route(match how { 0 => Route::Hold, 1 => Route::Draw { ms: ms as f32 }, _ => Route::Whole }))))
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_opacity(_: JNIEnv, _: JClass, at: jlong, group: jint, a: f32, ms: jint) -> jlong {
    safe(|| put(at, Command::Put(Put::Opacity { group, to: a, ms: ms as f32 })))
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_swell(_: JNIEnv, _: JClass, at: jlong, group: jint, by: f32) -> jlong { safe(|| put(at, Command::Put(Put::Size { group, by }))) }

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_pulse(_: JNIEnv, _: JClass, at: jlong, group: jint, on: jboolean) -> jlong { safe(|| put(at, Command::Put(Put::Pulse { group, on: on != 0 }))) }

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_calm(_: JNIEnv, _: JClass, at: jlong, on: jboolean) -> jlong { safe(|| put(at, Command::Put(Put::Calm(on != 0)))) }

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_dropImage(env: JNIEnv, _: JClass, at: jlong, name: JString) -> jlong { of(env, at, name, Put::DropImage) }

// A picture as Bitmap.copyPixelsToBuffer gives it (ARGB_8888: premultiplied R, G, B, A).
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_image(env: JNIEnv, _: JClass, at: jlong, name: JString, width: jint, height: jint, rgba: JByteArray) -> jlong {
    let mut env = env;
    safe(|| {
        let (Some(name), Ok(rgba)) = (text(&mut env, &name), env.convert_byte_array(&rgba)) else { return 0 };
        if width <= 0 || height <= 0 || rgba.len() != width as usize * height as usize * 4 { return 0; }
        put(at, Command::Put(Put::Image { name, width: width as u32, height: height as u32, rgba }))
    })
}

// Each pane: left, top, right, bottom, corner, red, green, blue, strength of the tint, saturation, density, alpha, id.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_glass(env: JNIEnv, _: JClass, at: jlong, panes: JFloatArray) -> jlong {
    safe(|| put(at, Command::Glass(floats(&env, &panes).chunks_exact(13).map(|p| Pane {
        left: p[0], top: p[1], right: p[2], bottom: p[3], corner: p[4], tint: [p[5], p[6], p[7], p[8]], saturation: p[9], alpha: p[11], id: p[12] as i32,
    }).collect())))
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_askBare(_: JNIEnv, _: JClass, at: jlong) -> jlong { safe(|| put(at, Command::Bare)) }

// Draw thread, its context current. The map for the glass in Kav's window goes into these buffers of width x height in turn (Share); null: no more.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_share(mut env: JNIEnv, _: JClass, at: jlong, buffers: JObjectArray, width: jint, height: jint) -> jboolean {
    safe(|| {
        let Some(e) = map(at).and_then(|m| unsafe { &mut *m.engine.get() }.as_mut()) else { return 0 };
        let n = if buffers.is_null() { 0 } else { env.get_array_length(&buffers).unwrap_or(0) };
        let gl = gl();
        let made = (0..n).map(|i| env.get_object_array_element(&buffers, i).map_err(|e| e.to_string()).and_then(|b| buffer(&env, &gl, &b))).collect::<Result<Vec<_>, _>>()
            .and_then(|t| e.share(&t, width, height));
        if let Err(e) = &made { crate::log(&format!("no shared picture: {e}")); }
        made.is_ok() as jboolean
    })
}

// Draw thread: the ones of them the next frame leaves alone, a bit each (Share::busy).
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_keep(_: JNIEnv, _: JClass, at: jlong, busy: jint) {
    safe(|| if let Some(e) = map(at).and_then(|m| unsafe { &mut *m.engine.get() }.as_mut()) { e.keep(busy as u32) })
}

// Draw thread, its context current: the number of the newest of those buffers the GPU is done with since the last time asked, 255 for none, and
// 256 more while another is on its way.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_shared(_: JNIEnv, _: JClass, at: jlong) -> jint {
    safe(|| {
        let Some(e) = map(at).and_then(|m| unsafe { &mut *m.engine.get() }.as_mut()) else { return NONE_SHARED };
        let (newest, more) = e.shared();
        (newest.map_or(0xff, |i| i as jint)) | (more as jint) << 8
    })
}
const NONE_SHARED: jint = 0xff;

// The map under the panes, once; null while it isn't here (Glass::read).
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_bare(env: JNIEnv, _: JClass, at: jlong) -> jintArray {
    let Some(b) = safe(|| map(at).and_then(|m| m.shared.bare.lock().unwrap_or_else(|e| e.into_inner()).take())) else { return std::ptr::null_mut() };
    let Ok(out) = env.new_int_array(b.len() as jint) else { return std::ptr::null_mut() };
    if env.set_int_array_region(&out, 0, &b).is_err() { return std::ptr::null_mut(); }
    out.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_buildings(_: JNIEnv, _: JClass, at: jlong, on: jboolean) -> jlong { safe(|| put(at, Command::Buildings(on != 0))) }

// layer: a pointer to a Foreign of other native code, copied here; 0 takes the layer away.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_foreign(_: JNIEnv, _: JClass, at: jlong, before: jint, layer: jlong) -> jlong {
    safe(|| put(at, Command::Foreign { before, layer: unsafe { (layer as *const Foreign).as_ref() }.copied() }))
}

// Any thread. The ids under a finger in groups from..to: marks and dots before lines before areas, each the nearest first.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_hit(env: JNIEnv, _: JClass, at: jlong, x: f32, y: f32, reach: f32, from: jint, to: jint) -> jobjectArray {
    let mut env = env;
    safe(|| {
        let m = map(at)?;
        let cam = *m.shared.camera.lock().unwrap_or_else(|e| e.into_inner());
        let ids: Vec<String> = crate::hit::hit(&m.shared.scene.lock().unwrap_or_else(|e| e.into_inner()), &cam, x, y, reach, from..to).into_iter().map(|h| h.id).collect();
        let out = env.new_object_array(ids.len() as i32, "java/lang/String", JObject::null()).ok()?;
        for (i, id) in ids.iter().enumerate() { let s = env.new_string(id).ok()?; env.set_object_array_element(&out, i as i32, s).ok()?; }
        Some(out.into_raw() as usize)
    }).map_or(std::ptr::null_mut(), |p| p as jobjectArray)
}

// The picture tiles to fetch, soonest first, each as "number address"; null when the list is the one given last.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_wants(env: JNIEnv, _: JClass, at: jlong) -> jobjectArray {
    let mut env = env;
    let Some(list) = safe(|| map(at).and_then(|m| m.shared.wants.lock().unwrap_or_else(|e| e.into_inner()).take())) else { return std::ptr::null_mut() };
    let Ok(out) = env.new_object_array(list.len() as jint, "java/lang/String", JObject::null()) else { return std::ptr::null_mut() };
    for (i, w) in list.iter().enumerate() {
        let Ok(s) = env.new_string(format!("{} {}", w.number, w.url)) else { return std::ptr::null_mut() };
        let _ = env.set_object_array_element(&out, i as jint, &s);
        let _ = env.delete_local_ref(s);
    }
    out.into_raw()
}

// rgba: premultiplied, rows from the top; null when there is no such picture.
#[no_mangle]
pub extern "system" fn Java_uk_noammm_kav_map_Native_picture(env: JNIEnv, _: JClass, at: jlong, number: jlong, width: jint, height: jint, rgba: JByteArray) -> jlong {
    safe(|| {
        let picture = if rgba.is_null() { None } else { env.convert_byte_array(&rgba).ok().map(|rgba| Picture { width: width.max(0) as u32, height: height.max(0) as u32, rgba }) };
        put(at, Command::Picture(number as u64, picture))
    })
}
