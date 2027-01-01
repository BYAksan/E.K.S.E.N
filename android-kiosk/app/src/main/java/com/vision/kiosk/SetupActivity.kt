package com.vision.kiosk

import android.app.TimePickerDialog
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.vision.kiosk.data.AiProfileStore
import com.vision.kiosk.data.LanKind
import com.vision.kiosk.data.LanScanner
import com.vision.kiosk.data.LanService
import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.media.MediaHostRuntime
import com.vision.kiosk.model.AiProfile
import com.vision.kiosk.model.ConnectedPcInfo
import com.vision.kiosk.model.VisionTheme
import com.vision.kiosk.ui.ActiveTheme
import com.vision.kiosk.ui.AppIconRow
import com.vision.kiosk.ui.KioskFormDialog
import com.vision.kiosk.ui.KioskFormValidators
import com.vision.kiosk.ui.LocationPicker
import com.vision.kiosk.ui.SystemUi
import com.vision.kiosk.ui.ThemePreview
import com.vision.kiosk.ui.ThemeRes
import com.vision.kiosk.util.NightModeHelper
import java.util.Calendar
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** İlk kurulum: beş adım. Seçimler anında kaydedilir; her adım atlanabilir. */
class SetupActivity : AppCompatActivity() {

    private enum class Step(val label: Int, val title: Int, val subtitle: Int) {
        LOOK(R.string.setup_step_look, R.string.setup_look_title, R.string.setup_look_sub),
        PLACE(R.string.setup_step_place, R.string.setup_place_title, R.string.setup_place_sub),
        LAN(R.string.setup_step_lan, R.string.setup_lan_title, R.string.setup_lan_sub),
        PC(R.string.setup_step_pc, R.string.setup_pc_title, R.string.setup_pc_sub),
        SCREEN(R.string.setup_step_screen, R.string.setup_screen_title, R.string.setup_screen_sub)
    }

    private lateinit var prefs: VisionPrefs
    private lateinit var aiStore: AiProfileStore
    private lateinit var body: LinearLayout

    private var step = Step.LOOK
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lanScanner = LanScanner()
    private var services: List<LanService>? = null
    private var scanning = false
    private var pcs: List<ConnectedPcInfo> = emptyList()

