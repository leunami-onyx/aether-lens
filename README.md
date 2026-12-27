<p align="center">
  <img src="docs/assets/logo.png" alt="Aether Lens logo" width="160">
</p>

<h1 align="center">Aether Lens</h1>

<p align="center">
  Camera2 manual video control for Android: focus distance, ISO, shutter, white balance, flat LOG, stabilization state.
</p>

<p align="center">
  <strong>Version 1.0.3 — Experimental pre-release</strong> · Android 8.0+ · Camera2 · Kotlin + Rust · English interface
</p>

[Download v1.0.3 Experimental](https://github.com/leunami-onyx/aether-lens/releases/tag/v1.0.3) · [Changelog](CHANGELOG.md) · [License](LICENSE)

## Technical summary

Camera2 only, no root, no private vendor interfaces. Capability
detection gates every control on what the HAL actually exposes;
unsupported controls are disabled rather than emulated. Preview and
record share one GPU bridge, so the LOG profile, crop, and zoom in
the file match the preview.

## Features

- **Manual exposure and focus controls:** focus distance with lock,
  ISO sensitivity, shutter speed, white balance presets and Kelvin
  adjustment, and exposure compensation with a reset control for
  automatic exposure. The shutter denominator is always a
  multiple of 2.
  Each AUTO control can be switched off with a second tap, holding
  the current value as a manual setting.
- **Exclusive focus modes:** tap focus and manual focus are never
  active at the same time. A single tap performs one directed focus
  correction at the selected point, after which the focus distance
  remains locked until the next tap or a manual adjustment. There
  is no autofocus, no focus hunting and no focus hold. A LANDSCAPE
  toggle beside the focus lock holds distant focus for scenery. The
  Tap Focus control is located in the bottom dock, immediately to
  the right of Manual.
- **Conventional Auto ISO behavior:** ISO remains stable in constant
  light rather than drifting. Once a tap has reached optimal
  exposure, ISO remains locked and subsequent taps do not change it
  while the light remains optimal.
- **Zoom 1x / 2x / 3x / 5x:** a smooth center crop of the main lens,
  available in preview and during recording, with the recorded file
  matching the preview. This is a digital crop, not optical zoom.
- **Image stabilization: EIS only.** EIS OFF or EIS ON, with no
  OIS option. Conventional HAL EIS runs where the device HAL
  exposes it. Where it does not, the calibrated Rust gyro EIS is
  the automatic fallback: gyro integration, intended-motion
  estimation, still detection, and robust gyroscope calibration
  run in the native Rust core, Kotlin only forwards gyro samples
  and applies the correction to a fixed-size crop, strength is
  adjustable, and the correction freezes exactly when the phone
  is still, so the field of view never breathes. OIS is requested
  OFF where the HAL exposes that mode and never requested ON.
  Where neither HAL EIS nor a gyroscope exists, EIS is shown
  unavailable and recording continues without it. The active
  path is named in the stabilization menu and About diagnostics.
- **Video recording:** device-supported resolutions and frame
  rates detected from the HAL and the real encoder list, never
  from a device name. First install defaults to 1080p60 where
  HAL and encoder truly support it, otherwise 1080p30, and
  weaker devices step down to their real ceiling. H.265 is only
  offered when an HEVC encoder supports the selected size and
  frame rate. If the encoder rejects a configuration, recording
  steps down resolution/frame rate in the open instead of
  failing. Bitrate selection, audio recording, and direct
  saving to Movies/Aether in shared storage through MediaStore.
- **Flat LOG profile:** a flat profile for color grading in the
  Video format, using an S-Log3-like curve derived from Sony's
  published transfer function. The profile is identical in the
  preview and the recorded file through the recording GPU bridge,
  and it does not force a specific frame rate or shutter speed.
- **Aspect ratios:** Full sensor, based on the device active array,
  and 16:9. Every ratio is a center crop of the full sensor, never
  a stretch. The ratio frame and 3x3 grid remain fully visible in
  the safe area between the docks.
- **Monitoring tools:** histogram, zebra pattern, focus peaking,
  false color, tap focus and exposure, recording timer, audio
  meter, and remaining storage estimate. Overlays appear in the
  preview only and are not recorded.

## Limitations

- OIS can only be disabled when the HAL exposes the official
  Camera2 OIS OFF mode. A HAL that does not expose it cannot be
  forced from the app, and the app says so instead of claiming
  OIS is off.
- Manual ISO/shutter, focus, and white balance are only live
  where the HAL exposes the capability and its value range.
  Unsupported controls disable with the reason shown in the
  manual panel.
- The flat LOG profile uses an S-Log3-like curve through the
  Camera2 tonemap. It is not genuine S-Log3, not S-Gamut, and not
  true 10-bit LOG. Color remains on the device auto white balance
  path and the recorded file remains 8-bit. The tonemap domain ends
  at normalized sensor saturation, so highlights clip at
  approximately 0.596, with no reflectance headroom above 100
  percent as on a Sony camera. Linear 18 percent middle gray maps
  to 420/1023, in accordance with the published transfer function.
- Auto ISO with a manual or locked shutter speed uses software
  metering that protects highlights and smooths ISO transitions.
  This preserves the range that fits within the 8-bit file; it is
  not a measurement of sensor dynamic range.
- The flat LOG profile requires manual post-processing, manual
  white balance, and at least five tonemap curve points. When the
  HAL does not support these requirements, the LOG toggle is
  disabled with a clear explanation and standard Video recording
  remains available.
- Acceptance of specific frame rates and stream sizes depends on
  the HAL of each device.

## Building from source

Requirements: JDK 21 and Android SDK platform 36.

```bash
./gradlew assembleDebug
```

The debug APK is written to
`app/build/outputs/apk/debug/app-debug.apk`.

The logic core in `rust/aether-core` is written in Rust. The
release APK ships it as a native arm64 library, including the
full EIS controller and gyroscope calibration. A source build
must compile that library into `app/src/main/jniLibs/arm64-v8a/`
first; without it, the Kotlin fallback below is used. Diagnostics report
`eisNative=true` when the native path is active. When the native
library is unavailable, the application uses an equivalent Kotlin
fallback and reports `eisNative=false`, so the build still works
without a Rust toolchain.

## Project structure

```text
app/                 Android application (Kotlin, Camera2)
rust/aether-core/    Rust logic core with Kotlin fallback
docs/assets/         Documentation assets
```

## Credit

Conceived, designed, and directed by Imanuel. Developed with AI
assistance, tested on real hardware.

## License

MIT. Copyright (c) 2026 Imanuel · Aether Studio.
See [LICENSE](LICENSE).
