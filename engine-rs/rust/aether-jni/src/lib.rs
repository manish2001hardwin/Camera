//! The only JNI surface. Status codes must match `NativeEngine.kt`.

mod bitmap;

use aether_core::{
    apply_bokeh, apply_rgba8, develop, merge_burst, Cfa, Lut3d, Mask, RawFrame, RawMeta, ShadingMap,
};
use bitmap::with_pixels;
use jni::objects::{JByteArray, JByteBuffer, JClass, JFloatArray, JObject, JObjectArray};
use jni::sys::{jfloat, jint};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

const OK: jint = 0;
const BAD_INPUT: jint = 1;
const BAD_BITMAP: jint = 2;
const INTERNAL: jint = 3;

/// cfa, black[4], white, wb[4], ccm[9], noise s, noise o. Matches `RawMetadata.pack`.
const META_LEN: usize = 21;
const MAX_SHADING: usize = 256 * 256 * 4;
const MAX_MASK: i32 = 4096 * 4096;

fn guard(body: impl FnOnce() -> Result<(), jint>) -> jint {
    match catch_unwind(AssertUnwindSafe(body)) {
        Ok(Ok(())) => OK,
        Ok(Err(status)) => status,
        Err(_) => INTERNAL,
    }
}

fn floats(env: &mut JNIEnv<'_>, array: &JFloatArray<'_>, max: usize) -> Result<Vec<f32>, jint> {
    let len = env.get_array_length(array).map_err(|_| BAD_INPUT)?;
    let len = usize::try_from(len).map_err(|_| BAD_INPUT)?;
    if len > max {
        return Err(BAD_INPUT);
    }
    let mut out = vec![0f32; len];
    env.get_float_array_region(array, 0, &mut out)
        .map_err(|_| BAD_INPUT)?;
    Ok(out)
}

