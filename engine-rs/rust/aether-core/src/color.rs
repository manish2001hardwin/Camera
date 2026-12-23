//! sRGB transfer functions. Blurring and merging happen in linear light.

pub fn srgb_to_linear(v: f32) -> f32 {
    if v <= 0.04045 {
        v / 12.92
    } else {
        ((v + 0.055) / 1.055).powf(2.4)
    }
}

pub fn linear_to_srgb(v: f32) -> f32 {
    let v = v.clamp(0.0, 1.0);
    if v <= 0.003_130_8 {
        v * 12.92
    } else {
        1.055 * v.powf(1.0 / 2.4) - 0.055
    }
}

/// Lookup tables so full-resolution loops avoid `powf`.
pub struct Transfer {
    decode: [f32; 256],
    encode: Vec<u8>,
}

const STEPS: usize = 1 << 14;

impl Default for Transfer {
    fn default() -> Self {
        let decode = std::array::from_fn(|i| srgb_to_linear(i as f32 / 255.0));
        let encode = (0..=STEPS)
            .map(|i| (linear_to_srgb(i as f32 / STEPS as f32) * 255.0).round() as u8)
            .collect();
        Self { decode, encode }
    }
}

impl Transfer {
    #[inline]
    pub fn decode(&self, v: u8) -> f32 {
        self.decode[usize::from(v)]
    }

    #[inline]
    pub fn encode(&self, v: f32) -> u8 {
        self.encode[(v.clamp(0.0, 1.0) * STEPS as f32 + 0.5) as usize]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_level_survives_a_round_trip() {
        let t = Transfer::default();
        for v in 0..=255u8 {
            assert_eq!(t.encode(t.decode(v)), v);
        }
    }
}
