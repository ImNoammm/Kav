// How a kind of name looks: its size, colors and opacity, which change with the zoom.
use crate::style::expr::{Cx, Expr, Out};
use crate::style::Layer;
use crate::mvt;

// The style's own expressions with all that a feature says filled in, so they ask for the zoom alone. None: the style says nothing.
#[derive(Clone, Debug, PartialEq)]
pub struct Rules { of: [Option<Expr>; 10] }

const NAMES: [(&str, bool); 10] = [
    ("text-size", false), ("text-color", true), ("text-halo-color", true), ("text-halo-width", true), ("text-halo-blur", true), ("text-opacity", true),
    ("text-padding", false), ("icon-size", false), ("icon-opacity", true), ("icon-padding", false),
];

// At one zoom. Lengths in dp, colors premultiplied; a size of icon is times the picture's own.
#[derive(Copy, Clone, Debug, PartialEq)]
pub struct Look {
    pub size: f32, pub ink: [f32; 4], pub halo: [f32; 4], pub halo_width: f32, pub halo_blur: f32, pub opacity: f32, pub pad: f32,
    pub icon_size: f32, pub icon_opacity: f32, pub icon_pad: f32,
}

impl Rules {
    pub fn new(style: &Layer, layer: &mvt::Layer, feature: &mvt::Feature) -> Rules {
        Rules { of: NAMES.map(|(name, paint)| (if paint { &style.paint } else { &style.layout }).get(name).map(|e| e.reduce(layer, feature))) }
    }

    pub fn at(&self, zoom: f32) -> Look {
        let cx = Cx { zoom, feature: None };
        let num = |i: usize, or: f32| match self.of[i].as_ref().map(|e: &Expr| e.eval(&cx)) { Some(Out::Num(n)) if n.is_finite() => n as f32, _ => or };
        let color = |i: usize, or: [f32; 4]| {
            let [r, g, b, a] = self.of[i].as_ref().and_then(|e| e.eval(&cx).color()).unwrap_or(or);
            [r * a, g * a, b * a, a]
        };
        Look {
            size: num(0, 16.0).clamp(0.0, 200.0), ink: color(1, [0.0, 0.0, 0.0, 1.0]), halo: color(2, [0.0; 4]), halo_width: num(3, 0.0), halo_blur: num(4, 0.0),
            opacity: num(5, 1.0).clamp(0.0, 1.0), pad: num(6, 2.0), icon_size: num(7, 1.0), icon_opacity: num(8, 1.0).clamp(0.0, 1.0), icon_pad: num(9, 2.0),
        }
    }
}
