package com.leunami.aetherlens

import android.media.MediaCodecList
import kotlin.math.roundToInt

/**
 * Which stabilization path actually runs when EIS is on.
 * Conventional EIS is the standard Camera2 HAL path; the
 * in-app Rust gyro EIS is only an automatic fallback for
 * devices whose HAL exposes no video stabilization but
 * which do have a gyroscope. There is no OIS option.
 */
enum class EisPath(val label: String) {
    OFF("EIS OFF"),
    HAL("HAL EIS"),
    RUST("RUST EIS FALLBACK"),
    UNAVAILABLE("EIS NOT AVAILABLE ON THIS DEVICE")
}

object EisPathLogic {
    /** Path that would run if the user turns EIS on. */
    fun availablePath(halEisSupported: Boolean, hasGyroscope: Boolean): EisPath = when {
        halEisSupported -> EisPath.HAL
        hasGyroscope -> EisPath.RUST
        else -> EisPath.UNAVAILABLE
    }

    /** Path for the current toggle state. */
    fun activePath(
        eisOn: Boolean,
        halEisSupported: Boolean,
        hasGyroscope: Boolean
    ): EisPath =
        if (!eisOn) EisPath.OFF
        else availablePath(halEisSupported, hasGyroscope)
}

/**
 * Manual-control capability gating. A slider is only live
 * when the HAL exposes the capability and the value range
 * behind it; anything else stays disabled with a stated
 * reason instead of silently falling back to autofocus
 * or an invented range.
 */
data class ManualGate(
    val manualSensor: Boolean,
    val manualFocus: Boolean,
    val manualWhiteBalance: Boolean
) {
    /** Unsupported controls, for the honest note in the panel. */
    val unsupportedLabels: List<String>
        get() = buildList {
            if (!manualFocus) add("MANUAL FOCUS")
            if (!manualSensor) add("ISO/SHUTTER")
            if (!manualWhiteBalance) add("WHITE BALANCE")
        }
}

object ManualGateLogic {
    fun gate(
        manualSensorCapability: Boolean,
        isoRangeKnown: Boolean,
        exposureRangeKnown: Boolean,
        afOffAvailable: Boolean,
        minFocusDiopters: Float,
        manualPostProcessing: Boolean,
        awbOffAvailable: Boolean
    ): ManualGate = ManualGate(
        manualSensor = manualSensorCapability &&
            isoRangeKnown && exposureRangeKnown,
        manualFocus = afOffAvailable && minFocusDiopters > 0f,
        manualWhiteBalance = manualPostProcessing && awbOffAvailable
    )
}

/** One record configuration attempt, plain ints for tests. */
data class RecordConfig(val width: Int, val height: Int, val fps: Int)

object RecordConfigLogic {
    /**
     * First-install default, tuned for the standard target
     * class: 1080p60 when the HAL offers 60 fps and the
     * encoder really supports 1080p60, otherwise 1080p30.
     * Weaker devices step down to the largest size they
     * actually list at 30 fps or below. Codec stays H.264
     * by default; H.265 is only ever a user choice gated
     * on a real HEVC encoder for the selected config.
     */
    fun defaultConfig(
        supportedResolutions: List<Pair<Int, Int>>,
        supportedFps: List<Int>,
        encoderSupports1080p60: Boolean
    ): RecordConfig {
        val resolution = supportedResolutions
            .firstOrNull { it.first == 1920 && it.second == 1080 }
            ?: supportedResolutions
                .filter { minOf(it.first, it.second) <= 1080 }
                .maxByOrNull { it.first.toLong() * it.second }
            ?: supportedResolutions
                .maxByOrNull { it.first.toLong() * it.second }
            ?: (1280 to 720)
        val fps = when {
            minOf(resolution.first, resolution.second) >= 1080 &&
                60 in supportedFps && encoderSupports1080p60 -> 60
            30 in supportedFps -> 30
            else -> supportedFps.filter { it <= 30 }.maxOrNull()
                ?: supportedFps.minOrNull() ?: 30
        }
        return RecordConfig(resolution.first, resolution.second, fps)
    }

    /**
     * Encoder prepare fallback ladder: the selected config
     * first, then lower fps, then a 720p-class size at the
     * same or lower fps. Aspect is preserved exactly, so a
     * step down never stretches the frame.
     */
    fun attemptLadder(width: Int, height: Int, fps: Int): List<RecordConfig> {
        val attempts = mutableListOf(RecordConfig(width, height, fps))
        if (fps > 30) attempts += RecordConfig(width, height, 30)
        val shortSide = minOf(width, height)
        if (shortSide > 720) {
            val scale = 720.0 / shortSide
            fun even(v: Double) = (v * scale).roundToInt() / 2 * 2
            val w = even(width.toDouble()).coerceAtLeast(320)
            val h = even(height.toDouble()).coerceAtLeast(240)
            attempts += RecordConfig(w, h, minOf(fps, 30))
            if (fps > 24) attempts += RecordConfig(w, h, 24)
        } else if (fps > 24 && fps <= 30) {
            attempts += RecordConfig(width, height, 24)
        }
        return attempts.distinct()
    }

    /**
     * Preview buffer area cap. The standard target class
     * keeps a 1080p-class preview; only genuinely weak
     * profiles (legacy HAL, or limited HAL whose recording
     * tops out at 1080p30) drop to a 720p-class preview so
     * the GPU and encoder are not starved.
     */
    fun previewMaxArea(
        hardwareLevel: String,
        maxRecordShortSide: Int,
        maxSupportedFps: Int
    ): Double {
        val weak = hardwareLevel == "LEGACY" ||
            (hardwareLevel == "LIMITED" &&
                maxRecordShortSide <= 1080 && maxSupportedFps <= 30)
        return if (weak) 1280.0 * 720.0 else 1920.0 * 1080.0
    }
}

/**
 * Real encoder capability from MediaCodecList, never
 * guessed from a device name. Used to gate H.265 and
 * the 1080p60 first-install default.
 */
object EncoderProbe {
    fun supports(mime: String, width: Int, height: Int, fps: Int): Boolean =
        try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder &&
                    info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                    try {
                        info.getCapabilitiesForType(mime).videoCapabilities
                            ?.areSizeAndRateSupported(
                                width, height, fps.toDouble()
                            ) == true
                    } catch (e: Exception) {
                        false
                    }
            }
        } catch (e: Exception) {
            false
        }
}
