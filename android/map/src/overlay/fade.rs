// What stays, comes and goes when a group's things are handed over again. The things carry when their fade began, and the
// GPU works out how much of each shows: a fade sends nothing.
use std::collections::HashMap;

#[derive(Copy, Clone, PartialEq, Debug)]
pub enum Kind { In = 0, Out = 1, /* there until the new look over it is in */ Last = 2 }

// since: seconds from the group's last hand-over.
#[derive(Copy, Clone, PartialEq, Debug)]
pub struct Fade { pub kind: Kind, pub since: f32 }

// Long in: always the same number, so a thing at rest is never sent again.
pub const THERE: Fade = Fade { kind: Kind::In, since: -1e6 };

impl Fade {
    pub fn shown(&self, now: f32, lasts: f32) -> f32 {
        let k = if lasts > 0.0 { ((now - self.since) / lasts).clamp(0.0, 1.0) } else { 1.0 };
        match self.kind { Kind::In => k, Kind::Out => 1.0 - k, Kind::Last => (k < 1.0) as u8 as f32 }
    }
    pub fn over(&self, now: f32, lasts: f32) -> bool { now - self.since >= lasts }
    fn from(kind: Kind, shown: f32, now: f32, lasts: f32) -> Fade {
        if kind == Kind::In && shown >= 1.0 { return THERE; }
        Fade { kind, since: now - lasts * if kind == Kind::In { shown } else { 1.0 - shown } }
    }
}

// How a change goes: both at once (stops), the new over the old before it goes (roads, so one they share stays bright), or
// the old out first (the picked stop).
#[derive(Copy, Clone, PartialEq, Debug, Default)]
pub enum Swap { #[default] Cross, InOut, OutIn }

#[derive(Copy, Clone, PartialEq, Debug)]
pub enum Change { Same, /* another place, there at once */ Moved, /* eases over the last look */ Look }

pub trait Thing: Clone {
    // The same thing from one hand-over to the next.
    fn key(&self) -> u64;
    fn change(&self, before: &Self) -> Change;
    fn fades(&self) -> bool { true }
}

#[derive(Clone, Debug)]
pub struct Kept<T> { /* the thing's own */ pub key: u64, pub thing: T, pub fade: Fade }

// now: seconds since the hand-over before; was and lasts: how long a fade took then and takes from here on. Times in the
// answer count from now.
pub fn merge<T: Thing>(old: Vec<Kept<T>>, new: Vec<T>, swap: Swap, now: f32, was: f32, lasts: f32) -> Vec<Kept<T>> {
    if lasts <= 0.0 { return new.into_iter().map(|thing| Kept { key: thing.key(), thing, fade: THERE }).collect(); }
    // Each old thing where it has got to.
    let mut old: Vec<Option<Kept<T>>> = old.into_iter().map(|k| {
        let shown = k.fade.shown(now, was);
        (shown > 0.0 || k.fade.kind == Kind::In).then(|| Kept { fade: Fade::from(k.fade.kind, shown, 0.0, lasts), ..k })
    }).collect();
    let mut at: HashMap<u64, Vec<usize>> = HashMap::with_capacity(old.len());
    for (i, k) in old.iter().enumerate().rev() { if let Some(k) = k { at.entry(k.key).or_default().push(i); } }
    // The new ones, each with the old one it was.
    let mut coming = false;
    let mut stayed = vec![false; old.len()];
    let mut listed: Vec<(Kept<T>, Option<usize>, Option<Kept<T>>)> = Vec::with_capacity(new.len());
    for thing in new {
        let key = thing.key();
        let mut found = None;
        if let Some(them) = at.get_mut(&key) {
            // One that looks the same before another, one still there before one on its way out.
            let find = |kind: Kind, same: bool| them.iter().position(|&i| old[i].as_ref()
                .is_some_and(|k| k.fade.kind == kind && (!same || thing.change(&k.thing) == Change::Same)));
            let pick = find(Kind::In, true).or_else(|| find(Kind::In, false)).or_else(|| find(Kind::Out, true));
            if let Some(p) = pick { found = Some(them.remove(p)); }
        }
        if let Some(i) = found { stayed[i] = true; }
        let before = found.and_then(|i| old[i].take());
        let (fade, under) = match before {
            None => { coming |= thing.fades(); (if thing.fades() { Fade { kind: Kind::In, since: 0.0 } } else { THERE }, None) }
            Some(b) if thing.change(&b.thing) == Change::Look && thing.fades() => {
                coming = true;
                let shown = b.fade.shown(0.0, lasts);
                (Fade { kind: Kind::In, since: 0.0 }, Some(Kept { fade: if shown >= 1.0 { Fade { kind: Kind::Last, since: 0.0 } } else { Fade::from(Kind::Out, shown, 0.0, lasts) }, ..b }))
            }
            Some(b) => (Fade::from(Kind::In, b.fade.shown(0.0, lasts), 0.0, lasts), None),
        };
        listed.push((Kept { key, thing, fade }, found, under));
    }
    // Those not listed any more go from where they are.
    let mut going = false;
    for k in &mut old {
        if let Some(b) = k {
            if !b.thing.fades() { *k = None; continue; }
            if b.fade.kind != Kind::In { continue; }
            let shown = b.fade.shown(0.0, lasts);
            if shown <= 0.0 { *k = None; continue; }
            b.fade = Fade::from(Kind::Out, shown, 0.0, lasts);
            going = true;
        }
    }
    let wait = |f: &mut Fade, kind: Kind| if f.kind == kind && f.since == 0.0 { f.since = lasts; };
    if swap == Swap::InOut && coming { for k in old.iter_mut().flatten() { wait(&mut k.fade, Kind::Out); } }
    if swap == Swap::OutIn && going { for (k, _, under) in &mut listed { if under.is_none() { wait(&mut k.fade, Kind::In); } } }
    // One going stays over what it was drawn over, under what comes.
    let mut out = Vec::with_capacity(listed.len() + old.len());
    let going_after = |i: usize, old: &mut Vec<Option<Kept<T>>>, out: &mut Vec<Kept<T>>| {
        for (k, stayed) in old.iter_mut().zip(&stayed).skip(i) { if *stayed { break; } out.extend(k.take()); }
    };
    // Where nothing before a going one stayed, it's the lowest of all.
    going_after(0, &mut old, &mut out);
    for (k, i, under) in listed {
        out.extend(under);
        out.push(k);
        if let Some(i) = i { going_after(i + 1, &mut old, &mut out); }
    }
    out
}
