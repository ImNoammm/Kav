// A line as a strip of triangles that knows no width: every vertex lies on the line and carries the way out, in half widths. The
// shader pushes it out as far as the style says at that moment, so a zoom builds nothing. Joins and caps are MapLibre's.
use super::clip::{length, P};
use super::{Raw, Vertex, AHEAD, BEHIND, LEFT, RIGHT, ROUND};

#[derive(Copy, Clone, Debug, PartialEq)]
pub enum Join { Miter, Bevel, Round }
#[derive(Copy, Clone, Debug, PartialEq)]
pub enum Cap { Butt, Square, Round }

#[derive(Copy, Clone, Debug)]
pub struct Pen { pub join: Join, pub cap: Cap, pub miter: f64, pub style: u16, pub dashed: bool }

// A round join this close to straight is no different from a corner.
const ROUND_FROM: f64 = 1.05;
// Over this a corner's point is cut off, whatever the style allows: the turn is sharper than 120 degrees.
const SHARP: f64 = 2.0;
// A dash cut aslant by less than this, in half widths, is not seen, and needs no vertices of its own.
const SKEW: f64 = 0.1;
// One slice of a round join.
const SLICE: f64 = 20.0;

type V = [f64; 2];
// The strip's two sides at one place: the numbers of the left vertex and the right one.
type Pair = [u32; 2];

fn unit(a: P, b: P) -> V { let l = length(a, b).max(1e-9); [(b[0] - a[0]) as f64 / l, (b[1] - a[1]) as f64 / l] }
// Left of the way d (y down).
fn left(d: V) -> V { [d[1], -d[0]] }
fn dot(a: V, b: V) -> f64 { a[0] * b[0] + a[1] * b[1] }
fn add(a: V, b: V) -> V { [a[0] + b[0], a[1] + b[1]] }
fn times(a: V, k: f64) -> V { [a[0] * k, a[1] * k] }

struct Strip<'a> {
    out: &'a mut Raw, pen: Pen, along: f64,
    // After a hairpin the sides have changed places: what was -1 across the line is 1. The shader only cares that they differ.
    turned: bool,
}

