use rayon::prelude::*;

pub const MIN_SIZE: usize = 2;
pub const MAX_SIZE: usize = 65;

#[derive(Debug, PartialEq, Eq)]
pub enum LutError {
    BadSize,
    BadLength,
    NotFinite,
}

#[derive(Debug, PartialEq, Eq)]
pub enum ImageError {
    BadDimensions,
    BufferTooSmall,
}

/// A 3D LUT in `.cube` order: red changes fastest, then green, then blue.
#[derive(Debug)]
pub struct Lut3d {
    size: usize,
    data: Vec<[f32; 3]>,
}

impl Lut3d {
    pub fn new(size: usize, flat: &[f32]) -> Result<Self, LutError> {
        if !(MIN_SIZE..=MAX_SIZE).contains(&size) {
            return Err(LutError::BadSize);
        }
        if flat.len() != size * size * size * 3 {
            return Err(LutError::BadLength);
        }
        if flat.iter().any(|v| !v.is_finite()) {
            return Err(LutError::NotFinite);
        }
        let data = flat.chunks_exact(3).map(|c| [c[0], c[1], c[2]]).collect();
        Ok(Self { size, data })
    }

    fn at(&self, r: usize, g: usize, b: usize) -> [f32; 3] {
        self.data[r + self.size * (g + self.size * b)]
    }

    /// Trilinear lookup, the same filtering the GPU applies to a 3D texture.
    pub fn sample(&self, rgb: [f32; 3]) -> [f32; 3] {
        let max = (self.size - 1) as f32;
        let mut lo = [0usize; 3];
        let mut hi = [0usize; 3];
        let mut t = [0f32; 3];
        for i in 0..3 {
            let p = rgb[i].clamp(0.0, 1.0) * max;
            lo[i] = p.floor() as usize;
            hi[i] = (lo[i] + 1).min(self.size - 1);
            t[i] = p - lo[i] as f32;
        }
        let lerp = |a: [f32; 3], b: [f32; 3], t: f32| {
            [
                a[0] + (b[0] - a[0]) * t,
                a[1] + (b[1] - a[1]) * t,
                a[2] + (b[2] - a[2]) * t,
            ]
        };
        let x00 = lerp(
            self.at(lo[0], lo[1], lo[2]),
            self.at(hi[0], lo[1], lo[2]),
            t[0],
        );
        let x10 = lerp(
            self.at(lo[0], hi[1], lo[2]),
            self.at(hi[0], hi[1], lo[2]),
            t[0],
        );
        let x01 = lerp(
            self.at(lo[0], lo[1], hi[2]),
            self.at(hi[0], lo[1], hi[2]),
            t[0],
        );
        let x11 = lerp(
            self.at(lo[0], hi[1], hi[2]),
            self.at(hi[0], hi[1], hi[2]),
            t[0],
        );
        lerp(lerp(x00, x10, t[1]), lerp(x01, x11, t[1]), t[2])
    }
}

/// Grades an RGBA8888 buffer in place. `stride` is in bytes. Alpha is kept.
pub fn apply_rgba8(
    lut: &Lut3d,
    pixels: &mut [u8],
    width: usize,
    height: usize,
    stride: usize,
    intensity: f32,
) -> Result<(), ImageError> {
    let row_bytes = width.checked_mul(4).ok_or(ImageError::BadDimensions)?;
    if width == 0 || height == 0 || stride < row_bytes {
        return Err(ImageError::BadDimensions);
    }
    let needed = stride
        .checked_mul(height - 1)
        .and_then(|n| n.checked_add(row_bytes))
        .ok_or(ImageError::BadDimensions)?;
    if pixels.len() < needed {
        return Err(ImageError::BufferTooSmall);
    }
    let k = if intensity.is_finite() {
        intensity.clamp(0.0, 1.0)
    } else {
        0.0
    };
    pixels.par_chunks_mut(stride).take(height).for_each(|row| {
        for px in row[..row_bytes].chunks_exact_mut(4) {
            let src = [
                f32::from(px[0]) / 255.0,
                f32::from(px[1]) / 255.0,
                f32::from(px[2]) / 255.0,
            ];
            let graded = lut.sample(src);
            for i in 0..3 {
                let v = src[i] + (graded[i] - src[i]) * k;
                px[i] = (v.clamp(0.0, 1.0) * 255.0).round() as u8;
            }
        }
    });
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cube(size: usize, f: impl Fn([f32; 3]) -> [f32; 3]) -> Lut3d {
        let m = (size - 1) as f32;
        let mut flat = Vec::new();
        for b in 0..size {
            for g in 0..size {
                for r in 0..size {
                    flat.extend(f([r as f32 / m, g as f32 / m, b as f32 / m]));
                }
            }
        }
        Lut3d::new(size, &flat).unwrap()
    }

    #[test]
    fn identity_leaves_every_level_unchanged() {
        let lut = cube(33, |c| c);
        let mut px: Vec<u8> = (0..=255u8).flat_map(|v| [v, 255 - v, v / 2, 200]).collect();
        let before = px.clone();
        apply_rgba8(&lut, &mut px, 256, 1, 1024, 1.0).unwrap();
        assert_eq!(px, before);
    }

    #[test]
    fn red_is_the_fastest_axis() {
        let lut = cube(2, |c| [c[2], c[1], c[0]]);
        assert_eq!(lut.sample([1.0, 0.0, 0.0]), [0.0, 0.0, 1.0]);
    }

    #[test]
    fn intensity_blends_and_alpha_is_kept() {
        let lut = cube(2, |c| [1.0 - c[0], 1.0 - c[1], 1.0 - c[2]]);
        let mut px = [0, 0, 0, 7];
        apply_rgba8(&lut, &mut px, 1, 1, 4, 0.5).unwrap();
        assert_eq!(px, [128, 128, 128, 7]);
    }

    #[test]
    fn row_padding_is_untouched() {
        let lut = cube(2, |_| [1.0, 1.0, 1.0]);
        let mut px = [0, 0, 0, 255, 9, 9, 9, 9, 0, 0, 0, 255];
        apply_rgba8(&lut, &mut px, 1, 2, 8, 1.0).unwrap();
        assert_eq!(px, [255, 255, 255, 255, 9, 9, 9, 9, 255, 255, 255, 255]);
    }

    #[test]
    fn bad_input_is_rejected() {
        assert_eq!(Lut3d::new(1, &[0.0; 3]).unwrap_err(), LutError::BadSize);
        assert_eq!(Lut3d::new(2, &[0.0; 3]).unwrap_err(), LutError::BadLength);
        assert_eq!(
            Lut3d::new(2, &[f32::NAN; 24]).unwrap_err(),
            LutError::NotFinite
        );
        let lut = cube(2, |c| c);
        assert_eq!(
            apply_rgba8(&lut, &mut [0; 4], 2, 1, 8, 1.0),
            Err(ImageError::BufferTooSmall)
        );
    }
}