    private val mediaListener = object : MediaHostRuntime.Listener {
        override fun onConnectedPcsChanged(pcs: List<ConnectedPcInfo>) {
            this@SetupActivity.pcs = pcs
            if (step == Step.PC) renderBody()
        }

        override fun onLocalIpChanged(ip: String?) {
            if (step == Step.PC) renderBody()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = VisionPrefs.get(this)
        setTheme(ActiveTheme.of(prefs).styleRes)
        super.onCreate(savedInstanceState)
        SystemUi.applyOrientation(this, prefs.isFlipped180)
        aiStore = AiProfileStore.fromPrefs(prefs)
        step = savedInstanceState?.getString("step")?.let { Step.valueOf(it) } ?: Step.LOOK
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // İlk adımda geri: kurulum yarıda kalmasın; Ayarlar'dan açıldıysa kapanır.
                if (step != Step.LOOK) go(step.ordinal - 1) else if (!prefs.needsSetup()) finish()
            }
        })
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("step", step.name)
    }

    override fun onStart() {
        super.onStart()
        MediaHostRuntime.attach(this, prefs, mediaListener)
    }

    override fun onStop() {
        super.onStop()
        MediaHostRuntime.detach(mediaListener)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) SystemUi.applyImmersive(this)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun go(index: Int) {
        if (index >= Step.entries.size) {
            prefs.finishSetup()
            finish()
            return
        }
        step = Step.entries[index]
        render()
    }

    private fun render() {
        val root = LinearLayout(this).apply { setBackgroundColor(color(R.attr.visionBackground)) }

        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(36), 0, 0)
        }
        side.addView(text(getString(R.string.setup_brand), 22f, R.attr.visionTextPrimary).apply {
            setPadding(dp(32), 0, dp(8), 0)
        })
        side.addView(text(getString(R.string.setup_title), 13f, R.attr.visionTextMuted).apply {
            setPadding(dp(32), 0, 0, dp(30))
        })
        for (item in Step.entries) {
            val active = item == step
            val line = LinearLayout(this)
            line.addView(
                View(this).apply {
                    setBackgroundColor(if (active) color(R.attr.visionAccent) else Color.TRANSPARENT)
                },
                LinearLayout.LayoutParams(dp(2), MATCH_PARENT)
            )
            line.addView(
                text(
                    getString(item.label), 15f,
                    if (active) R.attr.visionTextPrimary else R.attr.visionTextMuted
                ).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(30), 0, 0, 0)
                },
                LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            )
            side.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)))
        }
        root.addView(side, LinearLayout.LayoutParams(dp(220), MATCH_PARENT))
        root.addView(
            View(this).apply { setBackgroundColor(color(R.attr.visionDividerColor)) },
            LinearLayout.LayoutParams(dp(1), MATCH_PARENT)
        )

        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(56), dp(24), dp(56), dp(12))
        }
        main.addView(text(getString(step.title), 28f, R.attr.visionTextPrimary).apply {
            isAccessibilityHeading = true
        })
        main.addView(text(getString(step.subtitle), 14f, R.attr.visionTextMuted).apply {
            setPadding(0, dp(4), 0, dp(10))
        })
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        main.addView(
            ScrollView(this).apply { addView(body) },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        )
        main.addView(footer())
        root.addView(main, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))

        setContentView(root)
        SystemUi.applyImePadding(root)
        SystemUi.applyImmersive(this)
        renderBody()
    }

    private fun footer(): View {
        val last = step == Step.entries.last()
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        if (step != Step.LOOK) {
            bar.addView(link(getString(R.string.setup_back), R.attr.visionTextMuted) { go(step.ordinal - 1) })
        }
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        if (!last) {
            bar.addView(link(getString(R.string.setup_skip), R.attr.visionTextMuted) { go(step.ordinal + 1) })
        }
        val next = link(
            getString(if (last) R.string.setup_done else R.string.setup_next), R.attr.visionAccent
        ) { go(step.ordinal + 1) }
        next.gravity = Gravity.CENTER
        bar.addView(
            next,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(36) }
        )
        return bar
    }

    private fun renderBody() {
        body.removeAllViews()
        when (step) {
            Step.LOOK -> renderLook()
            Step.PLACE -> renderPlace()
            Step.LAN -> renderLan()
            Step.PC -> renderPc()
            Step.SCREEN -> renderScreen()
        }
    }

    // ------------------------------------------------------------ adımlar

    private fun renderLook() {
        val themes = listOf(
            VisionTheme.PAPER, VisionTheme.IVORY, VisionTheme.MOON,
            VisionTheme.EMBER, VisionTheme.DUNE, VisionTheme.POSTER
        )
        for (line in themes.chunked(3)) {
            val row = LinearLayout(this)
            line.forEachIndexed { index, theme ->
                val preview = ThemePreview.create(
                    this, theme, getString(ThemePreview.nameOf(theme)), theme == prefs.theme
                ) {
                    if (theme != prefs.theme) {
                        ActiveTheme.pick(prefs, theme)
                        recreate()
                    }
                }
                row.addView(
                    preview,
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (index > 0) marginStart = dp(16) }
                )
            }
            body.addView(row)
        }
        body.addView(text(getString(R.string.setup_look_note), 13f, R.attr.visionTextMuted).apply {
            setPadding(0, dp(6), 0, 0)
        })
        heading(getString(R.string.set_app_icon))
        body.addView(AppIconRow.create(this) { renderBody() })
        body.addView(text(getString(R.string.set_app_icon_note), 13f, R.attr.visionTextMuted))
    }

    private fun renderPlace() {
        val chosen = text("", 14f, R.attr.visionTextPrimary)
        fun showChosen() {
            val province = prefs.provinceName
            val name = if (province.isEmpty() || province == prefs.cityName) prefs.cityName
            else "${prefs.cityName} · $province"
            chosen.text = getString(R.string.setup_place_chosen_fmt, name)
        }
        showChosen()
        body.addView(chosen)
        LocationPicker(this, prefs.provinceName, prefs.cityName) {
            prefs.setPlace(it)
            renderBody()
        }.attach(body)
    }

    private fun renderLan() {
        if (services == null) scan()
        val found = services.orEmpty()
        val url = prefs.homelabBaseUrl
        val profile = aiStore.getActiveProfile()

        heading("Homelab")
        val servers = found.filter { it.kind == LanKind.HOMELAB }
        for (server in servers) {
            pickRow(server.name, server.address, sameUrl(url, server.url)) {
                prefs.homelabBaseUrl = server.url
                if (server.needsKey) {
                    ask(getString(R.string.set_api_key), prefs.homelabApiKey, secret = true) {
                        prefs.homelabApiKey = it
                    }
                }
                renderBody()
            }
        }
        if (url.isNotBlank() && servers.none { sameUrl(url, it.url) }) pickRow(url, null, true) {}
        if (servers.isEmpty()) emptyNote()
        body.addView(link(getString(R.string.setup_homelab_manual), R.attr.visionAccent) {
            ask(
                title = getString(R.string.setup_homelab_manual),
                current = prefs.homelabBaseUrl,
                validate = ::validateManualUrl
            ) { prefs.homelabBaseUrl = it }
        })

        heading(getString(R.string.setup_ai))
        val models = found.filter { it.kind == LanKind.AI }
        for (server in models) {
            val detail = server.address + " · " +
                if (server.needsKey) getString(R.string.set_needs_key)
                else getString(R.string.set_model_count_fmt, server.models.size)
            pickRow(server.name, detail, sameUrl(profile.baseUrl, server.url)) {
                useProvider(server.name, server.url, server.models.firstOrNull().orEmpty())
            }
        }
        if (models.isEmpty()) emptyNote()
        body.addView(link(getString(R.string.setup_ai_manual), R.attr.visionAccent) {
            ask(
                title = getString(R.string.setup_ai_manual),
                current = "",
                validate = ::validateManualUrl
            ) {
                useProvider(it.substringAfter("://"), it, "")
            }
        })
        body.addView(link(
            getString(if (scanning) R.string.set_scanning else R.string.set_rescan),
            if (scanning) R.attr.visionTextMuted else R.attr.visionAccent
        ) { scan(); renderBody() })
    }

    private fun scan() {
        if (scanning) return
        scanning = true
        scope.launch {
            services = lanScanner.scan()
            scanning = false
            if (step == Step.LAN) renderBody()
        }
    }

    private fun emptyNote() {
        body.addView(
            text(
                getString(if (scanning) R.string.set_scanning else R.string.set_found_none),
                14f, R.attr.visionTextMuted
            ).apply { setPadding(0, dp(6), 0, 0) }
        )
    }

    private fun sameUrl(a: String, b: String): Boolean {
        fun clean(u: String) = u.trim().trimEnd('/').removeSuffix("/v1").removePrefix("http://").lowercase()
        return clean(a) == clean(b)
    }

    private fun useProvider(name: String, url: String, model: String) {
        val profile = aiStore.listProfiles().firstOrNull { sameUrl(it.baseUrl, url) } ?: AiProfile(
            id = "profile-${UUID.randomUUID().toString().take(8)}",
            name = name,
            baseUrl = url,
            defaultModel = model
        ).also { aiStore.saveProfile(it) }
        aiStore.setActiveProfile(profile.id)
        renderBody()
    }

    private fun renderPc() {
        body.addView(text(MediaHostRuntime.getPairingPin(), 44f, R.attr.visionTextPrimary).apply {
            letterSpacing = 0.1f
            setPadding(0, 0, 0, dp(10))
        })
        row(getString(R.string.setup_pc_start))
        val address = MediaHostRuntime.getLocalIp()
            ?.let { getString(R.string.setup_pc_address_fmt, it, prefs.mediaPort) }
        row(getString(R.string.setup_pc_code), address)
        row(
            if (pcs.isEmpty()) getString(R.string.setup_pc_waiting)
            else getString(R.string.setup_pc_connected_fmt, pcs.joinToString { it.deviceName })
        )
    }

    private fun renderScreen() {
        val toggle = SwitchCompat(this).apply {
            isChecked = prefs.nightModeScheduleEnabled
            contentDescription = getString(R.string.set_night)
            setOnCheckedChangeListener { _, checked -> prefs.nightModeScheduleEnabled = checked }
        }
        row(getString(R.string.set_night), getString(R.string.set_night_desc), toggle) { toggle.toggle() }
        timeRow(R.string.night_start, prefs.nightStartMinutes) { prefs.nightStartMinutes = it }
        timeRow(R.string.night_end, prefs.nightEndMinutes) { prefs.nightEndMinutes = it }
        val choice = LinearLayout(this)
        for ((flipped, label) in listOf(false to R.string.setup_flip_normal, true to R.string.setup_flip_reverse)) {
            val active = prefs.isFlipped180 == flipped
            choice.addView(link(
                getString(label), if (active) R.attr.visionAccent else R.attr.visionTextMuted
            ) {
                prefs.isFlipped180 = flipped
                SystemUi.applyOrientation(this, flipped)
                renderBody()
            }.apply { isSelected = active })
        }
        row(getString(R.string.setup_flip), getString(R.string.setup_flip_desc), choice)
    }

    private fun timeRow(label: Int, minutes: Int, save: (Int) -> Unit) {
        val value = text(NightModeHelper.formatMinutes(minutes) + "  ›", 15f, R.attr.visionTextMuted)
        row(getString(label), trailing = value) {
            TimePickerDialog(
                this, ThemeRes.dialogThemeRes(this, isNightActive()),
                { _, hour, minute -> save(hour * 60 + minute); renderBody() },
                minutes / 60, minutes % 60, true
            ).show()
        }
    }

    // ------------------------------------------------------------ yapı taşları

    private fun pickRow(title: String, detail: String?, selected: Boolean, click: () -> Unit) {
        row(
            title, detail,
            text(
                getString(if (selected) R.string.set_selected else R.string.set_select), 15f,
                if (selected) R.attr.visionAccent else R.attr.visionTextMuted
            ),
            click
        )
    }

    private fun row(title: String, detail: String? = null, trailing: View? = null, click: (() -> Unit)? = null) {
        val line = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(50)
            setPadding(0, dp(5), 0, dp(5))
            if (click != null) {
                isClickable = true
                isFocusable = true
                ThemeRes.applyInteractiveForeground(this)
                setOnClickListener { click() }
            }
        }
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(text(title, 16f, R.attr.visionTextPrimary))
        if (detail != null) labels.addView(text(detail, 13f, R.attr.visionTextMuted))
        line.addView(labels, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        trailing?.let { line.addView(it) }
        body.addView(line)
        body.addView(
            View(this).apply { setBackgroundColor(color(R.attr.visionDividerColor)) },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(1))
        )
    }

    private fun heading(label: String) {
        body.addView(text(label, 13f, R.attr.visionTextMuted).apply { setPadding(0, dp(10), 0, 0) })
    }

    private fun link(label: String, colorAttr: Int, click: () -> Unit): TextView =
        text(label, 15f, colorAttr).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            minWidth = dp(48)
            setPadding(dp(4), 0, dp(12), 0)
            isClickable = true
            isFocusable = true
            ThemeRes.applyInteractiveForeground(this)
            setOnClickListener { click() }
        }

    private fun validateManualUrl(raw: String): String? =
        KioskFormValidators.validateRequiredUrl(
            raw = raw,
            emptyError = getString(R.string.form_url_required),
            invalidError = getString(R.string.form_invalid_url)
        )

    private fun ask(
        title: String,
        current: String,
        secret: Boolean = false,
        validate: (String) -> String? = { null },
        save: (String) -> Unit
    ) {
        KioskFormDialog.showSingleField(
            night = isNightActive(),
            context = this,
            title = title,
            initialValue = current,
            inputType = InputType.TYPE_CLASS_TEXT or
                if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI,
            secret = secret,
            positiveTextRes = R.string.set_ok,
            negativeTextRes = R.string.set_dismiss,
            validate = validate,
            onSubmit = { value ->
                save(value.trim())
                renderBody()
            }
        )
    }

    private fun text(content: String, sizeSp: Float, colorAttr: Int) = TextView(this).apply {
        text = content
        textSize = sizeSp
        setTextColor(color(colorAttr))
    }

    private fun isNightActive(): Boolean {
        val c = Calendar.getInstance()
        val nowMinutes = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        return NightModeHelper.evaluate(
            prefs.nightModeScheduleEnabled,
            prefs.nightStartMinutes,
            prefs.nightEndMinutes,
            nowMinutes,
            NightModeHelper.ManualOverride.NONE
        ).isActive
    }

    private fun color(attr: Int) = ThemeRes.color(this, attr)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
