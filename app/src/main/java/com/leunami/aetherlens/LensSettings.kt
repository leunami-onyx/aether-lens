package com.leunami.aetherlens

import android.util.Size

/**
 * Keluarga rasio aspek kamera: Full sensor dan 16:9.
 * Full memakai aspek active array perangkat, jadi nilainya
 * dinamis per HP dan crop-nya seluruh area aktif sensor.
 * Preview aplikasi selalu tegak portrait dan tidak ikut berputar
 * saat HP dimiringkan, jadi frame preview keluarga 16:9 tampil
 * 9:16. Hasil rekaman mengikuti rotasi awal
 * saat tombol rekam ditekan lewat hint rotasi file: mulai rekam
 * landscape menghasilkan file landscape, portrait menghasilkan
 * file portrait, dari crop sensor yang sama tanpa gepeng.
 * Ukuran encoder tetap kanonis landscape di sisi sensor.
 */
enum class AspectRatio(
    val label: String,
    val portraitLabel: String,
    val widthPart: Double,
    val heightPart: Double
) {
    FULL_SENSOR("FULL", "FULL", 0.0, 0.0),
    RATIO_16_9("16:9", "9:16", 16.0, 9.0);

    /**
     * Rasio kanonis sensor/encoder, lebar dibagi tinggi.
     * Full sensor dinamis, nilai ini hanya fallback aman sebelum
     * active array perangkat dibaca. Jalur utama memakai
     * LensSettings.aspectValue().
     */
    val value: Double
        get() = if (widthPart > 0.0 && heightPart > 0.0) {
            widthPart / heightPart
        } else {
            4.0 / 3.0
        }

    /** Label rasio efektif yang sedang berlaku untuk chip dan menu. */
    fun effectiveLabel(portrait: Boolean): String =
        if (portrait) portraitLabel else label

    /** Rasio efektif tampil, lebar dibagi tinggi di layar dan file. */
    fun effectiveValue(portrait: Boolean): Double =
        if (portrait) 1.0 / value else value
}

/**
 * Preset white balance untuk yang tidak mau utak-atik Kelvin.
 * Label Indonesia gampang dipahami, nilai Kelvin standar kamera.
 * MANUAL berarti nilai dari slider Kelvin.
 */
enum class WbPreset(val label: String, val kelvin: Int?) {
    AUTO("AUTO", null),
    DAYLIGHT("DAYLIGHT", 5500),
    CLOUDY("CLOUDY", 6500),
    SHADE("SHADE", 7500),
    TUNGSTEN("TUNGSTEN", 3200),
    FLUORESCENT("FLUORESCENT", 4000),
    MANUAL("MANUAL", null)
}

/**
 * Stabilization is EIS only, OFF or ON. The conventional
 * HAL EIS path runs when the device HAL exposes it; the
 * in-app Rust gyro EIS is an automatic fallback only.
 * There is no OIS option: OIS is always requested OFF
 * when the HAL exposes that mode, and never requested ON.
 */
enum class StabilizerMode(val label: String, val chipLabel: String) {
    OFF("EIS OFF", "EIS OFF"),
    EIS("EIS ON", "EIS ON");

    val eisOn: Boolean get() = this == EIS
    /** OIS request value: always OFF (0), in every mode. */
    val oisRequestMode: Int get() = 0

    companion object {
        /**
         * Migration from every older stored value. Modes
         * that had EIS on stay on; OIS-only and both-off
         * become EIS OFF. Unknown values become OFF.
         */
        fun fromStored(name: String?): StabilizerMode = when (name) {
            "EIS", "RUST_EIS", "EIS_ONLY",
            "OIS_RUST_EIS", "EIS_OIS", "BOTH_ON" -> EIS
            else -> OFF
        }
    }
}

/**
 * Codec video pilihan user. H.264 selalu ada di Android, H.265
 * hanya ditawarkan bila encoder perangkat benar mendukung ukuran
 * dan fps terpilih, dicek MediaCodecList di UI dan engine.
 */
enum class VideoCodecChoice(val label: String, val mime: String) {
    H264("H.264", "video/avc"),
    HEVC("H.265", "video/hevc")
}

/** Format rekam tunggal: Video, LOG flat sebagai toggle terpisah. */
enum class CaptureFormat(val label: String) {
    VIDEO("VIDEO")
}

/**
 * Semua pengaturan kamera dalam satu tempat.
 * Nilai manual hanya dipakai saat mode manual aktif.
 */
/**
 * Focus control has exactly two states. There is no autofocus
 * state in the model at all: MANUAL (slider/lock, AF OFF) or
 * TAP (one user tap, one correction, then held). Reset, restore
 * and session restart can only ever land in one of these.
 */
