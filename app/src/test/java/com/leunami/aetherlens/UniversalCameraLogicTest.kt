package com.leunami.aetherlens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Capability fixtures for three device classes. The
 * standard target class must stay optimal, the weak class
 * must degrade honestly, and the full-manual class must
 * not regress. No model names exist in production code;
 * these are capability shapes only.
 */
class UniversalCameraLogicTest {

    // Standard target class: HAL EIS, gyro, 1440p30 +
    // 1080p60 recording, full manual ranges.
    private val standardResolutions = listOf(2560 to 1440, 1920 to 1080)
    private val standardFps = listOf(24, 30, 60)

    // Weak class: no HAL EIS, no gyroscope, 1080p30 ceiling,
    // no manual sensor/focus/post ranges.
    private val weakResolutions = listOf(1920 to 1080)
    private val weakFps = listOf(24, 30)

    // Full-manual class: 4K60, gyro, every manual range.
    private val fullResolutions =
        listOf(3840 to 2160, 2560 to 1440, 1920 to 1080)
    private val fullFps = listOf(24, 30, 60)

    @Test
    fun eisPathSelection() {
        assertEquals(
            EisPath.HAL,
            EisPathLogic.availablePath(
                halEisSupported = true, hasGyroscope = true
            )
        )
        assertEquals(
            EisPath.HAL,
            EisPathLogic.availablePath(
                halEisSupported = true, hasGyroscope = false
            )
        )
        assertEquals(
            EisPath.RUST,
            EisPathLogic.availablePath(
                halEisSupported = false, hasGyroscope = true
            )
        )
        assertEquals(
            EisPath.UNAVAILABLE,
            EisPathLogic.availablePath(
                halEisSupported = false, hasGyroscope = false
            )
        )
        assertEquals(
            EisPath.OFF,
            EisPathLogic.activePath(
                eisOn = false,
                halEisSupported = true,
                hasGyroscope = true
            )
        )
    }

    @Test
    fun standardClassDefaultIs1080p60WhenEncoderReallySupportsIt() {
        assertEquals(
            RecordConfig(1920, 1080, 60),
            RecordConfigLogic.defaultConfig(
                standardResolutions, standardFps,
                encoderSupports1080p60 = true
            )
        )
        // HAL offers 60 but encoder cannot: honest 1080p30,
        // never a default the encoder will reject.
        assertEquals(
            RecordConfig(1920, 1080, 30),
            RecordConfigLogic.defaultConfig(
                standardResolutions, standardFps,
                encoderSupports1080p60 = false
            )
        )
    }

    @Test
    fun weakClassDefaultDegradesToItsRealCeiling() {
        assertEquals(
            RecordConfig(1920, 1080, 30),
            RecordConfigLogic.defaultConfig(
                weakResolutions, weakFps,
                encoderSupports1080p60 = false
            )
        )
        // Below-1080 ceiling: largest real size, no fake 1080p.
        assertEquals(
            RecordConfig(1280, 720, 30),
            RecordConfigLogic.defaultConfig(
                listOf(1280 to 720), listOf(30),
                encoderSupports1080p60 = false
            )
        )
        assertEquals(
            RecordConfig(1280, 720, 30),
            RecordConfigLogic.defaultConfig(
                emptyList(), emptyList(),
                encoderSupports1080p60 = false
            )
        )
    }

    @Test
    fun fullClassDefaultStays1080pNot4k() {
        val config = RecordConfigLogic.defaultConfig(
            fullResolutions, fullFps,
            encoderSupports1080p60 = true
        )
        assertEquals(RecordConfig(1920, 1080, 60), config)
    }

