// What is on the screen while tiles come and go. A tile that becomes the right one comes in over what was there, and what lies
// under it leaves only once whole tiles that came later cover it. What lies over a right one that was there already (out again
// before the level before had left) goes as it came. So a new level or a late tile never pops, and a place that has any tile
// at all, however coarse, is never bare. Knows nothing of GL.
use crate::types::TileId;

// Seconds a tile takes to come in.
const FADE: f64 = 0.15;
// How many levels finer than the right one a stand-in may be.
const FINER: u8 = 3;

// A tile being shown: when it came (what came later is painted over it) and how much of it shows.
#[derive(Copy, Clone, Debug, PartialEq)]
pub struct Part { pub id: TileId, pub came: u64, pub shows: f32 }

#[derive(Default)]
pub struct Play { pub parts: Vec<Part>, step: u64 }

impl Play {
    pub fn clear(&mut self) { self.parts.clear(); }

    // right: the tiles the camera needs. there: whether a tile is ready to be drawn. True while something still comes or goes.
    pub fn step(&mut self, right: &[TileId], there: impl Fn(TileId) -> bool, dt: f64) -> bool {
        self.step += 1;
        let by = (dt / FADE) as f32;
        self.parts.retain(|p| there(p.id));
        // Tiles that are no longer the right ones finish coming in too, under those that came after them, but for those over
        // whole right ones: these go.
        let over: Vec<bool> = self.parts.iter().map(|p| !right.contains(&p.id) && self.lies_over(p, right)).collect();
        for (p, over) in self.parts.iter_mut().zip(over) { p.shows = if over { p.shows - by } else { (p.shows + by).min(1.0) }; }
        self.parts.retain(|p| p.shows > 0.0 || right.contains(&p.id));
        // Nothing drawn yet: the first picture is there at once (the app fades the whole map in).
        let first = self.parts.is_empty();
        for t in right {
            if there(*t) && !self.parts.iter().any(|p| p.id == *t) {
                self.parts.push(Part { id: *t, came: self.step, shows: if first { 1.0 } else { 0.0 } });
            }
        }
        // A bare place takes the nearest coarser tile there is, whole and under everything.
        for t in right {
            if self.covered(*t, 0, FINER) { continue; }
            if let Some(a) = t.ancestors().find(|a| there(*a)) {
                match self.parts.iter_mut().find(|p| p.id == a) {
                    Some(p) => (p.came, p.shows) = (0, 1.0),
                    None => self.parts.push(Part { id: a, came: 0, shows: 1.0 }),
                }
            } else if let Some(p) = self.parts.iter_mut().find(|p| p.id == *t) {
                // Nothing at all to come in over.
                p.shows = 1.0;
            }
        }
        // Gone: what isn't on the screen, and what later whole tiles cover.
        let gone: Vec<bool> = self.parts.iter().map(|p| !right.contains(&p.id)
            && right.iter().filter(|t| p.id.contains(t) || t.contains(&p.id)).all(|t| {
                let place = if p.id.contains(t) { *t } else { p.id };
                self.covered(place, p.came + 1, FINER)
            })).collect();
        let mut gone = gone.iter();
        self.parts.retain(|_| !gone.next().unwrap_or(&false));
        self.parts.sort_by_key(|p| (p.came, p.id));
        self.parts.iter().any(|p| p.shows < 1.0 || !right.contains(&p.id) && self.lies_over(p, right))
    }

    // Whether whole right tiles are under all of a part that is on the screen.
    fn lies_over(&self, p: &Part, right: &[TileId]) -> bool {
        let whole = |t: &TileId| self.parts.iter().any(|q| q.id == *t && q.shows >= 1.0);
        let mut under = right.iter().filter(|t| p.id.contains(t) || t.contains(&p.id)).peekable();
        under.peek().is_some() && under.all(whole)
    }

    // Whether whole tiles that came at `since` or later cover all of a place: one it lies in, or finer ones together.
    fn covered(&self, place: TileId, since: u64, levels: u8) -> bool {
        self.parts.iter().any(|p| p.shows >= 1.0 && p.came >= since && p.id.contains(&place))
            || (levels > 0 && self.parts.iter().any(|p| p.id != place && place.contains(&p.id)) && place.children().iter().all(|c| self.covered(*c, since, levels - 1)))
    }
}