enum class FocusControl { MANUAL, TAP }

data class LensSettings(
    /** Ukuran encoder efektif sesudah rasio diterapkan. Engine memakai ini. */
    var videoSize: Size = Size(1920, 1080),
    /** Resolusi dasar pilihan user (4K, 1080p, dan seterusnya). */
    var baseResolution: Size = Size(1920, 1080),
    var aspectRatio: AspectRatio = AspectRatio.RATIO_16_9,
    /**
     * Aspek active array sensor perangkat, lebar dibagi tinggi.
     * Diisi MainActivity dari CameraCapabilities. Dipakai rasio
     * Full supaya universal, bukan mengasumsikan sensor 4:3.
     */
    var fullSensorAspect: Double = 4.0 / 3.0,
    /**
     * Preview selalu portrait, tidak pernah berputar mengikuti HP.
     * Konstanta ini hanya untuk rasio efektif frame preview.
     * Orientasi file ditentukan terpisah dari rotasi fisik saat
     * rekaman dimulai.
     */
    val effectivePortrait: Boolean = true,
    /**
     * Aspek layar tampil preview full screen, lebar dibagi tinggi
     * portrait. Diisi MainActivity dari ukuran layar. Buffer preview
     * dan crop sensor dihitung dari sini supaya preview mengisi
     * layar tanpa gepeng, sementara garis rasio menunjukkan area
     * yang benar-benar masuk file.
     */
    var previewDisplayAspect: Double = 9.0 / 16.0,
    /** Ukuran buffer preview full screen terpilih, diisi MainActivity. */
    var previewSize: Size? = null,
    var fps: Int = 24,
    var stabilizerMode: StabilizerMode = StabilizerMode.OFF,
    var rustEisStrength: Int = 50,
    var gyroBiasX: Float = 0f,
    var gyroBiasY: Float = 0f,
    var gyroBiasZ: Float = 0f,
    var gyroCalibrated: Boolean = false,

    var manualEnabled: Boolean = true,
    /** LOG flat toggle sendiri, tidak memaksa fps atau shutter. */
    var logEnabled: Boolean = false,
    var focusControl: FocusControl = FocusControl.MANUAL,
    /** Dioptri. 0 berarti fokus tak hingga. */
    var focusDiopters: Float = 0f,
    var focusLocked: Boolean = false,
    /**
     * LANDSCAPE toggle beside focus LOCK: user-chosen scenery
     * focus held at infinity, AF OFF, never releases until the
     * user turns it off, taps, or moves the manual slider.
     * Not autofocus.
     */
    var landscapeFocus: Boolean = false,
    /**
     * Jarak yang benar-benar ditahan saat terkunci, disalin dari slider
     * pada saat tombol Kunci ditekan. Engine memakai nilai ini selama
     * terkunci, jadi slider yang tersentuh tidak menggeser lensa.
     */
    var lockedFocusDiopters: Float = 0f,
    var iso: Int = 50,
    var isoLocked: Boolean = false,
    var isoAuto: Boolean = false,
    var lockedIso: Int = 50,
    var shutterLocked: Boolean = false,
    var shutterAuto: Boolean = false,
    var lockedExposureTimeNs: Long = 20_833_333L,
    var wbLocked: Boolean = false,
    var lockedWbKelvin: Int = 5500,
    var wbLockFromAuto: Boolean = false,
    /** Lama exposure dalam nanodetik. Default 1/48 detik untuk 24 fps. */
    var exposureTimeNs: Long = 20_833_333L,
    var wbAuto: Boolean = true,
    /** Suhu warna target untuk white balance manual, Kelvin. */
    var wbKelvin: Int = 5500,
    /** Preset WB terpilih. wbAuto dan wbKelvin selalu disinkronkan
        dari sini supaya engine tidak perlu tahu soal preset. */
    var wbPreset: WbPreset = WbPreset.AUTO,
    /** Kompensasi exposure EV untuk AE auto. Tidak bekerja saat
        exposure manual ISO/shutter aktif, UI mengatakannya jujur.
        Ini bukan ND filter: highlight yang sudah clip tidak kembali. */
    var exposureCompensationEv: Float = 0f,
    // Monitoring profesional, semua overlay preview saja, tidak
    // pernah masuk file. Saklarnya hanya di menu dock atas.
    var histogramEnabled: Boolean = false,
    var zebraEnabled: Boolean = false,
    var peakingEnabled: Boolean = false,
    var falseColorEnabled: Boolean = false,
    /** Tap fokus dan exposure terpisah: ketuk untuk fokus, tekan
        lama untuk exposure. Hanya bekerja di AF/AE auto. */
    var tapFocusEnabled: Boolean = false,
    /** Titik tap ternormalisasi di dalam garis rasio, -1 none. */
    var tapFocusU: Float = -1f,
    var tapFocusV: Float = -1f,
    var tapExposureU: Float = -1f,
    var tapExposureV: Float = -1f,
    var videoCodec: VideoCodecChoice = VideoCodecChoice.H264,
    /** Bitrate pilihan user Mbps, 0 berarti auto dari resolusi. */
    var videoBitrateMbps: Int = 0,
    /** Format rekam terpilih dari dock. Default video biasa. */
    var captureFormat: CaptureFormat = CaptureFormat.VIDEO,
    /** Torch video, hanya bila HAL membuka flash unit. */
    var torchEnabled: Boolean = false,
    /** Zoom digital crop tengah lensa utama: 1x, 3x, atau 5x.
        Disimpan dan dipulihkan seperti pengaturan terakhir lain.
        Bukan pindah lensa, bukan zoom optik. */
    var zoomRatio: Float = 1f
) {
    fun syncManualEnabled() { manualEnabled = !isoAuto || !shutterAuto }

    /**
     * Manual-panel Reset. ISO/shutter/WB return to Auto, but
     * focus NEVER does: autofocus was removed, so reset keeps
     * manual focus at the last locked/manual distance, clears
     * any tap point, and can never resurrect a focus-Auto state
     * whose button no longer exists.
     */
    fun resetManualPanel() {
        isoAuto = true; shutterAuto = true; syncManualEnabled()
        isoLocked = false; shutterLocked = false; wbLocked = false
        exposureCompensationEv = 0f
        if (focusLocked) focusDiopters = lockedFocusDiopters
        focusControl = FocusControl.MANUAL
        focusLocked = false
        landscapeFocus = false
        tapFocusEnabled = false
        tapFocusU = -1f; tapFocusV = -1f
        tapExposureU = -1f; tapExposureV = -1f
        applyWbPreset(WbPreset.AUTO)
    }

    /** Kurva LOG yang benar-benar aktif di preview dan file. */
    val logActive: Boolean
        get() = logEnabled

    /**
     * Rasio kanonis yang berlaku untuk Video.
     * Full dari active array perangkat, atau 16:9 pilihan user,
     * selalu crop tengah sensor tanpa stretch.
     */
    fun aspectValue(): Double =
        if (aspectRatio == AspectRatio.FULL_SENSOR) {
            fullSensorAspect.takeIf { it > 0.0 } ?: AspectRatio.FULL_SENSOR.value
        } else {
            aspectRatio.value
        }

    /** Rasio efektif tampil preview portrait atau file landscape. */
    fun effectiveAspectValue(portrait: Boolean): Double =
        if (portrait) 1.0 / aspectValue() else aspectValue()

    /** Pilih preset: Auto mengembalikan AWB, preset lain mengunci Kelvin-nya. */
    fun applyWbPreset(preset: WbPreset) {
        wbPreset = preset
        val k = preset.kelvin
        when {
            preset == WbPreset.MANUAL -> wbAuto = false
            k == null -> wbAuto = true
            else -> {
                wbAuto = false
                wbKelvin = k
            }
        }
    }

    /** Slider Kelvin digeser: pilihan jadi Manual dengan nilai itu. */
    fun applyWbManualKelvin(kelvin: Int) {
        wbPreset = WbPreset.MANUAL
        wbAuto = false
        wbKelvin = kelvin
    }

}

