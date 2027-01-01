// A road a name is written along: its line, and where on it a letter goes.

// Points of the world (Mercator, 0 to 1), and how far along the road each is.
#[derive(Debug, PartialEq)]
pub struct Road {
    pub points: Vec<[f64; 2]>,
    pub along: Vec<f64>,
}

impl Road {
    pub fn new(points: Vec<[f64; 2]>) -> Option<Self> {
        let mut kept: Vec<[f64; 2]> = Vec::with_capacity(points.len());
        let mut along: Vec<f64> = Vec::with_capacity(points.len());
        for p in points {
            let at = match kept.last() {
                Some(l) => {
                    let d = (p[0] - l[0]).hypot(p[1] - l[1]);
                    if d <= 0.0 {
                        continue;
                    }
                    along[along.len() - 1] + d
                }
                None => 0.0,
            };
            kept.push(p);
            along.push(at);
        }
        (kept.len() >= 2).then_some(Road { points: kept, along })
    }

    pub fn len(&self) -> f64 {
        self.along[self.along.len() - 1]
    }

    // The place `at` along, and the way the road goes there. Past an end it goes on straight.
    pub fn at(&self, at: f64) -> ([f64; 2], [f64; 2]) {
        let i = self.along.partition_point(|&a| a <= at).clamp(1, self.points.len() - 1);
        let (a, b) = (self.points[i - 1], self.points[i]);
        let whole = self.along[i] - self.along[i - 1];
        let way = [(b[0] - a[0]) / whole, (b[1] - a[1]) / whole];
        let d = at - self.along[i - 1];
        ([a[0] + way[0] * d, a[1] + way[1] * d], way)
    }

    // How far along the road's nearest place to a point is, and how far off it is.
    pub fn nearest(&self, p: [f64; 2]) -> (f64, f64) {
        let mut best = (0.0, f64::INFINITY);
        for i in 1..self.points.len() {
            let (a, b) = (self.points[i - 1], self.points[i]);
            let whole = self.along[i] - self.along[i - 1];
            let way = [(b[0] - a[0]) / whole, (b[1] - a[1]) / whole];
            let d = ((p[0] - a[0]) * way[0] + (p[1] - a[1]) * way[1]).clamp(0.0, whole);
            let off = (a[0] + way[0] * d - p[0]).hypot(a[1] + way[1] * d - p[1]);
            if off < best.1 {
                best = (self.along[i - 1] + d, off);
            }
        }
        best
    }

    // Whether a name can be written over the stretch: nowhere in it does the road turn more than `most` (radians) within `near`,
    // about a letter's width.
    pub fn is_smooth(&self, from: f64, to: f64, near: f64, most: f64) -> bool {
        let first = self.along.partition_point(|&a| a <= from).max(1);
        // The corners of the last `near`, and what they turn in all.
        let mut window: Vec<(f64, f64)> = Vec::new();
        for i in first..self.points.len() - 1 {
            if self.along[i] >= to { break; }
            let (a, b, c) = (self.points[i - 1], self.points[i], self.points[i + 1]);
            let (u, v) = ([b[0] - a[0], b[1] - a[1]], [c[0] - b[0], c[1] - b[1]]);
            window.push((self.along[i], (u[0] * v[1] - u[1] * v[0]).atan2(u[0] * v[0] + u[1] * v[1]).abs()));
            window.retain(|w| self.along[i] - w.0 <= near);
            if window.iter().map(|w| w.1).sum::<f64>() > most { return false; }
        }
        true
    }
}

// One name's pieces of road in a tile put together where one ends as another begins, so a long name finds its room.
pub fn join(mut pieces: Vec<Vec<[f64; 2]>>, near: f64) -> Vec<Vec<[f64; 2]>> {
    let same = |a: [f64; 2], b: [f64; 2]| (a[0] - b[0]).abs() <= near && (a[1] - b[1]).abs() <= near;
    pieces.retain(|p| p.len() >= 2);
    let mut i = 0;
    while i < pieces.len() {
        let mut j = i + 1;
        while j < pieces.len() {
            let (a, b) = (&pieces[i], &pieces[j]);
            let (a0, a1, b0, b1) = (a[0], a[a.len() - 1], b[0], b[b.len() - 1]);
            // Which of the two is turned round, and which comes first.
            let how = if same(a1, b0) { Some((false, false)) } else if same(a1, b1) { Some((false, true)) }
                else if same(a0, b1) { Some((true, true)) } else if same(a0, b0) { Some((true, false)) } else { None };
            // Two that meet at a sharp corner are left apart: no name goes round it.
            let Some((flip_a, flip_b)) = how else { j += 1; continue };
            let mut a = a.clone();
            let mut b = b.clone();
            if flip_a { a.reverse() }
            if flip_b { b.reverse() }
            let (p, q, r) = (a[a.len() - 2], a[a.len() - 1], b[1]);
            let straight = (q[0] - p[0]) * (r[0] - q[0]) + (q[1] - p[1]) * (r[1] - q[1]) > 0.0;
            if !straight {
                j += 1;
                continue;
            }
            a.extend_from_slice(&b[1..]);
            pieces[i] = a;
            pieces.swap_remove(j);
            j = i + 1;
        }
        i += 1;
    }
    pieces
}
