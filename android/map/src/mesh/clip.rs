// Cutting lines and rings to a square a little larger than the tile.
// All in quarters of a tile unit; points lie within 2^20, so products fit in 64 bits.
pub type P = [i32; 2];

// Where the way from a to b crosses axis = at.
fn cross(a: P, b: P, axis: usize, at: i32) -> P {
    let (d, part) = ((b[axis] - a[axis]) as f64, (at - a[axis]) as f64);
    let other = 1 - axis;
    let mut p = [at, at];
    p[other] = a[other] + ((b[other] - a[other]) as f64 * part / d).round() as i32;
    p
}

pub fn inside(points: &[P], lo: i32, hi: i32) -> bool { points.iter().all(|p| p[0] >= lo && p[0] <= hi && p[1] >= lo && p[1] <= hi) }

// A ring cut to the square lo..hi (Sutherland and Hodgman): what was outside runs along the border. Empty when nothing is left.
pub fn ring(points: &mut Vec<P>, lo: i32, hi: i32, spare: &mut Vec<P>) {
    for (axis, at, up) in [(0, lo, true), (0, hi, false), (1, lo, true), (1, hi, false)] {
        let within = |p: &P| if up { p[axis] >= at } else { p[axis] <= at };
        if points.iter().all(within) { continue; }
        spare.clear();
        let Some(mut a) = points.last().copied() else { return };
        for &b in points.iter() {
            if within(&a) != within(&b) { spare.push(cross(a, b, axis, at)); }
            if within(&b) { spare.push(b); }
            a = b;
        }
        spare.dedup();
        while spare.len() > 1 && spare.first() == spare.last() { spare.pop(); }
        std::mem::swap(points, spare);
    }
    if points.len() < 3 { points.clear(); }
}

// The pieces of a line inside the square, each with how far along the line it begins.
pub fn line(points: &[P], lo: i32, hi: i32, piece: &mut Vec<P>, mut each: impl FnMut(&[P], f64)) {
    if inside(points, lo, hi) { each(points, 0.0); return; }
    piece.clear();
    let (mut along, mut from) = (0.0, 0.0);
    for s in points.windows(2) {
        let long = length(s[0], s[1]);
        let cut = segment(s[0], s[1], lo, hi);
        if let Some((a, b)) = cut {
            if piece.last() != Some(&a) {
                if piece.len() > 1 { each(piece, from); }
                piece.clear();
                piece.push(a);
                from = along + length(s[0], a);
            }
            if a != b { piece.push(b); }
            if b != s[1] {
                if piece.len() > 1 { each(piece, from); }
                piece.clear();
            }
        }
        along += long;
    }
    if piece.len() > 1 { each(piece, from); }
}

fn segment(mut a: P, mut b: P, lo: i32, hi: i32) -> Option<(P, P)> {
    for axis in 0..2 {
        if a[axis].max(b[axis]) < lo || a[axis].min(b[axis]) > hi { return None; }
        for at in [lo, hi] {
            let out = |p: P| if at == lo { p[axis] < at } else { p[axis] > at };
            if out(a) { a = cross(a, b, axis, at); } else if out(b) { b = cross(a, b, axis, at); }
        }
    }
    Some((a, b))
}

pub fn length(a: P, b: P) -> f64 { ((b[0] - a[0]) as f64).hypot((b[1] - a[1]) as f64) }
