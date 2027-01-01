// An extension's area: its inside as triangles, and its edge as a line.
use super::lines::Line;
use super::road::{place, Place, Road};
use std::sync::Arc;

#[derive(Clone, Debug, Default)]
pub struct Area {
    pub id: String,
    // Three places each.
    pub triangles: Vec<Place>,
    pub edge: Arc<Road>,
    // 0..1, not premultiplied; an outline of alpha 0 for none.
    pub color: [f32; 4], pub outline: [f32; 4],
}

const EDGE_DP: f32 = 1.5;

impl Area {
    // points: world 0..1, around it once either way. Off the draw thread.
    pub fn new(id: String, points: impl IntoIterator<Item = (f64, f64)>, color: [f32; 4], outline: [f32; 4]) -> Area {
        let mut ring: Vec<Place> = points.into_iter().filter(|p| p.0.is_finite() && p.1.is_finite()).map(|(x, y)| place(x, y)).collect();
        ring.dedup();
        while ring.len() > 1 && ring.first() == ring.last() { ring.pop(); }
        let around = ring.iter().chain(ring.first()).map(|&p| super::road::world(p));
        Area { id, edge: Road::new(around), triangles: cut(&ring), color, outline }
    }

    pub(super) fn edge(&self) -> Option<Line> {
        // Without an outline a hair of its own color, so the edge isn't stairs.
        let (color, width) = if self.outline[3] > 0.0 { (self.outline, EDGE_DP) } else { (self.color, 0.4) };
        (self.edge.points.len() > 2).then(|| Line { id: self.id.clone(), road: self.edge.clone(), color, width, ..Line::default() })
    }
}

// The places counted from the ring's corner and coarse enough for whole-number arithmetic: a 250,000th of its size.
fn cut(ring: &[Place]) -> Vec<Place> {
    let low = [0, 1].map(|i| ring.iter().map(|p| p[i]).min().unwrap_or(0));
    let most = ring.iter().flat_map(|p| [p[0] - low[0], p[1] - low[1]]).max().unwrap_or(0);
    let coarse = (32 - most.leading_zeros()).saturating_sub(18);
    let small: Vec<[i32; 2]> = ring.iter().map(|p| [0, 1].map(|i| ((p[i] - low[i]) >> coarse) as i32)).collect();
    if small.len() < 3 { return Vec::new(); }
    crate::mesh::triangles(&[small]).into_iter().filter_map(|i| ring.get(i as usize).copied()).collect()
}
