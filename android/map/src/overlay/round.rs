// Roundabouts in a line, told by how they are driven: a bend to the right, round to the left, a bend to the right. Near by the line goes
// round the island as the road does. Far out that is only a knob on it, so there it is drawn as one calm bend, or straight on.

// Metres: how far from the round itself its bends right may be, and how much of them goes with it; the widest round, as a radius.
const REACH: f64 = 45.0;
const BEND: f64 = 24.0;
const RADIUS: f64 = 26.0;
// Radians: a wobble inside a bend, and the least round, bend right, and both of those together.
const WOBBLE: f64 = 0.157;
const LEAST: [f64; 3] = [0.31, 0.087, 0.35];
// No point goes further, metres: a loop round a terminal's yard stays one.
const FURTHEST: f64 = 32.0;

struct Round { first: usize, last: usize, before: f64, after: f64 }

// points: metres, north up.
fn rounds(q: &[[f64; 2]], way: &[f64]) -> Vec<Round> {
    // The way each piece goes, turns added up: to the left more.
    let mut h: Vec<f64> = q.windows(2).map(|p| (p[1][1] - p[0][1]).atan2(p[1][0] - p[0][0])).collect();
    for i in 1..h.len() { let d = h[i] - h[i - 1]; h[i] -= (d / std::f64::consts::TAU).round() * std::f64::consts::TAU; }
    let n = h.len();
    let mut out = Vec::new();
    // The piece a round begins after, and the one it has come to.
    let (mut low, mut top) = (0, None);
    for k in 0..=n {
        let t = match top {
            None if k == n => break,
            None => { if h[k] <= h[low] { low = k; } else if h[k] - h[low] >= WOBBLE { top = Some(k); } continue; }
            Some(t) if k < n && h[k] >= h[t] => { top = Some(k); continue; }
            Some(t) if k < n && h[t] - h[k] < WOBBLE && way[k] - way[t] < REACH => continue,
            Some(t) => t,
        };
        let (mut a, b) = (low + 1, t);
        while a < b && h[a] - h[low] < 0.017 { a += 1; }
        let (mut before, mut i) = (h[low], low);
        while i > 0 && way[a] - way[i] < REACH && h[i - 1] > before - WOBBLE { i -= 1; before = before.max(h[i]); }
        let (mut after, mut i) = (h[t], t);
        while i + 1 < n && way[i + 1] - way[b] < REACH && h[i + 1] < after + WOBBLE { i += 1; after = after.min(h[i]); }
        let (left, long, r, s) = (h[t] - h[low], way[b] - way[a], before - h[low], h[t] - after);
        if left > LEAST[0] && long > 4.0 && long < RADIUS * left + 6.0 && r.min(s) > LEAST[1] && r + s > LEAST[2] {
            // Back the way it came there is nothing to go straight on to: only what's close goes with it.
            let bend = if (after - before).abs() < 2.62 { BEND } else { BEND / 2.0 };
            let mut first = if way[a] - way[low] < bend { low } else { a };
            while first > 0 && first < a && way[a] - way[first - 1] < bend && h[first - 1] > h[first] - 0.009 { first -= 1; }
            let mut last = if way[t + 1] - way[b] < bend { t + 1 } else { b };
            while last > b && last < n && way[last + 1] - way[b] < bend && h[last] < h[last - 1] + 0.009 { last += 1; }
            // Two in a row meet halfway.
            if let Some(Round { last: l, .. }) = out.last_mut().filter(|o: &&mut Round| o.last > first) {
                let half = (way[*l] + way[first]) / 2.0;
                first = (first..=*l).min_by(|&i, &j| (way[i] - half).abs().total_cmp(&(way[j] - half).abs())).unwrap_or(first).min(a);
                *l = first;
            }
            out.push(Round { first, last, before, after });
        }
        (low, top) = ((t..=k.min(n - 1)).min_by(|&i, &j| h[i].total_cmp(&h[j])).unwrap_or(t), None);
    }
    out
}

// How far each point moves for a line drawn far out, metres; None where there is no roundabout.
pub fn calm(q: &[[f64; 2]]) -> Option<Vec<[f64; 2]>> {
    if q.len() < 4 { return None; }
    let mut way = vec![0.0; q.len()];
    for i in 1..q.len() { way[i] = way[i - 1] + (q[i][0] - q[i - 1][0]).hypot(q[i][1] - q[i - 1][1]); }
    let mut moved: Option<Vec<[f64; 2]>> = None;
    for Round { first, last, before, after } in rounds(q, &way) {
        let (from, to) = (q[first], q[last]);
        let on = [to[0] - from[0], to[1] - from[1]];
        let mut by = [(from[0] + to[0]) / 2.0, (from[1] + to[1]) / 2.0];
        // A turn bends where its two roads would meet; straight on, and back, needs no bend.
        if (0.44..2.62).contains(&(after - before).abs()) {
            let (u, v) = ([before.cos(), before.sin()], [after.cos(), after.sin()]);
            let cross = |a: [f64; 2], b: [f64; 2]| a[0] * b[1] - a[1] * b[0];
            let (k, m) = (cross(on, v) / cross(u, v), cross(u, on) / cross(u, v));
            if k > 0.0 && k < 2.0 * RADIUS && m > 0.0 && m < 2.0 * RADIUS { by = [from[0] + u[0] * k, from[1] + u[1] * k]; }
        }
        let new: Vec<[f64; 2]> = (first..=last).map(|i| {
            let t = (way[i] - way[first]) / (way[last] - way[first]).max(1e-9);
            [0, 1].map(|c| (1.0 - t) * (1.0 - t) * from[c] + 2.0 * t * (1.0 - t) * by[c] + t * t * to[c] - q[i][c])
        }).collect();
        if new.iter().any(|m| m[0].hypot(m[1]) > FURTHEST) { continue; }
        moved.get_or_insert_with(|| vec![[0.0; 2]; q.len()])[first..=last].copy_from_slice(&new);
    }
    moved
}
