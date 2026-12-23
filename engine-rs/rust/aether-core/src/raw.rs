//! Same-exposure RAW burst: align tiles to a reference frame, merge with motion
//! rejection, then develop to sRGB with a local shadow lift. Alignment works on
//! 2x2 luminance cells, so shifts are always even and the CFA phase is kept.

use crate::color::Transfer;
use crate::lut::ImageError;
use rayon::prelude::*;

pub const MAX_FRAMES: usize = 8;
pub const MAX_PHOTOSITES: usize = 64_000_000;

/// Tile spacing in 2x2 cells (32 photosites).
const TILE: usize = 16;

/// One Bayer frame, tightly packed, 16 bits per photosite.
#[derive(Clone, Copy)]
pub struct RawFrame<'a> {
    pub width: usize,
    pub height: usize,
    pub data: &'a [u16],
}

/// Colour filter layout, numbered like Camera2's `COLOR_FILTER_ARRANGEMENT`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Cfa {
    Rggb,
    Grbg,
    Gbrg,
    Bggr,
}

impl Cfa {
    pub fn from_index(i: i32) -> Option<Self> {
        [Self::Rggb, Self::Grbg, Self::Gbrg, Self::Bggr]
            .get(usize::try_from(i).ok()?)
            .copied()
    }

    /// 0 red, 1 green on a red row, 2 green on a blue row, 3 blue.
    fn channel(self, x: usize, y: usize) -> usize {
        let p = (y & 1) * 2 + (x & 1);
        match self {
            Self::Rggb => [0, 1, 2, 3][p],
            Self::Grbg => [1, 0, 3, 2][p],
            Self::Gbrg => [2, 3, 0, 1][p],
            Self::Bggr => [3, 2, 1, 0][p],
        }
    }
}

/// Lens shading gains, `cols x rows` cells of [R, Gr, Gb, B].
pub struct ShadingMap<'a> {
    pub cols: usize,
    pub rows: usize,
    pub gains: &'a [f32],
}

pub struct RawMeta<'a> {
    pub cfa: Cfa,
    /// Black level per 2x2 position, in raw counts.
    pub black: [f32; 4],
    pub white: f32,
    /// White balance gains [R, Gr, Gb, B].
    pub wb: [f32; 4],
    /// Row-major camera RGB to linear sRGB.
    pub ccm: [f32; 9],
    /// Noise variance = `noise.0 * signal + noise.1`, signal in 0..1.
    pub noise: (f32, f32),
    pub shading: Option<ShadingMap<'a>>,
}

#[derive(Debug, PartialEq, Eq)]
pub enum MergeError {
    NoFrames,
    TooManyFrames,
    BadDimensions,
    BadReference,
    BadMeta,
}

#[derive(Clone)]
struct Gray {
    w: usize,
    h: usize,
    v: Vec<f32>,
}

impl Gray {
    fn cells(f: &RawFrame<'_>) -> Gray {
        let (w, h) = (f.width / 2, f.height / 2);
        let mut v = vec![0f32; w * h];
        v.par_chunks_mut(w).enumerate().for_each(|(y, row)| {
            for (x, out) in row.iter_mut().enumerate() {
                let i = y * 2 * f.width + x * 2;
                let sum = u32::from(f.data[i])
                    + u32::from(f.data[i + 1])
                    + u32::from(f.data[i + f.width])
                    + u32::from(f.data[i + f.width + 1]);
                *out = sum as f32 / 4.0;
            }
        });
        Gray { w, h, v }
    }

    fn half(&self) -> Gray {
        let (w, h) = ((self.w / 2).max(1), (self.h / 2).max(1));
        let mut v = vec![0f32; w * h];
        for y in 0..h {
            for x in 0..w {
                let (x1, y1) = ((x * 2 + 1).min(self.w - 1), (y * 2 + 1).min(self.h - 1));
                let row0 = y * 2 * self.w;
                let row1 = y1 * self.w;
                v[y * w + x] = (self.v[row0 + x * 2]
                    + self.v[row0 + x1]
                    + self.v[row1 + x * 2]
                    + self.v[row1 + x1])
                    / 4.0;
            }
        }
        Gray { w, h, v }
    }
}

