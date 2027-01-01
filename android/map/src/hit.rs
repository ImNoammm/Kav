// What the app put on the map lies under a finger: marks and dots before lines before areas, as they lie on one another, and
// among each the nearest first.
use crate::camera::Camera;
use crate::overlay::lines::{far, level, moved};
use crate::overlay::road::{place, world};
use crate::overlay::{there, Scene};

#[derive(Copy, Clone, PartialEq, Eq, PartialOrd, Ord, Debug)]
pub enum Kind { Mark, Dot, Line, Area }

#[derive(Clone, PartialEq, Debug)]
pub struct Hit { pub group: i32, pub id: String, pub kind: Kind, /* from the finger to its middle, dp */ pub away: f32, /* right under the finger, not only near it */ pub under: bool }

type Spot = (f32, f32);

fn to_segment(p: Spot, a: Spot, b: Spot) -> f32 {
    let (dx, dy) = (b.0 - a.0, b.1 - a.1);
    let len2 = dx * dx + dy * dy;
    let t = if len2 == 0.0 { 0.0 } else { (((p.0 - a.0) * dx + (p.1 - a.1) * dy) / len2).clamp(0.0, 1.0) };
    (p.0 - a.0 - dx * t).hypot(p.1 - a.1 - dy * t)
}

// x, y: real pixels. reach: how far from the finger a thing's edge may be, dp. Only things with an id can be told.
pub fn hit(scene: &Scene, cam: &Camera, x: f32, y: f32, reach: f32, groups: std::ops::Range<i32>) -> Vec<Hit> {
    let (m, px, eye, dp) = (cam.matrix(), cam.px_per_world(), cam.eye_distance(), cam.density.max(0.1));
    // A place on the screen, and how much larger things are there than at the anchor.
    let on_screen = |wx: f64, wy: f64| -> Option<(Spot, f32)> {
        let (gx, gy) = ((wx - cam.x) * px, (wy - cam.y) * px);
        let c = |r: usize| m[r] * gx + m[4 + r] * gy + m[12 + r];
        let w = c(3);
        (w > eye * 0.02).then(|| ((((c(0) / w + 1.0) * 0.5 * cam.w as f64) as f32, ((1.0 - c(1) / w) * 0.5 * cam.h as f64) as f32), (eye / w) as f32))
    };
    let far = far(cam.zoom);
    let on_line = |x: f64, y: f64| { let (x, y) = moved(x, y, scene.by(x, y), far); on_screen(x, y) };
    let finger = (x, y);
    let ground = cam.to_world(x, y).map(|(x, y)| place(x, y));
    let mut out = Vec::new();
    for (&group, g) in scene.groups.range(groups).rev() {
        if g.shown(scene.now) < 0.02 { continue; }
        let size = scene.size(g);
        let mut add = |kind: Kind, id: &str, px: f32, under: bool| out.push(Hit { group, id: id.to_string(), kind, away: px / dp, under });
        for k in g.marks.iter().rev() {
            let m = &k.thing;
            if m.id.is_empty() || m.alpha < 0.5 || !there(&k.fade, &g.marks_hand, scene.now) { continue; }
            let (Some(image), Some((at, near))) = (scene.images.get(&m.icon), on_line(m.x, m.y)) else { continue };
            let s = size * m.scale * (0.5 + 0.5 * near);
            let (w, h) = (image.width as f32 * s / 2.0, image.height as f32 * s / 2.0);
            let (cx, cy) = (at.0 + m.offset[0] * dp * s, at.1 + m.offset[1] * dp * s - if m.bottom { h } else { 0.0 });
            let (dx, dy) = (finger.0 - cx, finger.1 - cy);
            let off = (dx.abs() - w).max(0.0).hypot((dy.abs() - h).max(0.0));
            if off <= reach * dp { add(Kind::Mark, &m.id, dx.hypot(dy), off == 0.0); }
        }
        for k in g.dots.iter().rev() {
            let d = &k.thing;
            if d.id.is_empty() || !there(&k.fade, &g.dots_hand, scene.now) { continue; }
            let Some((at, big)) = on_line(d.x, d.y) else { continue };
            let away = (finger.0 - at.0).hypot(finger.1 - at.1);
            let edge = (d.radius * size + d.ring) * big * dp;
            if away <= edge + reach * dp { add(Kind::Dot, &d.id, away, away <= edge); }
        }
        for (k, points) in g.lines.drawn(level(cam.zoom)) {
            let l = &k.thing;
            if l.id.is_empty() || !there(&k.fade, &g.lines_hand, scene.now) { continue; }
            let [from, to] = g.lines.part(k);
            let half = l.width.max(l.casing) / 2.0;
            let (mut best, mut under) = (f32::MAX, false);
            let mut last: Option<((Spot, f32), u32)> = None;
            for p in points {
                let (wx, wy) = world([p.x, p.y]);
                let (wx, wy) = moved(wx, wy, p.by, far);
                let spot = on_screen(wx, wy).map(|s| (s, p.along));
                if let (Some(((a, near_a), along_a)), Some(((b, near_b), along_b))) = (last, spot) {
                    if along_b > from && along_a < to {
                        let d = to_segment(finger, a, b);
                        let edge = half * near_a.max(near_b) * dp;
                        if d <= edge + reach * dp { best = best.min(d); under |= d <= edge; }
                    }
                }
                last = spot;
            }
            if best < f32::MAX { add(Kind::Line, &l.id, best, under); }
        }
        for a in g.areas.iter().rev() {
            if a.id.is_empty() { continue; }
            let inside = ground.is_some_and(|p| a.edge.points.windows(2).filter(|s| {
                let (a, b) = (s[0], s[1]);
                (a[1] > p[1]) != (b[1] > p[1])
                    && (p[0] as f64) < a[0] as f64 + (b[0] as f64 - a[0] as f64) * (p[1] as f64 - a[1] as f64) / (b[1] as f64 - a[1] as f64)
            }).count() % 2 == 1);
            let edge = || a.edge.points.windows(2).filter_map(|s| {
                let ((ax, ay), (bx, by)) = (world(s[0]), world(s[1]));
                Some(to_segment(finger, on_screen(ax, ay)?.0, on_screen(bx, by)?.0))
            }).fold(f32::MAX, f32::min);
            if inside { add(Kind::Area, &a.id, 0.0, true); } else { let d = edge(); if d <= reach * dp { add(Kind::Area, &a.id, d, false); } }
        }
    }
    let rank = |k: Kind| match k { Kind::Mark | Kind::Dot => 0, Kind::Line => 1, Kind::Area => 2 };
    // Steady, so of two as near the one on top is first.
    out.sort_by(|a: &Hit, b: &Hit| rank(a.kind).cmp(&rank(b.kind)).then(a.away.total_cmp(&b.away)));
    out
}
