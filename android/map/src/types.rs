// What every part of the engine shares.

// A tile unit is a 4096th of a tile's side, whatever the tile's own extent.
pub const EXTENT: f64 = 4096.0;

#[derive(Copy, Clone, PartialEq, Eq, Hash, Debug, PartialOrd, Ord)]
pub struct TileId { pub z: u8, pub x: u32, pub y: u32 }

impl TileId {
    pub fn parent(&self) -> Option<TileId> { self.up(1) }

    // So many levels up, or None above the whole world.
    pub fn up(&self, levels: u8) -> Option<TileId> {
        (self.z >= levels).then(|| TileId { z: self.z - levels, x: self.x >> levels, y: self.y >> levels })
    }

    // The nearest first.
    pub fn ancestors(&self) -> impl Iterator<Item = TileId> {
        let t = *self;
        (1..=t.z).filter_map(move |n| t.up(n))
    }

    pub fn children(&self) -> [TileId; 4] {
        let (z, x, y) = (self.z + 1, self.x * 2, self.y * 2);
        [TileId { z, x, y }, TileId { z, x: x + 1, y }, TileId { z, x, y: y + 1 }, TileId { z, x: x + 1, y: y + 1 }]
    }

    // Whether the other lies in this one; a tile contains itself.
    pub fn contains(&self, other: &TileId) -> bool { other.z >= self.z && other.up(other.z - self.z) == Some(*self) }

    // Its top left corner and its side, world 0..1.
    pub fn place(&self) -> (f64, f64, f64) {
        let side = (-(self.z as f64)).exp2();
        (self.x as f64 * side, self.y as f64 * side, side)
    }
}
