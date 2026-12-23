//! Minimal bindings to `<android/bitmap.h>`. Host builds get failing stubs so
//! the whole crate still type-checks and lints off-device.

use jni::objects::JObject;
use jni::sys::{jint, jobject, JNIEnv};
use std::ffi::c_void;
use std::panic::{catch_unwind, AssertUnwindSafe};

pub const RGBA_8888: i32 = 1;

#[repr(C)]
#[derive(Default)]
pub struct Info {
    pub width: u32,
    pub height: u32,
    pub stride: u32,
    pub format: i32,
    pub flags: u32,
}

#[cfg(target_os = "android")]
extern "C" {
    pub fn AndroidBitmap_getInfo(env: *mut JNIEnv, bitmap: jobject, info: *mut Info) -> i32;
    pub fn AndroidBitmap_lockPixels(
        env: *mut JNIEnv,
        bitmap: jobject,
        addr: *mut *mut c_void,
    ) -> i32;
    pub fn AndroidBitmap_unlockPixels(env: *mut JNIEnv, bitmap: jobject) -> i32;
}

#[cfg(not(target_os = "android"))]
mod host {
    use super::*;

    /// # Safety
    /// Stub: touches nothing.
    #[allow(non_snake_case)]
    pub unsafe fn AndroidBitmap_getInfo(_: *mut JNIEnv, _: jobject, _: *mut Info) -> i32 {
        -1
    }
    /// # Safety
    /// Stub: touches nothing.
    #[allow(non_snake_case)]
    pub unsafe fn AndroidBitmap_lockPixels(_: *mut JNIEnv, _: jobject, _: *mut *mut c_void) -> i32 {
        -1
    }
    /// # Safety
    /// Stub: touches nothing.
    #[allow(non_snake_case)]
    pub unsafe fn AndroidBitmap_unlockPixels(_: *mut JNIEnv, _: jobject) -> i32 {
        -1
    }
}

#[cfg(not(target_os = "android"))]
pub use host::*;

/// Locks an RGBA_8888 bitmap and hands `body` its pixels, width, height and
/// stride. The bitmap is unlocked on every path, including a panic.
pub fn with_pixels(
    env: &mut jni::JNIEnv<'_>,
    target: &JObject<'_>,
    body: impl FnOnce(&mut [u8], usize, usize, usize) -> Result<(), jint>,
) -> Result<(), jint> {
    let raw_env = env.get_raw();
    let raw_bitmap = target.as_raw();
    let mut info = Info::default();
    // SAFETY: env and bitmap are live for this call and `info` is a valid out-pointer.
    if unsafe { AndroidBitmap_getInfo(raw_env, raw_bitmap, &mut info) } != 0
        || info.format != RGBA_8888
    {
        return Err(super::BAD_BITMAP);
    }
    let mut addr = std::ptr::null_mut();
    // SAFETY: as above; on success the pixels stay pinned until unlockPixels.
    if unsafe { AndroidBitmap_lockPixels(raw_env, raw_bitmap, &mut addr) } != 0 || addr.is_null() {
        return Err(super::BAD_BITMAP);
    }
    let bytes = info.stride as usize * info.height as usize;
    // SAFETY: a locked RGBA_8888 bitmap owns `stride * height` bytes at `addr`,
    // and the Kotlin side holds the only reference while we write.
    let pixels = unsafe { std::slice::from_raw_parts_mut(addr.cast::<u8>(), bytes) };
    let result = catch_unwind(AssertUnwindSafe(|| {
        body(
            pixels,
            info.width as usize,
            info.height as usize,
            info.stride as usize,
        )
    }));
    // SAFETY: paired with the successful lock above.
    unsafe { AndroidBitmap_unlockPixels(raw_env, raw_bitmap) };
    result.unwrap_or(Err(super::INTERNAL))
}
