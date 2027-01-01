// Mercator: the whole world as 0..1 each way, y down.
use std::f64::consts::PI;

pub fn x(lon: f64) -> f64 { (lon + 180.0) / 360.0 }
pub fn y(lat: f64) -> f64 { (1.0 - lat.to_radians().tan().asinh() / PI) / 2.0 }
pub fn lon(x: f64) -> f64 { x * 360.0 - 180.0 }
pub fn lat(y: f64) -> f64 { (PI * (1.0 - 2.0 * y)).sinh().atan().to_degrees() }