/**
 * Penyimpanan pengaturan kamera terakhir. Dibuka lagi berarti
 * pulih persis pilihan terakhir user, bukan default paksa.
 * Default di LensSettings hanya untuk pemasangan pertama.
 * Nilai turunan perangkat seperti aspek full sensor dan ukuran
 * preview tidak disimpan, selalu dibaca ulang dari HAL.
 */
object LensSettingsStore {
    private const val PREFS = "aether_lens_settings"

    fun load(context: android.content.Context, s: LensSettings): Boolean {
        val p = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        if (!p.contains("fps")) return false
        fun <T : Enum<T>> enum(name: String, values: Array<T>, fallback: T): T =
            values.firstOrNull { it.name == p.getString(name, null) } ?: fallback
        // Resolusi tersimpan di bawah 1080p migrasi naik ke 1080p.
        val (migratedW, migratedH) = ResolutionMath.migrate(
            p.getInt("baseWidth", s.baseResolution.width),
            p.getInt("baseHeight", s.baseResolution.height)
        )
        s.baseResolution = Size(migratedW, migratedH)
        s.aspectRatio = enum("aspectRatio", AspectRatio.values(), s.aspectRatio)
        s.fps = p.getInt("fps", s.fps)
        s.stabilizerMode = StabilizerMode.fromStored(p.getString("stabilizerMode", null))
        s.rustEisStrength = p.getInt("rustEisStrength", s.rustEisStrength).coerceIn(0, 100)
        s.gyroBiasX = p.getFloat("gyroBiasX", 0f)
        s.gyroBiasY = p.getFloat("gyroBiasY", 0f)
        s.gyroBiasZ = p.getFloat("gyroBiasZ", 0f)
        s.gyroCalibrated = p.getBoolean("gyroCalibrated", false)
        s.manualEnabled = p.getBoolean("manualEnabled", s.manualEnabled)
        s.logEnabled = p.getBoolean("logEnabled", s.logEnabled)
        // Focus model has no Auto state. New storage is the enum;
        // legacy focusManualEnabled=false meant tap OR the removed
        // focus-Auto. Only a stored tap point proves TAP; anything
        // else (old Auto) migrates to MANUAL at the last distance.
        s.focusControl = when (p.getString("focusControl", null)) {
            "TAP" -> FocusControl.TAP
            "MANUAL" -> FocusControl.MANUAL
            else -> if (!p.getBoolean("focusManualEnabled", true) &&
                p.getBoolean("tapFocus", false) &&
                p.getFloat("tapFocusU", -1f) >= 0f &&
                p.getFloat("tapFocusV", -1f) >= 0f &&
                !p.getBoolean("focusLocked", false)
            ) FocusControl.TAP else FocusControl.MANUAL
        }
        if (s.focusControl == FocusControl.MANUAL) {
            s.tapFocusEnabled = false
            s.tapFocusU = -1f; s.tapFocusV = -1f
            s.tapExposureU = -1f; s.tapExposureV = -1f
        }
        s.focusDiopters = p.getFloat("focusDiopters", s.focusDiopters)
        s.focusLocked = p.getBoolean("focusLocked", s.focusLocked)
        s.landscapeFocus = p.getBoolean("landscapeFocus", s.landscapeFocus)
        if (s.landscapeFocus) {
            s.focusControl = FocusControl.MANUAL
            s.focusLocked = false
            s.tapFocusEnabled = false
            s.tapFocusU = -1f; s.tapFocusV = -1f
        }
        s.lockedFocusDiopters = p.getFloat("lockedFocusDiopters", s.lockedFocusDiopters)
        s.iso = p.getInt("iso", s.iso)
        s.isoLocked = p.getBoolean("isoLocked", s.isoLocked)
        s.lockedIso = p.getInt("lockedIso", s.iso)
        s.isoAuto = p.getBoolean("isoAuto", !s.manualEnabled)
        s.shutterLocked = p.getBoolean("shutterLocked", s.shutterLocked)
        s.lockedExposureTimeNs = ShutterMath.quantize(p.getLong("lockedExposureTimeNs", s.exposureTimeNs))
        s.shutterAuto = p.getBoolean("shutterAuto", !s.manualEnabled)
        s.syncManualEnabled()
        s.wbLocked = p.getBoolean("wbLocked", s.wbLocked)
        s.lockedWbKelvin = p.getInt("lockedWbKelvin", s.wbKelvin)
        s.wbLockFromAuto = p.getBoolean("wbLockFromAuto", false)
        s.exposureTimeNs = ShutterMath.quantize(p.getLong("exposureTimeNs", s.exposureTimeNs))
        s.wbPreset = enum("wbPreset", WbPreset.values(), s.wbPreset)
        s.wbKelvin = p.getInt("wbKelvin", s.wbKelvin)
        s.wbAuto = p.getBoolean("wbAuto", s.wbAuto)
        // EV has no Auto and no Lock anymore: a stored Auto
        // migrates to manual 0, a stored locked EV migrates to
        // that value as the manual slider value.
        s.exposureCompensationEv = when {
            p.getBoolean("evLocked", false) ->
                p.getFloat("lockedEv", p.getFloat("ev", 0f))
            p.getBoolean("evAuto", false) -> 0f
            else -> p.getFloat("ev", s.exposureCompensationEv)
        }.takeIf { it.isFinite() } ?: 0f
        s.histogramEnabled = p.getBoolean("histogram", s.histogramEnabled)
        s.zebraEnabled = p.getBoolean("zebra", s.zebraEnabled)
        s.peakingEnabled = p.getBoolean("peaking", s.peakingEnabled)
        s.falseColorEnabled = p.getBoolean("falseColor", s.falseColorEnabled)
        s.tapFocusEnabled = p.getBoolean("tapFocus", s.tapFocusEnabled) &&
            s.focusControl == FocusControl.TAP && !s.focusLocked
        if (s.focusControl == FocusControl.TAP) {
            s.tapFocusU = p.getFloat("tapFocusU", s.tapFocusU)
            s.tapFocusV = p.getFloat("tapFocusV", s.tapFocusV)
            s.tapExposureU = p.getFloat("tapExposureU", s.tapExposureU)
            s.tapExposureV = p.getFloat("tapExposureV", s.tapExposureV)
        }
        s.videoCodec = enum("videoCodec", VideoCodecChoice.values(), s.videoCodec)
        s.videoBitrateMbps = p.getInt("bitrateMbps", s.videoBitrateMbps)
        // Migrasi format lama yang sudah dihapus (RAW_DNG, DIRECT_LOG)
        // ke Video dengan toggle LOG menyala, sesuai perilaku terakhirnya.
        if (p.getString("captureFormat", null) in setOf("RAW_DNG", "DIRECT_LOG")) {
            s.logEnabled = true
        }
        s.captureFormat = CaptureFormat.VIDEO
        s.torchEnabled = p.getBoolean("torch", s.torchEnabled)
        s.zoomRatio = ZoomMath.clampZoom(p.getFloat("zoomRatio", s.zoomRatio))
        return true
    }

