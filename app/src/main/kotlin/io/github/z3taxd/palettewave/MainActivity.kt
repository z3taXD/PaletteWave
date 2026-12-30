package io.github.z3taxd.palettewave

import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import io.github.z3taxd.palettewave.WaveSettings.CaptureMode
import io.github.z3taxd.palettewave.WaveSettings.Style

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val current = WaveSettings.load(this)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(20f)
            setPadding(pad, dp(16f), pad, dp(32f))
        }
        scroll.addView(root, FrameLayout.LayoutParams(-1, -2))
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            scroll.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Header
        root.addView(
            TextView(this).apply {
                setText(R.string.app_name)
                textSize = 26f
                setPadding(0, dp(8f), 0, dp(6f))
            },
        )
        root.addView(
            bodyText(getString(R.string.setup_instructions)).apply {
                alpha = 0.82f
                setPadding(0, 0, 0, dp(16f))
            },
        )

        // Environment status card
        root.addView(sectionHeader(R.string.section_status))
        val statusCard = cardContainer().apply {
            addView(bodyText(getString(R.string.status_systemui, packageVersion("com.android.systemui"))))
            addView(
                bodyText(getString(R.string.status_plugin, packageVersion("com.oplus.systemui.plugins"))).apply {
                    setPadding(0, dp(4f), 0, 0)
                },
            )
        }
        root.addView(statusCard, cardParams())

        // Master enable switch
        root.addView(sectionHeader(R.string.section_misc))
        val miscCard = cardContainer()
        val enabledSwitch = styledSwitch(R.string.enabled_title, current.enabled) { checked ->
            WaveSettings.update(this) { it.copy(enabled = checked) }
        }
        miscCard.addView(enabledSwitch)
        miscCard.addView(hintText(R.string.enabled_hint))
        root.addView(miscCard, cardParams())

        // Appearance section
        root.addView(sectionHeader(R.string.section_appearance))
        val appearanceCard = cardContainer()
        val styleGroup = RadioGroup(this)
        val styleIos = radioOption(R.string.style_ios)
        val styleHybrid = radioOption(R.string.style_hybrid)
        val styleColorOs = radioOption(R.string.style_coloros)
        styleGroup.addView(styleIos)
        styleGroup.addView(styleHybrid)
        styleGroup.addView(styleColorOs)
        styleGroup.check(
            when (current.style) {
                Style.IOS -> styleIos.id
                Style.HYBRID -> styleHybrid.id
                Style.COLOROS -> styleColorOs.id
            },
        )
        styleGroup.setOnCheckedChangeListener { _, checkedId ->
            val selected = when (checkedId) {
                styleIos.id -> Style.IOS
                styleHybrid.id -> Style.HYBRID
                styleColorOs.id -> Style.COLOROS
                else -> return@setOnCheckedChangeListener
            }
            WaveSettings.update(this) { it.copy(style = selected) }
        }
        appearanceCard.addView(styleGroup)
        appearanceCard.addView(divider())
        appearanceCard.addView(
            styledSwitch(R.string.album_tint_title, current.albumTint) { checked ->
                WaveSettings.update(this) { it.copy(albumTint = checked) }
            },
        )
        appearanceCard.addView(hintText(R.string.album_tint_hint))
        root.addView(appearanceCard, cardParams())

        // Audio & dynamics section
        root.addView(sectionHeader(R.string.section_audio))
        val audioCard = cardContainer()

        val captureGroup = RadioGroup(this)
        val capAuto = radioOption(R.string.capture_auto)
        val capPcm = radioOption(R.string.capture_pcm)
        val capVis = radioOption(R.string.capture_visualizer)
        captureGroup.addView(capAuto)
        captureGroup.addView(capPcm)
        captureGroup.addView(capVis)
        captureGroup.check(
            when (current.captureMode) {
                CaptureMode.AUTO -> capAuto.id
                CaptureMode.PCM_LOOPBACK -> capPcm.id
                CaptureMode.VISUALIZER -> capVis.id
            },
        )
        captureGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                capAuto.id -> CaptureMode.AUTO
                capPcm.id -> CaptureMode.PCM_LOOPBACK
                capVis.id -> CaptureMode.VISUALIZER
                else -> return@setOnCheckedChangeListener
            }
            WaveSettings.update(this) { it.copy(captureMode = mode) }
        }
        audioCard.addView(captureGroup)
        audioCard.addView(divider())

        // Height slider
        addSliderRow(
            parent = audioCard,
            titleRes = R.string.height_title,
            minVal = WaveSettings.MIN_HEIGHT_PERCENT,
            maxVal = WaveSettings.MAX_HEIGHT_PERCENT,
            initial = current.heightPercent,
            formatValue = { getString(R.string.percent_value, it) },
            onChanged = { value -> WaveSettings.update(this) { it.copy(heightPercent = value) } },
        )

        // Sensitivity slider (for Visualizer fallback)
        addSliderRow(
            parent = audioCard,
            titleRes = R.string.sensitivity_title,
            minVal = WaveSettings.MIN_SENSITIVITY_PERCENT,
            maxVal = WaveSettings.MAX_SENSITIVITY_PERCENT,
            initial = current.sensitivityPercent,
            formatValue = { getString(R.string.sensitivity_value, it) },
            onChanged = { value -> WaveSettings.update(this) { it.copy(sensitivityPercent = value) } },
        )

        // FPS cap slider
        addSliderRow(
            parent = audioCard,
            titleRes = R.string.fps_title,
            minVal = WaveSettings.MIN_FPS_CAP,
            maxVal = WaveSettings.MAX_FPS_CAP,
            initial = current.fpsCap,
            formatValue = { getString(R.string.fps_value, it) },
            onChanged = { value -> WaveSettings.update(this) { it.copy(fpsCap = value) } },
        )
        root.addView(audioCard, cardParams())

        // Hide launcher entry
        val launcherCard = cardContainer()
        val launcherComponent = ComponentName(this, "$packageName.Launcher")
        val isHidden = packageManager.getComponentEnabledSetting(launcherComponent) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        launcherCard.addView(
            styledSwitch(R.string.hide_launcher_title, isHidden) { hidden ->
                packageManager.setComponentEnabledSetting(
                    launcherComponent,
                    if (hidden) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
            },
        )
        launcherCard.addView(hintText(R.string.hide_launcher_hint))
        root.addView(launcherCard, cardParams())

        setContentView(scroll)
    }

    private fun packageVersion(pkg: String): String = try {
        val info = packageManager.getPackageInfo(pkg, 0)
        "${info.versionName} (${info.longVersionCode})"
    } catch (_: PackageManager.NameNotFoundException) {
        getString(R.string.status_missing)
    }

    private fun addSliderRow(
        parent: LinearLayout,
        titleRes: Int,
        minVal: Int,
        maxVal: Int,
        initial: Int,
        formatValue: (Int) -> String,
        onChanged: (Int) -> Unit,
    ) {
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, dp(4f))
        }
        val label = bodyText(getString(titleRes)).apply { textSize = 15f }
        val valueView = bodyText(formatValue(initial)).apply {
            textSize = 14f
            alpha = 0.85f
        }
        header.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(valueView)
        parent.addView(header)

        val slider = SeekBar(this).apply {
            id = View.generateViewId()
            min = minVal
            max = maxVal
            progress = initial
            setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                        valueView.text = formatValue(progress)
                        if (fromUser) onChanged(progress)
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
                },
            )
        }
        parent.addView(slider, LinearLayout.LayoutParams(-1, dp(40f)))
    }

    private fun cardContainer(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = dp(16f)
        setPadding(p, dp(12f), p, dp(12f))
        background = GradientDrawable().apply {
            cornerRadius = dp(16f).toFloat()
            setColor(0x16808080)
        }
    }

    private fun cardParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16f) }

    private fun sectionHeader(resId: Int): TextView = TextView(this).apply {
        setText(resId)
        textSize = 13f
        alpha = 0.7f
        setPadding(dp(4f), dp(6f), dp(4f), dp(8f))
    }

    private fun bodyText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setLineSpacing(dp(2f).toFloat(), 1f)
    }

    private fun hintText(resId: Int): TextView = TextView(this).apply {
        setText(resId)
        textSize = 12.5f
        alpha = 0.68f
        setPadding(0, dp(2f), 0, dp(4f))
    }

    private fun styledSwitch(resId: Int, checked: Boolean, onToggle: (Boolean) -> Unit): Switch =
        Switch(this).apply {
            setText(resId)
            textSize = 15.5f
            minHeight = dp(44f)
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        }

    private fun radioOption(resId: Int): RadioButton = RadioButton(this).apply {
        id = View.generateViewId()
        setText(resId)
        textSize = 14.5f
        setPadding(dp(8f), dp(10f), dp(4f), dp(10f))
        layoutParams = RadioGroup.LayoutParams(-1, -2)
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(Color.argb(32, 128, 128, 128))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1f)).apply {
            topMargin = dp(8f)
            bottomMargin = dp(8f)
        }
    }

    private fun dp(value: Float): Int = Math.round(value * resources.displayMetrics.density)
}
