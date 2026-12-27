package com.leunami.aetherlens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.ImageButton
import android.widget.ImageView
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.os.Bundle
import android.util.Size
import android.view.OrientationEventListener
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.ProgressBar
import java.util.concurrent.Executors
import kotlin.math.log10
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

/**
 * UI kamera hitam bersih, tanpa tombol ganti kamera.
 *
 * Activity, dock, chip, dan preview selalu tegak portrait dan tidak
 * ikut berputar saat HP dimiringkan. Rotasi fisik hanya dibaca saat
 * tombol rekam ditekan untuk menentukan orientasi file hasil.
 * Bar mode standar di atas tombol rekam, panel manual muncul hanya
 * saat chip Manual diklik.
 */
class MainActivity : AppCompatActivity() {

    private val settings = LensSettings()
    private lateinit var engine: CameraEngine

    /** 0 portrait, 90 landscape kanan, 270 landscape kiri. */
    private var deviceOrientation = 0
    private var orientationListener: OrientationEventListener? = null
    private var lastShownActualFps = 0.0

    /** Panel manual terbuka atau tidak. Terpisah dari nilai manualnya:
        menutup panel tidak membatalkan pengaturan yang sudah dipilih. */
    private var manualPanelOpen = false
    /** Menu preset WB di dalam panel manual terbuka atau tidak. */
    private var wbMenuOpen = false
    /** Video terakhir hasil rekaman, untuk thumbnail shortcut galeri. */
    private var lastRecordingUri: Uri? = null
    /** Menu rasio terbuka atau tidak. Grid hanya toggle 3x3. */
    private var ratioMenuOpen = false
    private var stabMenuOpen = false
    private var monitorMenuOpen = false
    /** Analisis monitoring dibatasi resolusi dan frekuensi, satu
        frame pada satu waktu, supaya preview dan rekam tidak jank. */
    private val monitorHandler = Handler(Looper.getMainLooper())
    private val monitorExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var monitorAnalysisBusy = false
    private var monitorPollCount = 0
    private var monitorLoopRunning = false
    private var cachedStorageText = ""
    /** Pemberitahuan dalam aplikasi di kanan tombol record. */
    private val noticeHandler = Handler(Looper.getMainLooper())
    private var noticeHideRunnable: Runnable? = null

    /**
     * Ruang aman frame aktif: di bawah dock atas
     * sampai di atas bar bawah, dalam piksel layar. Diukur ulang tiap
     * layout berubah di applyPreviewTransform. Garis rasio, sudut
     * aksen, dan grid 3x3 tidak pernah keluar dari ruang ini.
     * 0 berarti belum terukur, overlay memakai seluruh tinggi.
     */
    private var frameSafeTopPx = 0f
    private var frameSafeBottomPx = 0f
    /** Skala koreksi aspek TextureView di applyPreviewTransform.
        Tap harus membalik skala ini supaya titik jari sama persis
        dengan titik konten preview yang dimetering HAL. */
    private var previewTransformScaleX = 1f
    private var previewTransformScaleY = 1f

    // Diisi dari deteksi kemampuan perangkat, bukan daftar tetap.
    // HP lain hanya ditawari resolusi dan fps yang HAL-nya benar buka.
    private lateinit var capabilities: CameraCapabilities
    private var resolutions: List<Pair<Size, String>> = listOf(Size(1920, 1080) to "1080p")
    private var resolutionIndex = 0
    private var fpsOptions: List<Int> = listOf(30)
    private var fpsIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.install(this)
        setContentView(R.layout.activity_main)

        val preview = findViewById<TextureView>(R.id.preview)

        capabilities = CameraCapabilities.probe(this)
        // Batas ISO asli dicatat sejak dibuka: logikal dan fisik
        // utama terpisah, fallback tidak menyamar sebagai asli.
        DebugLog.log(capabilities.isoRangeSummary())
        settings.fullSensorAspect = capabilities.fullSensorAspect
        resolutions = capabilities.supportedResolutions
        fpsOptions = capabilities.supportedFps
        // Pulihkan pengaturan terakhir setiap aplikasi dibuka.
        // Default LensSettings hanya pemasangan pertama, tidak
        // ada default paksa yang menimpa pilihan user. Nilai
        // tersimpan hanya di-clamp ke batas HAL perangkat ini.
        val restored = LensSettingsStore.load(this, settings)
        if (!restored) {
            // First install only: standard target class gets
            // 1080p60 when HAL and encoder really support it,
            // otherwise 1080p30; weaker devices step down to
            // their real ceiling. Restored user settings are
            // never overwritten by this default.
            val default = RecordConfigLogic.defaultConfig(
                resolutions.map { it.first.width to it.first.height },
                fpsOptions,
                EncoderProbe.supports(
                    VideoCodecChoice.H264.mime, 1920, 1080, 60
                )
            )
            settings.baseResolution = Size(default.width, default.height)
            settings.fps = default.fps
            settings.videoCodec = VideoCodecChoice.H264
            val shutterNs = 1_000_000_000L / (2L * default.fps)
            settings.exposureTimeNs = shutterNs
            settings.lockedExposureTimeNs = shutterNs
            DebugLog.log(
                "First-install default ${default.width}x" +
                    "${default.height} ${default.fps}fps H.264"
            )
        }
        // Zoom tersimpan di bawah 1x dari versi lama migrasi ke 1x.
        settings.zoomRatio = ZoomMath.clampZoom(settings.zoomRatio)
        resolutionIndex = resolutions.indexOfFirst {
            it.first.width == settings.baseResolution.width &&
                it.first.height == settings.baseResolution.height
        }.takeIf { it >= 0 }
            ?: resolutions.indices.minByOrNull { i ->
                kotlin.math.abs(
                    resolutions[i].first.width.toLong() *
                        resolutions[i].first.height -
                        settings.baseResolution.width.toLong() *
                        settings.baseResolution.height
                )
            } ?: 0
        settings.baseResolution = resolutions[resolutionIndex].first
        settings.videoSize = capabilities
            .chooseRecordSize(settings.baseResolution, settings.aspectRatio).size
        settings.fps = RustCore.nearestFps(fpsOptions, settings.fps)
        fpsIndex = fpsOptions.indexOf(settings.fps).coerceAtLeast(0)
        settings.iso = settings.iso.coerceIn(
            capabilities.isoMin, capabilities.isoMax
        )
        settings.exposureTimeNs = ShutterMath.quantize(
            settings.exposureTimeNs,
            capabilities.exposureMinNs, capabilities.exposureMaxNs
        )
        settings.lockedExposureTimeNs = ShutterMath.quantize(
            settings.lockedExposureTimeNs,
            capabilities.exposureMinNs, capabilities.exposureMaxNs
        )
        if (!capabilities.manualSensor) { settings.isoAuto = true; settings.shutterAuto = true; settings.syncManualEnabled() }
        if (!capabilities.manualFocus) {
            // No manual focus in this HAL: controls disable
            // with a stated reason, tap/landscape/lock clear,
            // and the engine writes no focus keys at all.
            settings.focusControl = FocusControl.MANUAL
            settings.focusLocked = false
            settings.landscapeFocus = false
            settings.tapFocusEnabled = false
            settings.tapFocusU = -1f; settings.tapFocusV = -1f
        }
        val maxFocus = capabilities.maxFocusDiopters.takeIf { it > 0f }
        if (maxFocus != null) {
            settings.focusDiopters =
                settings.focusDiopters.coerceIn(0f, maxFocus)
            settings.lockedFocusDiopters =
                settings.lockedFocusDiopters.coerceIn(0f, maxFocus)
        }
        // EIS only. If neither HAL EIS nor a gyroscope is
        // available, a stored EIS ON migrates to OFF and the
        // toggle disables with the reason shown in the menu.
        val eisAvailable = capabilities.eisSupported ||
            (getSystemService(android.content.Context.SENSOR_SERVICE)
                as android.hardware.SensorManager)
                .getDefaultSensor(
                    android.hardware.Sensor.TYPE_GYROSCOPE
                ) != null
        if (!eisAvailable) {
            settings.stabilizerMode = StabilizerMode.OFF
        }
        if (!capabilities.manualWhiteBalance) {
            settings.wbAuto = true
            settings.wbPreset = WbPreset.AUTO
        }
        if (!capabilities.manualPostProcessing ||
            !capabilities.manualWhiteBalance ||
            capabilities.tonemapMaxCurvePoints < 5
        ) {
            // LOG tidak boleh diam-diam jadi normal bila kurva
            // tidak didukung HAL.
            settings.logEnabled = false
        }
        if (!capabilities.torchSupported) settings.torchEnabled = false
        if (restored) {
            DebugLog.log("Last camera settings restored")
        }

        engine = CameraEngine(
            context = this,
            previewView = preview,
            settings = settings,
            capabilitiesIn = capabilities,
            onStatus = { msg ->
                // Semua pesan status penting tampil di area
                // pemberitahuan dalam aplikasi di kanan tombol
                // record, bukan toast sistem melayang.
                runOnUiThread { if (!isDestroyed) toast(msg) }
            },
            onRecordingSaved = { uri ->
                lastRecordingUri = uri
                loadGalleryThumbnail(uri)
            },
            onRecordingStateChanged = { recording ->
                runOnUiThread { if (!isDestroyed) setRecordingVisual(recording) }
            },
            onFormatChanged = {
                runOnUiThread {
                    if (!isDestroyed) {
                        cachedStorageText = ""
                        refreshChipStates()
                        updateMonitorInfo(forceStorage = true)
                    }
                }
            },
            onIsoTapLockChanged = { locked ->
                runOnUiThread {
                    if (!isDestroyed) {
                        findViewById<Button>(R.id.btnIsoAuto).text =
                            if (locked) "AUTO \u25cf" else "AUTO"
                    }
                }
            },
            onTapFocusLockChanged = { distance ->
                runOnUiThread {
                    if (!isDestroyed) {
                        findViewById<TextView>(R.id.valueFocus).text =
                            if (distance != null) {
                                "LOCK %.2f".format(distance)
                            } else "%.2f".format(settings.focusDiopters)
                        findViewById<Button>(R.id.btnTapFocus).text =
                            if (distance != null) {
                                "Tap Focus \u25cf"
                            } else "Tap Focus"
                    }
                }
            },
            onActualFps = { fps ->
                // Chip monitoring di dock atas saja, diperbarui hemat.
                if (kotlin.math.abs(fps - lastShownActualFps) >= 0.1) {
                    lastShownActualFps = fps
                    runOnUiThread {
                        if (!isDestroyed) {
                            findViewById<Button>(R.id.btnMonitor).text =
                                "%.1f".format(fps)
                        }
                    }
                }
            }
        )

