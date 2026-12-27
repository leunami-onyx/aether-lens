# Changelog

## 1.0.3

- Stabilization is EIS only: the menu is EIS OFF / EIS ON and
  every OIS option is removed. Conventional HAL EIS runs where
  the device HAL exposes it; the calibrated Rust gyro EIS is an
  automatic fallback only where it does not, with strength shown
  only on that path. OIS is requested OFF where the HAL exposes
  that mode and never requested ON. Where neither HAL EIS nor a
  gyroscope exists, the EIS toggle disables with the reason
  shown and recording continues without stabilization. Stored
  modes migrate: OIS-only becomes EIS OFF, any mode that had EIS
  on becomes EIS ON. The active path (HAL EIS, Rust EIS
  fallback, or unavailable) is named in the menu and About
  diagnostics.
- Universal device optimization from runtime capability
  detection, with no device-name special cases. First install
  defaults to 1080p60 H.264 where HAL and encoder truly support
  it, otherwise 1080p30; weaker devices step down to their real
  listed ceiling, including below 1080p where that is the HAL
  maximum. H.265 is only offered when a real HEVC encoder
  supports the selected size and frame rate, and an unsupported
  stored H.265 choice falls back to H.264 with a notice. If the
  encoder rejects the selected configuration at record time,
  recording steps down frame rate, then to a 720p-class size,
  and the status line says exactly what changed. Preview buffer
  size drops to 720p-class only on genuinely weak profiles.
- Honest manual capability gating: ISO/shutter need
  MANUAL_SENSOR plus real ISO and exposure ranges, manual focus
  needs AF OFF plus a reported minimum focus distance, and
  manual white balance needs manual post-processing plus AWB
  OFF. Unsupported controls disable with the reason written in
  the manual panel instead of a dead slider.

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
