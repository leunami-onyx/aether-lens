This folder holds `libaether_core.so`, the Rust core built per ABI
(arm64-v8a, armeabi-v7a, x86_64). The release APK ships the arm64
library. Without it, the application still runs through the
equivalent Kotlin fallback in `RustCore.kt`, and diagnostics report
`eisNative=false`.