    fun save(context: android.content.Context, s: LensSettings) {
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit()
            .putInt("baseWidth", s.baseResolution.width)
            .putInt("baseHeight", s.baseResolution.height)
            .putString("aspectRatio", s.aspectRatio.name)
            .putInt("fps", s.fps)
            .putString("stabilizerMode", s.stabilizerMode.name)
            .putInt("rustEisStrength", s.rustEisStrength.coerceIn(0, 100))
            .putFloat("gyroBiasX", s.gyroBiasX)
            .putFloat("gyroBiasY", s.gyroBiasY)
            .putFloat("gyroBiasZ", s.gyroBiasZ)
            .putBoolean("gyroCalibrated", s.gyroCalibrated)
            .putBoolean("manualEnabled", s.manualEnabled)
            .putBoolean("logEnabled", s.logEnabled)
            .putString("focusControl", s.focusControl.name)
            .remove("focusManualEnabled")
            .putFloat("focusDiopters", s.focusDiopters)
            .putBoolean("focusLocked", s.focusLocked)
            .putBoolean("landscapeFocus", s.landscapeFocus)
            .putFloat("lockedFocusDiopters", s.lockedFocusDiopters)
            .putInt("iso", s.iso)
            .putBoolean("isoLocked", s.isoLocked)
            .putInt("lockedIso", s.lockedIso)
            .putBoolean("isoAuto", s.isoAuto)
            .putBoolean("shutterLocked", s.shutterLocked)
            .putLong("lockedExposureTimeNs", s.lockedExposureTimeNs)
            .putBoolean("shutterAuto", s.shutterAuto)
            .putBoolean("wbLocked", s.wbLocked)
            .putInt("lockedWbKelvin", s.lockedWbKelvin)
            .putBoolean("wbLockFromAuto", s.wbLockFromAuto)
            .remove("evLocked")
            .remove("lockedEv")
            .remove("evAuto")
            .putLong("exposureTimeNs", s.exposureTimeNs)
            .putString("wbPreset", s.wbPreset.name)
            .putInt("wbKelvin", s.wbKelvin)
            .putBoolean("wbAuto", s.wbAuto)
            .putFloat("ev", s.exposureCompensationEv)
            .putBoolean("histogram", s.histogramEnabled)
            .putBoolean("zebra", s.zebraEnabled)
            .putBoolean("peaking", s.peakingEnabled)
            .putBoolean("falseColor", s.falseColorEnabled)
            .putBoolean("tapFocus", s.tapFocusEnabled)
            .putFloat("tapFocusU", s.tapFocusU)
            .putFloat("tapFocusV", s.tapFocusV)
            .putFloat("tapExposureU", s.tapExposureU)
            .putFloat("tapExposureV", s.tapExposureV)
            .putString("videoCodec", s.videoCodec.name)
            .putInt("bitrateMbps", s.videoBitrateMbps)
            .putString("captureFormat", s.captureFormat.name)
            .putBoolean("torch", s.torchEnabled)
            .putFloat("zoomRatio", ZoomMath.clampZoom(s.zoomRatio))
            .apply()
    }
}