/// Mean absolute difference of a tile shifted by (dx, dy), sampled sparsely.
fn cost(a: &Gray, b: &Gray, x0: usize, y0: usize, size: usize, dx: isize, dy: isize) -> f32 {
    let mut sum = 0.0;
    let mut n = 0u32;
    for y in (y0..(y0 + size).min(a.h)).step_by(2) {
        let by = (y as isize + dy).clamp(0, b.h as isize - 1) as usize;
        for x in (x0..(x0 + size).min(a.w)).step_by(2) {
            let bx = (x as isize + dx).clamp(0, b.w as isize - 1) as usize;
            sum += (a.v[y * a.w + x] - b.v[by * b.w + bx]).abs();
            n += 1;
        }
    }
    sum / n.max(1) as f32
}

/// Coarse-to-fine search. Returns one (dx, dy) in cells per tile of the finest level.
fn align(reference: &[Gray], other: &[Gray], tiles_x: usize, tiles_y: usize) -> Vec<(i16, i16)> {
    (0..tiles_x * tiles_y)
        .into_par_iter()
        .map(|t| {
            let (tx, ty) = (t % tiles_x, t / tiles_x);
            let (mut dx, mut dy) = (0isize, 0isize);
            for level in (0..reference.len()).rev() {
                let scale = 1usize << level;
                let (a, b) = (&reference[level], &other[level]);
                let size = (TILE * 2 / scale).max(8);
                let cx = (tx * TILE + TILE / 2) / scale;
                let cy = (ty * TILE + TILE / 2) / scale;
                let x0 = cx.saturating_sub(size / 2).min(a.w.saturating_sub(size));
                let y0 = cy.saturating_sub(size / 2).min(a.h.saturating_sub(size));
                if level + 1 < reference.len() {
                    dx *= 2;
                    dy *= 2;
                }
                let reach = if level + 1 == reference.len() { 4 } else { 1 };
                // Start from "no change" so flat tiles do not drift.
                let mut best = (cost(a, b, x0, y0, size, dx, dy), dx, dy);
                for oy in -reach..=reach {
                    for ox in -reach..=reach {
                        let c = cost(a, b, x0, y0, size, dx + ox, dy + oy);
                        if c < best.0 * 0.999 {
                            best = (c, dx + ox, dy + oy);
                        }
                    }
                }
                (dx, dy) = (best.1, best.2);
            }
            (dx as i16, dy as i16)
        })
        .collect()
}

