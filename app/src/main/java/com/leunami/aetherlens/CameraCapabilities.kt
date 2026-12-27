package com.leunami.aetherlens

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Deteksi kemampuan kamera per perangkat, supaya Aether Lens universal:
 * jalan di HP Android lain, bukan cuma perangkat Android.
 *
 * Prinsipnya jujur dan aman:
 * - Features yang tidak didukung HAL dimatikan atau diturunkan, diberi label
 *   di UI, dan tidak pernah dipaksakan ke CaptureRequest.
 * - Resolusi dan fps yang ditawarkan hanya yang benar-benar dibuka HAL.
 * - LOG terbatas butuh manual post processing. Kalau none,
 *   tombol LOG nonaktif, aplikasi tetap bisa merekam normal.
 * - Versi universal: hanya jalur resmi Camera2 yang dipakai.
 */
data class CameraCapabilities(
    val cameraId: String,
    /**
     * ID kamera fisik lensa utama di bawah kamera logikal terpilih,
     * null bila kamera terpilih bukan logikal multi-lensa. Stream
     * preview dan rekam dipin ke fisik ini, none UI ganti
     * lensa dan none switching otomatis ke lensa lain.
     */
    val physicalCameraId: String?,
    /** Label jujur lensa utama aktif untuk badge, misalnya Utama 24mm. */
    val lensLabel: String,
    /** Focal length lensa utama, mm asli dan equivalent full frame. */
    val focalLengthMm: Float,
    val equivalentFocalMm: Float,
    /** LEGACY, LIMITED, FULL, atau LEVEL_3 dari INFO_SUPPORTED_HARDWARE_LEVEL. */
    val hardwareLevel: String,
    /** ISO dan shutter manual, dari REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR. */
    val manualSensor: Boolean,
    /** Fokus manual terkunci: AF OFF tersedia dan jarak fokus minimum ada. */
    val manualFocus: Boolean,
    /** White balance manual: AWB OFF plus manual post processing. */
    val manualWhiteBalance: Boolean,
    /** LOG flat terbatas: butuh manual post processing untuk matriks warna. */
    val manualPostProcessing: Boolean,
    /** Titik kurva tonemap maksimum HAL, untuk kurva flat LOG. */
    val tonemapMaxCurvePoints: Int,
    /** Conventional HAL EIS (video stabilization ON) is exposed. */
    val eisSupported: Boolean,
    /** Mode EIS OFF diekspos HAL. */
    val eisOffSupported: Boolean,
    /** Optical stabilization hardware detected in HAL modes. Diagnostic only, never an option. */
    val oisPresent: Boolean,
    /**
     * Mode OIS OFF diekspos HAL di kamera logikal atau fisiknya.
     * Inilah syarat resmi mematikan OIS dari aplikasi. Kalau false,
     * OIS tidak bisa dimatikan lewat Camera2, dan
     * UI wajib mengatakannya, bukan berpura-pura.
     */
    val oisOffSupported: Boolean,
    /** Preset resolusi yang benar-benar didukung, urut besar ke kecil. */
    val supportedResolutions: List<Pair<Size, String>>,
    /** fps yang benar-benar masuk range AE HAL. */
    val supportedFps: List<Int>,
    /** Semua ukuran MediaRecorder yang dibuka HAL, untuk pilihan rasio. */
    val recordSizes: List<Size>,
    /** Ukuran preview SurfaceTexture yang dibuka HAL. */
    val previewSizes: List<Size>,
    /** Orientasi sensor, degrees. Untuk diagnosis rotasi preview. */
    val sensorOrientation: Int,
    /**
     * Area aktif sensor. Crop region dihitung dari sini supaya aspek
     * crop sama persis dengan aspek stream rekam. Tanpa itu HAL
     * menarik gambar sensor penuh ke buffer rasio terpilih dan
     * subjek jadi gepeng, di preview maupun file.
     */
    val activeArraySize: Rect?,
    val maxFocusDiopters: Float,
    /**
     * Batas ISO efektif untuk slider. Bila HAL tidak membuka
     * SENSOR_INFO_SENSITIVITY_RANGE sama sekali, nilai ini hanya
     * fallback operasional 50-3200 dan isoRangeKnown=false:
     * fallback tidak boleh menyamar sebagai batas asli sensor.
     */
    val isoMin: Int = 50,
    val isoMax: Int = 3200,
    /** Rentang ISO asli kamera logikal, null bila HAL tidak membuka. */
    val logicalIsoRange: Range<Int>? = null,
    /** Rentang ISO asli main physical terpilih, null bila tidak dibuka. */
    val physicalIsoRange: Range<Int>? = null,
    /** True hanya bila minimal satu rentang asli terbaca dari HAL. */
    val isoRangeKnown: Boolean = false,
    /** Batas exposure sensor nanodetik, untuk clamp shutter 1/48. */
    val exposureMinNs: Long = 100_000L,
    val exposureMaxNs: Long = 1_000_000_000L,
    /**
     * Range fps AE gabungan kamera logikal dan main physical terpilih.
     * Engine memilih range dari sini, bukan hanya dari logikal,
     * supaya fps yang hanya dibuka main physical tetap benar-benar
     * requested ke HAL.
     */
    val fpsRanges: List<Range<Int>> = emptyList(),
    /** Region AF/AE maksimum HAL untuk tap focus dan exposure. */
    val afMaxRegions: Int = 0,
    val aeMaxRegions: Int = 0,
    /** Mode AF resmi yang benar-benar diekspos HAL lensa utama. */
    val afModes: Set<Int> = emptySet(),
    val awbMaxRegions: Int = 0,
    /** Mode deteksi wajah resmi HAL dan jumlah wajah maksimum. */
    val faceDetectModes: Set<Int> = emptySet(),
    val maxFaces: Int = 0,
    /** Rentang kompensasi exposure AE dalam langkah HAL, dan
        besar satu langkah dalam EV. Nol berarti tidak dibuka. */
    val aeCompensationMin: Int = 0,
    val aeCompensationMax: Int = 0,
    val aeCompensationStepEv: Float = 0f,
    /** Kunci result stabilizer yang benar-benar diekspos HAL. */
    val eisResultKeyExposed: Boolean = false,
    val oisResultKeyExposed: Boolean = false,
    val oisSamplesResultKeyExposed: Boolean = false,
    /**
     * Vendor LOG key detected sebagai request/session key.
     * API publik Camera2 tidak mengekspos tipe generik kunci
     * request, jadi tipe dan nilainya tidak ditebak dan kunci ini
     * tidak pernah ditulis aplikasi.
     */
    val vendorLogRequestKeyExposed: Boolean = false,
    val vendorLogSessionKeyExposed: Boolean = false,
    /** Flash unit tersedia untuk torch video. */
    val torchSupported: Boolean = false
) {
    val anyManual: Boolean get() = manualSensor || manualFocus || manualWhiteBalance

    /**
     * Ringkasan batas ISO asli untuk Monitor dan log debug.
     * Logikal dan main physical dilaporkan terpisah persis seperti
     * dibaca dari SENSOR_INFO_SENSITIVITY_RANGE. Rentang efektif
     * slider adalah irisan keduanya bila beririsan (subset yang
     * diakui dua-duanya), main physical bila tidak beririsan karena
     * stream dipin ke fisik itu, atau satu-satunya yang dibuka.
     * Tanpa rentang asli, fallback disebut fallback apa adanya.
     */
    fun isoRangeSummary(): String {
        fun fmt(range: Range<Int>?): String =
            if (range == null) "not exposed by the HAL"
            else "${range.lower}-${range.upper}"
        val base = "Native ISO: logical ${fmt(logicalIsoRange)}" +
            " · main physical ${fmt(physicalIsoRange)}"
        if (!isoRangeKnown) {
            return base + " · slider fallback $isoMin-$isoMax" +
                ", not the native limit"
        }
        val logical = logicalIsoRange
        val physical = physicalIsoRange
        val disjoint = logical != null && physical != null &&
            maxOf(logical.lower, physical.lower) >
            minOf(logical.upper, physical.upper)
        return if (disjoint) {
            base + " · ranges do not overlap" +
                ", slider follows the main physical camera $isoMin-$isoMax"
        } else {
            base + " · slider $isoMin-$isoMax"
        }
    }

    /** Aspek active array sensor, untuk rasio Full universal. */
    val fullSensorAspect: Double
        get() {
            val active = activeArraySize
            return if (active != null && active.width() > 0 && active.height() > 0) {
                active.width().toDouble() / active.height()
            } else {
                4.0 / 3.0
            }
        }

    /** Nilai rasio terpilih, Full langsung dari active array. */
    fun aspectValue(ratio: AspectRatio): Double =
        if (ratio == AspectRatio.FULL_SENSOR) fullSensorAspect else ratio.value

    /** Hasil memilih ukuran encoder untuk satu rasio. */
    data class RatioChoice(val size: Size, val exact: Boolean)

    /**
     * Ukuran encoder exact untuk rasio terpilih, diturunkan dari
     * tinggi tier resolusi dasar: 1080p menjadi 1920x1080 untuk
     * 16:9 dan mengikuti active array untuk Full sensor.
     * Ukuran terdekat dari daftar HAL tidak lagi dipakai sebagai
     * pengganti rasio, karena itulah yang membuat rasio tampil
     * sebagai frame lain dan terasa gepeng. exact berarti HAL
     * mendaftarkan ukuran exact ini untuk MediaRecorder. Bila
     * ukuran turunan tidak terdaftar tetapi HAL mendaftarkan
     * ukuran lain yang aspeknya exact sama, ukuran terdaftar
     * terdekat areanya yang dipakai: meminta ukuran encoder
     * yang unknown HAL adalah jalur stretch vendor.
     * Hanya bila none satu pun ukuran exact-aspect
     * terdaftar ukuran turunan exact tetap diminta, dan UI
     * mengatakannya jujur.
     */
    fun chooseRecordSize(base: Size, ratio: AspectRatio): RatioChoice {
        fun even(v: Double) = (v.roundToInt() / 2 * 2).coerceAtLeast(320)
        // 1080p floor only when the HAL ceiling reaches it.
        // A weaker device whose largest listed size is below
        // 1080p records at its real ceiling instead of being
        // forced into an unlisted size the HAL will reject.
        val halCeilingShortSide =
            recordSizes.maxOfOrNull { minOf(it.width, it.height) } ?: 1080
        val floorShortSide = minOf(1080, halCeilingShortSide)
        val baseShortSide = minOf(base.width, base.height)
        val targetShortSide = baseShortSide
            .coerceIn(floorShortSide, 2160)
        val aspect = aspectValue(ratio)
        // Height is the short side for the canonical landscape
        // encoder sizes this app requests (aspect >= 1). For a
        // portrait full-sensor aspect below 1, width is short.
        var height = if (aspect >= 1.0) {
            even(targetShortSide.toDouble())
        } else {
            even(targetShortSide / aspect)
        }
        var width = even(height * aspect)
        // Jangan melampaui dimensi terbesar yang dibuka HAL.
        // Skala turun proporsional menjaga rasio exact.
        val maxWidth = recordSizes.maxOfOrNull { it.width } ?: 3840
        val maxHeight = recordSizes.maxOfOrNull { it.height } ?: 2160
        if (width > maxWidth || height > maxHeight) {
            val scale = minOf(
                maxWidth.toDouble() / width,
                maxHeight.toDouble() / height
            )
            width = even(width * scale)
            height = even(width / aspect)
        }
        if (halCeilingShortSide >= 1080 &&
            !ResolutionMath.isAtLeast1080(width, height)
        ) {
            val (mw, mh) = ResolutionMath.migrate(width, height)
            width = mw; height = mh
        }
        val derived = Size(width, height)
        val listed = recordSizes.any {
            it.width == derived.width && it.height == derived.height
        }
        if (listed) return RatioChoice(derived, exact = true)
        val exactAspectListed = recordSizes.filter { size ->
            minOf(size.width, size.height) >= floorShortSide &&
                abs(ln((size.width.toDouble() / size.height) / aspect)) < 0.001
        }
        if (exactAspectListed.isNotEmpty()) {
            val targetArea = derived.width.toDouble() * derived.height
            val best = exactAspectListed.minByOrNull { size ->
                abs(ln(size.width.toDouble() * size.height / targetArea))
            }!!
            return RatioChoice(best, exact = true)
        }
        return RatioChoice(derived, exact = false)
    }

    /**
     * Ukuran buffer preview: aspek sama persis dengan ukuran rekam,
     * sisi panjang dibatasi 1920. Buffer preview sebesar encoder 4K
     * tidak perlu dan di sebagian HAL diskalakan ulang dengan cara
     * yang menggeser aspek. Kandidat HAL dipilih yang aspeknya
     * paling dekat, tanpa kandidat ukuran diturunkan proporsional
     * dari ukuran rekam, aspeknya tidak berubah.
     */
    fun choosePreviewSize(videoSize: Size): Size =
        choosePreviewSizeForAspect(videoSize.width.toDouble() / videoSize.height)

    /**
     * Ukuran buffer preview untuk aspek target di koordinat sensor
     * (lebar dibagi tinggi buffer). Preview sekarang full screen,
     * jadi targetnya aspek layar dibalik mengikuti orientasi sensor,
     * bukan aspek rekaman. Ukuran HAL dipakai bila aspeknya cukup
     * persis, supaya garis rasio di layar benar-benar sama dengan
     * area file. Kalau daftar HAL tidak punya yang persis, ukuran
     * diturunkan proporsional dari aspek target, sisi panjang
     * dibatasi 1920, aspek tidak berubah dan subjek tidak gepeng.
     */
    fun choosePreviewSizeForAspect(targetAspect: Double): Size {
        // Hanya ukuran HAL yang aspeknya exact sampai galat
        // pembulatan piksel yang dipakai. Selain itu ukuran
        // diturunkan exact dari aspek target. Area dibatasi
        // equivalent 1920x1080 supaya buffer rasio tidak menjadi
        // terlalu besar yang bisa ditolak sesi preview HAL.
        // Standard target class keeps a 1080p-class preview.
        // Only genuinely weak profiles drop to 720p-class so
        // preview, LOG bridge, and encoder do not starve.
        val maxArea = RecordConfigLogic.previewMaxArea(
            hardwareLevel,
            recordSizes.maxOfOrNull { minOf(it.width, it.height) } ?: 1080,
            supportedFps.maxOrNull() ?: 30
        )
        val maxLongSide = if (maxArea <= 1280.0 * 720.0) 1280 else 1920
        val candidates = previewSizes.filter {
            it.width >= 320 && it.height >= 240 &&
                maxOf(it.width, it.height) <= maxLongSide &&
                it.width.toDouble() * it.height <= maxArea * 1.01
        }
        if (candidates.isNotEmpty()) {
            val best = candidates.minByOrNull { size ->
                val ratioError = abs(ln((size.width.toDouble() / size.height) / targetAspect))
                val areaError = abs(ln(size.width.toDouble() * size.height / maxArea))
                ratioError * 10.0 + areaError
            }!!
            val bestError = abs(ln((best.width.toDouble() / best.height) / targetAspect))
            if (bestError < 0.001) return best
        }
        fun even(v: Double) = (v.roundToInt() / 2 * 2).coerceAtLeast(320)
        var width = sqrt(maxArea * targetAspect)
        var height = width / targetAspect
        val longSide = maxOf(width, height)
        if (longSide > maxLongSide) {
            val scale = maxLongSide / longSide
            width *= scale
            height *= scale
        }
        val w = even(width)
        val h = even(w / targetAspect)
        return Size(w, h)
    }

    /** Ringkasan satu baris untuk label status saat aplikasi dibuka. */
    fun summary(): String {
        val manual = when {
            manualSensor && manualFocus && manualWhiteBalance -> "manual"
            anyManual -> "partial manual"
            else -> "auto"
        }
        val eis = when {
            eisSupported -> "HAL EIS available"
            else -> "no HAL EIS"
        }
        return "$lensLabel · $hardwareLevel · $manual · $eis"
    }

    companion object {
        private data class LensCandidate(
            val logicalId: String,
            val physicalId: String?,
            val focalMm: Float,
            val equivalentMm: Float,
            val score: Double,
            val horizontalFovDeg: Float = 0f
        )

        const val VENDOR_LOG_KEY = "xiaomi.pro.video.log.enabled"
        private val PRESET_RESOLUTIONS = listOf(
            Size(3840, 2160) to "4K",
            Size(2560, 1440) to "1440p",
            Size(1920, 1080) to "1080p"
        )
        private val PRESET_FPS = listOf(24, 30, 60)

        /**
         * Baca karakteristik kamera belakang utama. Tidak butuh izin kamera,
         * aman dipanggil sebelum engine start, dan tidak melempar ke UI:
         * HP aneh yang gagal dibaca jatuh ke kemampuan paling aman.
         */
        fun probe(context: Context): CameraCapabilities {
            return try {
                probeInternal(context)
            } catch (e: Exception) {
                fallback()
            }
        }

        private fun probeInternal(context: Context): CameraCapabilities {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val backIds = manager.cameraIdList.filter { id ->
                try {
                    manager.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.LENS_FACING) ==
                        CameraCharacteristics.LENS_FACING_BACK
                } catch (e: Exception) {
                    // Satu kamera aneh tidak menjatuhkan probe
                    // kamera belakang lain yang sehat.
                    false
                }
            }
            // Lensa utama dikunci, none pindah-pindah lensa.
            // Kandidat dinilai dari kamera
            // fisiknya: focal equivalent paling dekat ke normal sekitar
            // 24mm, fokus manual, OIS, kemampuan manual, dan sensor
            // besar. Lensa lebar/tele kalah di focal. Kamera logikal
            // multi-lensa yang menang tetap dibuka sebagai logikal,
            // tapi stream-nya dipin ke main physical ini di engine,
            // jadi crop rasio dan stabilizer tidak bisa memicu HAL
            // pindah lensa diam-diam.
            fun focalOf(chars: CameraCharacteristics): Triple<Float, Float, Float> {
                val focal = chars.get(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
                )?.firstOrNull() ?: 0f
                val sensor = chars.get(
                    CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE
                )
                val diagonal = if (sensor != null && sensor.width > 0f) {
                    sqrt(
                        (sensor.width * sensor.width +
                            sensor.height * sensor.height).toDouble()
                    ).toFloat()
                } else 0f
                val equivalent = if (focal > 0f && diagonal > 0f) {
                    focal * 43.27f / diagonal
                } else 0f
                // FOV horizontal dari focal dan lebar sensor:
                // cadangan penilaian focal bila focal equivalent
                // tidak bisa dihitung dari diagonal sensor.
                val fov = if (focal > 0f && sensor != null &&
                    sensor.width > 0f
                ) {
                    (2.0 * kotlin.math.atan(
                        (sensor.width / (2f * focal)).toDouble()
                    ) * 180.0 / Math.PI).toFloat()
                } else 0f
                return Triple(focal, equivalent, fov)
            }
            /**
             * Dukungan fokus manual satu kamera: AF OFF tersedia dan
             * jarak fokus minimum ada. Kamera logikal ikut memeriksa
             * kamera fisiknya, karena di perangkat Android kemampuan ini hanya
             * muncul di karakteristik fisik. Mengembalikan pasangan
             * eksplisit Pair, bukan array, supaya destructuring di
             * pemanggil tidak ambigu.
             */
            fun focusSupport(id: String): Pair<Boolean, Float> {
                // Hanya kamera ini sendiri, tidak meminjam dukungan
                // fokus kamera fisik tetangganya.
                val chars = try {
                    manager.getCameraCharacteristics(id)
                } catch (e: Exception) { return Pair(false, 0f) }
                val afModes = chars.get(
                    CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
                )?.toSet() ?: emptySet()
                val maxFocus = chars.get(
                    CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE
                ) ?: 0f
                return Pair(
                    CaptureRequest.CONTROL_AF_MODE_OFF in afModes && maxFocus > 0f,
                    maxFocus
                )
            }
            fun lensScore(id: String): Double {
                val chars = try {
                    manager.getCameraCharacteristics(id)
                } catch (e: Exception) { return -1e9 }
                val (focal, equivalent, _) = focalOf(chars)
                // Kedekatan ke focal normal 24mm equivalent. Tanpa data
                // sensor, focal asli sekitar 5 sampai 7mm dianggap
                // normal, lensa jauh dari normal dihukum dari
                // jarak logaritmiknya.
                var score = if (equivalent > 0f) {
                    -abs(ln(equivalent / 24.0)) * 40.0
                } else if (focal > 0f) {
                    -abs(ln(focal / 6.0)) * 40.0
                } else -20.0
                if (focusSupport(id).first) score += 18.0
                // Optical stabilization never scores a lens:
                // stabilization is EIS only, universal.
                val caps = chars.get(
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES
                )?.toSet() ?: emptySet()
                if (CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps) score += 6.0
                if (CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in caps) score += 4.0
                val active = chars.get(
                    CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE
                )
                if (active != null) {
                    // Sensor utama biasanya jauh lebih besar dari
                    // lensa pendamping. Skala log supaya tidak
                    // mengalahkan focal dan kemampuan manual.
                    score += ln(
                        (active.width().toDouble() * active.height())
                            .coerceAtLeast(1.0)
                    ) * 1.5
                }
                return score
            }
            val candidates = backIds.flatMap { logicalId ->
                val chars = manager.getCameraCharacteristics(logicalId)
                val physicalIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    chars.physicalCameraIds.toList()
                } else emptyList()
                if (physicalIds.isEmpty()) {
                    val (focal, equivalent, fov) = focalOf(chars)
                    listOf(
                        LensCandidate(
                            logicalId, null, focal, equivalent,
                            lensScore(logicalId), fov
                        )
                    )
                } else {
                    physicalIds.map { physicalId ->
                        val pc = try {
                            manager.getCameraCharacteristics(physicalId)
                        } catch (e: Exception) { null }
                        val (focal, equivalent, fov) =
                            pc?.let { focalOf(it) }
                                ?: Triple(0f, 0f, 0f)
                        // Bonus kecil untuk kamera logikal: stream
                        // sizes dan kemampuan logikalnya biasanya
                        // paling lengkap, fisiknya tetap yang dipin.
                        LensCandidate(
                            logicalId, physicalId, focal, equivalent,
                            lensScore(physicalId) + 2.0, fov
                        )
                    }
                }
            }
            val chosen = candidates.maxByOrNull { it.score }
                ?: return fallback()
            return buildFor(manager, chosen, "Main")
        }

        /** Bangun kemampuan lensa utama terpilih. */
        private fun buildFor(
            manager: CameraManager,
            chosen: LensCandidate,
            labelPrefix: String
        ): CameraCapabilities {
            val cameraId = chosen.logicalId
            val physicalCameraId = chosen.physicalId
            val focalMm = chosen.focalMm
            val equivalentMm = chosen.equivalentMm
            val lensLabel = when {
                equivalentMm > 0f ->
                    "$labelPrefix ${equivalentMm.roundToInt()}mm"
                focalMm > 0f ->
                    "$labelPrefix ${"%.1f".format(focalMm)}mm"
                else -> labelPrefix
            }

            val c = manager.getCameraCharacteristics(cameraId)
            // Semua klaim kemampuan lensa utama dibaca dari gabungan
            // kamera logikal dan main physical TERPILIH saja. Dulu
            // manualSensor hanya dari logikal, jadi kalau MANUAL_SENSOR
            // hanya ada di main physical, default ISO 50 dan shutter 1/48
            // tidak diterapkan dan slider nonaktif. Sebaliknya
            // manualPost, fokus, dan stabilizer dulu digabung dari
            // semua fisik, jadi kemampuan lensa lain bisa
            // diklaim sebagai kemampuan lensa utama. Sekarang satu
            // aturan untuk semuanya: logikal plus fisik terpilih.
            // Deteksi yang sudah terbukti di perangkat Android tidak berubah,
            // karena kemampuan itu memang milik logikal atau fisik
            // utama yang dipin ke stream.
            val physicalChars = physicalCameraId?.let { id ->
                try {
                    manager.getCameraCharacteristics(id)
                } catch (e: Exception) { null }
            }
            val selectedChars = listOfNotNull(c, physicalChars)
            val allCaps = mutableSetOf<Int>()
            var tonemapPoints = 0
            for (chars in selectedChars) {
                chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    ?.let { allCaps.addAll(it.toList()) }
                val pts = chars.get(
                    CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS
                ) ?: 0
                if (pts > tonemapPoints) tonemapPoints = pts
            }
            val manualSensorCapability = CameraCharacteristics
                .REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in allCaps
            val manualPost = CameraCharacteristics
                .REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in allCaps
            // Fokus manual: AF OFF tersedia di logikal ATAU main
            // physical terpilih. Syarat lama menuntut AF OFF dan
            // minimum focus distance di characteristics yang sama;
            // HAL yang memisah keduanya (AF modes di logikal,
            // jarak di fisik, atau sebaliknya) membuat slider
            // fokus mati total walau lensa mendukung manual.
            val afOffAvailable = selectedChars.any { chars ->
                val afModes = chars.get(
                    CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
                )?.toSet() ?: emptySet()
                CaptureRequest.CONTROL_AF_MODE_OFF in afModes
            }
            val reportedMaxFocus = selectedChars.maxOfOrNull { chars ->
                chars.get(
                    CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE
                ) ?: 0f
            } ?: 0f

            val awbModes = mutableSetOf<Int>()
            for (chars in selectedChars) {
                chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
                    ?.let { awbModes.addAll(it.toList()) }
            }
            val awbOffAvailable =
                CaptureRequest.CONTROL_AWB_MODE_OFF in awbModes

            // Mode stabilizer juga hanya logikal plus main physical
            // terpilih, pola yang sama dengan kemampuan di atas.
            val stabModes = mutableSetOf<Int>()
            val oisModes = mutableSetOf<Int>()
            for (chars in selectedChars) {
                chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                    ?.let { stabModes.addAll(it.toList()) }
                chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                    ?.let { oisModes.addAll(it.toList()) }
            }
            val eis = CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON in stabModes
            val eisOff = CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF in stabModes
            // Any non-OFF optical mode means OIS hardware is
            // present. It is only ever requested OFF.
            val ois = oisModes.any {
                it != CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
            }
            val oisOff = CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF in oisModes

            // Resolusi: hanya preset yang dibuka HAL untuk MediaRecorder.
            // Kalau none yang cocok, pakai ukuran rekam terbesar yang ada.
            // Ukuran stream dan active array dari main physical
            // terpilih bila ada, logikal jadi cadangan.
            val map = physicalChars?.get(
                CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
            ) ?: c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val recordSizes = map?.getOutputSizes(MediaRecorder::class.java)
                ?.toList() ?: emptyList()
            val previewSizes = map?.getOutputSizes(SurfaceTexture::class.java)
                ?.toList() ?: emptyList()
            var resolutions = PRESET_RESOLUTIONS.filter { (size, _) ->
                recordSizes.any { it.width == size.width && it.height == size.height }
            }
            if (resolutions.isEmpty() && recordSizes.isNotEmpty()) {
                // Largest size the HAL really lists. A device
                // whose ceiling is below 1080p gets its real
                // ceiling, never a fabricated 1080p promise.
                val best = recordSizes
                    .maxByOrNull { it.width.toLong() * it.height }
                if (best != null) {
                    resolutions = listOf(
                        best to "${minOf(best.width, best.height)}p"
                    )
                }
            }
            if (resolutions.isEmpty()) {
                resolutions = listOf(Size(1280, 720) to "720p")
            }

            // fps: hanya yang masuk salah satu range AE. 24 fps yang tidak
            // dibuka HAL tidak ditawarkan sebagai janji palsu.
            val ranges = selectedChars.flatMap { chars ->
                chars.get(
                    CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
                )?.toList() ?: emptyList()
            }
            var fps = PRESET_FPS.filter { target ->
                ranges.any { it.lower <= target && target <= it.upper }
            }
            if (fps.isEmpty()) {
                val maxFps = ranges.maxOfOrNull { it.upper } ?: 30
                fps = listOf(maxFps)
            }

            // Batas ISO asli dibaca terpisah dari logikal dan fisik
            // utama terpilih, tidak digabung union: union bisa
            // mengklaim ISO yang tidak diakui salah satu kamera,
            // dan fallback 50 lama bisa menyamar sebagai minimum
            // asli. Efektif slider adalah irisan bila keduanya ada
            // dan beririsan, main physical bila tidak beririsan
            // (stream dipin ke fisik itu), atau satu-satunya yang
            // dibuka HAL. Tanpa rentang asli sama sekali, fallback
            // 50-3200 hanya operasional dan ditandai unknown.
            val logicalIsoRange = c.get(
                CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE
            )
            val physicalIsoRange = physicalChars?.get(
                CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE
            )
            val effectiveIsoRange = when {
                logicalIsoRange != null && physicalIsoRange != null -> {
                    val lower = maxOf(
                        logicalIsoRange.lower, physicalIsoRange.lower
                    )
                    val upper = minOf(
                        logicalIsoRange.upper, physicalIsoRange.upper
                    )
                    if (lower <= upper) Range(lower, upper)
                    else physicalIsoRange
                }
                physicalIsoRange != null -> physicalIsoRange
                logicalIsoRange != null -> logicalIsoRange
                else -> Range(50, 3200)
            }
            val isoRangeKnown = logicalIsoRange != null ||
                physicalIsoRange != null
            val exposureRanges = selectedChars.mapNotNull { chars ->
                chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            }
            // Manual sliders are live only when the capability
            // and the value range behind it are both real.
            val gate = ManualGateLogic.gate(
                manualSensorCapability = manualSensorCapability,
                isoRangeKnown = isoRangeKnown,
                exposureRangeKnown = exposureRanges.isNotEmpty(),
                afOffAvailable = afOffAvailable,
                minFocusDiopters = reportedMaxFocus,
                manualPostProcessing = manualPost,
                awbOffAvailable = awbOffAvailable
            )
            val manualSensor = gate.manualSensor
            val manualFocus = gate.manualFocus
            val manualWb = gate.manualWhiteBalance
            val maxFocus = if (manualFocus) reportedMaxFocus else 0f
            val requestKeyNames = selectedChars.flatMap { chars ->
                chars.availableCaptureRequestKeys?.map { it.name }
                    ?: emptyList()
            }.toSet()
            val resultKeyNames = selectedChars.flatMap { chars ->
                chars.availableCaptureResultKeys?.map { it.name }
                    ?: emptyList()
            }.toSet()
            val sessionKeyNames = if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            ) {
                selectedChars.flatMap { chars ->
                    try {
                        chars.availableSessionKeys.map { it.name }
                    } catch (e: Exception) {
                        emptyList()
                    }
                }.toSet()
            } else {
                emptySet()
            }
            return CameraCapabilities(
                cameraId = cameraId,
                physicalCameraId = physicalCameraId,
                lensLabel = lensLabel,
                focalLengthMm = focalMm,
                equivalentFocalMm = equivalentMm,
                hardwareLevel = hardwareLevelLabel(
                    c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                ),
                manualSensor = manualSensor,
                manualFocus = manualFocus,
                manualWhiteBalance = manualWb,
                manualPostProcessing = manualPost,
                tonemapMaxCurvePoints = tonemapPoints,
                eisSupported = eis,
                eisOffSupported = eisOff,
                oisPresent = ois,
                oisOffSupported = oisOff,
                supportedResolutions = resolutions,
                supportedFps = fps,
                recordSizes = recordSizes,
                previewSizes = previewSizes,
                sensorOrientation = physicalChars?.get(
                    CameraCharacteristics.SENSOR_ORIENTATION
                ) ?: c.get(
                    CameraCharacteristics.SENSOR_ORIENTATION
                ) ?: 90,
                activeArraySize = physicalChars?.get(
                    CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE
                ) ?: c.get(
                    CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE
                ),
                maxFocusDiopters = maxFocus,
                isoMin = effectiveIsoRange.lower,
                isoMax = effectiveIsoRange.upper,
                logicalIsoRange = logicalIsoRange,
                physicalIsoRange = physicalIsoRange,
                isoRangeKnown = isoRangeKnown,
                exposureMinNs = exposureRanges.minOfOrNull { it.lower }
                    ?: 100_000L,
                exposureMaxNs = exposureRanges.maxOfOrNull { it.upper }
                    ?: 1_000_000_000L,
                fpsRanges = ranges,
                afMaxRegions = selectedChars.maxOfOrNull { chars ->
                    chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                } ?: 0,
                aeMaxRegions = selectedChars.maxOfOrNull { chars ->
                    chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
                } ?: 0,
                afModes = selectedChars.flatMap { chars ->
                    chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                        ?.toList() ?: emptyList()
                }.toSet(),
                awbMaxRegions = selectedChars.maxOfOrNull { chars ->
                    chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AWB) ?: 0
                } ?: 0,
                faceDetectModes = selectedChars.flatMap { chars ->
                    chars.get(
                        CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES
                    )?.toList() ?: emptyList()
                }.toSet(),
                maxFaces = selectedChars.maxOfOrNull { chars ->
                    chars.get(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT) ?: 0
                } ?: 0,
                aeCompensationMin = c.get(
                    CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE
                )?.lower ?: 0,
                aeCompensationMax = c.get(
                    CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE
                )?.upper ?: 0,
                aeCompensationStepEv = c.get(
                    CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP
                )?.let {
                    if (it.denominator != 0) {
                        it.numerator.toFloat() / it.denominator
                    } else 0f
                } ?: 0f,
                eisResultKeyExposed =
                    "android.control.videoStabilizationMode" in resultKeyNames,
                oisResultKeyExposed =
                    "android.lens.opticalStabilizationMode" in resultKeyNames,
                oisSamplesResultKeyExposed =
                    "android.statistics.oisSamples" in resultKeyNames,
                vendorLogRequestKeyExposed =
                    VENDOR_LOG_KEY in requestKeyNames,
                vendorLogSessionKeyExposed =
                    VENDOR_LOG_KEY in sessionKeyNames,
                torchSupported = selectedChars.any { chars ->
                    chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
            )
        }

        private fun hardwareLevelLabel(level: Int?): String = when (level) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            else -> "unknown"
        }

        /** Safest fallback: auto 720p30, every manual control off. */
        private fun fallback() = CameraCapabilities(
            cameraId = "0",
            physicalCameraId = null,
            lensLabel = "Main",
            focalLengthMm = 0f,
            equivalentFocalMm = 0f,
            hardwareLevel = "unknown",
            manualSensor = false,
            manualFocus = false,
            manualWhiteBalance = false,
            manualPostProcessing = false,
            tonemapMaxCurvePoints = 0,
            eisSupported = false,
            eisOffSupported = false,
            oisPresent = false,
            oisOffSupported = false,
            supportedResolutions = listOf(Size(1280, 720) to "720p"),
            supportedFps = listOf(30),
            recordSizes = listOf(Size(1280, 720)),
            previewSizes = listOf(Size(1280, 720)),
            sensorOrientation = 90,
            activeArraySize = null,
            maxFocusDiopters = 0f
        )

        /**
         * Dump karakteristik kamera yang aman untuk riset.
         *
         * API publik Camera2 tidak mengekspos tipe generik
         * CaptureRequest.Key, CaptureResult.Key, atau session key:
         * Key hanya membuka name. Karena itu dump tidak mengarang
         * tipe kunci request vendor. Tipe hanya dicatat bila nilai
         * karakteristik statis benar-benar bisa dibaca, kelas nilai
         * itulah buktinya. Nilai vendor statis hanya dicatat untuk
         * kunci relevan dan hanya Boolean/angka/array kecil; String
         * dan objek besar tidak dicatat supaya tidak membawa data
         * perangkat yang tidak perlu. Tidak ada serial.
         */
        fun dumpCharacteristics(context: Context): String {
            val sb = StringBuilder()
            sb.appendLine("Aether Lens camera characteristics dump")
            sb.appendLine("Android ${Build.VERSION.RELEASE}, device name not recorded")
            sb.appendLine(
                "Note on types: the public Camera2 API does not expose " +
                    "request/result/session key types. The types below are " +
                    "derived only from readable static characteristics values."
            )

            fun relevantVendor(name: String): Boolean {
                val n = name.lowercase()
                return listOf(
                    "log", "movie", "eis", "stabil", "ois", "video",
                    "session", "hdr", "cinematic", "cinelook"
                ).any { it in n }
            }

            fun safeValue(value: Any?): String? = when (value) {
                null -> "null"
                is Boolean, is Number -> value.toString()
                is IntArray -> value.take(16).toString()
                is LongArray -> value.take(16).toString()
                is FloatArray -> value.take(16).toString()
                is DoubleArray -> value.take(16).toString()
                is BooleanArray -> value.take(16).toString()
                is ByteArray -> value.take(16).toString()
                is Array<*> -> {
                    val items = value.take(8)
                    if (items.all { it == null || it is Boolean || it is Number }) {
                        items.toString()
                    } else {
                        null
                    }
                }
                else -> null
            }

            fun typeName(value: Any?): String = when (value) {
                null -> "null"
                is IntArray -> "IntArray"
                is LongArray -> "LongArray"
                is FloatArray -> "FloatArray"
                is DoubleArray -> "DoubleArray"
                is BooleanArray -> "BooleanArray"
                is ByteArray -> "ByteArray"
                is Array<*> -> "Array<${value.firstOrNull()?.javaClass?.simpleName ?: "?"}>"
                else -> value.javaClass.simpleName
            }

            try {
                val selected = probe(context)
                sb.appendLine(
                    "Selected and locked: logical camera ${selected.cameraId}, " +
                        "main physical ${selected.physicalCameraId ?: "(not a logical multi-camera)"}, " +
                        "${selected.lensLabel}, focal ${selected.focalLengthMm}mm, " +
                        "equivalent ${selected.equivalentFocalMm}mm. " +
                        "Main lens pinned to the physical camera, no automatic switching."
                )
                sb.appendLine(
                    "Selected key evidence: EIS result=" +
                        "${selected.eisResultKeyExposed}, OIS result=" +
                        "${selected.oisResultKeyExposed}, oisSamples result=" +
                        "${selected.oisSamplesResultKeyExposed}, " +
                        "vendor LOG request=${selected.vendorLogRequestKeyExposed}, " +
                        "vendor LOG session=${selected.vendorLogSessionKeyExposed}, " +
                        "vendor LOG type is not exposed by the public API and is not attempted"
                )
                val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                for (id in manager.cameraIdList) {
                    val c = manager.getCameraCharacteristics(id)
                    sb.appendLine()
                    val marker = when (id) {
                        selected.cameraId -> " [SELECTED logical]"
                        selected.physicalCameraId -> " [SELECTED main physical]"
                        else -> ""
                    }
                    sb.appendLine("Camera $id$marker, facing=${c.get(CameraCharacteristics.LENS_FACING)}, level=${c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)}")
                    sb.appendLine("  focal mm: ${c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList()}, sensor size: ${c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)}")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        sb.appendLine("  physical: ${c.physicalCameraIds}")
                    }
                    sb.appendLine("  EIS modes: ${c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList()}")
                    sb.appendLine("  OIS modes: ${c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toList()}")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        sb.appendLine(
                            "  OIS data modes: " +
                                c.get(
                                    CameraCharacteristics
                                        .STATISTICS_INFO_AVAILABLE_OIS_DATA_MODES
                                )?.toList()
                        )
                    }
                    sb.appendLine("  capabilities: ${c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList()}")
                    sb.appendLine("  AF modes: ${c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toList()}, max regions AF/AE/AWB: ${c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF)}/${c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE)}/${c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AWB)}")
                    sb.appendLine("  face detect modes: ${c.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)?.toList()}, max faces: ${c.get(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT)}")
                    sb.appendLine("  min focus diopters: ${c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)}, hyperfocal: ${c.get(CameraCharacteristics.LENS_INFO_HYPERFOCAL_DISTANCE)}, focus calibration: ${c.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)}")
                    sb.appendLine("  sensor orientation: ${c.get(CameraCharacteristics.SENSOR_ORIENTATION)}")
                    sb.appendLine("  sensor active array: ${c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)}")
                    sb.appendLine("  preview sizes: ${c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(SurfaceTexture::class.java)?.toList()}")
                    sb.appendLine("  recording sizes: ${c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(MediaRecorder::class.java)?.toList()}")

                    val sessionNames = if (
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ) {
                        try {
                            c.availableSessionKeys.map { it.name }.toSet()
                        } catch (e: Exception) {
                            emptySet()
                        }
                    } else {
                        emptySet()
                    }
                    sb.appendLine("  session keys (type not exposed by the public API):")
                    if (sessionNames.isEmpty()) {
                        sb.appendLine("    none, or API unavailable")
                    } else {
                        sessionNames.sorted().forEach {
                            sb.appendLine("    $it")
                        }
                    }

                    sb.appendLine("  request keys (type not exposed by the public API):")
                    c.availableCaptureRequestKeys
                        ?.sortedBy { it.name }
                        ?.forEach { key ->
                            val sessionMark = if (key.name in sessionNames) {
                                " [session]"
                            } else {
                                ""
                            }
                            sb.appendLine("    ${key.name}$sessionMark")
                        }
                    sb.appendLine("  result keys (type not exposed by the public API):")
                    c.availableCaptureResultKeys
                        ?.sortedBy { it.name }
                        ?.forEach { sb.appendLine("    ${it.name}") }

                    sb.appendLine("  relevant vendor characteristics keys, safe type and value:")
                    val vendorChars = try {
                        c.keys.filter { !it.name.startsWith("android.") }
                            .sortedBy { it.name }
                    } catch (e: Exception) {
                        emptyList()
                    }
                    if (vendorChars.isEmpty()) {
                        sb.appendLine("    none")
                    }
                    for (key in vendorChars) {
                        if (!relevantVendor(key.name)) continue
                        val value = try {
                            @Suppress("UNCHECKED_CAST")
                            c.get(
                                key as CameraCharacteristics.Key<Any?>
                            )
                        } catch (e: Exception) {
                            sb.appendLine(
                                "    ${key.name}: value unreadable " +
                                    "(${e.javaClass.simpleName})"
                            )
                            continue
                        }
                        val shown = safeValue(value)
                        sb.appendLine(
                            "    ${key.name}: type=${typeName(value)}" +
                                if (shown != null) ", value=$shown"
                                else ", value not recorded for safety"
                        )
                    }

                    if (Build.VERSION.SDK_INT >= 35) {
                        sb.appendLine(
                            "  relevant vendor session characteristics keys, " +
                                "safe type and value:"
                        )
                        val sessionChars = try {
                            c.availableSessionCharacteristicsKeys
                                .filter { !it.name.startsWith("android.") }
                                .sortedBy { it.name }
                        } catch (e: Exception) {
                            emptyList()
                        }
                        if (sessionChars.isEmpty()) {
                            sb.appendLine("    none")
                        }
                        for (key in sessionChars) {
                            if (!relevantVendor(key.name)) continue
                            val value = try {
                                @Suppress("UNCHECKED_CAST")
                                c.get(
                                    key as CameraCharacteristics.Key<Any?>
                                )
                            } catch (e: Exception) {
                                sb.appendLine(
                                    "    ${key.name}: value unreadable " +
                                        "(${e.javaClass.simpleName})"
                                )
                                continue
                            }
                            val shown = safeValue(value)
                            sb.appendLine(
                                "    ${key.name}: type=${typeName(value)}" +
                                    if (shown != null) ", value=$shown"
                                    else ", value not recorded for safety"
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                sb.appendLine("Failed to read characteristics: ${e.message}")
            }
            return sb.toString()
        }

        /** fps didukung terdekat ke target, untuk default 24 fps di HP lain. */
        fun nearestFps(supported: List<Int>, target: Int): Int =
            RustCore.nearestFps(supported, target)
    }
}
