// Where an archive's bytes come from, and unzipping them.
pub mod online;

use crate::pmtiles::{broken, Piece};
use std::fs::File;
use std::io;
use std::os::unix::fs::FileExt;

// A piece of a file, whole; less only where the file ends. Read and not mapped into memory: a file that is deleted or cut while it is
// open gives an error then, and a mapped one kills the app.
pub(crate) fn read_at(file: &File, piece: Piece) -> io::Result<Vec<u8>> {
    let mut out = vec![0; piece.len as usize];
    let mut have = 0;
    while have < out.len() {
        match file.read_at(&mut out[have..], piece.at.saturating_add(have as u64)) {
            Ok(0) => break,
            Ok(n) => have += n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
            Err(e) => return Err(e),
        }
    }
    out.truncate(have);
    Ok(out)
}

// Unzips a gzip file, straight into one buffer, and checks its sum. most: how large it may get.
pub fn gunzip(data: &[u8], most: usize) -> io::Result<Vec<u8>> {
    use std::io::Read;
    // Its last four bytes say how large it gets. They are only a hint: 1032 times is the most the format can do.
    let hint = data.last_chunk::<4>().map_or(0, |b| u32::from_le_bytes(*b) as usize).min(most).min(data.len().saturating_mul(1032));
    let mut out = Vec::with_capacity(hint + 1);
    flate2::bufread::GzDecoder::new(data).take(most as u64 + 1).read_to_end(&mut out).map_err(|e| broken(format!("not whole: {e}")))?;
    if out.len() > most { return Err(broken("larger than a tile can be")); }
    Ok(out)
}