#[no_mangle]
pub extern "system" fn Java_com_aethercam_engine_NativeEngine_nativeApplyLut<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    target: JObject<'local>,
    size: jint,
    table: JFloatArray<'local>,
    intensity: jfloat,
) -> jint {
    guard(|| {
        let flat = floats(&mut env, &table, aether_core::lut::MAX_SIZE.pow(3) * 3)?;
        let size = usize::try_from(size).map_err(|_| BAD_INPUT)?;
        let lut = Lut3d::new(size, &flat).map_err(|_| BAD_INPUT)?;
        with_pixels(&mut env, &target, |px, w, h, stride| {
            apply_rgba8(&lut, px, w, h, stride, intensity).map_err(|_| BAD_BITMAP)
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_aethercam_engine_NativeEngine_nativeBokeh<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    target: JObject<'local>,
    mask: JByteArray<'local>,
    mask_width: jint,
    mask_height: jint,
    f_number: jfloat,
) -> jint {
    guard(|| {
        let len = env.get_array_length(&mask).map_err(|_| BAD_INPUT)?;
        let ok = mask_width > 0
            && mask_height > 0
            && len <= MAX_MASK
            && mask_width.checked_mul(mask_height) == Some(len);
        if !ok {
            return Err(BAD_INPUT);
        }
        let data = env.convert_byte_array(&mask).map_err(|_| BAD_INPUT)?;
        let mask = Mask {
            width: mask_width as usize,
            height: mask_height as usize,
            data: &data,
        };
        with_pixels(&mut env, &target, |px, w, h, stride| {
            apply_bokeh(px, w, h, stride, &mask, f_number).map_err(|_| BAD_BITMAP)
        })
    })
}

/// Copies one direct buffer of little-endian 16-bit rows into a packed plane.
fn read_frame(
    env: &mut JNIEnv<'_>,
    buffer: &JByteBuffer<'_>,
    width: usize,
    height: usize,
    row_stride: usize,
) -> Result<Vec<u16>, jint> {
    let address = env
        .get_direct_buffer_address(buffer)
        .map_err(|_| BAD_INPUT)?;
    let capacity = env
        .get_direct_buffer_capacity(buffer)
        .map_err(|_| BAD_INPUT)?;
    let row_bytes = width.checked_mul(2).ok_or(BAD_INPUT)?;
    let needed = row_stride
        .checked_mul(height - 1)
        .and_then(|n| n.checked_add(row_bytes))
        .ok_or(BAD_INPUT)?;
    if address.is_null() || row_stride < row_bytes || capacity < needed {
        return Err(BAD_INPUT);
    }
    // SAFETY: a direct buffer owns `capacity` bytes, checked above, and Kotlin
    // does not touch it during this call.
    let bytes = unsafe { std::slice::from_raw_parts(address, needed) };
    let mut out = Vec::with_capacity(width * height);
    for y in 0..height {
        let row = &bytes[y * row_stride..y * row_stride + row_bytes];
        out.extend(
            row.chunks_exact(2)
                .map(|p| u16::from_le_bytes([p[0], p[1]])),
        );
    }
    Ok(out)
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_aethercam_engine_NativeEngine_nativeMergeRaw<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    buffers: JObjectArray<'local>,
    row_stride: jint,
    width: jint,
    height: jint,
    reference: jint,
    meta: JFloatArray<'local>,
    shading: JFloatArray<'local>,
    shading_cols: jint,
    shading_rows: jint,
    target: JObject<'local>,
) -> jint {
    guard(|| {
        let count = env.get_array_length(&buffers).map_err(|_| BAD_INPUT)?;
        let count = usize::try_from(count).map_err(|_| BAD_INPUT)?;
        let (w, h, stride, reference) = (
            usize::try_from(width).map_err(|_| BAD_INPUT)?,
            usize::try_from(height).map_err(|_| BAD_INPUT)?,
            usize::try_from(row_stride).map_err(|_| BAD_INPUT)?,
            usize::try_from(reference).map_err(|_| BAD_INPUT)?,
        );
        let area = w.checked_mul(h).ok_or(BAD_INPUT)?;
        if count == 0
            || count > aether_core::raw::MAX_FRAMES
            || h == 0
            || area > aether_core::raw::MAX_PHOTOSITES
        {
            return Err(BAD_INPUT);
        }
        let mut planes = Vec::with_capacity(count);
        for i in 0..count {
            let object = env
                .get_object_array_element(&buffers, i as jint)
                .map_err(|_| BAD_INPUT)?;
            planes.push(read_frame(
                &mut env,
                &JByteBuffer::from(object),
                w,
                h,
                stride,
            )?);
        }
        let m = floats(&mut env, &meta, META_LEN)?;
        if m.len() != META_LEN {
            return Err(BAD_INPUT);
        }
        let gains = floats(&mut env, &shading, MAX_SHADING)?;
        let shading = if gains.is_empty() {
            None
        } else {
            Some(ShadingMap {
                cols: usize::try_from(shading_cols).map_err(|_| BAD_INPUT)?,
                rows: usize::try_from(shading_rows).map_err(|_| BAD_INPUT)?,
                gains: &gains,
            })
        };
        let meta = RawMeta {
            cfa: Cfa::from_index(m[0] as i32).ok_or(BAD_INPUT)?,
            black: std::array::from_fn(|i| m[1 + i]),
            white: m[5],
            wb: std::array::from_fn(|i| m[6 + i]),
            ccm: std::array::from_fn(|i| m[10 + i]),
            noise: (m[19], m[20]),
            shading,
        };
        let frames: Vec<_> = planes
            .iter()
            .map(|data| RawFrame {
                width: w,
                height: h,
                data,
            })
            .collect();
        let merged = merge_burst(&frames, reference, &meta).map_err(|_| BAD_INPUT)?;
        drop(frames);
        drop(planes);
        with_pixels(&mut env, &target, |px, bw, bh, bstride| {
            if (bw, bh) != (w, h) {
                return Err(BAD_BITMAP);
            }
            develop(&merged, w, h, &meta, px, bstride).map_err(|_| BAD_BITMAP)
        })
    })
}
