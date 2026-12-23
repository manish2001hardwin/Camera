# AetherCam

Offline Android camera. Package `com.aethercam.camera`. "AetherCam" is a working
title until a trademark search clears it.

## Status: all four phases written, not yet built for Android

Tested off-device: the Rust engine (16 tests, on a desktop CPU), 36 Kotlin unit
tests for the pure logic, the shaders, the looks and the pose templates. The
Android code (CameraX, Compose, Room, MediaPipe, JNI on a phone) has **not** been
compiled or run. Expect the first build to surface errors.

## First run

1. Create an empty GitHub repository and push this folder to `main`.
2. Open the Actions tab. The workflows download the pose model and check its hash. `check` builds a debug APK; `verify` builds a release APK
   and tests permissions and 16 KB alignment.
3. Download `aethercam-debug-apk` and install it with `adb install`.

## Signing

Create a key once and keep a backup outside the repository:

    keytool -genkeypair -v -keystore release.jks -alias aether \
      -keyalg RSA -keysize 4096 -validity 10000
    base64 -w0 release.jks

Add repository secrets `AETHER_KEYSTORE_BASE64`, `AETHER_KEYSTORE_PASSWORD`,
`AETHER_KEY_ALIAS` and `AETHER_KEY_PASSWORD`. Push a tag such as `v0.1.0` to run
`release`. Without the secrets the APK and AAB are unsigned and cannot be installed
or uploaded as they are.

## Local build

Needs JDK 17, Android SDK (API 37), NDK 28.2.13676358, Rust 1.97 with the three
Android targets, and `cargo-ndk` 4.1.2.

    bash tools/fetch_models.sh
    bash ./gradlew assembleDebug

## Layout

| Path | Role |
| --- | --- |
| `app` | Compose screens: viewfinder, coach HUD, "Show Me" card, gallery, diagnostics |
| `camera` | CameraX session and RAW burst; the only camera code |
| `coach` | Tilt, steadiness, framing, light and pose matching; MediaPipe |
| `render-gl` | `.cube` parser and OpenGL ES 3 preview LUT |
| `engine-rs` | Rust grading, portrait blur and RAW merge |
| `gallery` | Recipes, Room index, render queue, MediaStore export |
| `device-profile` | Tiers, thermal policy, event log |
| `assets`, `tools` | Five looks, 40 poses, generators and checks |

## How it behaves, and its limits

- The five looks are numeric recipes with skin-tone guard rails
  (`tools/test_luts.py`). Nobody has judged them on real photographs.
- The 40 poses are geometric compositions, not reviewed by a photographer.
- The coach's framing and pose checks work in portrait. In landscape only tilt
  and steadiness are reported.
- Blur uses the pose model's person mask, sharpened by a guided filter. Fine hair
  may not be cut cleanly. The preview is never blurred.
- RAW frames are taken one after another (CameraX has no burst call), so there are
  short gaps; moving areas fall back to the first frame. Sensors above 16.8 MP use
  the ordinary JPEG path.
- A phone that fails one RAW burst is switched to JPEG permanently.
- The model hash came from a [Hugging Face mirror](https://huggingface.co/litert-community/MediaPipe-PoseLandmarker-Lite)
  and has not been checked against Google's file. A mismatch stops the build.
- MediaPipe's own manifest entries have not been inspected. Network permissions
  are stripped; watch logcat for `SecurityException` on first run.
- No emulator test workflow.

## Device checklist

On each phone, check: preview matches the saved photo's colour; portrait and
landscape shots are upright; front camera preview is mirrored correctly; editing a
shot updates it; a shot survives killing the app during "Processing"; the tier
dialog matches the phone; 100 shots without a crash.

Coach and blur: tilt hints point the right way; the outline lines up with a person
on both cameras; countdown can be cancelled; "Show Me" shows both pictures; blur
keeps hair and hands; diagnostics export opens as text.

RAW phones: colours and brightness match the JPEG path; no pink highlights or
dark corners; a walking subject leaves no ghost; heat drops back to JPEG.
