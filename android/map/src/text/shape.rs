// A name turned into letters with places: Arabic letters joined, right-to-left and left-to-right put in the order they are
// seen in (the Unicode rules), long names broken into lines as MapLibre breaks them.

use super::glyphs::{FontId, GlyphId, Letters, EM, ROOM};
use unicode_bidi::{bidi_class, BidiClass, BidiInfo};

// What a style layer asks of its names. Lengths in ems.
#[derive(Copy, Clone, Debug)]
pub struct Shape {
    pub spacing: f32,
    // Lines longer than this are broken; f32::INFINITY along a road.
    pub max_width: f32,
    // Where on the name its place is: 0 left or top, 0.5 the middle, 1 right or bottom.
    pub anchor: [f32; 2],
    // Its lines among themselves: 0 left, 0.5 centered, 1 right.
    pub justify: f32,
    pub line: f32,
    // Moved from its place by this much: right and down.
    pub offset: [f32; 2],
}

// A letter's box in the name, in glyph pixels (EM to an em), from the name's own place.
#[derive(Copy, Clone, Debug, PartialEq)]
pub struct Letter {
    pub id: GlyphId,
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
    // How much shorter its line is than the longest.
    pub free: f32,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Shaped {
    pub letters: Vec<Letter>,
    // The room it takes, left, top, right, bottom.
    pub bounds: [f32; 4],
}

// From a line's middle to where its letters' tops are measured from.
const TOP: f32 = -17.0;

// A name's parts, each in its font: a place abroad has its own language under ours in a lighter one.
pub fn shape(letters: &Letters, parts: &[(String, FontId)], how: &Shape) -> Option<Shaped> {
    let mut text = String::new();
    // Where each part ends in the text.
    let mut fonts: Fonts = Vec::new();
    for (part, font) in parts {
        text.push_str(&join_arabic(part));
        fonts.push((text.len(), *font));
    }
    if how.max_width == f32::INFINITY {
        // A name in two languages is one line along a road.
        text = text.replace('\n', " ");
    }
    let blank = text.len() - text.trim_start().len();
    text = text.trim().to_string();
    fonts.iter_mut().for_each(|f| f.0 = f.0.saturating_sub(blank));
    if text.is_empty() {
        return None;
    }
    // Letters that join have no room between them.
    let how = &Shape { spacing: if text.chars().any(|c| matches!(c as u32, 0x600..=0x6FF | 0xFB50..=0xFEFC)) { 0.0 } else { how.spacing }, ..*how };
    let bidi = BidiInfo::new(&text, None);
    let mut lines: Vec<(Vec<(char, FontId)>, f32)> = Vec::new();
    for line in break_lines(letters, &text, &fonts, how) {
        let line = line.start..line.start + text[line].trim_end().len();
        let Some(para) = bidi.paragraphs.iter().find(|p| p.range.contains(&line.start)) else { continue };
        let mut seen = Vec::new();
        let (levels, runs) = bidi.visual_runs(para, line);
        for run in runs {
            if levels[run.start].is_rtl() {
                push_reversed(&mut seen, &text, run, &fonts);
            } else {
                seen.extend(text[run.clone()].char_indices().map(|(i, ch)| (ch, font_at(&fonts, run.start + i))));
            }
        }
        while seen.last().is_some_and(|l| l.0.is_whitespace()) {
            seen.pop();
        }
        let blank = seen.iter().take_while(|l| l.0.is_whitespace()).count();
        seen.drain(..blank);
        let wide = width(letters, &seen, how);
        lines.push((seen, wide));
    }
    let widest = lines.iter().map(|l| l.1).fold(0.0, f32::max);
    let (count, tall) = (lines.len() as f32, how.line * EM);
    let [ox, oy] = how.offset.map(|o| o * EM);
    let left = -widest * how.anchor[0] + ox;
    let mut out = Shaped { letters: Vec::new(), bounds: [left, oy - how.anchor[1] * count * tall, left + widest, oy + (1.0 - how.anchor[1]) * count * tall] };
    for (i, (line, wide)) in lines.iter().enumerate() {
        let mut x = left + (widest - wide) * how.justify;
        let y = oy + TOP + (i as f32 - how.anchor[1] * count + 0.5) * tall;
        // The letter the next marks sit on: its middle, and how high the marks on it reach already.
        let (mut middle, mut reached) = (x, f32::INFINITY);
        for &(ch, font) in line {
            let Some((id, g)) = letters.glyph(font, ch) else { continue };
            let mark = is_mark(ch);
            if !mark {
                (middle, reached) = (x + g.advance / 2.0, f32::INFINITY);
            }
            if !g.field.is_empty() {
                let mut top = y - g.top as f32;
                // The files say nothing of where on a letter a mark goes: over or under its middle, a second one over the first.
                if mark && top < y + 9.0 {
                    top = top.min(reached - g.h as f32 - 1.0);
                    reached = top;
                }
                out.letters.push(Letter {
                    id,
                    x: if mark { middle - g.w as f32 / 2.0 } else { x + g.left as f32 } - ROOM as f32,
                    y: top - ROOM as f32,
                    w: (g.w as i32 + 2 * ROOM) as f32,
                    h: (g.h as i32 + 2 * ROOM) as f32,
                    free: widest - wide,
                });
            }
            if !mark {
                x += g.advance + how.spacing * EM;
            }
        }
    }
    (!out.letters.is_empty()).then_some(out)
}

// Up to which byte of a text each font is.
type Fonts = Vec<(usize, FontId)>;

fn font_at(fonts: &Fonts, at: usize) -> FontId {
    fonts.iter().find(|f| at < f.0).map_or(0, |f| f.1)
}

fn width(letters: &Letters, line: &[(char, FontId)], how: &Shape) -> f32 {
    let mut w = 0.0;
    for &(ch, font) in line.iter().filter(|l| !is_mark(l.0)) {
        w += letters.glyph(font, ch).map_or(0.0, |(_, g)| g.advance + how.spacing * EM);
    }
    (w - how.spacing * EM).max(0.0)
}

// A mark that sits on the letter before it (Hebrew points, Arabic vowels, accents).
fn is_mark(ch: char) -> bool {
    bidi_class(ch) == BidiClass::NSM
}

// A right-to-left run as it's seen from the left: last letter first, each still followed by its own marks, brackets turned.
fn push_reversed(out: &mut Vec<(char, FontId)>, text: &str, run: std::ops::Range<usize>, fonts: &Fonts) {
    let (start, run) = (run.start, &text[run]);
    let mut end = run.len();
    for (at, ch) in run.char_indices().rev() {
        if is_mark(ch) && at > 0 {
            continue;
        }
        let mut whole = run[at..end].chars();
        let font = font_at(fonts, start + at);
        out.extend(whole.next().map(|c| (mirrored(c), font)));
        out.extend(whole.map(|c| (c, font)));
        end = at;
    }
}

fn mirrored(ch: char) -> char {
    match ch {
        '(' => ')', ')' => '(', '[' => ']', ']' => '[', '{' => '}', '}' => '{', '<' => '>', '>' => '<', '«' => '»', '»' => '«', c => c,
    }
}

// Where a name is broken so its lines come out about as long as each other: MapLibre's way, a line's cost the square of how far it is
// from the length they'd all have, and a newline always taken. Lines are measured without their spaces, that length with them.
fn break_lines(letters: &Letters, text: &str, fonts: &Fonts, how: &Shape) -> Vec<std::ops::Range<usize>> {
    let max = how.max_width * EM;
    if max.is_infinite() {
        return vec![0..text.len()];
    }
    let one = |(at, ch): (usize, char)| if is_mark(ch) { 0.0 } else { letters.glyph(font_at(fonts, at), ch).map_or(0.0, |(_, g)| g.advance + how.spacing * EM) };
    let total: f32 = text.char_indices().map(one).sum();
    let target = total / (total / max).ceil().max(1.0);
    // Each place a line can end at: byte, how far along, the best break before it, and what that costs.
    let mut breaks: Vec<(usize, f32, Option<usize>, f32)> = Vec::new();
    let best = |breaks: &[(usize, f32, Option<usize>, f32)], x: f32, extra: f32, last: bool| {
        let cost = |from: f32| {
            let off = (x - from - target).powi(2);
            if !last { off + extra } else if x - from < target { off / 2.0 } else { off * 2.0 }
        };
        let mut best = (None, cost(0.0));
        for (i, b) in breaks.iter().enumerate() {
            let c = cost(b.1) + b.3;
            if c <= best.1 {
                best = (Some(i), c);
            }
        }
        best
    };
    let mut x = 0.0;
    let mut chars = text.char_indices().peekable();
    while let Some((at, ch)) = chars.next() {
        if !ch.is_whitespace() {
            x += one((at, ch));
        }
        let Some(&(next, after)) = chars.peek() else { break };
        let ends = matches!(ch, '\n' | ' ' | '&' | ')' | '+' | '-' | '/' | '\u{ad}' | '\u{b7}' | '\u{5be}' | '\u{200b}' | '\u{2010}' | '\u{2013}');
        if ends || after == '(' {
            // Never a bracket alone at a line's end or start, if there's another way.
            let extra = if ch == '\n' { -1e8 } else { ((ch == '(') as u8 as f32 + (after == ')') as u8 as f32).powi(2) * 2500.0 };
            let (from, cost) = best(&breaks, x, extra, false);
            breaks.push((next, x, from, cost));
        }
    }
    let mut ends = vec![text.len()];
    let mut from = best(&breaks, x, 0.0, true).0;
    while let Some(i) = from {
        ends.push(breaks[i].0);
        from = breaks[i].2;
    }
    ends.push(0);
    ends.reverse();
    ends.windows(2).filter(|w| w[0] < w[1]).map(|w| w[0]..w[1]).collect()
}

// The Arabic letters that join, the shape each has alone (the ones it has at a word's end, start and middle follow it), and
// whether it joins the letter after it.
const ARABIC: [(u32, u32, bool); 42] = [
    (0x621, 0xFE80, false), (0x622, 0xFE81, false), (0x623, 0xFE83, false), (0x624, 0xFE85, false), (0x625, 0xFE87, false),
    (0x626, 0xFE89, true), (0x627, 0xFE8D, false), (0x628, 0xFE8F, true), (0x629, 0xFE93, false), (0x62A, 0xFE95, true),
    (0x62B, 0xFE99, true), (0x62C, 0xFE9D, true), (0x62D, 0xFEA1, true), (0x62E, 0xFEA5, true), (0x62F, 0xFEA9, false),
    (0x630, 0xFEAB, false), (0x631, 0xFEAD, false), (0x632, 0xFEAF, false), (0x633, 0xFEB1, true), (0x634, 0xFEB5, true),
    (0x635, 0xFEB9, true), (0x636, 0xFEBD, true), (0x637, 0xFEC1, true), (0x638, 0xFEC5, true), (0x639, 0xFEC9, true),
    (0x63A, 0xFECD, true), (0x641, 0xFED1, true), (0x642, 0xFED5, true), (0x643, 0xFED9, true), (0x644, 0xFEDD, true),
    (0x645, 0xFEE1, true), (0x646, 0xFEE5, true), (0x647, 0xFEE9, true), (0x648, 0xFEED, false), (0x649, 0xFEEF, false),
    (0x64A, 0xFEF1, true), (0x67E, 0xFB56, true), (0x686, 0xFB7A, true), (0x698, 0xFB8A, false), (0x6A9, 0xFB8E, true),
    (0x6AF, 0xFB92, true), (0x6CC, 0xFBFC, true),
];

const HAMZA: u32 = 0x621;
const LAM: u32 = 0x644;
const TATWEEL: u32 = 0x640;

fn arabic(ch: char) -> Option<(u32, bool)> {
    let c = ch as u32;
    ARABIC.binary_search_by_key(&c, |a| a.0).ok().map(|i| (ARABIC[i].1, ARABIC[i].2))
}

// Arabic letters as they're written in a word: joined to the ones beside them, lam and alef as one. The glyph files have these
// shapes as letters of their own.
fn join_arabic(text: &str) -> String {
    if !text.chars().any(|c| arabic(c).is_some()) {
        return text.to_string();
    }
    let chars: Vec<char> = text.chars().collect();
    let joins_next = |i: usize| chars[i] as u32 == TATWEEL || arabic(chars[i]).is_some_and(|a| a.1);
    let joins_before = |i: usize| chars[i] as u32 == TATWEEL || (chars[i] as u32 != HAMZA && arabic(chars[i]).is_some());
    let mut out = String::with_capacity(text.len());
    // Whether the last letter reaches out to this one.
    let mut reached = false;
    let mut i = 0;
    while i < chars.len() {
        let ch = chars[i];
        if is_mark(ch) {
            out.push(ch);
            i += 1;
            continue;
        }
        let next = (i + 1..chars.len()).find(|&j| !is_mark(chars[j]));
        let Some((alone, joins)) = arabic(ch) else {
            reached = ch as u32 == TATWEEL;
            out.push(ch);
            i += 1;
            continue;
        };
        let end = reached && joins_before(i);
        let alef = next.and_then(|j| Some((j, match chars[j] as u32 { 0x622 => 0xFEF5, 0x623 => 0xFEF7, 0x625 => 0xFEF9, 0x627 => 0xFEFB, _ => return None })));
        if let (LAM, Some((j, one))) = (ch as u32, alef) {
            out.extend(char::from_u32(one + end as u32));
            out.extend(&chars[i + 1..j]);
            reached = false;
            i = j + 1;
            continue;
        }
        let start = joins && next.is_some_and(joins_before);
        out.extend(char::from_u32(alone + match (end, start) { (false, false) => 0, (true, false) => 1, (false, true) => 2, (true, true) => 3 }));
        reached = joins_next(i);
        i += 1;
    }
    out
}
