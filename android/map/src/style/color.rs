// A color as the styles write it: #rgb, #rrggbb, with alpha or without, rgb(), hsl(), and the few names a style may use.
// Red, green, blue, alpha, 0..1, not premultiplied.
pub fn parse(s: &str) -> Option<[f32; 4]> {
    let s = s.trim().to_ascii_lowercase();
    if let Some(hex) = s.strip_prefix('#') { return from_hex(hex); }
    let gray = |v: f32| Some([v, v, v, 1.0]);
    match s.as_str() {
        "transparent" => return Some([0.0; 4]),
        "black" => return gray(0.0), "white" => return gray(1.0), "gray" | "grey" => return gray(128.0 / 255.0),
        "red" => return Some([1.0, 0.0, 0.0, 1.0]), "blue" => return Some([0.0, 0.0, 1.0, 1.0]),
        "yellow" => return Some([1.0, 1.0, 0.0, 1.0]), "green" => return Some([0.0, 128.0 / 255.0, 0.0, 1.0]),
        _ => {}
    }
    let (name, rest) = s.split_once('(')?;
    let parts: Vec<&str> = rest.strip_suffix(')')?.split([',', '/', ' ']).filter(|p| !p.is_empty()).collect();
    if !(3..=4).contains(&parts.len()) { return None; }
    // A number, or a percentage of the whole.
    let part = |i: usize, whole: f32| -> Option<f32> {
        let p = parts[i];
        let n: f32 = p.strip_suffix('%').unwrap_or(p).parse().ok()?;
        n.is_finite().then(|| (if p.ends_with('%') { n / 100.0 } else { n / whole }).clamp(0.0, 1.0))
    };
    let a = if parts.len() == 4 { part(3, 1.0)? } else { 1.0 };
    match name {
        "rgb" | "rgba" => Some([part(0, 255.0)?, part(1, 255.0)?, part(2, 255.0)?, a]),
        "hsl" | "hsla" => {
            let hue: f32 = parts[0].strip_suffix("deg").unwrap_or(parts[0]).parse().ok()?;
            if !hue.is_finite() || !parts[1].ends_with('%') || !parts[2].ends_with('%') { return None; }
            let (h, s, l) = (hue.rem_euclid(360.0), part(1, 1.0)?, part(2, 1.0)?);
            let f = |n: f32| { let k = (n + h / 30.0) % 12.0; l - s * l.min(1.0 - l) * (k - 3.0).min(9.0 - k).clamp(-1.0, 1.0) };
            Some([f(0.0), f(8.0), f(4.0), a])
        }
        _ => None,
    }
}

fn from_hex(h: &str) -> Option<[f32; 4]> {
    if !h.bytes().all(|b| b.is_ascii_hexdigit()) { return None; }
    let n = u32::from_str_radix(h, 16).ok()?;
    let short = |at: u32| (n >> at & 15) as f32 / 15.0;
    let long = |at: u32| (n >> at & 255) as f32 / 255.0;
    match h.len() {
        3 => Some([short(8), short(4), short(0), 1.0]),
        4 => Some([short(12), short(8), short(4), short(0)]),
        6 => Some([long(16), long(8), long(0), 1.0]),
        8 => Some([long(24), long(16), long(8), long(0)]),
        _ => None,
    }
}