        // Edge-to-edge Android 16: dock digeser inset manual.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        applyWindowInsets()
        applyCapabilities()
        loadLastRecordingThumbnail()
        // Garis rasio dan grid menunjukkan area yang benar-benar
        // terekam, selalu utuh di antara dock atas dan bar bawah.
        // Dihitung ulang tiap ukuran layar berubah.
        findViewById<View>(R.id.mainLayout)
            .addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                applyPreviewTransform()
            }
        wireButtons()
        wireMonitor()
        wireSliders()
        syncSlidersFromSettings()
        if (settings.videoCodec == VideoCodecChoice.HEVC &&
            !engine.codecSupported(VideoCodecChoice.HEVC)
        ) {
            settings.videoCodec = VideoCodecChoice.H264
            toast("H.265 is not supported by the encoder for this configuration, using H.264")
        }
        if (capabilities.oisPresent && !capabilities.oisOffSupported) {
            toast("Stabilization is EIS only; this HAL does not expose OIS OFF, so optical stabilization cannot be disabled from the app")
        }
        if (engine.availableEisPath() == EisPath.UNAVAILABLE) {
            toast("EIS is not available on this device: no HAL EIS and no gyroscope")
        }
        // Preview selalu portrait: pinggir frame dan grid tegak
        // mengikuti rasio preview sejak frame pertama.
        syncGridOverlay()
        refreshChipStates()
        watchOrientation()

        if (hasPermissions()) engine.start()
        requestPermissions()
    }

    override fun onResume() {
        super.onResume()
        syncGridOverlay()
        refreshChipStates()
        orientationListener?.enable()
        startMonitorLoop()
        if (::engine.isInitialized && hasPermissions()) engine.start()
        loadLastRecordingThumbnail()
    }

    override fun onPause() {
        LensSettingsStore.save(this, settings)
        // Kamera dan loop monitor tidak jalan di background.
        // Rekaman aktif difinalisasi engine.stop, bukan dibiarkan
        // merekam tanpa UI terlihat.
        orientationListener?.disable()
        monitorHandler.removeCallbacksAndMessages(null)
        monitorLoopRunning = false
        if (::engine.isInitialized) engine.stop()
        super.onPause()
    }

    override fun onDestroy() {
        orientationListener?.disable()
        monitorHandler.removeCallbacksAndMessages(null)
        monitorLoopRunning = false
        monitorExecutor.shutdownNow()
        if (::engine.isInitialized) engine.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    /** Dock melayang tidak boleh tertutup notch atau navigation bar. */
    private fun applyWindowInsets() {
        val main = findViewById<View>(R.id.mainLayout)
        val topDock = findViewById<LinearLayout>(R.id.topDock)
        val density = resources.displayMetrics.density
        ViewCompat.setOnApplyWindowInsetsListener(main) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout()
            )
            val topParams = topDock.layoutParams as FrameLayout.LayoutParams
            topParams.topMargin = bars.top + (12 * density).toInt()
            topDock.layoutParams = topParams
            // Inset kiri/kanan (cutout samping, gesture bar) jadi
            // padding dock supaya chip tidak masuk area aman
            // perangkat di layar sempit maupun lebar.
            val sidePad = (18 * density).toInt()
            topDock.setPadding(
                bars.left + sidePad, topDock.paddingTop,
                bars.right + sidePad, topDock.paddingBottom
            )
            // Bar bawah full width menempel tepi layar: inset navigasi
            // jadi padding di dalam bar, bukan celah di bawahnya.
            val bottomDock = findViewById<LinearLayout>(R.id.bottomDock)
            bottomDock.setPadding(
                bars.left + sidePad,
                bottomDock.paddingTop,
                bars.right + sidePad,
                bars.bottom + (12 * density).toInt()
            )
            // Inset mengubah posisi dan tinggi dock tanpa mengubah
            // ukuran layar, jadi ruang aman frame dihitung ulang
            // sesudah layout berikutnya, bukan dari posisi lama.
            main.post { applyPreviewTransform() }
            insets
        }
    }

    /**
     * Universal: fitur yang tidak didukung HP ini dimatikan dan diberi
     * label jujur, bukan disembunyikan diam-diam atau dipaksakan.
     */
    private fun applyCapabilities() {
        // Lensa utama tetap terkunci di engine, tanpa badge di UI.
        findViewById<Button>(R.id.btnResolution).text = resolutions[resolutionIndex].second
        findViewById<Button>(R.id.btnFps).text = "${settings.fps} FPS"

        fun disable(view: View, label: String? = null) {
            view.isEnabled = false
            view.alpha = 0.38f
            if (view is Button && label != null) view.text = label
        }
        // Manual controls the HAL cannot back stay disabled
        // with the reason written in the panel, never a
        // dead slider without explanation.
        val unsupported = buildList {
            if (!capabilities.manualFocus) {
                add("MANUAL FOCUS (HAL DEFAULT FOCUS)")
            }
            if (!capabilities.manualSensor) add("ISO/SHUTTER")
            if (!capabilities.manualWhiteBalance) add("WHITE BALANCE")
        }
        val note = findViewById<TextView>(R.id.manualCapabilityNote)
        if (unsupported.isEmpty()) {
            note.visibility = View.GONE
        } else {
            note.visibility = View.VISIBLE
            note.text = "NOT SUPPORTED BY THIS DEVICE HAL: " +
                unsupported.joinToString(" · ")
        }
        if (!capabilities.manualPostProcessing ||
            !capabilities.manualWhiteBalance
        ) {
            disable(findViewById(R.id.btnLog), "LOG")
        }
        if (!capabilities.anyManual) {
            disable(findViewById(R.id.btnManual), "AUTO")
        }
        // Focus control state is centralized in
        // refreshChipStates: live only when the HAL really
        // supports manual focus, held only by Lock otherwise.
        if (!capabilities.manualSensor) {
            listOf(R.id.seekIso, R.id.seekShutter, R.id.btnIsoMinus,
                R.id.btnIsoPlus, R.id.btnIsoAuto, R.id.btnIsoLock,
                R.id.btnShutterMinus, R.id.btnShutterPlus,
                R.id.btnShutterAuto, R.id.btnShutterLock)
                .forEach { disable(findViewById(it)) }
            findViewById<TextView>(R.id.labelIso).alpha = 0.38f
            findViewById<TextView>(R.id.labelShutter).alpha = 0.38f
            findViewById<TextView>(R.id.valueIso).text = "AUTO"
            findViewById<TextView>(R.id.valueShutter).text = "AUTO"
        }
        if (!capabilities.manualWhiteBalance) {
            listOf(R.id.seekWb, R.id.btnWbMinus, R.id.btnWbPlus,
                R.id.btnWbLock)
                .forEach { disable(findViewById(it)) }
            disable(findViewById(R.id.btnWbPreset), "PRESETS \u25be")
            wbPresetButtons().forEach { (button, _) -> disable(button) }
            findViewById<TextView>(R.id.labelWb).alpha = 0.38f
            findViewById<TextView>(R.id.valueWb).text = "AUTO"
        }
    }

    /** Satu tempat untuk semua state visual chip di dock. */
    private fun refreshChipStates() {
        LensSettingsStore.save(this, settings)
        // Chip stabilizer menunjukkan mode terpilih, menyala saat EIS
        // mati. Teks chip adalah yang diminta, konfirmasi HAL datang
        // lewat toast dari CaptureResult, jadi keduanya tidak dicampur.
        val btnTorch = findViewById<ImageButton>(R.id.btnTorch)
        btnTorch.isSelected = settings.torchEnabled
        btnTorch.alpha = if (capabilities.torchSupported) 1f else 0.35f
        btnTorch.setColorFilter(
            if (settings.torchEnabled) 0xFFFFD60A.toInt()
            else 0xFFFFFFFF.toInt()
        )
        // Zoom terpilih menyala kuning di pill 1x/2x/3x/5x.
        listOf(
            R.id.btnZoom1 to 1f,
            R.id.btnZoom2 to 2f,
            R.id.btnZoom3 to 3f, R.id.btnZoom5 to 5f
        ).forEach { (id, level) ->
            findViewById<Button>(id).isSelected =
                settings.zoomRatio == level
        }
        val btnEis = findViewById<Button>(R.id.btnEis)
        btnEis.text = settings.stabilizerMode.chipLabel
        btnEis.isSelected = settings.stabilizerMode.eisOn
        val availablePath = engine.availableEisPath()
        stabButtons().forEach { (button, mode) ->
            button.isSelected = mode == settings.stabilizerMode
            val enabled = mode == StabilizerMode.OFF ||
                availablePath != EisPath.UNAVAILABLE
            button.isEnabled = enabled
            button.alpha = if (enabled) 1f else 0.38f
        }
        findViewById<TextView>(R.id.stabPathNote).text =
            if (settings.stabilizerMode.eisOn) {
                engine.eisPath().label
            } else if (availablePath == EisPath.UNAVAILABLE) {
                EisPath.UNAVAILABLE.label
            } else {
                "EIS OFF · " + availablePath.label
            }
        // Strength only exists on the Rust fallback path.
        findViewById<LinearLayout>(R.id.rustEisStrengthRow).visibility =
            if (engine.eisPath() == EisPath.RUST) {
                View.VISIBLE
            } else {
                View.GONE
            }
        findViewById<TextView>(R.id.valueRustEisStrength).text =
            settings.rustEisStrength.toString()
        val seekStrength = findViewById<SeekBar>(R.id.seekRustEisStrength)
        if (seekStrength.progress != settings.rustEisStrength) {
            seekStrength.progress = settings.rustEisStrength
        }
        // Chip LOG toggle sendiri di bar mode, menyala aksen dan
        // bertitik saat aktif.
        val btnLog = findViewById<Button>(R.id.btnLog)
        btnLog.isSelected = settings.logActive
        btnLog.text = if (settings.logActive) "LOG ●" else "LOG"
        // Chip Manual menyala saat panel terbuka. Kalau panel tertutup
        // tapi nilai manual masih aktif, titik menandainya.
        val btnManual = findViewById<Button>(R.id.btnManual)
        val manualActive = settings.manualEnabled || settings.focusControl == FocusControl.MANUAL ||
            settings.focusLocked || !settings.wbAuto
        btnManual.isSelected = manualPanelOpen
        if (capabilities.anyManual) {
            btnManual.text = if (!manualPanelOpen && manualActive) "MANUAL \u25cf" else "MANUAL"
        }
        // Chip menunjukkan keluarga rasio. Preview selalu portrait,
        // file mengikuti rotasi awal rekaman. Chip Grid adalah
        // toggle 3x3 saja, menyala aksen saat aktif.
        // Resolusi dan rasio normal di Video.
        val btnResolutionChip = findViewById<Button>(R.id.btnResolution)
        btnResolutionChip.isEnabled = true
        btnResolutionChip.alpha = 1f
        btnResolutionChip.text = resolutions[resolutionIndex].second
        findViewById<Button>(R.id.btnFps).text = "${settings.fps} FPS"
        val btnRatioChip = findViewById<Button>(R.id.btnRatio)
        btnRatioChip.isEnabled = true
        btnRatioChip.alpha = 1f
        btnRatioChip.text = settings.aspectRatio.label
        ratioButtons().forEach { (button, ratio) ->
            button.isSelected = ratio == settings.aspectRatio
            button.text = ratio.label
            button.isEnabled = true
            button.alpha = 1f
        }
        val btnFocusLock = findViewById<Button>(R.id.btnFocusLock)
        btnFocusLock.isSelected = settings.focusLocked
        btnFocusLock.text = "LOCK"
        val btnLandscape = findViewById<Button>(R.id.btnFocusLandscape)
        btnLandscape.isSelected = settings.landscapeFocus
        btnLandscape.text = "LANDSCAPE"
        if (settings.landscapeFocus) {
            findViewById<TextView>(R.id.valueFocus).text = "LANDSCAPE"
        }
        findViewById<Button>(R.id.btnIsoAuto).isSelected = settings.isoAuto
        // Titik di AUTO: ISO terkunci di titik tap. Ketuk AUTO
        // lagi untuk melepas lock-nya.
        findViewById<Button>(R.id.btnIsoAuto).text =
            if (engine.isoTapLocked()) "AUTO \u25cf" else "AUTO"
        findViewById<Button>(R.id.btnShutterAuto).isSelected = settings.shutterAuto
        findViewById<Button>(R.id.btnIsoLock).isSelected = settings.isoLocked
        findViewById<Button>(R.id.btnShutterLock).isSelected = settings.shutterLocked
        findViewById<Button>(R.id.btnWbLock).isSelected = settings.wbLocked
        // State fokus dipulihkan eksplisit di sini, satu tempat. Bug
        // kemarin: sesudah Reset slider dan tombol Kunci terasa mati
        // karena none yang menegaskan ulang enabled dan alpha
        // keduanya, apalagi bila Reset ditekan saat terkunci (slider
        // sedang nonaktif dan meredup). Sekarang Reset, lock, dan
        // unlock semua lewat sini dan hasilnya selalu konsisten.
        // Menu Monitor dock atas: toggle menyala aksen, codec dan
        // bitrate menunjukkan pilihan yang akan dipakai rekaman.
        findViewById<Button>(R.id.btnMonHistogram).isSelected =
            settings.histogramEnabled
        findViewById<Button>(R.id.btnMonZebra).isSelected =
            settings.zebraEnabled
        findViewById<Button>(R.id.btnMonPeaking).isSelected =
            settings.peakingEnabled
        findViewById<Button>(R.id.btnMonFalseColor).isSelected =
            settings.falseColorEnabled
        findViewById<Button>(R.id.btnTapFocus).isSelected =
            settings.tapFocusEnabled
        findViewById<Button>(R.id.btnMonCodecH264).isSelected =
            settings.videoCodec == VideoCodecChoice.H264
        val btnH265 = findViewById<Button>(R.id.btnMonCodecH265)
        btnH265.isSelected =
            settings.videoCodec == VideoCodecChoice.HEVC
        // H.265 only when a real HEVC encoder supports the
        // selected size and frame rate, checked and cached
        // in the engine, never offered on hope.
        val hevcSupported = engine.codecSupported(VideoCodecChoice.HEVC)
        btnH265.isEnabled = hevcSupported
        btnH265.alpha = if (hevcSupported) 1f else 0.38f
        findViewById<Button>(R.id.btnMonBitrate).text =
            if (settings.videoBitrateMbps > 0) {
                "Bitrate ${settings.videoBitrateMbps}M"
            } else {
                "Bitrate Auto"
            }
        findViewById<Button>(R.id.btnMonitor).isSelected =
            settings.histogramEnabled || settings.zebraEnabled ||
                settings.peakingEnabled || settings.falseColorEnabled ||
                settings.tapFocusEnabled
        btnFocusLock.isEnabled = capabilities.manualFocus
        btnFocusLock.alpha = if (capabilities.manualFocus) 1f else 0.38f
        btnLandscape.isEnabled = capabilities.manualFocus
        btnLandscape.alpha = if (capabilities.manualFocus) 1f else 0.38f
        val btnTapFocus = findViewById<Button>(R.id.btnTapFocus)
        btnTapFocus.isEnabled = capabilities.manualFocus
        btnTapFocus.alpha = if (capabilities.manualFocus) 1f else 0.38f
        syncWbUi()

        val focusAlpha = when {
            !capabilities.manualFocus -> 0.38f
            settings.focusLocked -> 0.35f
            else -> 1f
        }
        val seekFocus = findViewById<SeekBar>(R.id.seekFocus)
        seekFocus.alpha = focusAlpha
        // Slider fokus bisa digeser kecuali Lock aktif atau
        // HAL memang tidak mendukung fokus manual.
        seekFocus.isEnabled =
            capabilities.manualFocus && !settings.focusLocked
        if (!capabilities.manualFocus) {
            findViewById<TextView>(R.id.valueFocus).text = "N/A"
        }
        // Indikator kunci tap: jarak exact yang ditahan.
        engine.tapLockedDistanceDiopters()?.let { distance ->
            findViewById<TextView>(R.id.valueFocus).text =
                "LOCK %.2f".format(distance)
        }
        seekFocus.isClickable = seekFocus.isEnabled
        seekFocus.isFocusable = seekFocus.isEnabled
        listOf(R.id.btnFocusMinus, R.id.btnFocusPlus).forEach {
            findViewById<Button>(it).isEnabled = seekFocus.isEnabled
            findViewById<Button>(it).alpha = focusAlpha
        }
        fun rowEnabled(seekId: Int, minusId: Int, plusId: Int,
                       locked: Boolean, supported: Boolean) {
            val enabled = supported && !locked
            listOf(seekId, minusId, plusId).forEach {
                findViewById<View>(it).isEnabled = enabled
                findViewById<View>(it).alpha =
                    if (!supported) 0.38f else if (locked) 0.45f else 1f
            }
        }
        rowEnabled(R.id.seekIso, R.id.btnIsoMinus, R.id.btnIsoPlus,
            settings.isoLocked, capabilities.manualSensor)
        rowEnabled(R.id.seekShutter, R.id.btnShutterMinus, R.id.btnShutterPlus,
            settings.shutterLocked, capabilities.manualSensor)
        rowEnabled(R.id.seekWb, R.id.btnWbMinus, R.id.btnWbPlus,
            settings.wbLocked, capabilities.manualWhiteBalance)
        findViewById<TextView>(R.id.labelFocus).alpha = focusAlpha
        findViewById<TextView>(R.id.valueFocus).alpha = focusAlpha

        // Bingkai tengah: terlihat saat fokus manual, aksen saat terkunci,
        // hilang saat AF auto. Ini tanda visual lock yang bisa dicek.
        val frame = findViewById<View>(R.id.focusFrame)
        frame.visibility =
            if (settings.focusControl == FocusControl.MANUAL || settings.focusLocked) View.VISIBLE else View.GONE
        frame.setBackgroundResource(
            if (settings.focusLocked) R.drawable.bg_focus_frame_locked
            else R.drawable.bg_focus_frame
        )
    }

    private fun wireButtons() {
        findViewById<Button>(R.id.btnAbout).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        findViewById<ImageButton>(R.id.btnRefreshCamera).setOnClickListener {
            if (engine.isRecording) {
                toast("Stop recording before refreshing the camera")
                return@setOnClickListener
            }
            toast("Refresh camera")
            engine.stop(); engine.start()
        }
        findViewById<ImageButton>(R.id.btnTorch).setOnClickListener {
            if (!capabilities.torchSupported) {
                toast("Flash/torch is not available on this device")
                return@setOnClickListener
            }
            settings.torchEnabled = !settings.torchEnabled
            toast(if (settings.torchEnabled) "Torch on" else "Torch off")
            refreshChipStates()
            engine.refreshSettings()
        }
        // Chip stabilizer membuka menu EIS OFF/ON saja.
        findViewById<Button>(R.id.btnEis).setOnClickListener {
            stabMenuOpen = !stabMenuOpen
            ratioMenuOpen = false
            monitorMenuOpen = false
            findViewById<LinearLayout>(R.id.monitorMenu).visibility = View.GONE
            findViewById<LinearLayout>(R.id.ratioMenu).visibility = View.GONE
            // Menu stabilizer selalu tepat di bawah dock atas,
            // bukan di bawah layar. Posisikan ulang dari dock
            // yang sebenarnya sebelum menu ditampilkan.
            val main = findViewById<View>(R.id.mainLayout)
            syncMonitorOverlay(main.width, main.height)
            val menu = findViewById<LinearLayout>(R.id.stabMenu)
            menu.rotation = 0f
            menu.visibility = if (stabMenuOpen) View.VISIBLE else View.GONE
            refreshChipStates()
        }
        stabButtons().forEach { (button, mode) ->
            button.setOnClickListener {
                if (engine.isRecording) {
                    toast("Stop recording before changing stabilization")
                    return@setOnClickListener
                }
                if (mode.eisOn &&
                    engine.availableEisPath() == EisPath.UNAVAILABLE
                ) {
                    toast("EIS is not available on this device: no HAL EIS and no gyroscope")
                    return@setOnClickListener
                }
                settings.stabilizerMode = mode
                stabMenuOpen = false
                findViewById<LinearLayout>(R.id.stabMenu).visibility =
                    if (stabMenuOpen) View.VISIBLE else View.GONE
                val oisNote = if (capabilities.oisOffSupported) {
                    "OIS requested off"
                } else {
                    "OIS OFF not exposed by this HAL"
                }
                toast(
                    when {
                        mode == StabilizerMode.OFF ->
                            "EIS off, $oisNote"
                        engine.eisPath() == EisPath.HAL ->
                            "HAL EIS on, $oisNote"
                        else ->
                            "Rust EIS fallback on, strength " +
                                "${settings.rustEisStrength}, $oisNote"
                    }
                )
                refreshChipStates()
                // Sesi dibuat ulang supaya mode masuk sebagai session
                // parameter sejak awal, bukan diubah di tengah sesi
                // yang bisa diabaikan HAL.
                engine.onStabilizerChanged()
                engine.resetStabilizerConfirmation()
                engine.stop(); engine.start()
            }
        }

        findViewById<SeekBar>(R.id.seekRustEisStrength)
            .setOnSeekBarChangeListener(slider { progress ->
                settings.rustEisStrength = progress.coerceIn(0, 100)
                refreshChipStates()
                engine.refreshSettings()
            })

        val btnResolution = findViewById<Button>(R.id.btnResolution)
        btnResolution.setOnClickListener {
            if (engine.isRecording) return@setOnClickListener toast("Stop recording before changing resolution")
            resolutionIndex = (resolutionIndex + 1) % resolutions.size
            settings.baseResolution = resolutions[resolutionIndex].first
            btnResolution.text = resolutions[resolutionIndex].second
            applyAspectRatio(announce = false)
            if (settings.videoCodec == VideoCodecChoice.HEVC &&
                !engine.codecSupported(VideoCodecChoice.HEVC)
            ) {
                settings.videoCodec = VideoCodecChoice.H264
                toast("H.265 is not supported by the encoder at this resolution, using H.264")
            }
            engine.stop(); engine.start()
        }

        findViewById<Button>(R.id.btnMonitor).setOnClickListener {
            monitorMenuOpen = !monitorMenuOpen
            ratioMenuOpen = false
            stabMenuOpen = false
            findViewById<LinearLayout>(R.id.ratioMenu).visibility = View.GONE
            findViewById<LinearLayout>(R.id.stabMenu).visibility = View.GONE
            findViewById<LinearLayout>(R.id.monitorMenu).visibility =
                if (monitorMenuOpen) View.VISIBLE else View.GONE
            if (monitorMenuOpen) {
                updateMonitorInfo(forceStorage = true)
                val main = findViewById<View>(R.id.mainLayout)
                syncMonitorOverlay(main.width, main.height)
                findViewById<LinearLayout>(R.id.monitorMenu).post {
                    applyMenuRotation()
                }
            }
            refreshChipStates()
        }
        val btnFps = findViewById<Button>(R.id.btnFps)
        btnFps.setOnClickListener {
            if (engine.isRecording) {
                toast("Stop recording before changing frame rate")
                return@setOnClickListener
            }
            fpsIndex = (fpsIndex + 1) % fpsOptions.size
            settings.fps = fpsOptions[fpsIndex]
            btnFps.text = "${settings.fps} FPS"
            if (settings.videoCodec == VideoCodecChoice.HEVC &&
                !engine.codecSupported(VideoCodecChoice.HEVC)
            ) {
                settings.videoCodec = VideoCodecChoice.H264
                toast("H.265 is not supported by the encoder at this frame rate, using H.264")
            }
            refreshChipStates()
            engine.refreshSettings()
        }

        findViewById<Button>(R.id.btnLog).setOnClickListener {
            if (engine.isRecording) {
                toast("Stop recording before changing LOG")
                return@setOnClickListener
            }
            if (!capabilities.manualPostProcessing ||
                !capabilities.manualWhiteBalance ||
                capabilities.tonemapMaxCurvePoints < 5
            ) {
                toast("LOG is not supported on this device")
                return@setOnClickListener
            }
            val before = settings.logEnabled
            settings.logEnabled = !settings.logEnabled
            try {
                toast(
                    if (settings.logEnabled)
                        "LOG with an S-Log3-like curve on, not genuine S-Log3, waiting for HAL confirmation"
                    else
                        "LOG off, normal color"
                )
                // fps dan shutter tidak disentuh, tetap pilihan user.
                refreshChipStates()
                engine.refreshSettings()
            } catch (e: Exception) {
                settings.logEnabled = before
                refreshChipStates()
                toast(
                    "LOG failed to apply " +
                        "(${e.javaClass.simpleName}: ${e.message}), " +
                        "returning to normal color"
                )
                try { engine.refreshSettings() } catch (e2: Exception) { }
            }
        }

        findViewById<Button>(R.id.btnLog).setOnLongClickListener {
            toast(
                when {
                    capabilities.vendorLogRequestKeyExposed ||
                        capabilities.vendorLogSessionKeyExposed ->
                        "Vendor LOG key detected " +
                            "(request=" +
                            "${capabilities.vendorLogRequestKeyExposed}, " +
                            "session=" +
                            "${capabilities.vendorLogSessionKeyExposed}), " +
                            "type not exposed by the public Camera2 API, " +
                            "not attempted and not claimed"
                    else ->
                        "Vendor LOG key not detected in this HAL"
                }
            )
            true
        }

        // Zoom smooth 1x/2x/3x/5x crop digital lensa utama.
        listOf(
            R.id.btnZoom1 to 1f,
            R.id.btnZoom2 to 2f,
            R.id.btnZoom3 to 3f, R.id.btnZoom5 to 5f
        ).forEach { (id, level) ->
            findViewById<Button>(id).setOnClickListener {
                engine.setZoom(level)
                refreshChipStates()
            }
        }

        findViewById<Button>(R.id.btnManual).setOnClickListener {
            manualPanelOpen = !manualPanelOpen
            val panel = findViewById<LinearLayout>(R.id.manualPanel)
            if (manualPanelOpen) {
                syncSlidersFromSettings()
                syncEvUi()
                // Batalkan animasi tutup yang masih jalan, kalau tidak
                // withEndAction-nya menyembunyikan panel yang baru dibuka
                // dan kontrol di dalamnya terasa mati.
                panel.animate().cancel()
                // Jangan bringToFront(): panel dan dock bawah adalah
                // anak LinearLayout vertikal yang sama, jadi mengubah
                // urutan anak memindahkan panel ke bawah dock dan
                // mendorong dock naik ke tengah. Perilaku sebelumnya:
                // urutan layout tetap, panel di atas dock. Elevation
                // saja cukup untuk gambar dan sentuhan di atas dock.
                panel.elevation = 12f * resources.displayMetrics.density
                panel.isClickable = true
                panel.visibility = View.VISIBLE
                DebugLog.log("Manual panel opened: focusControl=${settings.focusControl} lock=${settings.focusLocked} tap=${settings.tapFocusEnabled} sliderEnabled=${findViewById<SeekBar>(R.id.seekFocus).isEnabled}")
                panel.alpha = 0f
                // Posisi dan skala dihitung dari rotasi perangkat
                // supaya panel landscape utuh, tidak tercrop.
                panel.post { applyMenuRotation() }
                panel.animate().alpha(1f).setDuration(180).start()
            } else {
                wbMenuOpen = false
                findViewById<LinearLayout>(R.id.wbMenu).visibility = View.GONE
                panel.animate().alpha(0f).setDuration(150)
                    .withEndAction { panel.visibility = View.GONE }.start()
            }
            refreshChipStates()
        }

        findViewById<Button>(R.id.btnManualReset).setOnClickListener {
            // Reset never touches focus-Auto: it does not exist.
            // Focus stays manual at the last distance (pure logic
            // in LensSettings.resetManualPanel, unit tested).
            val hadTap = settings.tapFocusEnabled ||
                settings.tapFocusU >= 0f || settings.tapFocusV >= 0f
            settings.resetManualPanel()
            syncEvUi()
            if (hadTap) { syncGridOverlay(); engine.clearTapFocus() }
            findViewById<TextView>(R.id.valueFocus).text = "%.2f".format(settings.focusDiopters)
            // Posisi slider fokus disinkronkan ulang ke dioptri terakhir
            // dan state enabled/alpha slider plus tombol Kunci ditegaskan
            // lagi lewat refreshChipStates. Reset mengembalikan ISO/SS/WB ke auto, fokus tetap manual,
            // tapi slider dan kunci harus langsung bisa dipakai lagi.
            syncSlidersFromSettings()
            toast("Reset done; focus stays manual, no autofocus")
            refreshChipStates()
            engine.holdManualFocus()
        }

        val btnFocusLock = findViewById<Button>(R.id.btnFocusLock)
        btnFocusLock.setOnClickListener {
            settings.landscapeFocus = false
            if (settings.focusLocked) {
                settings.focusLocked = false
                settings.focusControl = FocusControl.MANUAL
                settings.focusDiopters = settings.lockedFocusDiopters
                findViewById<TextView>(R.id.valueFocus).text =
                    "%.2f".format(settings.focusDiopters)
                toast("Focus lock released, manual retained")
            } else {
                // Baca posisi slider saat ini langsung, bukan dioptri lama
                // di settings yang bisa basi sesudah Reset. Jadi Kunci
                // yang ditekan tepat sesudah Reset tetap mengunci jarak
                // yang terlihat di slider.
                val seekFocus = findViewById<SeekBar>(R.id.seekFocus)
                val max = engine.manualRanges().maxFocusDiopters
                    .takeIf { it > 0f } ?: capabilities.maxFocusDiopters
                settings.focusDiopters =
                    FocusRequestLogic.sliderDistance(seekFocus.progress, max)
                settings.lockedFocusDiopters = settings.focusDiopters
                settings.focusLocked = true
                settings.focusControl = FocusControl.MANUAL
                selectManualFocus()
                val d = settings.lockedFocusDiopters
                toast(
                    if (d > 0.05f) "Focus locked at approximately %.1f m".format(1f / d)
                    else "Focus locked at infinity"
                )
            }
            refreshChipStates()
            engine.refreshSettings()
        }

        findViewById<Button>(R.id.btnFocusLandscape)
            .setOnClickListener {
                if (settings.landscapeFocus) {
                    // Off: back to manual at the last distance.
                    settings.landscapeFocus = false
                    settings.focusControl = FocusControl.MANUAL
                    findViewById<TextView>(R.id.valueFocus).text =
                        "%.2f".format(settings.focusDiopters)
                    toast("Landscape focus off, manual retained")
                } else {
                    settings.landscapeFocus = true
                    settings.focusLocked = false
                    settings.focusControl = FocusControl.MANUAL
                    selectManualFocus()
                    toast("Landscape focus locked at infinity")
                }
                LensSettingsStore.save(this, settings)
                refreshChipStates()
                engine.refreshSettings()
            }

        // Klik WB membuka menu preset, klik lagi menutupnya.
        findViewById<Button>(R.id.btnWbPreset).setOnClickListener {
            wbMenuOpen = !wbMenuOpen
            val menu = findViewById<LinearLayout>(R.id.wbMenu)
            if (wbMenuOpen) {
                syncWbUi()
                menu.visibility = View.VISIBLE
                menu.alpha = 0f
                menu.animate().alpha(1f).setDuration(150).start()
            } else {
                menu.visibility = View.GONE
            }
            // Tinggi panel berubah, hitung ulang batas rotasi
            // landscape sesudah layout baru selesai.
            findViewById<LinearLayout>(R.id.manualPanel).post {
                applyMenuRotation()
            }
        }
        // Pilih preset langsung diterapkan lalu menu ditutup.
        wbPresetButtons().forEach { (button, preset) ->
            button.setOnClickListener {
                settings.wbLocked = false
                settings.wbLockFromAuto = false
                settings.applyWbPreset(preset)
                wbMenuOpen = false
                findViewById<LinearLayout>(R.id.wbMenu).visibility = View.GONE
                findViewById<LinearLayout>(R.id.manualPanel).post {
                    applyMenuRotation()
                }
                toast(
                    when {
                        settings.logActive ->
                            "WB selected; applies after LOG is turned off. LOG uses auto AWB"
                        preset == WbPreset.AUTO -> "WB Auto"
                        else -> "WB ${preset.label} ${preset.kelvin}K"
                    }
                )
                refreshChipStates()
                engine.refreshSettings()
            }
        }

        // Chip rasio membuka bar rasio seperti bar stabilizer,
        // tepat di bawah dock atas dan tidak rotate. Satu menu
        // terbuka pada satu waktu supaya tidak berantakan.
        findViewById<Button>(R.id.btnRatio).setOnClickListener {
            ratioMenuOpen = !ratioMenuOpen
            stabMenuOpen = false
            monitorMenuOpen = false
            findViewById<LinearLayout>(R.id.monitorMenu).visibility = View.GONE
            findViewById<LinearLayout>(R.id.stabMenu).visibility = View.GONE
            // Bar rasio selalu tepat di bawah dock atas seperti
            // bar stabilizer, bukan di bawah layar.
            val main = findViewById<View>(R.id.mainLayout)
            syncMonitorOverlay(main.width, main.height)
            val menu = findViewById<LinearLayout>(R.id.ratioMenu)
            menu.rotation = 0f
            menu.visibility = if (ratioMenuOpen) View.VISIBLE else View.GONE
            refreshChipStates()
        }
        ratioButtons().forEach { (button, ratio) ->
            button.setOnClickListener {
                if (engine.isRecording) {
                    toast("Stop recording before changing aspect ratio")
                    return@setOnClickListener
                }
                settings.aspectRatio = ratio
                ratioMenuOpen = false
                findViewById<LinearLayout>(R.id.ratioMenu).visibility = View.GONE
                applyAspectRatio(announce = true)
                refreshChipStates()
                engine.stop(); engine.start()
            }
        }
        findViewById<ImageView>(R.id.btnGallery).setOnClickListener {
            openGallery()
        }

        val btnRecord = findViewById<Button>(R.id.btnRecord)
        btnRecord.setOnClickListener {
            if (engine.isRecording) {
                engine.stopRecording()
            } else {
                // Rotasi dibaca sekali di sini, saat rekaman dimulai.
                // Memutar HP di tengah rekaman tidak mengubah file.
                engine.startRecording(recordingOrientationDegrees())
            }
        }
    }


    /**
     * Monitoring profesional dari dock atas saja: histogram, zebra,
     * focus peaking, false color, tap focus/exposure, codec, dan
     * bitrate. Semua overlay hanya preview dari sampel kecil,
     * tidak masuk file dan tidak menyentuh sesi kamera, jadi LOG
     * dan rekaman tidak regresi oleh monitoring.
     */
    private fun wireMonitor() {
        fun toggle(buttonId: Int, label: String, apply: (Boolean) -> Unit) {
            findViewById<Button>(buttonId).setOnClickListener {
                val view = findViewById<Button>(buttonId)
                val next = !view.isSelected
                apply(next)
                toast(
                    if (next) "$label on, preview only"
                    else "$label off"
                )
                syncGridOverlay()
                val main = findViewById<View>(R.id.mainLayout)
                syncMonitorOverlay(main.width, main.height)
                refreshChipStates()
            }
        }
        toggle(R.id.btnMonHistogram, "Histogram") {
            settings.histogramEnabled = it
        }
        toggle(R.id.btnMonZebra, "Zebra clipping") {
            settings.zebraEnabled = it
        }
        toggle(R.id.btnMonPeaking, "Focus peaking") {
            settings.peakingEnabled = it
        }
        toggle(R.id.btnMonFalseColor, "False color") {
            settings.falseColorEnabled = it
        }
        findViewById<Button>(R.id.btnTapFocus).setOnClickListener {
            if (!capabilities.manualFocus) {
                toast("Tap focus is not supported by this device HAL")
                return@setOnClickListener
            }
            settings.tapFocusEnabled = !settings.tapFocusEnabled
            if (!settings.tapFocusEnabled) {
                // Mati berarti kembali ke manual aktif: lock tap
                // dilepas, slider fokus dan tombol Lock hidup
                // lagi dengan dioptri terakhir. State eksklusif
                // tidak boleh tertinggal setengah mati.
                settings.tapFocusU = -1f
                settings.tapFocusV = -1f
                settings.tapExposureU = -1f
                settings.tapExposureV = -1f
                settings.focusLocked = false
                settings.focusControl = FocusControl.MANUAL
                findViewById<TextView>(R.id.valueFocus).text =
"%.2f".format(settings.focusDiopters)
                syncGridOverlay()
                engine.clearTapFocus()
                syncSlidersFromSettings()
                engine.refreshSettings()
            }
            toast(
                if (settings.tapFocusEnabled) {
                    "Tap focus on: tap once, one correction, immediate lock"
                } else {
                    "Tap focus off"
                }
            )
            refreshChipStates()
        }
        findViewById<Button>(R.id.btnMonClearTap).setOnClickListener {
            settings.tapFocusU = -1f
            settings.tapFocusV = -1f
            settings.tapExposureU = -1f
            settings.tapExposureV = -1f
            syncGridOverlay()
            engine.clearTapFocus()
            toast("Tap point cleared")
        }
        fun codecButton(buttonId: Int, choice: VideoCodecChoice) {
            findViewById<Button>(buttonId).setOnClickListener {
                if (engine.isRecording) {
                    toast("Stop recording before changing recording format")
                    return@setOnClickListener
                }
                if (settings.videoCodec == choice) return@setOnClickListener
                if (!engine.codecSupported(choice)) {
                    toast(
                        "${choice.label} is not supported by the encoder for " +
                            "${settings.videoSize.width}x${settings.videoSize.height} " +
                            "${settings.fps} fps, keeping ${settings.videoCodec.label}"
                    )
                    return@setOnClickListener
                }
                settings.videoCodec = choice
                toast("Recording format ${choice.label}, effective bitrate ${engine.effectiveBitrateBps() / 1_000_000} Mbps")
                refreshChipStates()
            }
        }
        codecButton(R.id.btnMonCodecH264, VideoCodecChoice.H264)
        codecButton(R.id.btnMonCodecH265, VideoCodecChoice.HEVC)
        findViewById<Button>(R.id.btnMonBitrate).setOnClickListener {
            if (engine.isRecording) {
                toast("Stop recording before changing bitrate")
                return@setOnClickListener
            }
            val options = listOf(0, 16, 30, 50, 80)
            val index = options.indexOf(settings.videoBitrateMbps)
                .takeIf { it >= 0 } ?: 0
            settings.videoBitrateMbps = options[(index + 1) % options.size]
            toast(
                "Bitrate " +
                    if (settings.videoBitrateMbps > 0) {
                        "${settings.videoBitrateMbps} Mbps requested, effective " +
                            "${engine.effectiveBitrateBps() / 1_000_000} Mbps"
                    } else {
                        "Auto, effective ${engine.effectiveBitrateBps() / 1_000_000} Mbps"
                    }
            )
            refreshChipStates()
        }
        wireEv()
        wireTapFocus()
        startMonitorLoop()
    }


    /** Slider EV di panel Manual, hanya untuk AE auto. */
    private fun wireEv() {
        val seek = findViewById<SeekBar>(R.id.seekEv)
        seek.max = 1000
        syncEvUi()
        seek.setOnSeekBarChangeListener(slider { progress -> applyEv(progress) })
        wireStepButtons(R.id.btnEvMinus, R.id.btnEvPlus, seek) { applyEv(it) }
        findViewById<Button>(R.id.btnEvReset).setOnClickListener {
            settings.exposureCompensationEv = 0f
            syncEvUi()
            engine.refreshSettings()
        }
    }

    private fun applyEv(progress: Int) {
        run {
            val minEv = capabilities.aeCompensationMin *
                capabilities.aeCompensationStepEv
            val maxEv = capabilities.aeCompensationMax *
                capabilities.aeCompensationStepEv
            if (capabilities.aeCompensationStepEv <= 0f || maxEv <= minEv) {
                toast("The HAL does not expose EV compensation")
                return
            }
            settings.exposureCompensationEv =
                minEv + (maxEv - minEv) * progress / 1000f
            syncEvUi(updateSlider = false)
            if (!settings.isoAuto && !settings.shutterAuto && capabilities.manualSensor) {
                toast("EV saved, but inactive with manual ISO and shutter")
            }
            engine.refreshSettings()
        }
    }

    private fun syncEvUi(updateSlider: Boolean = true) {
        val supported = capabilities.aeCompensationStepEv > 0f &&
            capabilities.aeCompensationMax > capabilities.aeCompensationMin
        val seek = findViewById<SeekBar>(R.id.seekEv)
        seek.isEnabled = supported
        seek.alpha = if (!supported) 0.38f else 1f
        listOf(R.id.btnEvMinus, R.id.btnEvPlus, R.id.btnEvReset).forEach {
            findViewById<Button>(it).isEnabled = seek.isEnabled
            findViewById<Button>(it).alpha = seek.alpha
        }
        findViewById<TextView>(R.id.valueEv).text =
            "%+.1f".format(settings.exposureCompensationEv)
        findViewById<TextView>(R.id.evInfo).text = when {
            !supported ->
                "The HAL does not expose EV compensation. EV is unavailable on this device."
            !settings.isoAuto && !settings.shutterAuto && capabilities.manualSensor ->
                "Manual ISO and shutter: EV is inactive. It is not an ND filter; clipped highlights cannot be recovered."
            else ->
                "EV works with Auto ISO or Auto shutter. Lower EV before highlights clip. It is not an ND filter; clipped highlights cannot be recovered."
        }
        if (updateSlider && supported) {
            val minEv = capabilities.aeCompensationMin *
                capabilities.aeCompensationStepEv
            val maxEv = capabilities.aeCompensationMax *
                capabilities.aeCompensationStepEv
            seek.progress = ((settings.exposureCompensationEv - minEv) /
                (maxEv - minEv) * 1000f).roundToInt().coerceIn(0, 1000)
        }
    }

    /** Ketuk sekali: satu koreksi fokus lalu kunci sampai tap
     * lagi. Tidak ada gestur tahan di preview sama sekali. */
    private fun wireTapFocus() {
        // Gestur tahan dihapus tuntas (1.0): none
        // long-press di preview, titik exposure lama dibersihkan.
        settings.tapExposureU = -1f
        settings.tapExposureV = -1f
        val preview = findViewById<TextureView>(R.id.preview)
        val detector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean =
                    settings.tapFocusEnabled

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    if (!settings.tapFocusEnabled) return false
                    val point = framePoint(e.x, e.y) ?: return false
                    // Eksklusif: memilih tap mematikan manual.
                    selectTapFocus()
                    if (capabilities.afMaxRegions <= 0) {
                        toast("The HAL does not expose AF regions; tap focus is not supported")
                        return true
                    }
                    settings.tapFocusU = point.first
                    settings.tapFocusV = point.second
                    syncGridOverlay()
                    refreshChipStates()
                    engine.triggerTapFocus()
                    toast("Focus at tap point")
                    return true
                }

            }
        )
        preview.setOnTouchListener { _, event ->
            if (settings.tapFocusEnabled) detector.onTouchEvent(event) else false
        }
    }

    /**
     * Titik sentuh ke koordinat ternormalisasi konten preview.
     *
     * Akar bug tap ngaco di 0.1.3: listener dipasang di TextureView
     * preview yang ukurannya persis frame rasio dan posisinya diberi
     * margin di dalam layar, jadi MotionEvent.x/y adalah koordinat
     * lokal preview, bukan koordinat layar. Kode lama memperlakukannya
     * sebagai koordinat layar lalu mengurangi frame.left/top, sehingga
     * tap di sepertiga bawah bergeser naik ke arah tengah dan marker
     * tidak pernah tepat di jari.
     *
     * Sekarang: bagi langsung dengan ukuran preview lokal, lalu balik
     * skala koreksi aspek TextureView (scale di sekitar tengah) supaya
     * yang disimpan adalah titik konten yang benar-benar terlihat di
     * bawah jari. Marker digambar dengan transform kebalikannya di
     * syncGridOverlay, jadi marker tetap tepat di jari.
     */
    private fun framePoint(x: Float, y: Float): Pair<Float, Float>? {
        val preview = findViewById<TextureView>(R.id.preview)
        if (preview.width <= 0 || preview.height <= 0) return null
        val viewU = x / preview.width
        val viewV = y / preview.height
        if (viewU < 0f || viewU > 1f || viewV < 0f || viewV > 1f) {
            return null
        }
        val u = 0.5f + (viewU - 0.5f) / previewTransformScaleX
        val v = 0.5f + (viewV - 0.5f) / previewTransformScaleY
        return u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f)
    }

    /** Koordinat konten tap ke koordinat tampil untuk marker. */
    private fun tapDisplayPoint(u: Float, v: Float): Pair<Float, Float> {
        if (u < 0f || v < 0f) return u to v
        return (0.5f + (u - 0.5f) * previewTransformScaleX) to
            (0.5f + (v - 0.5f) * previewTransformScaleY)
    }

    private fun anyMonitorEnabled(): Boolean =
        settings.histogramEnabled || settings.zebraEnabled ||
            settings.peakingEnabled || settings.falseColorEnabled

    /**
     * Loop monitoring hemat: sampel preview maksimum lebar 216 px,
     * sekitar 8 kali per detik, satu analisis pada satu waktu di
     * thread terpisah. Mati total bila none overlay aktif,
     * jadi default aplikasi tidak membayar biaya apa pun.
     */
    private fun startMonitorLoop() {
        if (monitorLoopRunning) return
        monitorLoopRunning = true
        val runnable = object : Runnable {
            override fun run() {
                if (isDestroyed || !monitorLoopRunning) return
                monitorPollCount++
                if (engine.isRecording || monitorMenuOpen) {
                    updateMonitorInfo(
                        forceStorage = monitorPollCount % 4 == 0
                    )
                }
                // Metering ISO perangkat lunak saat shutter manual
                // atau terkunci dan ISO Auto butuh sampel preview
                // walau none overlay: hanya ISO yang boleh
                // berubah, shutter tetap (AE HAL mati di engine).
                val isoMetering = engine.softwareAutoIsoActive()
                if ((anyMonitorEnabled() || isoMetering) &&
                    !monitorAnalysisBusy
                ) {
                    analyzePreviewSample()
                } else if (!anyMonitorEnabled()) {
                    val overlay = findViewById<MonitorOverlayView>(
                        R.id.monitorOverlay
                    )
                    if (overlay.maskBitmap != null) overlay.maskBitmap = null
                    val histogram = findViewById<HistogramView>(
                        R.id.histogramView
                    )
                    if (histogram.bins != null) histogram.bins = null
                }
                // Zebra butuh tracking rapat, false color/peaking
                // lebih berat jadi lebih jarang. Sampel kecil di
                // bawah menjaga preview tetap mulus.
                val delay = when {
                    isoMetering && !anyMonitorEnabled() -> 120L
                    settings.zebraEnabled && !settings.falseColorEnabled &&
                        !settings.peakingEnabled -> 66L
                    settings.falseColorEnabled || settings.peakingEnabled -> 160L
                    else -> 100L
                }
                monitorHandler.postDelayed(this, delay)
            }
        }
        monitorHandler.post(runnable)
    }

    private fun analyzePreviewSample() {
        val preview = findViewById<TextureView>(R.id.preview)
        if (!preview.isAvailable || preview.width <= 0 || preview.height <= 0) return
        // Preview sekarang persis frame rasio, jadi sampel langsung
        // dari TextureView tanpa crop pemetaan layar. Lebar kecil
        // 176 px cukup untuk zebra/false color dan jauh lebih
        // ringan daripada sampel layar penuh lama.
        val sampleWidth = 176
        val sampleHeight = (sampleWidth * preview.height / preview.width)
            .coerceIn(120, 360)
        val crop: Bitmap = try {
            preview.getBitmap(sampleWidth, sampleHeight) ?: return
        } catch (e: Exception) {
            return
        }
        val pixels = IntArray(sampleWidth * sampleHeight)
        try {
            crop.getPixels(
                pixels, 0, sampleWidth, 0, 0, sampleWidth, sampleHeight
            )
        } catch (e: Exception) {
            crop.recycle()
            return
        }
        crop.recycle()
        // Statistik metering ISO saat shutter manual/terkunci:
        // mean terbobot halus di sekitar titik tap
        // fokus (bukan kotak keras yang melompat saat subjek
        // bergerak), ditambah persentil dan fraksi clip/black
        // seluruh frame untuk menjaga dynamic range terpakai.
        // Titik tap menggerakkan ISO saja, tidak pernah shutter.
        if (engine.softwareAutoIsoActive()) {
            val u = when {
                settings.tapExposureU >= 0f -> settings.tapExposureU
                settings.tapFocusU >= 0f -> settings.tapFocusU
                else -> -1f
            }
            val v = when {
                settings.tapExposureV >= 0f -> settings.tapExposureV
                settings.tapFocusV >= 0f -> settings.tapFocusV
                else -> -1f
            }
            val histogram = IntArray(256)
            var weightedSum = 0.0
            var weightTotal = 0.0
            var count = 0
            var above56 = 0
            var above90 = 0
            var below13 = 0
            var below05 = 0
            val step = 3
            var y = 0
            while (y < sampleHeight) {
                var x = 0
                while (x < sampleWidth) {
                    val pixel = pixels[y * sampleWidth + x]
                    val lum = MonitorAnalyzer.luminance(pixel)
                    // Clip per kanal: lampu berwarna bisa blow di
                    // satu kanal sebelum luminance terlihat tinggi.
                    val maxChannel = maxOf(
                        android.graphics.Color.red(pixel),
                        android.graphics.Color.green(pixel),
                        android.graphics.Color.blue(pixel)
                    )
                    histogram[lum.coerceIn(0, 255)]++
                    count++
                    if (maxChannel > 143) above56++
                    if (maxChannel > 230) above90++
                    if (lum < 33) below13++
                    if (lum < 13) below05++
                    // Bobot dasar seluruh frame menjaga highlight
                    // di luar titik tap tetap terlihat controller.
                    var weight = 0.22
                    if (u >= 0f) {
                        val dx = x.toFloat() / sampleWidth - u
                        val dy = y.toFloat() / sampleHeight - v
                        val dist2 = dx * dx + dy * dy
                        weight += 0.78 * kotlin.math.exp(
                            (-dist2 / 0.045f).toDouble()
                        )
                    }
                    weightedSum += lum * weight
                    weightTotal += weight
                    x += step
                }
                y += step
            }
            if (count > 0 && weightTotal > 0.0) {
                fun percentile(q: Double): Float {
                    val need = (count * q).toInt().coerceAtLeast(1)
                    var seen = 0
                    for (i in histogram.indices) {
                        seen += histogram[i]
                        if (seen >= need) return i / 255f
                    }
                    return 1f
                }
                engine.onPreviewMetering(
                    CameraEngine.PreviewMetering(
                        mean = (weightedSum / weightTotal / 255.0).toFloat(),
                        p10 = percentile(0.10),
                        p50 = percentile(0.50),
                        p90 = percentile(0.90),
                        p98 = percentile(0.98),
                        fracAbove56 = above56.toFloat() / count,
                        fracAbove90 = above90.toFloat() / count,
                        fracBelow13 = below13.toFloat() / count,
                        fracBelow05 = below05.toFloat() / count
                    )
                )
            }
        }
        val wantHistogram = settings.histogramEnabled
        val wantZebra = settings.zebraEnabled
        val wantPeaking = settings.peakingEnabled
        val wantFalse = settings.falseColorEnabled
        val startedAt = System.currentTimeMillis()
        monitorAnalysisBusy = true
        try {
            monitorExecutor.execute {
              try {
                val bins = if (wantHistogram) {
                    MonitorAnalyzer.histogram(pixels)
                } else {
                    null
                }
                val mask = if (wantZebra || wantPeaking || wantFalse) {
                    MonitorAnalyzer.buildMask(
                        pixels, sampleWidth, sampleHeight,
                        wantZebra, wantPeaking, wantFalse
                    )
                } else null
                runOnUiThread {
                    monitorAnalysisBusy = false
                    if (isDestroyed) {
                        mask?.recycle()
                        return@runOnUiThread
                    }
                    // Hasil basi dibuang: zebra yang telat lebih
                    // menyesatkan daripada tidak tampil sesaat.
                    if (System.currentTimeMillis() - startedAt > 300L) {
                        mask?.recycle()
                        return@runOnUiThread
                    }
                    if (wantHistogram && settings.histogramEnabled) {
                        findViewById<HistogramView>(R.id.histogramView)
                            .bins = bins
                    }
                    val overlay = findViewById<MonitorOverlayView>(
                        R.id.monitorOverlay
                    )
                    if ((wantZebra || wantPeaking || wantFalse) &&
                        (settings.zebraEnabled || settings.peakingEnabled ||
                            settings.falseColorEnabled)
                    ) {
                        overlay.maskBitmap = mask
                    } else {
                        mask?.recycle()
                        overlay.maskBitmap = null
                    }
                }
              } catch (e: Exception) {
                monitorAnalysisBusy = false
              }
            }
        } catch (e: Exception) {
            monitorAnalysisBusy = false
        }
    }

    /**
     * Meter audio, timer durasi, dan sisa storage untuk dock.
     * Amplitudo dari MediaRecorder, skala dB kasar untuk meter,
     * bukan pengukuran kalibrasi. Storage dari volume eksternal
     * tempat galeri Movies berada, plus estimasi menit rekam pada
     * bitrate efektif saat ini.
     */
    private fun updateMonitorInfo(forceStorage: Boolean = false) {
        if (forceStorage || cachedStorageText.isEmpty()) {
            cachedStorageText = try {
                val stat = StatFs(
                    (getExternalFilesDir(null) ?: filesDir).path
                )
                val freeBytes = stat.availableBytes
                val freeGb = freeBytes / 1_000_000_000.0
                val bps = engine.effectiveBitrateBps().toDouble()
                val minutes = if (bps > 0) {
                    freeBytes * 8.0 / bps / 60.0
                } else {
                    0.0
                }
                "%.1f GB free, approximately %.0f min".format(freeGb, minutes)
            } catch (e: Exception) {
                "Storage unavailable"
            }
        }
        val recording = engine.isRecording
        val elapsedMs = if (recording && engine.recordingStartedAtMs > 0L) {
            SystemClock.elapsedRealtime() - engine.recordingStartedAtMs
        } else {
            0L
        }
        val totalSeconds = elapsedMs / 1000
        val timer = "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)
        val amplitude = if (recording) engine.maxAmplitude() else 0
        val db = if (amplitude > 0) {
            (20.0 * log10(amplitude / 32767.0)).coerceIn(-60.0, 0.0)
        } else {
            -60.0
        }
        val meter = ((db + 60.0) / 60.0 * 100.0).roundToInt()
            .coerceIn(0, 100)
        findViewById<ProgressBar>(R.id.audioMeter).progress = meter
        val codecText = if (recording) {
            engine.activeCodec.label
        } else {
            settings.videoCodec.label
        }
        val bitrateText =
            "${engine.effectiveBitrateBps() / 1_000_000} Mbps"
        val info = if (recording) {
            "● $timer · ${settings.captureFormat.label} · Audio %.0f dB · $codecText $bitrateText · $cachedStorageText"
                .format(db)
        } else {
            "Ready · ${settings.captureFormat.label} · $codecText $bitrateText · $cachedStorageText"
        }
        findViewById<TextView>(R.id.monitorInfo).text =
            info + "\n" + capabilities.isoRangeSummary()
        findViewById<TextView>(R.id.recordInfo).text =
            "● $timer · ${settings.captureFormat.label} · %.0f dB".format(db)
    }

    /**
     * Shortcut galeri standar kamera bawaan: thumbnail hasil terakhir
     * di bar bawah. Klik membuka video terakhir, atau galeri bila
     * belum ada rekaman. Placeholder logo tampil sebelum ada hasil.
     */
    private fun openGallery() {
        // Seperti kamera biasa: thumbnail membuka item media
        // terakhir di aplikasi galeri, dari sana user bisa geser
        // dan masuk koleksi penuh. Intent lama ACTION_VIEW ke URI
        // koleksi MediaStore (content://media/external/images/media)
        // dibuka galeri sebagai satu item kosong, hasilnya blank.
        // Yang benar URI item persis (…/media/<id>) plus MIME
        // aslinya dan izin baca URI untuk aplikasi galeri.
        val latest = queryLatestMedia() ?: lastRecordingUri?.let {
            it to (try {
                contentResolver.getType(it)
            } catch (e: Exception) {
                null
            } ?: "video/*")
        }
        if (latest != null) {
            val (uri, mime) = latest
            lastRecordingUri = uri
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                )
                return
            } catch (e: Exception) {
                // Jatuh ke pemilih media di bawah, bukan blank.
            }
        }
        // Belum ada media terbaca: pemilih media sistem menampilkan
        // grid foto/video, bukan halaman galeri kosong.
        try {
            startActivity(
                Intent(Intent.ACTION_GET_CONTENT).apply {
                    type = "*/*"
                    putExtra(
                        Intent.EXTRA_MIME_TYPES,
                        arrayOf("image/*", "video/*")
                    )
                    addCategory(Intent.CATEGORY_OPENABLE)
                }
            )
        } catch (e: Exception) {
            toast("Gallery cannot be opened on this device")
        }
    }

    /**
     * Media terakhir (foto atau video) dari MediaStore beserta
     * MIME aslinya. Query dua koleksi baris pertama saja, cukup
     * cepat untuk klik thumbnail; pemuat thumbnail memanggilnya
     * dari thread latar.
     */
    private fun queryLatestMedia(): Pair<Uri, String>? {
        var best: Pair<Uri, String>? = null
        var bestDate = -1L
        for (collection in listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        )) {
            try {
                contentResolver.query(
                    collection,
                    arrayOf(
                        MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.DATE_ADDED,
                        MediaStore.MediaColumns.MIME_TYPE
                    ),
                    null, null,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC, " +
                        "${MediaStore.MediaColumns._ID} DESC"
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val date = cursor.getLong(1)
                        if (date > bestDate) {
                            bestDate = date
                            val uri = Uri.withAppendedPath(
                                collection, cursor.getLong(0).toString()
                            )
                            val mime = cursor.getString(2)
                                ?.takeIf { it.isNotBlank() }
                                ?: if (collection ==
                                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                                ) "video/*" else "image/*"
                            best = uri to mime
                        }
                    }
                }
            } catch (e: Exception) {
                // Koleksi tanpa izin dilewati, koleksi lain jalan.
            }
        }
        return best
    }

    /** Thumbnail dari media galeri terakhir (foto atau video),
        bukan hanya rekaman Aether Lens, seperti kamera biasa.
        Gagal baca berarti placeholder, klik tetap membuka galeri. */
    private fun loadLastRecordingThumbnail() {
        Thread {
            try {
                queryLatestMedia()?.let { (uri, _) ->
                    lastRecordingUri = uri
                    loadGalleryThumbnail(uri)
                }
            } catch (e: Exception) {
                // Tanpa izin baca media thumbnail tetap placeholder.
            }
        }.start()
    }

    private fun loadGalleryThumbnail(uri: Uri) {
        Thread {
            try {
                val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentResolver.loadThumbnail(uri, Size(256, 256), null)
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(
                        contentResolver,
                        uri.lastPathSegment?.toLongOrNull() ?: 0L,
                        MediaStore.Video.Thumbnails.MINI_KIND,
                        null
                    )
                }
                if (bitmap != null) {
                    runOnUiThread {
                        findViewById<ImageView>(R.id.btnGallery)
                            .setImageBitmap(bitmap)
                    }
                }
            } catch (e: Exception) {
                // Thumbnail gagal dimuat: placeholder tetap tampil,
                // klik tetap membuka video terakhir.
            }
        }.start()
    }

    /** Lingkaran merah saat siap, kotak membulat saat merekam. */
    private fun setRecordingVisual(recording: Boolean) {
        val btnRecord = findViewById<Button>(R.id.btnRecord)
        btnRecord.setBackgroundResource(
            if (recording) R.drawable.bg_record_active else R.drawable.bg_record
        )
        btnRecord.contentDescription =
            getString(if (recording) R.string.stop else R.string.record)
        findViewById<TextView>(R.id.recordInfo).visibility =
            if (recording) View.VISIBLE else View.GONE
        if (recording) updateMonitorInfo(forceStorage = true)
        refreshChipStates()
    }

    private fun applyFocus(progress: Int) {
        if (settings.focusLocked) return
        settings.landscapeFocus = false
        // Setting manual ditulis SEBELUM clearTapFocus async,
        // supaya request penahan tap lama tidak menimpa slider.
        settings.focusLocked = false
        settings.focusControl = FocusControl.MANUAL
        val max = engine.manualRanges().maxFocusDiopters
            .takeIf { it > 0f } ?: capabilities.maxFocusDiopters
        settings.focusDiopters =
            FocusRequestLogic.sliderDistance(progress, max)
        selectManualFocus()
        findViewById<TextView>(R.id.valueFocus).text =
            "%.2f".format(settings.focusDiopters)
        refreshChipStates()
        engine.refreshSettings()
    }

    private fun applyIso(progress: Int) {
        settings.isoAuto = false
        settings.syncManualEnabled()
        settings.isoLocked = false
        val r = engine.manualRanges()
        settings.iso = RustCore.logScale(
            progress, r.isoMin.toDouble(), r.isoMax.toDouble()
        ).roundToInt()
        findViewById<TextView>(R.id.valueIso).text = "${settings.iso}"
        findViewById<TextView>(R.id.valueShutter).text =
            "1/${ShutterMath.denominator(settings.exposureTimeNs)}"
        syncEvUi()
        refreshChipStates()
        engine.refreshSettings()
    }

    private fun applyShutter(progress: Int) {
        settings.shutterAuto = false
        settings.syncManualEnabled()
        settings.shutterLocked = false
        val r = engine.manualRanges()
        settings.exposureTimeNs = ShutterMath.quantize(
            RustCore.logScale(
                progress, r.exposureMinNs.toDouble(),
                r.exposureMaxNs.toDouble()
            ).toLong(),
            r.exposureMinNs, r.exposureMaxNs
        )
        findViewById<TextView>(R.id.valueShutter).text =
            "1/${ShutterMath.denominator(settings.exposureTimeNs)}"
        findViewById<TextView>(R.id.valueIso).text = "${settings.iso}"
        syncEvUi()
        refreshChipStates()
        engine.refreshSettings()
    }

    private fun applyWb(progress: Int) {
        settings.wbLocked = false
        settings.applyWbManualKelvin(RustCore.wbKelvin(progress))
        syncWbUi(updateSlider = false)
        refreshChipStates()
        engine.refreshSettings()
    }

    /** Minus/plus langkah halus 5 dari 1000, tahan untuk mengulang. */
    private fun wireStepButtons(
        minusId: Int, plusId: Int, seek: SeekBar, apply: (Int) -> Unit
    ) {
        fun bind(id: Int, delta: Int) {
            val button = findViewById<Button>(id)
            var repeat: Runnable? = null
            fun step() {
                if (!seek.isEnabled) return
                val next = (seek.progress + delta).coerceIn(0, seek.max)
                if (next == seek.progress) return
                seek.progress = next
                apply(next)
                LensSettingsStore.save(this, settings)
            }
            button.setOnClickListener { step() }
            button.setOnLongClickListener {
                val runnable = object : Runnable {
                    override fun run() {
                        step()
                        monitorHandler.postDelayed(this, 90)
                    }
                }
                repeat = runnable
                monitorHandler.postDelayed(runnable, 350)
                true
            }
            button.setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_UP ||
                    event.action == MotionEvent.ACTION_CANCEL
                ) {
                    repeat?.let { monitorHandler.removeCallbacks(it) }
                    repeat = null
                }
                false
            }
        }
        bind(minusId, -5)
        bind(plusId, 5)
    }

    private fun isoAutoOnly() {
        if (settings.isoAuto && !engine.isoTapLocked()) {
            // AUTO dimatikan: ISO berhenti di nilai terakhir,
            // jadi manual, slider bisa digeser, tidak lompat.
            engine.lastActualIso?.let { settings.iso = it }
            settings.isoAuto = false
            settings.isoLocked = false
            settings.syncManualEnabled()
            syncSlidersFromSettings(); syncEvUi()
            refreshChipStates(); engine.refreshSettings()
            toast("ISO Auto off, manual ${settings.iso}")
            return
        }
        // Ketuk ISO Auto saat tap-lock melepas ISO tap lock.
        engine.releaseIsoTapLock()
        settings.isoAuto = true
        settings.isoLocked = false
        settings.syncManualEnabled()
        syncSlidersFromSettings(); syncEvUi(); refreshChipStates(); engine.refreshSettings()
        toast(if (settings.shutterLocked) "ISO Auto, locked shutter unchanged" else "ISO Auto only")
    }
    private fun shutterAutoOnly() {
        if (settings.shutterAuto) {
            // AUTO dimatikan: shutter berhenti di nilai terakhir.
            engine.lastActualExposureNs?.let {
                settings.exposureTimeNs = ShutterMath.quantize(it)
            }
            settings.shutterAuto = false
            settings.shutterLocked = false
            settings.syncManualEnabled()
            syncSlidersFromSettings(); syncEvUi()
            refreshChipStates(); engine.refreshSettings()
            toast("Shutter Auto off, manual 1/" +
                ShutterMath.denominator(settings.exposureTimeNs))
            return
        }
        settings.shutterAuto = true
        settings.shutterLocked = false
        settings.syncManualEnabled()
        syncSlidersFromSettings(); syncEvUi(); refreshChipStates(); engine.refreshSettings()
        toast(if (settings.isoLocked) "Shutter Auto, locked ISO unchanged" else "Shutter Auto only")
    }

    private fun wireSliders() {
        val seekFocus = findViewById<SeekBar>(R.id.seekFocus)
        seekFocus.setOnSeekBarChangeListener(slider { applyFocus(it) })
        seekFocus.setOnTouchListener { view, event ->
            // Drag slider tidak boleh dicuri parent/overlay mana pun.
            view.parent?.requestDisallowInterceptTouchEvent(
                event.action != MotionEvent.ACTION_UP &&
                    event.action != MotionEvent.ACTION_CANCEL
            )
            false
        }
        wireStepButtons(R.id.btnFocusMinus, R.id.btnFocusPlus, seekFocus) {
            applyFocus(it)
        }
        val seekIso = findViewById<SeekBar>(R.id.seekIso)
        seekIso.setOnSeekBarChangeListener(slider { applyIso(it) })
        wireStepButtons(R.id.btnIsoMinus, R.id.btnIsoPlus, seekIso) {
            applyIso(it)
        }
        findViewById<Button>(R.id.btnIsoAuto).setOnClickListener { isoAutoOnly() }
        findViewById<Button>(R.id.btnIsoLock).setOnClickListener {
            if (!settings.isoLocked) {
                if (settings.isoAuto) engine.lastActualIso?.let { settings.iso = it }
                    ?: applyIso(seekIso.progress)
                else applyIso(seekIso.progress)
                settings.isoAuto = false; settings.syncManualEnabled()
                settings.lockedIso = settings.iso
                DebugLog.log("ISO lock requested ${settings.lockedIso}, shutterAuto=${settings.shutterAuto} shutterLocked=${settings.shutterLocked}")
            }
            settings.isoLocked = !settings.isoLocked
            syncSlidersFromSettings(); refreshChipStates(); engine.refreshSettings()
            toast(if (settings.isoLocked) "ISO locked at ${settings.lockedIso}" else "ISO lock released, manual retained")
        }

        val seekShutter = findViewById<SeekBar>(R.id.seekShutter)
        seekShutter.setOnSeekBarChangeListener(slider { applyShutter(it) })
        wireStepButtons(R.id.btnShutterMinus, R.id.btnShutterPlus, seekShutter) {
            applyShutter(it)
        }
findViewById<Button>(R.id.btnShutterAuto).setOnClickListener { shutterAutoOnly() }
        findViewById<Button>(R.id.btnShutterLock).setOnClickListener {
            if (!settings.shutterLocked) {
                if (settings.shutterAuto) engine.lastActualExposureNs?.let { settings.exposureTimeNs = ShutterMath.quantize(it) }
                    ?: applyShutter(seekShutter.progress)
                else applyShutter(seekShutter.progress)
                settings.shutterAuto = false; settings.syncManualEnabled()
                settings.lockedExposureTimeNs = settings.exposureTimeNs
                DebugLog.log("Shutter lock requested ${settings.lockedExposureTimeNs}ns, isoAuto=${settings.isoAuto} isoLocked=${settings.isoLocked}")
            }
            settings.shutterLocked = !settings.shutterLocked
            syncSlidersFromSettings(); refreshChipStates(); engine.refreshSettings()
            toast(if (settings.shutterLocked) "Shutter locked at 1/${ShutterMath.denominator(settings.lockedExposureTimeNs)}" else "Shutter lock released, manual retained")
        }

        val seekWb = findViewById<SeekBar>(R.id.seekWb)
        seekWb.setOnSeekBarChangeListener(slider { applyWb(it) })
        wireStepButtons(R.id.btnWbMinus, R.id.btnWbPlus, seekWb) {
            applyWb(it)
        }
        findViewById<Button>(R.id.btnWbLock).setOnClickListener {
            if (!settings.wbLocked) {
                settings.wbLockFromAuto = settings.wbAuto
                if (!settings.wbAuto) applyWb(seekWb.progress)
                settings.lockedWbKelvin = settings.wbKelvin
                DebugLog.log("WB lock requested fromAuto=${settings.wbLockFromAuto} kelvin=${settings.lockedWbKelvin}")
            } else settings.wbLockFromAuto = false
            settings.wbLocked = !settings.wbLocked
            refreshChipStates(); engine.refreshSettings()
            toast(if (settings.wbLocked) "WB locked" else "WB lock released")
        }
    }

    /** Tombol rasio beserta rasionya, satu daftar untuk semua. */
    /** Tombol stabilizer beserta modenya, satu daftar untuk semua. */
    private fun stabButtons(): List<Pair<Button, StabilizerMode>> = listOf(
        findViewById<Button>(R.id.btnStabOff) to StabilizerMode.OFF,
        findViewById<Button>(R.id.btnStabEis) to StabilizerMode.EIS
    )

    /**
     * Ekspor dump karakteristik ke Downloads, aman: hanya mode dan
     * nama kunci yang diekspos HAL, termasuk vendor tag, tanpa serial.
     * Ini bukti dari perangkat user sendiri untuk riset stabilizer/vendor.
     */
    /** Ekspor log crash/debug ke Downloads untuk dikirim ke pengembang. */
    private fun exportDebugLog() {
        Thread {
            try {
                val version = try {
                    packageManager.getPackageInfo(packageName, 0).versionName
                        ?: "?"
                } catch (e: Exception) { "?" }
                val text = DebugLog.exportText(version)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = android.content.ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME,
                            "aether-lens-log-crash.txt")
                        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                        put(MediaStore.Downloads.RELATIVE_PATH,
                            android.os.Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = contentResolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                    ) ?: throw IllegalStateException("MediaStore rejected the request")
                    val stream = contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("log file cannot be opened")
                    stream.use { it.write(text.toByteArray()) }
                    runOnUiThread {
                        toast("Log saved to Downloads: aether-lens-log-crash.txt. Please send that file")
                    }
                } else {
                    val file = java.io.File(getExternalFilesDir(null),
                        "aether-lens-log-crash.txt")
                    file.writeText(text)
                    runOnUiThread { toast("Log saved: ${file.absolutePath}") }
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Log could not be saved: ${e.message}") }
            }
        }.start()
    }

    private fun exportCharacteristicsDump() {
        Thread {
            val text = CameraCapabilities.dumpCharacteristics(this) +
                "\n" + engine.stabilizerEvidenceSummary() + "\n"
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = android.content.ContentValues().apply {
                        put(
                            MediaStore.Downloads.DISPLAY_NAME,
                            "aether-lens-characteristics.txt"
                        )
                        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                        put(
                            MediaStore.Downloads.RELATIVE_PATH,
                            android.os.Environment.DIRECTORY_DOWNLOADS
                        )
                    }
                    val uri = contentResolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                    ) ?: throw IllegalStateException("MediaStore rejected the request")
                    val stream = contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException(
                            "dump file cannot be opened"
                        )
                    stream.use { it.write(text.toByteArray()) }
                    runOnUiThread {
                        toast(
                            "Dump saved to Downloads: " +
                                "aether-lens-characteristics.txt"
                        )
                    }
                } else {
                    val file = java.io.File(
                        getExternalFilesDir(null),
                        "aether-lens-characteristics.txt"
                    )
                    file.writeText(text)
                    runOnUiThread {
                        toast("Dump saved: ${file.absolutePath}")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    toast("Dump could not be saved: ${e.message}")
                }
            }
        }.start()
    }

    private fun ratioButtons(): List<Pair<Button, AspectRatio>> = listOf(
        findViewById<Button>(R.id.btnRatioFull) to AspectRatio.FULL_SENSOR,
        findViewById<Button>(R.id.btnRatio169) to AspectRatio.RATIO_16_9,
    )

    /**
     * Terapkan rasio terpilih ke ukuran encoder efektif, preview, dan
     * grid. Ukuran dipilih dari daftar HAL paling dekat dengan rasio
     * dan resolusi dasar. Kalau HAL tidak membuka rasio itu persis,
     * toast mengatakannya apa adanya beserta ukuran terdekat yang
     * dipakai, tidak diam-diam dan tidak crash.
     */
    private fun applyAspectRatio(announce: Boolean) {
        // Ukuran encoder dipilih untuk keluarga rasio kanonis
        // landscape. Bentuk portrait tidak mengubah ukuran encoder,
        // hanya persegi panjang preview dan hint rotasi file.
        val choice = capabilities.chooseRecordSize(
            settings.baseResolution, settings.aspectRatio
        )
        settings.videoSize = choice.size
        DebugLog.log(
            "Aspect ratio ${settings.aspectRatio.label} " +
                "(${settings.aspectValue()}) , encoder " +
                "${choice.size.width}x${choice.size.height}, center crop " +
                "full sensor, active " +
                "${capabilities.activeArraySize?.width()}x" +
                "${capabilities.activeArraySize?.height()}"
        )
        applyPreviewTransform()
        syncGridOverlay()
        if (announce) {
            toast(
                if (choice.exact)
                    "Aspect ratio ${settings.aspectRatio.label}, recording area frame lines, file follows initial rotation"
                else
                    "Aspect ratio ${settings.aspectRatio.label}, center crop " +
                        "${choice.size.width}x${choice.size.height}, " +
                        "this exact size is not registered in the HAL"
            )
        }
    }

    /**
     * Aspek tampil area rekam dari ukuran encoder aktual terpilih,
     * bukan dari enum rasio. Kalau HAL tidak membuka rasio persis
     * dan ukuran terdekat yang dipakai, garis rasio, grid, dan
     * transform preview tetap sama persis dengan isi file.
     * Ukuran encoder kanonis landscape di sisi sensor, preview
     * selalu portrait, jadi aspek tampilnya kebalikan aspek sensor.
     */
    private fun recordDisplayAspect(): Double =
        settings.effectiveAspectValue(settings.effectivePortrait)

    /**
     * Preview hanya sebesar frame rasio aktif, sebesar mungkin di
     * ruang aman antara dock atas dan bar bawah, tidak melewati
     * dock dan tidak full view dipaksa. Area di luar rasio tidak
     * ditampilkan, latar hitam saja. Buffer preview aspeknya aspek
     * rekam, jadi yang terlihat persis isi file tanpa gepeng.
     * Preview, dock, dan chip selalu tegak portrait. Hasil rekaman
     * mengikuti rotasi awal saat tombol rekam ditekan.
     */
    private fun applyPreviewTransform() {
        val preview = findViewById<TextureView>(R.id.preview)
        val main = findViewById<View>(R.id.mainLayout)
        if (main.width == 0 || main.height == 0) return
        // Jangan hitung frame dari dock yang belum ter-layout.
        // Nilai basi di sini pernah mengunci preview ke persegi
        // yang salah sampai layout berikutnya yang mungkin tidak
        // pernah datang, tampil sebagai preview lonjong tiba-tiba.
        val topDockEarly = findViewById<LinearLayout>(R.id.topDock)
        val bottomDockEarly = findViewById<LinearLayout>(R.id.bottomDock)
        if (topDockEarly.height <= 0 || bottomDockEarly.height <= 0 ||
            topDockEarly.bottom <= 0
        ) {
            main.post { applyPreviewTransform() }
            return
        }
        val density = resources.displayMetrics.density
        val gap = 10f * density
        val topDock = findViewById<LinearLayout>(R.id.topDock)
        val bottomDock = findViewById<LinearLayout>(R.id.bottomDock)
        frameSafeTopPx = if (topDock.height > 0) {
            topDock.bottom + gap
        } else {
            0f
        }
        frameSafeBottomPx = if (bottomDock.height > 0) {
            main.height - bottomDock.height - gap
        } else {
            0f
        }
        syncGridOverlay()
        syncMonitorOverlay(main.width, main.height)

        val recordAspect = recordDisplayAspect()
        settings.previewDisplayAspect = recordAspect
        // Buffer preview aspek sensor exact sama dengan ukuran
        // encoder exact. Tidak ada aspek turunan layar atau
        // ukuran HAL terdekat yang bisa menarik subjek.
        settings.previewSize =
            capabilities.choosePreviewSize(settings.videoSize)

        val frame = FrameGeometry.activeRect(
            main.width, main.height, recordAspect,
            frameSafeTopPx, frameSafeBottomPx
        )
        val params = preview.layoutParams as FrameLayout.LayoutParams
        val targetW = frame.width().roundToInt().coerceAtLeast(2)
        val targetH = frame.height().roundToInt().coerceAtLeast(2)
        val targetLeft = frame.left.roundToInt()
        val targetTop = frame.top.roundToInt()
        if (params.width != targetW || params.height != targetH ||
            params.leftMargin != targetLeft || params.topMargin != targetTop
        ) {
            params.width = targetW
            params.height = targetH
            params.leftMargin = targetLeft
            params.topMargin = targetTop
            params.gravity = android.view.Gravity.TOP or
                android.view.Gravity.START
            preview.layoutParams = params
            // Ukuran view baru berlaku sesudah layout berikutnya.
            // Sesudah itu tegaskan buffer kamera dan hitung ulang
            // matrix dari ukuran view aktual, bukan target yang
            // belum tentu sudah terpasang saat fungsi ini jalan.
            preview.post {
                if (::engine.isInitialized) engine.reassertPreviewBuffer()
                applyPreviewTransform()
            }
        }
        // Buffer dan frame sama-sama aspek rekam exact. Bila
        // ukuran view aktual sesaat berbeda karena layout belum
        // selesai, matrix mengoreksi dengan crop tengah seragam:
        // satu sumbu diperbesar dan kelebihannya terpotong di
        // pinggir view, subjek tidak pernah ditarik gepeng.
        val bufferSize = settings.previewSize!!
        val shownAspect = if (capabilities.sensorOrientation == 90 ||
            capabilities.sensorOrientation == 270
        ) bufferSize.height.toDouble() / bufferSize.width
        else bufferSize.width.toDouble() / bufferSize.height
        val matrix = Matrix()
        val pivotW = if (preview.width > 0) preview.width else targetW
        val pivotH = if (preview.height > 0) preview.height else targetH
        val viewAspect = pivotW.toDouble() / pivotH.coerceAtLeast(1)
        previewTransformScaleX = 1f
        previewTransformScaleY = 1f
        if (shownAspect > viewAspect) {
            previewTransformScaleX =
                (shownAspect / viewAspect).toFloat()
            matrix.setScale(
                previewTransformScaleX, 1f,
                pivotW / 2f, pivotH / 2f
            )
        } else if (shownAspect < viewAspect) {
            previewTransformScaleY =
                (viewAspect / shownAspect).toFloat()
            matrix.setScale(
                1f, previewTransformScaleY,
                pivotW / 2f, pivotH / 2f
            )
        }
        preview.setTransform(matrix)
        // Skala berubah berarti posisi marker tap ikut dikalibrasi.
        syncGridOverlay()
    }

    /**
     * Grid dan batas pinggir area rekam mengikuti rasio aktif dan
     * ruang aman yang sama persis, hanya overlay preview. Batas
     * frame selalu tampil dan selalu utuh di antara dock atas dan
     * bar bawah, di semua rasio.
     */
    private fun syncGridOverlay() {
        val aspect = recordDisplayAspect()
        val overlay = findViewById<GridOverlayView>(R.id.gridOverlay)
        overlay.previewAspect = aspect
        overlay.safeTopPx = frameSafeTopPx
        overlay.safeBottomPx = frameSafeBottomPx
        overlay.gridEnabled = true // Grid 3x3 selalu nyala di frame rasio, tanpa tombol
        val frameOverlay = findViewById<RecordFrameOverlayView>(R.id.recordFrameOverlay)
        frameOverlay.previewAspect = aspect
        frameOverlay.safeTopPx = frameSafeTopPx
        frameOverlay.safeBottomPx = frameSafeBottomPx
        val monitorOverlay = findViewById<MonitorOverlayView>(R.id.monitorOverlay)
        monitorOverlay.previewAspect = aspect
        monitorOverlay.safeTopPx = frameSafeTopPx
        monitorOverlay.safeBottomPx = frameSafeBottomPx
        val focusMarker = tapDisplayPoint(
            settings.tapFocusU, settings.tapFocusV
        )
        monitorOverlay.tapFocusU = focusMarker.first
        monitorOverlay.tapFocusV = focusMarker.second
        val exposureMarker = tapDisplayPoint(
            settings.tapExposureU, settings.tapExposureV
        )
        monitorOverlay.tapExposureU = exposureMarker.first
        monitorOverlay.tapExposureV = exposureMarker.second
        monitorOverlay.invalidate()
    }

    /**
     * Posisi histogram, menu Monitor, menu stabilizer, menu
     * rasio, dan info rekam mengikuti dock atas yang sebenarnya.
     * Histogram di sudut dalam garis rasio, menu Monitor, menu
     * stabilizer, dan menu rasio tepat di bawah dock atas, info
     * rekam di bawah dock.
     * Frame rasio sendiri tidak berubah oleh monitoring.
     */
    private fun syncMonitorOverlay(mainWidth: Int, mainHeight: Int) {
        if (mainWidth <= 0 || mainHeight <= 0) return
        val density = resources.displayMetrics.density
        val gap = (10f * density).roundToInt()
        val topDock = findViewById<LinearLayout>(R.id.topDock)
        val menu = findViewById<LinearLayout>(R.id.monitorMenu)
        if (topDock.height > 0) {
            val menuParams = menu.layoutParams as FrameLayout.LayoutParams
            val desired = topDock.bottom + gap
            if (menuParams.topMargin != desired) {
                menuParams.topMargin = desired
                menu.layoutParams = menuParams
            }
            val info = findViewById<TextView>(R.id.recordInfo)
            val infoParams = info.layoutParams as FrameLayout.LayoutParams
            val badgeTop = topDock.bottom + gap
            if (infoParams.topMargin != badgeTop) {
                infoParams.topMargin = badgeTop
                info.layoutParams = infoParams
            }
            // Menu stabilizer menempel tepat di bawah dock atas,
            // sejajar kanan, kompak, dan tidak pernah rotate.
            val stabMenu = findViewById<LinearLayout>(R.id.stabMenu)
            val stabParams = stabMenu.layoutParams as FrameLayout.LayoutParams
            if (stabParams.topMargin != desired) {
                stabParams.topMargin = desired
                stabMenu.layoutParams = stabParams
            }
            stabMenu.rotation = 0f
            // Menu rasio menempel tepat di bawah dock atas seperti
            // menu stabilizer, full kiri kanan, dan tidak rotate.
            val ratioMenu = findViewById<LinearLayout>(R.id.ratioMenu)
            val ratioParams = ratioMenu.layoutParams as FrameLayout.LayoutParams
            if (ratioParams.topMargin != desired) {
                ratioParams.topMargin = desired
                ratioMenu.layoutParams = ratioParams
            }
            ratioMenu.rotation = 0f
            if (menu.visibility == View.VISIBLE && monitorMenuOpen) {
                fitMonitorMenuRotation(currentMenuRotation(), animate = false)
            }
        }
        val frame = FrameGeometry.activeRect(
            mainWidth, mainHeight, recordDisplayAspect(),
            frameSafeTopPx, frameSafeBottomPx
        )
        val histogram = findViewById<HistogramView>(R.id.histogramView)
        histogram.visibility =
            if (settings.histogramEnabled) View.VISIBLE else View.GONE
        val histParams = histogram.layoutParams as FrameLayout.LayoutParams
        val left = (frame.left + 8f * density).roundToInt()
        val top = (frame.top + 8f * density).roundToInt()
        if (histParams.leftMargin != left || histParams.topMargin != top) {
            histParams.leftMargin = left
            histParams.topMargin = top
            histogram.layoutParams = histParams
        }
    }

    /** Tombol preset WB beserta presetnya, satu daftar untuk semua. */
    private fun wbPresetButtons(): List<Pair<Button, WbPreset>> = listOf(
        findViewById<Button>(R.id.btnWbAuto) to WbPreset.AUTO,
        findViewById<Button>(R.id.btnWbDaylight) to WbPreset.DAYLIGHT,
        findViewById<Button>(R.id.btnWbCloudy) to WbPreset.CLOUDY,
        findViewById<Button>(R.id.btnWbShade) to WbPreset.SHADE,
        findViewById<Button>(R.id.btnWbTungsten) to WbPreset.TUNGSTEN,
        findViewById<Button>(R.id.btnWbFluorescent) to WbPreset.FLUORESCENT
    )

    /**
     * Satu tempat untuk tampilan WB: teks tombol, nilai, tanda preset
     * aktif, dan posisi slider Kelvin. Nilai yang diterapkan engine
     * tetap wbAuto dan wbKelvin, jadi jalur LOG tidak berubah: LOG
     * menyala memakai gains Kelvin preset/slider bila manual, atau
     * gains AWB auto terakhir bila Auto.
     */
    private fun syncWbUi(updateSlider: Boolean = true) {
        val preset = settings.wbPreset
        // The WB row opener is PRESETS, never a second AUTO:
        // AUTO lives only as a preset inside the menu.
        findViewById<Button>(R.id.btnWbPreset).text = "PRESETS \u25be"
        findViewById<TextView>(R.id.valueWb).text =
            if (settings.wbAuto) "AUTO" else "${settings.wbKelvin}K"
        findViewById<TextView>(R.id.valueWbManual).text = "${settings.wbKelvin}K"
        wbPresetButtons().forEach { (button, p) -> button.isSelected = p == preset }
        if (updateSlider) {
            // Kebalikan pemetaan RustCore.wbKelvin: 2500K sampai 8000K.
            findViewById<SeekBar>(R.id.seekWb).progress =
                ((settings.wbKelvin - 2500) * 1000 / 5500).coerceIn(0, 1000)
        }
    }

    private fun syncSlidersFromSettings() {
        val r = engine.manualRanges().let {
            // Karakteristik engine belum tentu terbuka saat aplikasi
            // baru dibuka; rentang dari probe kemampuan lebih bisa
            // dipercaya untuk posisi slider default ISO 50 dan 1/48.
            CameraEngine.ManualRanges(
                isoMin = capabilities.isoMin,
                isoMax = capabilities.isoMax,
                exposureMinNs = capabilities.exposureMinNs,
                exposureMaxNs = capabilities.exposureMaxNs,
                maxFocusDiopters = it.maxFocusDiopters
            )
        }
        // Slider fokus ikut disinkronkan, dulu tidak: sesudah Reset atau
        // panel dibuka lagi posisi thumb tidak mewakili dioptri yang
        // dipakai, dan Kunci membaca nilai yang tidak terlihat user.
        val focusMax = r.maxFocusDiopters.takeIf { it > 0f }
            ?: capabilities.maxFocusDiopters
        if (focusMax > 0f) {
            findViewById<SeekBar>(R.id.seekFocus).progress =
                FocusSliderLogic.progress(
                    settings.focusDiopters, focusMax
                )
        }
        findViewById<SeekBar>(R.id.seekIso).progress =
            RustCore.logProgress(settings.iso.toDouble(), r.isoMin.toDouble(), r.isoMax.toDouble())
        findViewById<SeekBar>(R.id.seekShutter).progress =
            RustCore.logProgress(settings.exposureTimeNs.toDouble(), r.exposureMinNs.toDouble(), r.exposureMaxNs.toDouble())
        val denom = ShutterMath.denominator(settings.exposureTimeNs)
        findViewById<TextView>(R.id.valueShutter).text =
            if (capabilities.manualSensor && !settings.shutterAuto) "1/$denom" else "auto"
        findViewById<TextView>(R.id.valueIso).text =
            if (capabilities.manualSensor && !settings.isoAuto) "${settings.iso}" else "auto"
        findViewById<TextView>(R.id.valueFocus).text = when {
            settings.landscapeFocus -> "LANDSCAPE"
            settings.focusLocked -> "%.2f".format(settings.lockedFocusDiopters)
            settings.focusControl == FocusControl.MANUAL -> "%.2f".format(settings.focusDiopters)
            else -> "TAP"
        }
    }

    private fun slider(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {
            LensSettingsStore.save(this@MainActivity, settings)
        }
    }


    // ------------------------------------------------------------ Orientasi

    private fun watchOrientation() {
        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                // Preview dan dock atas tidak berputar dan
                // posisinya tetap. Menu popup dan panel Manual
                // berputar mengikuti orientasi perangkat supaya
                // teksnya terbaca saat landscape. Nilai ini juga
                // dibaca sekali saat rekam dimulai untuk orientasi
                // file, memutar HP sesudahnya tidak mengubah file.
                val next = when {
                    orientation in 45..134 -> 270
                    orientation in 135..224 -> 180
                    orientation in 225..314 -> 90
                    else -> 0
                }
                if (next != deviceOrientation) {
                    deviceOrientation = next
                    applyMenuRotation()
                }
            }
        }.also { it.enable() }
    }

    /**
     * Putar hanya menu popup dan panel Manual mengikuti orientasi
     * perangkat supaya terbaca saat landscape.
     *
     * Tanda rotasi dibalik dari 0.1.3: tes perangkat membuktikan
     * menu berputar berlawanan arah putaran HP. Sekarang landscape
     * satu sisi memberi +90 dan sisi sebaliknya -90, jadi teks menu
     * searah pandangan di kedua landscape.
     *
     * Bar bawah dekat tombol record tidak ikut rotate sama sekali:
     * modeBar dikeluarkan dari daftar, dan dock atas, dock bawah
     * (bar mode, record, thumbnail), serta preview dipaksa
     * rotation 0 eksplisit supaya sisa animasi versi lama tidak
     * pernah tertinggal miring.
     */
    private fun applyMenuRotation() {
        val rotation = when (deviceOrientation) {
            90 -> 90f
            270 -> -90f
            180 -> 180f
            else -> 0f
        }
        // Menu stabilizer dan menu rasio sengaja tidak ikut rotate,
        // sama seperti bar stabilizer, dipaksa 0 di daftar bawah.
        fitMonitorMenuRotation(rotation, animate = true)
        fitManualPanelRotation(rotation)
        fitNoticeRotation(rotation)
        for (id in intArrayOf(
            R.id.topDock, R.id.bottomDock, R.id.modeBar,
            R.id.zoomBar,
            R.id.preview, R.id.stabMenu, R.id.ratioMenu
        )) {
            val view = findViewById<View>(id)
            view.animate().cancel()
            view.rotation = 0f
        }
    }

    private fun currentMenuRotation(): Float = when (deviceOrientation) {
        90 -> 90f
        270 -> -90f
        180 -> 180f
        else -> 0f
    }

    /**
     * Menu Monitor seperti panel Manual, tetapi menempel dock
     * atas. Bounds hasil rotasi dihitung utuh, diskalakan seperlunya,
     * lalu tepi atasnya berhenti satu gap di bawah dock atas.
     * Ini mencegah menu landscape keluar layar/tercrop.
     */
    private fun fitMonitorMenuRotation(rotation: Float, animate: Boolean) {
        val menu = findViewById<LinearLayout>(R.id.monitorMenu)
        if (menu.visibility != View.VISIBLE || !monitorMenuOpen) {
            menu.animate().cancel()
            menu.rotation = rotation
            menu.scaleX = 1f
            menu.scaleY = 1f
            menu.translationX = 0f
            menu.translationY = 0f
            return
        }
        val main = findViewById<View>(R.id.mainLayout)
        val topDock = findViewById<LinearLayout>(R.id.topDock)
        val bottomContainer = findViewById<LinearLayout>(R.id.bottomContainer)
        val bottomDock = findViewById<LinearLayout>(R.id.bottomDock)
        if (main.width <= 0 || main.height <= 0 || menu.width <= 0 || menu.height <= 0) {
            menu.post { fitMonitorMenuRotation(rotation, animate) }
            return
        }
        val density = resources.displayMetrics.density
        val margin = 14f * density
        val gap = 10f * density
        val safeTop = topDock.bottom + gap
        val safeBottom = bottomContainer.top + bottomDock.top - gap
        val safeHeight = (safeBottom - safeTop).coerceAtLeast(1f)
        val landscape = kotlin.math.abs(rotation) == 90f
        if (!landscape) {
            // Portrait sudah aman, pertahankan perilaku lama persis:
            // nempel dock atas, skala turun hanya di layar pendek,
            // pivot tepi atas, tanpa translation.
            val fit = minOf(1f, safeHeight / menu.height)
            menu.pivotX = menu.width / 2f
            menu.pivotY = 0f
            menu.animate().cancel()
            menu.rotation = rotation
            menu.scaleX = fit
            menu.scaleY = fit
            menu.translationX = 0f
            menu.translationY = 0f
            return
        }
        val boundsWidth = menu.height
        val boundsHeight = menu.width
        val scale = minOf(
            1f,
            (main.width - margin * 2f) / boundsWidth,
            safeHeight / boundsHeight
        ).coerceIn(0.2f, 1f)
        val baseCenterX = menu.left + menu.width / 2f
        val baseCenterY = menu.top + menu.height / 2f
        val targetCenterX = main.width / 2f
        val targetCenterY = safeTop + boundsHeight * scale / 2f
        menu.pivotX = menu.width / 2f
        menu.pivotY = menu.height / 2f
        menu.animate().cancel()
        if (animate) {
            menu.animate().alpha(1f).rotation(rotation)
                .scaleX(scale).scaleY(scale)
                .translationX(targetCenterX - baseCenterX)
                .translationY(targetCenterY - baseCenterY)
                .setDuration(180).start()
        } else {
            menu.rotation = rotation
            menu.scaleX = scale
            menu.scaleY = scale
            menu.translationX = targetCenterX - baseCenterX
            menu.translationY = targetCenterY - baseCenterY
        }
    }

    /**
     * Panel Manual diputar mengikuti landscape dan ditempelkan
     * tepat di atas dock bawah: tepi bawah bounds hasil rotasi
     * berhenti satu gap di atas dock, tidak melayang di tengah
     * ruang aman. Skala diturunkan seperlunya supaya seluruh
     * bounds muat di antara dock atas dan dock bawah, dan parent
     * tidak meng-clip anak (clipChildren=false di layout), jadi
     * panel utuh di kedua landscape. Portrait kembali persis
     * posisi dan skala semula.
     */
    private fun fitManualPanelRotation(rotation: Float) {
        val panel = findViewById<LinearLayout>(R.id.manualPanel)
        if (panel.visibility != View.VISIBLE || !manualPanelOpen) {
            panel.animate().cancel()
            panel.rotation = rotation
            panel.scaleX = 1f
            panel.scaleY = 1f
            panel.translationX = 0f
            panel.translationY = 0f
            return
        }
        val main = findViewById<View>(R.id.mainLayout)
        val bottomContainer = findViewById<LinearLayout>(R.id.bottomContainer)
        val topDock = findViewById<LinearLayout>(R.id.topDock)
        val bottomDock = findViewById<LinearLayout>(R.id.bottomDock)
        if (main.width <= 0 || main.height <= 0 ||
            panel.width <= 0 || panel.height <= 0
        ) {
            panel.post { fitManualPanelRotation(rotation) }
            return
        }
        val density = resources.displayMetrics.density
        val margin = 14f * density
        val gap = 10f * density
        val safeTop = topDock.bottom + gap
        val safeBottom = bottomContainer.top + bottomDock.top - gap
        // Ruang aman sebenarnya tiap layar, tanpa lantai buatan:
        // di layar pendek panel diskalakan turun sampai muat,
        // tidak pernah dipaksa lebih besar dari ruang yang ada.
        val safeHeight = (safeBottom - safeTop).coerceAtLeast(1f)
        val landscape = kotlin.math.abs(rotation) == 90f
        val boundsWidth = if (landscape) panel.height else panel.width
        val boundsHeight = if (landscape) panel.width else panel.height
        val scale = minOf(
            1f,
            (main.width - margin * 2f) / boundsWidth,
            safeHeight / boundsHeight
        ).coerceIn(0.2f, 1f)
        // Pusat layout tanpa translation, relatif mainLayout.
        val baseCenterX = bottomContainer.left + panel.left + panel.width / 2f
        val baseCenterY = bottomContainer.top + panel.top + panel.height / 2f
        val targetCenterX = if (landscape) main.width / 2f else baseCenterX
        // Nempel dock bawah: pusat digeser supaya tepi bawah
        // bounds hasil rotasi persis di safeBottom (satu gap di
        // atas dock bawah). Skala di atas menjamin tepi atasnya
        // tidak melewati safeTop, jadi tidak tercrop.
        val targetCenterY = safeBottom - boundsHeight * scale / 2f
        panel.pivotX = panel.width / 2f
        panel.pivotY = panel.height / 2f
        panel.animate().cancel()
        panel.animate()
            .alpha(1f)
            .rotation(rotation)
            .scaleX(scale)
            .scaleY(scale)
            .translationX(targetCenterX - baseCenterX)
            .translationY(targetCenterY - baseCenterY)
            .setDuration(180)
            .start()
    }

    /** Notif kanan record ikut rotasi landscape, arah sama menu.
        Transform lama selalu direset sebelum diukur, dan bounds
        hasil rotasi dikunci di dalam dock bawah supaya tidak
        hilang, keluar dock, atau tercrop. */
    private fun fitNoticeRotation(rotation: Float = currentMenuRotation()) {
        val notice = findViewById<TextView>(R.id.noticeText)
        var parent = notice.parent
        while (parent is android.view.ViewGroup) {
            parent.clipChildren = false
            parent.clipToPadding = false
            parent = parent.parent
        }
        // Jangan batalkan animator alpha di sini: toast() memakai
        // animator itu untuk fade-in. Membatalkannya dari post()
        // membuat alpha tertinggal 0 dan notif tampak hilang.
        notice.translationX = 0f
        notice.translationY = 0f
        notice.scaleX = 1f
        notice.scaleY = 1f
        notice.rotation = rotation
        if (notice.visibility != View.VISIBLE) return
        if (notice.width <= 0 || notice.height <= 0) {
            notice.post { fitNoticeRotation(rotation) }
            return
        }
        val main = findViewById<View>(R.id.mainLayout)
        val dock = findViewById<View>(R.id.bottomDock)
        if (main.width <= 0 || dock.width <= 0 || dock.height <= 0) {
            notice.post { fitNoticeRotation(rotation) }
            return
        }
        // Pusat layout murni relatif mainLayout, dihitung dari
        // rantai parent. Tidak memakai getLocationOnScreen sesudah
        // transform, karena translation lama ikut terhitung dan
        // menggeser notif makin jauh tiap rotasi.
        fun centerInMain(view: View): Pair<Float, Float> {
            var x = view.left + view.width / 2f
            var y = view.top + view.height / 2f
            var p = view.parent
            while (p is View && p !== main) {
                x += p.left
                y += p.top
                p = p.parent
            }
            return x to y
        }
        val (baseCenterX, baseCenterY) = centerInMain(notice)
        val (dockCenterX, dockCenterY) = centerInMain(dock)
        val dockLeft = dockCenterX - dock.width / 2f
        val dockTop = dockCenterY - dock.height / 2f
        val dockRight = dockCenterX + dock.width / 2f
        val dockBottom = dockCenterY + dock.height / 2f
        val landscape = kotlin.math.abs(rotation) == 90f
        val boundsW = if (landscape) notice.height.toFloat() else notice.width.toFloat()
        val boundsH = if (landscape) notice.width.toFloat() else notice.height.toFloat()
        val density = resources.displayMetrics.density
        val inset = 4f * density
        val scale = minOf(
            1f,
            (dock.width - inset * 2f) / boundsW,
            (dock.height - inset * 2f) / boundsH
        ).coerceIn(0.35f, 1f)
        val halfW = boundsW * scale / 2f
        val halfH = boundsH * scale / 2f
        val targetCenterX = baseCenterX.coerceIn(dockLeft + halfW + inset, dockRight - halfW - inset)
        val targetCenterY = baseCenterY.coerceIn(dockTop + halfH + inset, dockBottom - halfH - inset)
        notice.pivotX = notice.width / 2f
        notice.pivotY = notice.height / 2f
        notice.scaleX = scale
        notice.scaleY = scale
        notice.translationX = targetCenterX - baseCenterX
        notice.translationY = targetCenterY - baseCenterY
        if (notice.alpha < 0.99f) notice.alpha = 1f
    }

    /**
     * Hint rotasi file dari rotasi fisik saat tombol rekam ditekan.
     * Encoder kanonis landscape: mulai rekam portrait menghasilkan
     * hint 90/270 dan file portrait, mulai landscape hint 0/180
     * dan file landscape. Nilai ini dikunci ke MediaRecorder saat
     * rekaman dimulai, memutar HP sesudahnya tidak mengubah file.
     * Preview tidak ikut berputar dan komposisinya sama, hanya
     * orientasi tampil file yang mengikuti posisi awal HP.
     */
    private fun recordingOrientationDegrees(): Int =
        (capabilities.sensorOrientation - deviceOrientation + 360) % 360


    // --------------------------------------------------------------- Izin

    private fun hasPermissions(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

    private fun mediaPermission(): String = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
            Manifest.permission.READ_MEDIA_VIDEO
        else -> Manifest.permission.READ_EXTERNAL_STORAGE
    }

    private fun hasMediaPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this, mediaPermission()
        ) == PackageManager.PERMISSION_GRANTED ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                ContextCompat.checkSelfPermission(
                    this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                ) == PackageManager.PERMISSION_GRANTED)

    private fun requestPermissions() {
        // Diminta langsung saat aplikasi dibuka, termasuk izin
        // galeri/media supaya thumbnail hasil terakhir bisa masuk
        // walau belum merekam di sesi ini.
        val wanted = mutableListOf<String>()
        if (!hasPermissions()) wanted.add(Manifest.permission.CAMERA)
        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) wanted.add(Manifest.permission.RECORD_AUDIO)
        if (!hasMediaPermission()) {
            wanted.add(mediaPermission())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                wanted.add(Manifest.permission.READ_MEDIA_IMAGES)
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) != PackageManager.PERMISSION_GRANTED
        ) wanted.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        if (wanted.isNotEmpty()) {
            ActivityCompat.requestPermissions(
                this, wanted.toTypedArray(), REQUEST_PERMISSIONS
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS) return
        if (hasPermissions()) {
            engine.start()
        } else {
            toast("Camera permission is required; microphone is optional for audio")
        }
        if (hasMediaPermission()) loadLastRecordingThumbnail()
    }

    /**
     * Pemberitahuan dalam aplikasi, kecil di kanan tombol record,
     * hilang sendiri. Nama toast dipertahankan supaya semua pesan
     * status lama otomatis pindah ke area ini, none lagi
     * toast sistem melayang yang menutupi preview.
     */
    private fun toast(message: String) {
        DebugLog.log(message)
        if (isDestroyed) return
        val notice = findViewById<TextView>(R.id.noticeText)
        noticeHideRunnable?.let { noticeHandler.removeCallbacks(it) }
        notice.animate().cancel()
        notice.text = message
        notice.alpha = 0f
        notice.visibility = View.VISIBLE
        notice.post {
            fitNoticeRotation()
            notice.alpha = 0f
            notice.animate().alpha(1f).setDuration(150).start()
        }
        val hide = Runnable {
            notice.animate().alpha(0f).setDuration(250)
                .withEndAction { notice.visibility = View.GONE }.start()
        }
        noticeHideRunnable = hide
        noticeHandler.postDelayed(
            hide, if (message.length > 70) 5200L else 3200L
        )
    }

    /**
     * Fokus eksklusif, pilih salah satu: manual dipilih berarti
     * tap mati dan titiknya dibersihkan, tap dipilih berarti
     * manual dan kunci manual mati. Tidak pernah dua-duanya.
     */
    private fun selectManualFocus() {
        val hadTap = settings.tapFocusEnabled ||
            settings.tapFocusU >= 0f || settings.tapFocusV >= 0f
        settings.tapFocusEnabled = false
        settings.tapFocusU = -1f
        settings.tapFocusV = -1f
        settings.tapExposureU = -1f
        settings.tapExposureV = -1f
        if (hadTap) {
            syncGridOverlay()
            engine.clearTapFocus()
        }
    }

    private fun selectTapFocus() {
        settings.focusControl = FocusControl.TAP
        settings.focusLocked = false
        settings.landscapeFocus = false
        findViewById<TextView>(R.id.valueFocus).text = "%.2f".format(settings.focusDiopters)
    }

    companion object {
        private const val REQUEST_PERMISSIONS = 1001
    }
}
