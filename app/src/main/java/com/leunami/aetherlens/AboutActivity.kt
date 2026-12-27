package com.leunami.aetherlens

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

class AboutActivity : AppCompatActivity() {

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun roundedBackground(
        fill: Int,
        stroke: Int? = null,
        radiusDp: Int = 16
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun text(
        value: String,
        size: Float,
        color: Int = Color.WHITE,
        bold: Boolean = false,
        lineSpacing: Float = 1.35f
    ): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        setLineSpacing(0f, lineSpacing)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = true
    }

    private fun section(title: String, body: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBackground(0xFF111111.toInt(), 0xFF2A2A2A.toInt())
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }

            addView(text(title.uppercase(), 12f, 0xFFFFD60A.toInt(), true, 1.2f).apply {
                letterSpacing = 0.12f
            })
            addView(text(body, 15f, 0xFFE8E8E8.toInt()).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            })
        }

    private fun actionButton(label: String, primary: Boolean = false): Button =
        Button(this).apply {
            text = label.uppercase()
            isAllCaps = true
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (primary) Color.BLACK else Color.WHITE)
            background = roundedBackground(
                if (primary) 0xFFF5F0E8.toInt() else 0xFF1A1A1A.toInt(),
                if (primary) null else 0xFF333333.toInt(),
                14
            )
            minHeight = dp(52)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(52)
            ).apply { topMargin = dp(12) }
            stateListAnimator = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            "1.0"
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.BLACK)
        }

        content.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            contentDescription = "Aether Lens logo"
            layoutParams = LinearLayout.LayoutParams(dp(104), dp(104))
        })

        content.addView(text("AETHER LENS", 30f, Color.WHITE, true, 1.15f).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        })

        content.addView(text("VERSION $version", 13f, 0xFFFFD60A.toInt(), true, 1.2f).apply {
            gravity = Gravity.CENTER
            background = roundedBackground(0xFF1A1A1A.toInt(), 0xFF333333.toInt(), 999)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })

        content.addView(
            text(
                "Manual video control beyond the stock camera: locked focus, locked shutter, flat LOG, and stabilization you can switch off.",
                16f,
                0xFFCFCFCF.toInt()
            ).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(16) }
            }
        )

        content.addView(
            section(
                "Why Aether Lens",
                "• Full manual focus distance, ISO, shutter, and white balance\n" +
                    "• Tap focus: one correction, then exact lock with no jitter\n" +
                    "• Locked shutter with stable Auto ISO that never hunts\n" +
                    "• 8-bit flat LOG, identical in preview and file\n" +
                    "• EIS only: conventional HAL EIS where the device exposes it, calibrated Rust gyro EIS as fallback, or fully off\n" +
                    "• Smooth 1x / 2x / 3x / 5x center-crop zoom"
            )
        )

        content.addView(
            section(
                "Known limitations",
                "Flat LOG uses an S-Log3-like curve. It is not genuine S-Log3, not S-Gamut, and the file remains 8-bit. Highlights already clipped by the sensor cannot be recovered. ISO, shutter, focus, stabilization, resolution, and frame rate are limited by the device HAL. Stabilization is EIS only with no OIS option; OIS is requested off where the HAL exposes that mode, and a HAL that does not expose it cannot be forced from the app. Where neither HAL EIS nor a gyroscope exists, EIS is unavailable and recording continues without it."
            )
        )

        val caps = try {
            CameraCapabilities.probe(this)
        } catch (e: Exception) {
            null
        }
        val diagSettings = LensSettings()
        LensSettingsStore.load(this, diagSettings)
        val hasGyro = (getSystemService(
            android.content.Context.SENSOR_SERVICE
        ) as android.hardware.SensorManager)
            .getDefaultSensor(
                android.hardware.Sensor.TYPE_GYROSCOPE
            ) != null
        val eisPath = EisPathLogic.activePath(
            diagSettings.stabilizerMode.eisOn,
            caps?.eisSupported == true,
            hasGyro
        )
        content.addView(
            section(
                "Camera diagnostics",
                "stabilization=EIS only" +
                    " eisMode=" + diagSettings.stabilizerMode.label +
                    " eisPath=" + eisPath.label +
                    " halEisSupported=" + caps?.eisSupported +
                    " gyroscope=" + hasGyro +
                    " oisPresent=" + caps?.oisPresent +
                    " oisRequested=" +
                    (if (caps?.oisOffSupported == true) {
                        "off"
                    } else {
                        "not-exposed"
                    }) +
                    " manualSensor=" + caps?.manualSensor +
                    " manualFocus=" + caps?.manualFocus +
                    " manualWhiteBalance=" +
                    caps?.manualWhiteBalance +
                    " AF modes=" + caps?.afModes +
                    " minFocusDiopters=" + caps?.maxFocusDiopters +
                    " lastCropSize=" +
                    (CameraEngine.lastCropSizeText ?: "none yet") +
                    " zoomRatio=1.0" +
                    " native=" + RustCore.nativeLoaded +
                    " focusVerdictNative=" +
                    RustCore.lastFocusVerdictNative +
                    " eisNative=" + RustCore.eisNative +
                    " nativeError=" + RustCore.nativeError
            )
        )

        content.addView(
            section(
                "Credits and license",
                "Aether Lens is an original concept by Imanuel, developed with the assistance of an AI agent and refined through hands-on testing on real devices. Every feature, constraint, and design decision comes from Imanuel.\n\nImanuel · Aether Studio\nMIT License. Copyright (c) 2026 Imanuel · Aether Studio"
            )
        )

        val calibStatus = text("", 14f, 0xFFCFCFCF.toInt()).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val calibSettings = LensSettings()
        LensSettingsStore.load(this, calibSettings)
        calibStatus.text = if (calibSettings.gyroCalibrated)
            "GYROSCOPE CALIBRATED" else "GYROSCOPE NOT CALIBRATED"
        content.addView(actionButton("Calibrate gyroscope").apply {
            setOnClickListener {
                isEnabled = false
                calibStatus.text = "KEEP THE PHONE STILL ON A TABLE..."
                calibrateGyroscope { ok, message ->
                    isEnabled = true
                    calibStatus.text = message
                }
            }
        })
        content.addView(calibStatus)

        content.addView(actionButton("GitHub repository").apply {
            setOnClickListener {
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://github.com/leunami-onyx/aether-lens")
                    )
                )
            }
        })

        content.addView(actionButton("Web profile").apply {
            setOnClickListener {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://is.gd/imnlvfx"))
                )
            }
        })

        content.addView(actionButton("Back to camera", primary = true).apply {
            setOnClickListener { finish() }
        })

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFillViewport = true
            clipToPadding = false
            addView(
                content,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        // Inset aman: konten tidak mepet status bar, cutout, atau
        // navigation bar di perangkat mana pun.
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(
                bars.left + dp(20),
                bars.top + dp(24),
                bars.right + dp(20),
                bars.bottom + dp(24)
            )
            insets
        }

        setContentView(scroll)
        ViewCompat.requestApplyInsets(scroll)
    }

    /** 3 s still-phone gyro bias capture; movement rejects. */
    private fun calibrateGyroscope(done: (Boolean, String) -> Unit) {
        val sm = getSystemService(android.content.Context.SENSOR_SERVICE)
            as android.hardware.SensorManager
        val gyro = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE)
        if (gyro == null) { done(false, "NO GYROSCOPE ON THIS DEVICE"); return }
        val samples = mutableListOf<FloatArray>()
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(event: android.hardware.SensorEvent) {
                samples.add(event.values.copyOf(3))
            }
            override fun onAccuracyChanged(
                sensor: android.hardware.Sensor?, accuracy: Int
            ) {}
        }
        sm.registerListener(
            listener, gyro,
            android.hardware.SensorManager.SENSOR_DELAY_GAME
        )
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            sm.unregisterListener(listener)
            // Robust still-phone check: table noise and single spikes
            // pass, sustained movement rejects. A rejection never
            // overwrites a previously valid calibration.
            val bias = when (val result = RustCore.gyroCalibrate(samples)) {
                is GyroCalibration.Result.Ok -> result.bias
                GyroCalibration.Result.Moved -> {
                    done(false, "PHONE MOVED, CALIBRATION REJECTED")
                    return@postDelayed
                }
                GyroCalibration.Result.TooFewSamples -> {
                    done(false, "CALIBRATION FAILED, TRY AGAIN")
                    return@postDelayed
                }
            }
            val settings = LensSettings()
            LensSettingsStore.load(this, settings)
            settings.gyroBiasX = bias[0]
            settings.gyroBiasY = bias[1]
            settings.gyroBiasZ = bias[2]
            settings.gyroCalibrated = true
            LensSettingsStore.save(this, settings)
            done(true, "GYROSCOPE CALIBRATED")
        }, 3000L)
    }
}