fn check(frames: &[RawFrame<'_>], reference: usize) -> Result<(usize, usize), MergeError> {
    let first = frames.first().ok_or(MergeError::NoFrames)?;
    if frames.len() > MAX_FRAMES {
        return Err(MergeError::TooManyFrames);
    }
    if reference >= frames.len() {
        return Err(MergeError::BadReference);
    }
    let (w, h) = (first.width, first.height);
    let area = w.checked_mul(h).ok_or(MergeError::BadDimensions)?;
    let ok =
        w >= 64 && h >= 64 && w.is_multiple_of(2) && h.is_multiple_of(2) && area <= MAX_PHOTOSITES;
    if !ok
        || frames
            .iter()
            .any(|f| f.width != w || f.height != h || f.data.len() < area)
    {
        return Err(MergeError::BadDimensions);
    }
    Ok((w, h))
}

/// Merges into black-subtracted signal normalised to 0..1.
pub fn merge_burst(
    frames: &[RawFrame<'_>],
    reference: usize,
    meta: &RawMeta<'_>,
) -> Result<Vec<f32>, MergeError> {
    let (w, h) = check(frames, reference)?;
    let max_black = meta.black.iter().fold(0f32, |a, &b| a.max(b));
    let finite = meta
        .black
        .iter()
        .chain(meta.wb.iter())
        .chain(meta.ccm.iter())
        .all(|v| v.is_finite());
    if !finite || !meta.white.is_finite() || meta.white <= max_black + 1.0 {
        return Err(MergeError::BadMeta);
    }

    let pyramid = |f: &RawFrame<'_>| {
        let fine = Gray::cells(f);
        let mid = fine.half();
        let coarse = mid.half();
        [fine, mid, coarse]
    };
    let base = pyramid(&frames[reference]);
    let tiles_x = (w / 2).div_ceil(TILE);
    let tiles_y = (h / 2).div_ceil(TILE);
    let others: Vec<(RawFrame<'_>, Vec<(i16, i16)>)> = frames
        .iter()
        .enumerate()
        .filter(|(i, _)| *i != reference)
        .map(|(_, f)| (*f, align(&base, &pyramid(f), tiles_x, tiles_y)))
        .collect();

    let scale: [f32; 4] = std::array::from_fn(|i| 1.0 / (meta.white - meta.black[i]));
    let refdata = frames[reference].data;
    let (s, o) = (meta.noise.0.max(0.0), meta.noise.1.max(0.0));
    let span = (TILE * 2) as f32;
    let mut out = vec![0f32; w * h];
    out.par_chunks_mut(w).enumerate().for_each(|(y, row)| {
        let fy = (y as f32 + 0.5) / span - 0.5;
        let ty0 = (fy.floor().max(0.0) as usize).min(tiles_y - 1);
        let ty1 = (ty0 + 1).min(tiles_y - 1);
        let wy = (fy - ty0 as f32).clamp(0.0, 1.0);
        for (x, value) in row.iter_mut().enumerate() {
            let p = (y & 1) * 2 + (x & 1);
            let norm = |raw: u16| (f32::from(raw) - meta.black[p]) * scale[p];
            let here = norm(refdata[y * w + x]);
            // Twice the single-frame variance, because both samples are noisy.
            let sigma = (2.0 * (s * here.max(0.0) + o)).sqrt().max(1.5 * scale[p]);
            let fx = (x as f32 + 0.5) / span - 0.5;
            let tx0 = (fx.floor().max(0.0) as usize).min(tiles_x - 1);
            let tx1 = (tx0 + 1).min(tiles_x - 1);
            let wx = (fx - tx0 as f32).clamp(0.0, 1.0);
            let corners = [
                (tx0, ty0, (1.0 - wx) * (1.0 - wy)),
                (tx1, ty0, wx * (1.0 - wy)),
                (tx0, ty1, (1.0 - wx) * wy),
                (tx1, ty1, wx * wy),
            ];
            let mut sum = here;
            let mut total = 1.0;
            for (frame, vectors) in &others {
                for &(tx, ty, window) in &corners {
                    if window <= 0.0 {
                        continue;
                    }
                    let (dx, dy) = vectors[ty * tiles_x + tx];
                    let sx = x as isize + 2 * isize::from(dx);
                    let sy = y as isize + 2 * isize::from(dy);
                    if sx < 0 || sy < 0 || sx >= w as isize || sy >= h as isize {
                        continue;
                    }
                    let v = norm(frame.data[sy as usize * w + sx as usize]);
                    // Full weight inside 1.5 sigma, none beyond 3 sigma.
                    let keep = ((3.0 * sigma - (v - here).abs()) / (1.5 * sigma)).clamp(0.0, 1.0);
                    sum += v * keep * window;
                    total += keep * window;
                }
            }
            *value = (sum / total).clamp(0.0, 1.0);
        }
    });
    Ok(out)
}

fn shade(map: &ShadingMap<'_>, channel: usize, u: f32, v: f32) -> f32 {
    let x = u * (map.cols - 1) as f32;
    let y = v * (map.rows - 1) as f32;
    let (x0, y0) = (x as usize, y as usize);
    let (x1, y1) = ((x0 + 1).min(map.cols - 1), (y0 + 1).min(map.rows - 1));
    let (tx, ty) = (x - x0 as f32, y - y0 as f32);
    let at = |x: usize, y: usize| map.gains[(y * map.cols + x) * 4 + channel];
    let top = at(x0, y0) + (at(x1, y0) - at(x0, y0)) * tx;
    let bottom = at(x0, y1) + (at(x1, y1) - at(x0, y1)) * tx;
    top + (bottom - top) * ty
}

/// Gain for a neighbourhood of the given linear luminance: lifts shadows by up
/// to 1.8x and leaves mid-tones and highlights alone.
pub fn shadow_gain(local: f32) -> f32 {
    let t = (local / 0.18).clamp(0.0, 1.0);
    1.0 + 0.8 * (1.0 - t * t * (3.0 - 2.0 * t))
}

/// Soft shoulder, identity below 0.75.
fn shoulder(v: f32) -> f32 {
    if v <= 0.75 {
        v
    } else {
        0.75 + 0.25 * (1.0 - (-(v - 0.75) / 0.25).exp())
    }
}

/// Demosaics a merged Bayer plane into an RGBA8888 buffer.
pub fn develop(
    bayer: &[f32],
    width: usize,
    height: usize,
    meta: &RawMeta<'_>,
    out: &mut [u8],
    stride: usize,
) -> Result<(), ImageError> {
    if width < 4
        || height < 4
        || !width.is_multiple_of(2)
        || !height.is_multiple_of(2)
        || stride < width * 4
    {
        return Err(ImageError::BadDimensions);
    }
    if bayer.len() < width * height || out.len() < stride * (height - 1) + width * 4 {
        return Err(ImageError::BufferTooSmall);
    }
    if let Some(m) = &meta.shading {
        if m.cols < 2 || m.rows < 2 || m.gains.len() < m.cols * m.rows * 4 {
            return Err(ImageError::BufferTooSmall);
        }
    }

    // Shading and white balance first, so the demosaic sees neutral greys.
    let mut plane = vec![0f32; width * height];
    plane
        .par_chunks_mut(width)
        .enumerate()
        .for_each(|(y, row)| {
            for (x, v) in row.iter_mut().enumerate() {
                let c = meta.cfa.channel(x, y);
                let lens = meta.shading.as_ref().map_or(1.0, |m| {
                    shade(
                        m,
                        c,
                        x as f32 / (width - 1) as f32,
                        y as f32 / (height - 1) as f32,
                    )
                });
                // Clipping here keeps blown highlights white instead of pink.
                *v = (bayer[y * width + x] * lens * meta.wb[c]).min(1.0);
            }
        });

    // Local luminance on a coarse grid for the shadow lift.
    let cell = (width.max(height) / 48).max(2) & !1;
    let cell = cell.max(2);
    let (gw, gh) = (width.div_ceil(cell), height.div_ceil(cell));
    let mut grid = vec![0f32; gw * gh];
    for (gy, row) in grid.chunks_mut(gw).enumerate() {
        for (gx, g) in row.iter_mut().enumerate() {
            let mut sum = 0.0;
            let mut n = 0.0;
            for y in gy * cell..((gy + 1) * cell).min(height) {
                for x in gx * cell..((gx + 1) * cell).min(width) {
                    sum += plane[y * width + x];
                    n += 1.0;
                }
            }
            *g = sum / n;
        }
    }
    let smooth: Vec<f32> = (0..gw * gh)
        .map(|i| {
            let (x, y) = ((i % gw) as isize, (i / gw) as isize);
            let mut sum = 0.0;
            for dy in -1..=1 {
                for dx in -1..=1 {
                    let sx = (x + dx).clamp(0, gw as isize - 1) as usize;
                    let sy = (y + dy).clamp(0, gh as isize - 1) as usize;
                    sum += grid[sy * gw + sx];
                }
            }
            sum / 9.0
        })
        .collect();

    let transfer = Transfer::default();
    let m = meta.ccm;
    out.par_chunks_mut(stride)
        .take(height)
        .enumerate()
        .for_each(|(y, row)| {
            // Mirror at the borders in steps of two to keep the CFA phase.
            let at = |x: isize, y: isize| {
                let fold = |v: isize, len: usize| {
                    let len = len as isize;
                    if v < 0 {
                        v + 2
                    } else if v >= len {
                        v - 2
                    } else {
                        v
                    }
                };
                plane[fold(y, height) as usize * width + fold(x, width) as usize]
            };
            let gy = ((y as f32 + 0.5) / cell as f32 - 0.5).clamp(0.0, (gh - 1) as f32);
            let (gy0, fy) = (gy as usize, gy.fract());
            let gy1 = (gy0 + 1).min(gh - 1);
            for x in 0..width {
                let (xi, yi) = (x as isize, y as isize);
                let c = at(xi, yi);
                let cross = at(xi - 1, yi) + at(xi + 1, yi) + at(xi, yi - 1) + at(xi, yi + 1);
                let far_h = at(xi - 2, yi) + at(xi + 2, yi);
                let far_v = at(xi, yi - 2) + at(xi, yi + 2);
                let diag = at(xi - 1, yi - 1)
                    + at(xi + 1, yi - 1)
                    + at(xi - 1, yi + 1)
                    + at(xi + 1, yi + 1);
                // Malvar-He-Cutler gradient-corrected interpolation.
                let green = (4.0 * c + 2.0 * cross - far_h - far_v) / 8.0;
                let opposite = (6.0 * c + 2.0 * diag - 1.5 * (far_h + far_v)) / 8.0;
                let along_row = (5.0 * c + 4.0 * (at(xi - 1, yi) + at(xi + 1, yi)) - far_h
                    + 0.5 * far_v
                    - diag)
                    / 8.0;
                let along_col = (5.0 * c + 4.0 * (at(xi, yi - 1) + at(xi, yi + 1)) - far_v
                    + 0.5 * far_h
                    - diag)
                    / 8.0;
                let rgb = match meta.cfa.channel(x, y) {
                    0 => [c, green, opposite],
                    1 => [along_row, c, along_col],
                    2 => [along_col, c, along_row],
                    _ => [opposite, green, c],
                }
                .map(|v| v.clamp(0.0, 1.0));

                let gx = ((x as f32 + 0.5) / cell as f32 - 0.5).clamp(0.0, (gw - 1) as f32);
                let (gx0, fx) = (gx as usize, gx.fract());
                let gx1 = (gx0 + 1).min(gw - 1);
                let top = smooth[gy0 * gw + gx0] * (1.0 - fx) + smooth[gy0 * gw + gx1] * fx;
                let bottom = smooth[gy1 * gw + gx0] * (1.0 - fx) + smooth[gy1 * gw + gx1] * fx;
                let gain = shadow_gain(top + (bottom - top) * fy);

                let px = &mut row[x * 4..x * 4 + 4];
                for i in 0..3 {
                    let v = m[i * 3] * rgb[0] + m[i * 3 + 1] * rgb[1] + m[i * 3 + 2] * rgb[2];
                    px[i] = transfer.encode(shoulder(v.max(0.0) * gain));
                }
                px[3] = 255;
            }
        });
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const W: usize = 256;
    const H: usize = 192;

    fn meta() -> RawMeta<'static> {
        RawMeta {
            cfa: Cfa::Rggb,
            black: [64.0; 4],
            white: 1023.0,
            wb: [1.0; 4],
            ccm: [1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0],
            noise: (4e-4, 4e-6),
            shading: None,
        }
    }

    struct Rng(u64);
    impl Rng {
        fn gauss(&mut self) -> f32 {
            let mut sum = 0.0;
            for _ in 0..12 {
                self.0 ^= self.0 << 13;
                self.0 ^= self.0 >> 7;
                self.0 ^= self.0 << 17;
                sum += (self.0 >> 40) as f32 / (1u32 << 24) as f32;
            }
            sum - 6.0
        }
    }

    /// Smooth texture with detail at several scales, in 0..1.
    fn scene(x: isize, y: isize) -> f32 {
        let (x, y) = (x as f32, y as f32);
        0.4 + 0.15 * (x * 0.13).sin() * (y * 0.11).cos() + 0.1 * (x * 0.041 + y * 0.057).sin()
    }

    fn frame(shift: (isize, isize), rng: &mut Rng, noise: f32) -> Vec<u16> {
        let mut v = Vec::with_capacity(W * H);
        for y in 0..H as isize {
            for x in 0..W as isize {
                let s = scene(x - shift.0, y - shift.1) + rng.gauss() * noise;
                v.push((64.0 + s * 959.0).clamp(0.0, 1023.0).round() as u16);
            }
        }
        v
    }

    fn rmse(img: &[f32]) -> f32 {
        let mut sum = 0.0;
        let mut n = 0.0;
        for y in 16..H - 16 {
            for x in 16..W - 16 {
                sum += (img[y * W + x] - scene(x as isize, y as isize)).powi(2);
                n += 1.0;
            }
        }
        (sum / n).sqrt()
    }

    fn merge(data: &[Vec<u16>]) -> Vec<f32> {
        let frames: Vec<_> = data
            .iter()
            .map(|d| RawFrame {
                width: W,
                height: H,
                data: d,
            })
            .collect();
        merge_burst(&frames, 0, &meta()).unwrap()
    }

    #[test]
    fn shifted_burst_is_cleaner_than_one_frame() {
        let mut rng = Rng(7);
        let shifts = [(0, 0), (4, 2), (-6, 4), (2, -8), (8, 8), (-4, -2)];
        let data: Vec<_> = shifts.iter().map(|&s| frame(s, &mut rng, 0.02)).collect();
        let single = rmse(&merge(&data[..1]));
        let six = rmse(&merge(&data));
        assert!(six < single * 0.65, "single {single}, merged {six}");
    }

    #[test]
    fn moving_object_does_not_ghost() {
        let mut rng = Rng(11);
        let mut data: Vec<_> = (0..4).map(|_| frame((0, 0), &mut rng, 0.005)).collect();
        // A bright square that appears only in the later frames.
        for d in data.iter_mut().skip(1) {
            for y in 80..104 {
                for x in 100..124 {
                    d[y * W + x] = 1000;
                }
            }
        }
        let out = merge(&data);
        let i = 92 * W + 112;
        assert!((out[i] - scene(112, 92)).abs() < 0.04, "ghost: {}", out[i]);
    }

    #[test]
    fn flat_grey_develops_neutral_under_every_cfa() {
        for index in 0..4 {
            let mut m = meta();
            m.cfa = Cfa::from_index(index).unwrap();
            m.wb = [2.0, 1.0, 1.0, 1.6];
            // Raw response of a grey card: each channel divided by its gain.
            let bayer: Vec<f32> = (0..W * H)
                .map(|i| 0.4 / m.wb[m.cfa.channel(i % W, i / W)])
                .collect();
            let mut out = vec![0u8; W * H * 4];
            develop(&bayer, W, H, &m, &mut out, W * 4).unwrap();
            for px in out.chunks_exact(4) {
                assert!(
                    px[0].abs_diff(px[1]) <= 1 && px[1].abs_diff(px[2]) <= 1,
                    "{px:?}"
                );
                assert!(px[0].abs_diff(170) <= 2, "{px:?}");
            }
        }
    }

    #[test]
    fn shadows_lift_and_midtones_hold() {
        assert!(shadow_gain(0.01) > 1.7);
        assert_eq!(shadow_gain(0.18), 1.0);
        assert_eq!(shadow_gain(0.9), 1.0);
        // The lifted curve must stay monotonic, or tones would invert.
        let mut last = 0.0;
        for i in 0..1000 {
            let v = i as f32 / 1000.0;
            let out = v * shadow_gain(v);
            assert!(out >= last, "inversion at {v}");
            last = out;
        }
    }

    #[test]
    fn invalid_bursts_are_rejected() {
        let d = vec![0u16; 64 * 64];
        let f = RawFrame {
            width: 64,
            height: 64,
            data: &d,
        };
        assert_eq!(
            merge_burst(&[], 0, &meta()).unwrap_err(),
            MergeError::NoFrames
        );
        assert_eq!(
            merge_burst(&[f; 9], 0, &meta()).unwrap_err(),
            MergeError::TooManyFrames
        );
        assert_eq!(
            merge_burst(&[f], 1, &meta()).unwrap_err(),
            MergeError::BadReference
        );
        let mut m = meta();
        m.white = 10.0;
        assert_eq!(merge_burst(&[f], 0, &m).unwrap_err(), MergeError::BadMeta);
    }
}