    @Test
    fun attemptLadderStepsDownHonestly() {
        assertEquals(
            listOf(
                RecordConfig(3840, 2160, 60),
                RecordConfig(3840, 2160, 30),
                RecordConfig(1280, 720, 30),
                RecordConfig(1280, 720, 24)
            ),
            RecordConfigLogic.attemptLadder(3840, 2160, 60)
        )
        assertEquals(
            listOf(
                RecordConfig(1920, 1080, 60),
                RecordConfig(1920, 1080, 30),
                RecordConfig(1280, 720, 30),
                RecordConfig(1280, 720, 24)
            ),
            RecordConfigLogic.attemptLadder(1920, 1080, 60)
        )
        assertEquals(
            listOf(
                RecordConfig(1920, 1080, 30),
                RecordConfig(1280, 720, 30),
                RecordConfig(1280, 720, 24)
            ),
            RecordConfigLogic.attemptLadder(1920, 1080, 30)
        )
        // Aspect preserved on the 720p step: 4:3 stays 4:3.
        assertEquals(
            RecordConfig(960, 720, 30),
            RecordConfigLogic.attemptLadder(2880, 2160, 30)[1]
        )
        // Already at the floor: one attempt, no fake ladder.
        assertEquals(
            listOf(RecordConfig(1280, 720, 24)),
            RecordConfigLogic.attemptLadder(1280, 720, 24)
        )
    }

    @Test
    fun previewCapOnlyForGenuinelyWeakProfiles() {
        // Standard class: LIMITED HAL but 1440p/60fps ceiling
        // keeps the 1080p-class preview.
        assertEquals(
            1920.0 * 1080.0,
            RecordConfigLogic.previewMaxArea("LIMITED", 1440, 60),
            0.0
        )
        assertEquals(
            1920.0 * 1080.0,
            RecordConfigLogic.previewMaxArea("FULL", 2160, 60),
            0.0
        )
        // Weak class: LIMITED, 1080p30 ceiling, 720p preview.
        assertEquals(
            1280.0 * 720.0,
            RecordConfigLogic.previewMaxArea("LIMITED", 1080, 30),
            0.0
        )
        assertEquals(
            1280.0 * 720.0,
            RecordConfigLogic.previewMaxArea("LEGACY", 1080, 30),
            0.0
        )
    }

    @Test
    fun manualGateStandardAndFullClassAllLive() {
        val gate = ManualGateLogic.gate(
            manualSensorCapability = true,
            isoRangeKnown = true,
            exposureRangeKnown = true,
            afOffAvailable = true,
            minFocusDiopters = 8.0f,
            manualPostProcessing = true,
            awbOffAvailable = true
        )
        assertTrue(gate.manualSensor)
        assertTrue(gate.manualFocus)
        assertTrue(gate.manualWhiteBalance)
        assertTrue(gate.unsupportedLabels.isEmpty())
    }

    @Test
    fun manualGateWeakClassAllDisabledWithReasons() {
        val gate = ManualGateLogic.gate(
            manualSensorCapability = false,
            isoRangeKnown = false,
            exposureRangeKnown = false,
            afOffAvailable = false,
            minFocusDiopters = 0f,
            manualPostProcessing = false,
            awbOffAvailable = false
        )
        assertFalse(gate.manualSensor)
        assertFalse(gate.manualFocus)
        assertFalse(gate.manualWhiteBalance)
        assertEquals(
            listOf("MANUAL FOCUS", "ISO/SHUTTER", "WHITE BALANCE"),
            gate.unsupportedLabels
        )
    }

    @Test
    fun manualGateCapabilityWithoutRangeIsNotManual() {
        // MANUAL_SENSOR claimed but no ISO range: slider
        // must not run on an invented range.
        val gate = ManualGateLogic.gate(
            manualSensorCapability = true,
            isoRangeKnown = false,
            exposureRangeKnown = true,
            afOffAvailable = true,
            minFocusDiopters = 0f,
            manualPostProcessing = true,
            awbOffAvailable = false
        )
        assertFalse(gate.manualSensor)
        // AF OFF without a minimum focus distance is not
        // manual focus either.
        assertFalse(gate.manualFocus)
        assertFalse(gate.manualWhiteBalance)
    }
}
