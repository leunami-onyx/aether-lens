# Changelog

## 1.0.2

- Rust EIS now runs in the native Rust core. Gyro integration,
  intended-motion estimation, still detection, correction, and
  robust gyroscope calibration are computed in Rust; Kotlin only
  forwards gyro samples and applies the correction. Diagnostics
  report `eisNative=true` on the native path and fall back to an
  equivalent Kotlin controller only if the native library cannot
  load. Behaviour is unchanged: no panning while still at any
  strength, and still-phone calibration passes on a table.

## 1.0.1

- Gyroscope calibration now accepts normal still-phone sensor noise
  on a table. Movement is judged from sustained deviation with robust
  statistics, so single spikes no longer reject calibration, while
  real movement still does. A rejected calibration never overwrites
  the previous valid one.

## 1.0

- Manual focus distance, ISO, shutter, and white balance, with
  independent Auto/Lock where applicable. Shutter denominator is always
  a multiple of 2.
- No autofocus. Tap focus corrects to the subject distance, then
  locks exactly with no jitter until the next tap. LANDSCAPE toggle
  beside the focus lock holds distant focus for scenery. ISO Auto follows the tapped area to
  optimal and locks; locked or manual ISO is never changed by a tap.
- Locked shutter with stable Auto ISO that never hunts.
- 8-bit flat LOG with an S-Log3-like curve, identical in preview
  and file. Not genuine S-Log3, not S-Gamut, not 10-bit.
- Stabilization: Off, OIS Only, Rust EIS, OIS + Rust EIS. HAL EIS
  always OFF; calibrated gyro Rust EIS, adjustable strength, fixed
  crop, correction frozen when still. Gyroscope calibration in
  About.
- Smooth 1x / 2x / 3x / 5x center-crop zoom, Full sensor and 16:9,
  minimum 1080p, H.264 / H.265, recordings saved to Movies/Aether.
- English interface, uppercase dock and menu labels.