impl Strip<'_> {
    // way: where the segment goes that this vertex ends or begins.
    fn vertex(&mut self, p: P, out: V, right: bool, way: V) -> u32 { let on = dot(out, way); self.mark(p, out, right, if !self.pen.dashed || on.abs() < SKEW { 0 } else if on > 0.0 { AHEAD } else { BEHIND }) }

    fn mark(&mut self, p: P, out: V, right: bool, mark: u16) -> u32 {
        let side = if right != self.turned { RIGHT } else { LEFT };
        self.out.push(Vertex {
            pos: [p[0] as i16, p[1] as i16],
            normal: [(out[0] * 4096.0).round() as i16, (out[1] * 4096.0).round() as i16],
            along: if self.pen.dashed { (self.along * 0.5).round() as u16 } else { 0 },
            style: self.pen.style | side | mark,
        })
    }

    fn pair(&mut self, p: P, out: V, way: V) -> Pair { [self.vertex(p, out, false, way), self.vertex(p, times(out, -1.0), true, way)] }

    fn quad(&mut self, a: Pair, b: Pair) { self.out.indices.extend([a[0], a[1], b[0], b[0], a[1], b[1]]); }

    // The end of a line: d leads away from it.
    fn cap(&mut self, p: P, way: V, d: V) -> Pair {
        let n = left(way);
        if self.pen.cap == Cap::Square { return self.tip(p, n, d, 0); }
        let end = self.pair(p, n, way);
        if self.pen.cap == Cap::Round { self.round(p, n, d, end); }
        end
    }

    fn round(&mut self, p: P, n: V, d: V, end: Pair) {
        let tip = self.tip(p, n, d, ROUND);
        self.quad(end, tip);
    }

    fn tip(&mut self, p: P, n: V, d: V, mark: u16) -> Pair { [self.mark(p, add(n, d), false, mark), self.mark(p, add(times(n, -1.0), d), true, mark)] }

    // Where a segment going a meets one going b: what the first ends with and the second begins with.
    fn corner(&mut self, p: P, a: V, b: V) -> (Pair, Pair) {
        let (na, nb) = (left(a), left(b));
        let half = (dot(add(na, nb), add(na, nb)).sqrt() / 2.0).min(1.0);
        let long = if half > 1e-6 { 1.0 / half } else { f64::INFINITY };
        let (round, limit) = match self.pen.join {
            Join::Round => (long >= ROUND_FROM, f64::INFINITY),
            // As long as a vertex can say.
            Join::Miter => (false, self.pen.miter.min(7.9)),
            Join::Bevel => (false, 1.05),
        };
        if long > SHARP && round {
            let end = self.pair(p, na, a);
            self.round(p, na, a, end);
            return (end, self.pair(p, nb, b));
        }
        if long > SHARP && long > limit {
            // Cut straight across the tip: the same two vertices serve both, with the sides changed over.
            let across = add(a, b);
            let k = dot(across, na);
            let across = if k.abs() > 1e-6 { times(across, 1.0 / k) } else { na };
            let one = self.pair(p, across, a);
            self.turned = !self.turned;
            return (one, if self.apart(across, a) { self.pair(p, times(across, -1.0), b) } else { [one[1], one[0]] });
        }
        let miter = times(add(na, nb), 0.5 * long * long);
        if !round && long <= limit {
            let one = self.pair(p, miter, a);
            return (one, if self.apart(miter, a) { self.pair(p, miter, b) } else { one });
        }
        // The inner side meets in one point; the outer one is filled with slices from it.
        let right = a[0] * b[1] - a[1] * b[0] < 0.0;
        let sign = if right { -1.0 } else { 1.0 };
        let inner = self.vertex(p, times(miter, -sign), !right, a);
        let first = self.vertex(p, times(na, sign), right, a);
        let turn = 2.0 * half.acos();
        let slices = if round { (turn.to_degrees() / SLICE).round().max(1.0) as usize } else { 1 };
        let mut last = first;
        for i in 1..=slices {
            let t = i as f64 / slices as f64;
            let n = if i == slices { nb } else { let s = turn.sin(); add(times(na, ((1.0 - t) * turn).sin() / s), times(nb, (t * turn).sin() / s)) };
            let next = self.mark(p, times(n, sign), right, 0);
            self.out.indices.extend([inner, last, next]);
            last = next;
        }
        let on = if self.apart(miter, a) { self.vertex(p, times(miter, -sign), !right, b) } else { inner };
        if right { ([inner, first], [on, last]) } else { ([first, inner], [last, on]) }
    }

    // Whether the two segments need a vertex each here, as their dashes are cut differently.
    fn apart(&self, out: V, way: V) -> bool { self.pen.dashed && dot(out, way).abs() >= SKEW }
}

// points: none twice in a row; a closed line doesn't repeat its first. from: how far along the first point is.
pub fn stroke(out: &mut Raw, points: &[P], closed: bool, from: f64, pen: &Pen) {
    let n = points.len();
    if n < if closed { 3 } else { 2 } { return; }
    let way = |i: usize| unit(points[i % n], points[(i + 1) % n]);
    let mut s = Strip { out, pen: *pen, along: if from < 1e5 { from } else { 0.0 }, turned: false };
    let first = way(0);
    let begin = if closed { s.corner(points[0], way(n - 1), first) } else { let c = s.cap(points[0], first, times(first, -1.0)); (c, c) };
    let (mut last, mut was) = (begin.1, first);
    let segments = if closed { n } else { n - 1 };
    for i in 1..=segments {
        let p = points[i % n];
        s.along += length(points[i - 1], p);
        if i == segments && !closed {
            let end = s.cap(p, was, was);
            s.quad(last, end);
        } else if i == segments && !pen.dashed && !s.turned {
            s.quad(last, begin.0);
        } else {
            let next = way(i);
            let (end, start) = s.corner(p, was, next);
            s.quad(last, end);
            (last, was) = (start, next);
            // As far as 16 bits count: a dash may jump there, once in eight tiles.
            if pen.dashed && s.along > 1e5 { s.along = 0.0; last = s.pair(p, left(next), next); }
        }
    }
}
