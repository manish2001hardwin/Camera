//! Synthetic aperture. A low-resolution person mask is snapped to image edges
//! with a guided filter, then the background is blurred with a disc kernel in
//! linear light, excluding foreground pixels so they cannot bleed outwards.

use crate::color::Transfer;
use crate::lut::ImageError;
use rayon::prelude::*;

pub const MIN_F: f32 = 1.4;
pub const MAX_F: f32 = 8.0;

/// Person confidence, 0 (background) to 255 (person), covering the whole image.
pub struct Mask<'a> {
    pub width: usize,
    pub height: usize,
    pub data: &'a [u8],
}

/// Longest side of the buffer the guided filter is solved on.
const GUIDE_SIDE: usize = 640;
/// Largest disc radius actually convolved; bigger blurs work on a smaller copy.
const MAX_KERNEL: f32 = 14.0;

struct Plane {
    w: usize,
    h: usize,
    v: Vec<f32>,
}

impl Plane {
    fn sample(&self, x: f32, y: f32) -> f32 {
        let (x0, x1, tx) = axis(x, self.w);
        let (y0, y1, ty) = axis(y, self.h);
        let at = |x, y| self.v[y * self.w + x];
        let top = at(x0, y0) + (at(x1, y0) - at(x0, y0)) * tx;
        let bottom = at(x0, y1) + (at(x1, y1) - at(x0, y1)) * tx;
        top + (bottom - top) * ty
    }
}

/// Neighbouring indices and weight for a continuous pixel coordinate.
fn axis(p: f32, len: usize) -> (usize, usize, f32) {
    let p = p.clamp(0.0, (len - 1) as f32);
    let i = p as usize;
    (i, (i + 1).min(len - 1), p - i as f32)
}

/// Mean over a (2r+1)² window, clamped at the borders.
fn box_mean(src: &Plane, r: usize) -> Plane {
    let (w, h) = (src.w, src.h);
    let pass = |input: &[f32], w: usize, h: usize| {
        let mut out = vec![0f32; w * h];
        for y in 0..h {
            let row = &input[y * w..(y + 1) * w];
            let mut prefix = vec![0f64; w + 1];
            for x in 0..w {
                prefix[x + 1] = prefix[x] + f64::from(row[x]);
            }
            for x in 0..w {
                let a = x.saturating_sub(r);
                let b = (x + r + 1).min(w);
                // Written transposed, so the second pass filters columns.
                out[x * h + y] = ((prefix[b] - prefix[a]) / (b - a) as f64) as f32;
            }
        }
        out
    };
    let once = pass(&src.v, w, h);
    Plane {
        w,
        h,
        v: pass(&once, h, w),
    }
}

/// Guided filter coefficients: alpha = a * luma + b.
fn guided(guide: &Plane, mask: &Plane, r: usize, eps: f32) -> (Plane, Plane) {
    let like = |v: Vec<f32>| Plane {
        w: guide.w,
        h: guide.h,
        v,
    };
    let product = |a: &Plane, b: &Plane| like(a.v.iter().zip(&b.v).map(|(x, y)| x * y).collect());
    let mean_i = box_mean(guide, r);
    let mean_p = box_mean(mask, r);
    let mean_ip = box_mean(&product(guide, mask), r);
    let mean_ii = box_mean(&product(guide, guide), r);
    let n = guide.v.len();
    let mut a = vec![0f32; n];
    let mut b = vec![0f32; n];
    for i in 0..n {
        let var = mean_ii.v[i] - mean_i.v[i] * mean_i.v[i];
        let cov = mean_ip.v[i] - mean_i.v[i] * mean_p.v[i];
        a[i] = cov / (var.max(0.0) + eps);
        b[i] = mean_p.v[i] - a[i] * mean_i.v[i];
    }
    (box_mean(&like(a), r), box_mean(&like(b), r))
}

fn luma(px: &[u8]) -> f32 {
    (0.2126 * f32::from(px[0]) + 0.7152 * f32::from(px[1]) + 0.0722 * f32::from(px[2])) / 255.0
}

/// Disc radius in source pixels for a simulated f-number.
pub fn blur_radius(f_number: f32, long_side: usize) -> f32 {
    let f = f_number.clamp(MIN_F, MAX_F);
    // 2.4% of the long side at f/1.4, falling to zero at f/8.
    let strength = (1.0 / f - 1.0 / MAX_F) / (1.0 / MIN_F - 1.0 / MAX_F);
    0.024 * long_side as f32 * strength
}

