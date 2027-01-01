// An area as triangles (ears cut with whole numbers, MapLibre's algorithm), with a rim one pixel wide around it that fades out.
use super::clip::{length, P};
use super::{Raw, Vertex, RIM};
use earcut::int::EarcutI32;

#[derive(Default)]
pub struct Cutter { ears: EarcutI32, points: Vec<P>, holes: Vec<u32>, triangles: Vec<u32> }

impl Cutter {
    // The triangles of an outer ring and its holes, as numbers of their points in a row.
    pub fn cut<'a>(&mut self, rings: impl Iterator<Item = &'a [P]>) -> &[u32] {
        self.points.clear();
        self.holes.clear();
        for r in rings {
            if !self.points.is_empty() { self.holes.push(self.points.len() as u32); }
            self.points.extend_from_slice(r);
        }
        self.ears.earcut_slice(&self.points, &self.holes, &mut self.triangles);
        &self.triangles
    }
}

// rings: the outer one (positive area, y down), then its holes the other way around. edge: an edge beyond it, on any side, is
// outside the tile and needs no rim; so a tile that is all sea is four vertices.
pub fn fill(out: &mut Raw, cutter: &mut Cutter, rings: &[Vec<P>], style: u16, rim: Option<i32>) {
    let base = out.vertices.len() as u32;
    let cut = cutter.cut(rings.iter().map(|r| &r[..]));
    if cut.is_empty() { return; }
    for p in rings.iter().flatten() { out.push(Vertex { pos: [p[0] as i16, p[1] as i16], style, ..Default::default() }); }
    out.indices.extend(cut.iter().map(|i| base + i));
    let Some(edge) = rim else { return };
    let hidden = |a: P, b: P| (0..2).any(|k| (a[k] < -edge && b[k] < -edge) || (a[k] > super::SIDE + edge && b[k] > super::SIDE + edge));
    let mut at = base;
    for r in rings {
        let n = r.len();
        let shown = |i: usize| !hidden(r[i], r[(i + 1) % n]);
        // The rim's vertex beside each of the ring's, or none between two hidden edges.
        let mut first = None;
        let mut last: Option<u32> = None;
        for i in 0..n {
            let (before, after) = (shown((i + n - 1) % n), shown(i));
            let rim = (before || after).then(|| {
                let (a, b) = (way(r[(i + n - 1) % n], r[i]), way(r[i], r[(i + 1) % n]));
                let way = match (before, after) { (true, false) => [a[1], -a[0]], (false, true) => [b[1], -b[0]], _ => corner(a, b) };
                out.push(Vertex { pos: [r[i][0] as i16, r[i][1] as i16], normal: way.map(|x| (x * 4096.0).round() as i16), along: 0, style: style | RIM })
            });
            if i == 0 { first = rim; }
            if let (true, Some(a), Some(b)) = (before && i > 0, last, rim) { out.indices.extend(quad(at + i as u32 - 1, at + i as u32, a, b)); }
            last = rim;
        }
        if let (true, Some(a), Some(b)) = (shown(n - 1), last, first) { out.indices.extend(quad(at + n as u32 - 1, at, a, b)); }
        at += n as u32;
    }
}

// Two points of a ring and the rim's two beside them.
fn quad(a: u32, b: u32, ra: u32, rb: u32) -> [u32; 6] { [a, b, ra, ra, b, rb] }

fn way(a: P, b: P) -> [f64; 2] { let l = length(a, b).max(1e-9); [(b[0] - a[0]) as f64 / l, (b[1] - a[1]) as f64 / l] }

// The way out where an edge going a meets one going b, as long as it takes for the rim to stay one wide, at most two.
fn corner(a: [f64; 2], b: [f64; 2]) -> [f64; 2] {
    let n = [a[1] + b[1], -a[0] - b[0]];
    let half = (n[0] * n[0] + n[1] * n[1]) / 4.0;
    // A spike: straight on past its tip.
    if half < 0.01 { return a; }
    let k = 0.5 / half;
    let long = 2.0 * half.sqrt() * k;
    let k = k * (2.0 / long).min(1.0);
    [n[0] * k, n[1] * k]
}