/// Blurs the background of an RGBA8888 image in place. `stride` is in bytes.
pub fn apply_bokeh(
    pixels: &mut [u8],
    width: usize,
    height: usize,
    stride: usize,
    mask: &Mask<'_>,
    f_number: f32,
) -> Result<(), ImageError> {
    let row_bytes = width.checked_mul(4).ok_or(ImageError::BadDimensions)?;
    if width == 0 || height == 0 || stride < row_bytes || mask.width == 0 || mask.height == 0 {
        return Err(ImageError::BadDimensions);
    }
    let needed = stride
        .checked_mul(height - 1)
        .and_then(|n| n.checked_add(row_bytes))
        .ok_or(ImageError::BadDimensions)?;
    let mask_len = mask.width.checked_mul(mask.height);
    if pixels.len() < needed || mask_len.is_none_or(|n| mask.data.len() < n) {
        return Err(ImageError::BufferTooSmall);
    }
    if !f_number.is_finite() {
        return Err(ImageError::BadDimensions);
    }
    let long = width.max(height);
    let radius = blur_radius(f_number, long);
    if radius < 0.75 {
        return Ok(());
    }
    let transfer = Transfer::default();

    // Guide and raw mask at a modest size.
    let gs = (long as f32 / GUIDE_SIDE as f32).max(1.0);
    let gw = ((width as f32 / gs).round() as usize).max(1);
    let gh = ((height as f32 / gs).round() as usize).max(1);
    let mask_plane = Plane {
        w: mask.width,
        h: mask.height,
        v: mask.data[..mask.width * mask.height]
            .iter()
            .map(|&v| f32::from(v) / 255.0)
            .collect(),
    };
    let mut guide = Plane {
        w: gw,
        h: gh,
        v: vec![0.0; gw * gh],
    };
    let mut coarse = Plane {
        w: gw,
        h: gh,
        v: vec![0.0; gw * gh],
    };
    for y in 0..gh {
        let sy = (((y as f32 + 0.5) * gs) as usize).min(height - 1);
        for x in 0..gw {
            let sx = (((x as f32 + 0.5) * gs) as usize).min(width - 1);
            guide.v[y * gw + x] = luma(&pixels[sy * stride + sx * 4..]);
            coarse.v[y * gw + x] = mask_plane.sample(
                (x as f32 + 0.5) * mask.width as f32 / gw as f32 - 0.5,
                (y as f32 + 0.5) * mask.height as f32 / gh as f32 - 0.5,
            );
        }
    }
    let window = (gw.max(gh) / 80).max(2);
    let (a, b) = guided(&guide, &coarse, window, 1e-4);
    let alpha_at = |x: usize, y: usize, l: f32| {
        let gx = (x as f32 + 0.5) / gs - 0.5;
        let gy = (y as f32 + 0.5) / gs - 0.5;
        let raw = a.sample(gx, gy) * l + b.sample(gx, gy);
        // Stretch the soft ramp so solid areas are fully solid.
        let t = ((raw - 0.15) / 0.7).clamp(0.0, 1.0);
        t * t * (3.0 - 2.0 * t)
    };

    // Premultiplied background on a reduced grid: [r, g, b, weight].
    let ds = (radius / MAX_KERNEL).ceil().max(1.0) as usize;
    let dw = width.div_ceil(ds);
    let dh = height.div_ceil(ds);
    let mut small = vec![[0f32; 4]; dw * dh];
    small.par_chunks_mut(dw).enumerate().for_each(|(dy, row)| {
        for (dx, cell) in row.iter_mut().enumerate() {
            let mut sum = [0f32; 4];
            let mut n = 0f32;
            for y in dy * ds..((dy + 1) * ds).min(height) {
                for x in dx * ds..((dx + 1) * ds).min(width) {
                    let px = &pixels[y * stride + x * 4..];
                    let l = luma(px);
                    let bg = 1.0 - alpha_at(x, y, l);
                    // Bright points keep their punch, as through a real lens.
                    let boost = 1.0 + ((l - 0.9) / 0.1).clamp(0.0, 1.0);
                    let w = bg * bg * boost;
                    for c in 0..3 {
                        sum[c] += transfer.decode(px[c]) * w;
                    }
                    sum[3] += w;
                    n += 1.0;
                }
            }
            *cell = sum.map(|v| v / n);
        }
    });

    let r = (radius / ds as f32).max(1.0);
    let ri = r.floor() as isize;
    let spans: Vec<isize> = (-ri..=ri)
        .map(|dy| (r * r - (dy * dy) as f32).max(0.0).sqrt().floor() as isize)
        .collect();
    let mut prefix = vec![[0f64; 4]; (dw + 1) * dh];
    for y in 0..dh {
        for x in 0..dw {
            let p = prefix[y * (dw + 1) + x];
            let s = small[y * dw + x];
            prefix[y * (dw + 1) + x + 1] = std::array::from_fn(|c| p[c] + f64::from(s[c]));
        }
    }
    let mut blurred = vec![[0f32; 4]; dw * dh];
    blurred.par_chunks_mut(dw).enumerate().for_each(|(y, row)| {
        for (x, out) in row.iter_mut().enumerate() {
            let mut sum = [0f64; 4];
            for (k, &half) in spans.iter().enumerate() {
                let yy = y as isize + k as isize - ri;
                if yy < 0 || yy >= dh as isize {
                    continue;
                }
                let lo = (x as isize - half).max(0) as usize;
                let hi = ((x as isize + half + 1) as usize).min(dw);
                let base = yy as usize * (dw + 1);
                for c in 0..4 {
                    sum[c] += prefix[base + hi][c] - prefix[base + lo][c];
                }
            }
            *out = sum.map(|v| v as f32);
        }
    });

    let channel = |c: usize| Plane {
        w: dw,
        h: dh,
        v: blurred.iter().map(|p| p[c]).collect(),
    };
    let planes = [channel(0), channel(1), channel(2), channel(3)];
    pixels
        .par_chunks_mut(stride)
        .take(height)
        .enumerate()
        .for_each(|(y, row)| {
            for x in 0..width {
                let px = &mut row[x * 4..x * 4 + 4];
                let alpha = alpha_at(x, y, luma(px));
                if alpha >= 0.998 {
                    continue;
                }
                let bx = (x as f32 + 0.5) / ds as f32 - 0.5;
                let by = (y as f32 + 0.5) / ds as f32 - 0.5;
                let weight = planes[3].sample(bx, by);
                if weight <= 1e-6 {
                    continue;
                }
                for c in 0..3 {
                    let soft = planes[c].sample(bx, by) / weight;
                    let sharp = transfer.decode(px[c]);
                    px[c] = transfer.encode(soft + (sharp - soft) * alpha);
                }
            }
        });
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    const W: usize = 240;
    const H: usize = 180;

    /// Stripes behind a solid red square.
    fn scene() -> Vec<u8> {
        let mut px = Vec::new();
        for y in 0..H {
            for x in 0..W {
                if (80..160).contains(&x) && (50..130).contains(&y) {
                    px.extend([200, 30, 30, 255]);
                } else {
                    let v = if (x / 3) % 2 == 0 { 0 } else { 255 };
                    px.extend([v, v, v, 255]);
                }
            }
        }
        px
    }

    /// Deliberately coarse, like a real segmentation mask.
    fn mask() -> Vec<u8> {
        let mut m = vec![0u8; 60 * 45];
        for y in 0..45 {
            for x in 0..60 {
                if (20..40).contains(&x) && (13..32).contains(&y) {
                    m[y * 60 + x] = 255;
                }
            }
        }
        m
    }

    fn run(f: f32) -> Vec<u8> {
        let mut px = scene();
        let m = mask();
        let mask = Mask {
            width: 60,
            height: 45,
            data: &m,
        };
        apply_bokeh(&mut px, W, H, W * 4, &mask, f).unwrap();
        px
    }

    fn red(px: &[u8], x: usize, y: usize) -> [u8; 3] {
        let i = (y * W + x) * 4;
        [px[i], px[i + 1], px[i + 2]]
    }

    #[test]
    fn subject_stays_sharp_and_background_softens() {
        let out = run(1.4);
        assert_eq!(red(&out, 120, 90), [200, 30, 30]);
        let (a, b) = (red(&out, 20, 20)[0], red(&out, 23, 20)[0]);
        assert!(a.abs_diff(b) < 60, "stripes survived: {a} {b}");
    }

    #[test]
    fn subject_colour_does_not_bleed_into_background() {
        let out = run(1.4);
        for x in [70, 74, 165, 170] {
            let p = red(&out, x, 90);
            assert!(p[0].abs_diff(p[1]) < 14, "red halo at {x}: {p:?}");
        }
    }

    #[test]
    fn blurred_stripes_average_in_linear_light() {
        // Half black, half white is 0.5 linear, about 188 in sRGB, not 128. Clipped
        // whites are deliberately weighted up, which lifts it a little further.
        let v = red(&run(1.4), 30, 30)[0];
        assert!((165..=220).contains(&v), "{v}");
    }

    #[test]
    fn narrow_aperture_changes_nothing() {
        assert_eq!(run(8.0), scene());
        assert!(blur_radius(1.4, 4000) > blur_radius(2.8, 4000));
        assert!(blur_radius(2.8, 4000) > blur_radius(5.6, 4000));
    }

    #[test]
    fn short_mask_is_rejected() {
        let mut px = scene();
        let mask = Mask {
            width: 60,
            height: 45,
            data: &[0; 10],
        };
        assert!(apply_bokeh(&mut px, W, H, W * 4, &mask, 2.0).is_err());
    }
}
