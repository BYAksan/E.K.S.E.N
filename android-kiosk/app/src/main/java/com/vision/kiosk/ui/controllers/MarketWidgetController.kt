package com.vision.kiosk.ui.controllers

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.vision.kiosk.R
import com.vision.kiosk.data.ApiResult
import com.vision.kiosk.data.MarketClient
import com.vision.kiosk.data.MarketResult
import com.vision.kiosk.data.PrefsMarketCache
import com.vision.kiosk.data.VisionPrefs
import com.vision.kiosk.model.MarketQuote
import com.vision.kiosk.ui.SparklineView
import com.vision.kiosk.ui.ThemeRes
import com.vision.kiosk.ui.UiKit
import com.vision.kiosk.ui.applyInteractiveControl
import com.vision.kiosk.ui.applyMinTextSize
import com.vision.kiosk.ui.dpToPx
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Bilgi Paneli sol sütun altındaki kompakt `Piyasalar` bileşeni.
 * Gerçek Yahoo Finance verisini 5 dk yerel önbellekle gösterir;
 * kapalı piyasalar için `Kapalı` rozeti ve dokunulunca açılan
 * 5 günlük sparkline + gün içi aralık + çift yönlü `₺` çevirici penceresi sunar.
 */
class MarketWidgetController(
    private val context: Context,
    private val containerView: ViewGroup,
    private val prefs: VisionPrefs,
    private val marketClient: MarketClient = MarketClient(cache = PrefsMarketCache(prefs))
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var fetchJob: Job? = null
    private var historyJob: Job? = null
    private var activeDetailDialog: AlertDialog? = null
    private var activeDetailViews: DetailDialogViews? = null

    private data class DetailDialogViews(
        val quote: MarketQuote,
        val root: View,
        val titleTv: TextView,
        val symbolTv: TextView,
        val statusBadge: TextView,
        val priceTv: TextView,
        val changeTv: TextView,
        val rangeTv: TextView,
        val sparklineContainer: View,
        val sparkline: SparklineView,
        val historyStatus: TextView,
        val converterBox: View,
        val converterTitle: TextView,
        val unitLabel: TextView,
        val converterArrow: TextView,
        val tryLabel: TextView,
        val unitInput: EditText,
        val tryInput: EditText,
        val btnClose: TextView
    )

    private val headerTitle: TextView
    private val statusLabel: TextView
    private val refreshButton: ImageButton
    private val dividerView: View
    private val rowsContainer: LinearLayout
    private val emptyLabel: TextView

    private var lastQuotes: List<MarketQuote> = emptyList()
    private var lastUpdatedMs: Long = 0L
    private var lastIsStale: Boolean = false
    private var lastEmptyMessage: String? = null
    private var isNightMode = false
    private var appliedNightMode: Boolean? = null

    private val trLocale = Locale("tr", "TR")
    private val timeFormat = SimpleDateFormat("HH:mm", trLocale)
    private val priceFmt2 = DecimalFormat("#,##0.00", DecimalFormatSymbols(trLocale))
    private val priceFmt0 = DecimalFormat("#,##0", DecimalFormatSymbols(trLocale))
    private val pctFmt = DecimalFormat("0.00", DecimalFormatSymbols(trLocale))
    private val plainInputFmt = DecimalFormat("0.##", DecimalFormatSymbols(Locale.US))

    init {
        if (containerView is LinearLayout) {
            containerView.orientation = LinearLayout.VERTICAL
        }
        containerView.removeAllViews()
        val pad = dp(12f)
        containerView.setPadding(pad, 0, 0, dp(10f))

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dpToPx(UiKit.MIN_TOUCH_TARGET_DP)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        headerTitle = TextView(context).apply {
            text = context.getString(R.string.market_title)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
        }
        statusLabel = TextView(context).apply {
            applyMinTextSize(12f)
            fontFeatureSettings = "tnum"
            text = context.getString(R.string.market_loading)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8f), 0, 0, 0)
        }
        titleRow.addView(headerTitle)
        titleRow.addView(statusLabel)

        refreshButton = ImageButton(context).apply {
            val touchSize = context.dpToPx(UiKit.MIN_TOUCH_TARGET_DP)
            layoutParams = LinearLayout.LayoutParams(touchSize, touchSize)
            setBackgroundResource(android.R.color.transparent)
            setImageResource(R.drawable.ic_refresh)
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            contentDescription = context.getString(R.string.market_refresh_cd)
            setOnClickListener { refresh(force = true) }
            applyInteractiveControl(borderless = true)
        }

        header.addView(titleRow)
        header.addView(refreshButton)
        containerView.addView(header)

        dividerView = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1f).coerceAtLeast(1)
            ).apply {
                topMargin = dp(4f)
                bottomMargin = dp(8f)
            }
        }
        containerView.addView(dividerView)

        rowsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        containerView.addView(rowsContainer)

        emptyLabel = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6f)
                bottomMargin = dp(4f)
            }
            gravity = Gravity.CENTER
            textSize = 12f
            text = context.getString(R.string.market_loading)
        }
        containerView.addView(emptyLabel)

        applyTheme(ThemeRes)
    }

    fun refresh(force: Boolean = false) {
        fetchJob?.cancel()
        val watchlist = MarketClient.parseWatchlist(prefs.marketWatchlistJson)
        fetchJob = scope.launch {
            when (val res = marketClient.fetchQuotes(symbols = watchlist, forceRefresh = force)) {
                is MarketResult.Success -> {
                    lastQuotes = res.quotes
                    lastUpdatedMs = res.updatedAtMs
                    lastIsStale = res.isStale
                    lastEmptyMessage = null
                    renderState()
                }
                is MarketResult.Offline -> {
                    lastQuotes = emptyList()
                    lastEmptyMessage = context.getString(R.string.market_offline_no_cache)
                    renderState()
                }
                is MarketResult.Error -> {
                    lastQuotes = emptyList()
                    lastEmptyMessage = context.getString(R.string.market_error_no_cache)
                    renderState()
                }
            }
        }
    }

    fun applyTheme(themeRes: ThemeRes = ThemeRes) {
        containerView.background = if (isNightMode) {
            ContextCompat.getDrawable(context, R.drawable.bg_night_flat)
        } else {
            null
        }
        headerTitle.setTextColor(themeRes.color(context, R.attr.visionTextPrimary, isNightMode))
        statusLabel.setTextColor(themeRes.color(context, R.attr.visionTextMuted, isNightMode))
        refreshButton.imageTintList = ColorStateList.valueOf(
            themeRes.color(context, R.attr.visionTextMuted, isNightMode)
        )
        dividerView.setBackgroundColor(themeRes.color(context, R.attr.visionDividerColor, isNightMode))
        emptyLabel.setTextColor(themeRes.color(context, R.attr.visionTextMuted, isNightMode))
        if (themeRes.bool(context, R.attr.visionIsMonospace)) {
            headerTitle.typeface = Typeface.MONOSPACE
            statusLabel.typeface = Typeface.MONOSPACE
            emptyLabel.typeface = Typeface.MONOSPACE
        }
        containerView.alpha = 1.0f
        renderState()
        if (activeDetailDialog?.isShowing == true) {
            activeDetailViews?.let { applyDetailDialogTheme(it, themeRes) }
        }
    }

    fun applyNightMode(enabled: Boolean) {
        if (appliedNightMode == enabled) return
        appliedNightMode = enabled
        isNightMode = enabled
        containerView.alpha = 1.0f
        applyTheme()
    }

    fun release() {
        fetchJob?.cancel()
        historyJob?.cancel()
        activeDetailDialog?.dismiss()
        activeDetailDialog = null
        activeDetailViews = null
        scope.cancel()
    }

    private fun renderState() {
        rowsContainer.removeAllViews()
        if (lastQuotes.isEmpty()) {
            rowsContainer.visibility = View.GONE
            emptyLabel.visibility = View.VISIBLE
            emptyLabel.text = lastEmptyMessage ?: context.getString(R.string.market_loading)
            statusLabel.text = if (lastEmptyMessage != null) {
                context.getString(R.string.market_error_no_cache)
            } else {
                context.getString(R.string.market_loading)
            }
            return
        }

        rowsContainer.visibility = View.VISIBLE
        emptyLabel.visibility = View.GONE

        val tsText = if (lastUpdatedMs > 0L) timeFormat.format(Date(lastUpdatedMs)) else "--:--"
        statusLabel.text = if (lastIsStale) {
            context.getString(R.string.market_stale_fmt, tsText)
        } else {
            context.getString(R.string.market_updated_fmt, tsText)
        }

        val inflater = LayoutInflater.from(context)
        val primaryColor = ThemeRes.color(context, R.attr.visionTextPrimary, isNightMode)
        val bodyColor = ThemeRes.color(context, R.attr.visionTextBody, isNightMode)
        val successColor = ThemeRes.color(context, R.attr.visionSuccess, isNightMode)
        val dangerColor = ThemeRes.color(context, R.attr.visionDanger, isNightMode)
        val mutedColor = ThemeRes.color(context, R.attr.visionTextMuted, isNightMode)
        val isMono = ThemeRes.bool(context, R.attr.visionIsMonospace)

        for (quote in lastQuotes) {
            val row = inflater.inflate(R.layout.item_market_quote, rowsContainer, false)
            val nameTv = row.findViewById<TextView>(R.id.marketQuoteName)
            val closedBadge = row.findViewById<TextView>(R.id.marketQuoteClosedBadge)
            val priceTv = row.findViewById<TextView>(R.id.marketQuotePrice)
            val changeTv = row.findViewById<TextView>(R.id.marketQuoteChange)

            nameTv.text = quote.displayName
            nameTv.setTextColor(bodyColor)
            closedBadge.visibility = if (quote.isMarketClosed) View.VISIBLE else View.GONE
            closedBadge.setTextColor(mutedColor)
            priceTv.text = formatPrice(quote)
            priceTv.setTextColor(primaryColor)

            val chg = quote.changePercent
            val sign = if (chg > 0.005) "+" else ""
            changeTv.text = "$sign${pctFmt.format(chg)}%"
            changeTv.setTextColor(
                when {
                    chg > 0.005 -> successColor
                    chg < -0.005 -> dangerColor
                    else -> mutedColor
                }
            )

            if (isMono) {
                nameTv.typeface = Typeface.MONOSPACE
                closedBadge.typeface = Typeface.MONOSPACE
                priceTv.typeface = Typeface.MONOSPACE
                changeTv.typeface = Typeface.MONOSPACE
            }

            row.setOnClickListener { showDetailDialog(quote) }
            rowsContainer.addView(row)
        }
    }

    private fun showDetailDialog(quote: MarketQuote) {
        activeDetailDialog?.dismiss()
        historyJob?.cancel()

        val themedCtx = ThemeRes.themedContext(context, isNightMode)
        val view = LayoutInflater.from(themedCtx).inflate(R.layout.dialog_market_detail, null)
        val root = view.findViewById<View>(R.id.marketDetailRoot)
        val titleTv = view.findViewById<TextView>(R.id.marketDetailTitle)
        val symbolTv = view.findViewById<TextView>(R.id.marketDetailSymbol)
        val statusBadge = view.findViewById<TextView>(R.id.marketDetailStatusBadge)
        val priceTv = view.findViewById<TextView>(R.id.marketDetailPrice)
        val changeTv = view.findViewById<TextView>(R.id.marketDetailChange)
        val rangeTv = view.findViewById<TextView>(R.id.marketDetailRange)
        val sparklineContainer = view.findViewById<View>(R.id.marketDetailSparklineContainer)
        val sparkline = view.findViewById<SparklineView>(R.id.marketDetailSparkline)
        val historyStatus = view.findViewById<TextView>(R.id.marketDetailHistoryStatus)
        val converterBox = view.findViewById<View>(R.id.marketConverterBox)
        val converterTitle = view.findViewById<TextView>(R.id.marketConverterTitle)
        val unitLabel = view.findViewById<TextView>(R.id.marketConverterUnitLabel)
        val converterArrow = view.findViewById<TextView>(R.id.marketConverterArrow)
        val tryLabel = view.findViewById<TextView>(R.id.marketConverterTryLabel)
        val unitInput = view.findViewById<EditText>(R.id.marketConverterUnitInput)
        val tryInput = view.findViewById<EditText>(R.id.marketConverterTryInput)
        val btnClose = view.findViewById<TextView>(R.id.btnMarketDetailClose)

        val detailViews = DetailDialogViews(
            quote = quote,
            root = root,
            titleTv = titleTv,
            symbolTv = symbolTv,
            statusBadge = statusBadge,
            priceTv = priceTv,
            changeTv = changeTv,
            rangeTv = rangeTv,
            sparklineContainer = sparklineContainer,
            sparkline = sparkline,
            historyStatus = historyStatus,
            converterBox = converterBox,
            converterTitle = converterTitle,
            unitLabel = unitLabel,
            converterArrow = converterArrow,
            tryLabel = tryLabel,
            unitInput = unitInput,
            tryInput = tryInput,
            btnClose = btnClose
        )

        titleTv.text = quote.displayName
        symbolTv.text = quote.symbol
        statusBadge.text = context.getString(
            if (quote.isMarketClosed) R.string.market_closed_badge else R.string.market_live_badge
        )
        priceTv.text = formatPrice(quote)

        val chg = quote.changePercent
        val sign = if (chg > 0.005) "+" else ""
        changeTv.text = "$sign${pctFmt.format(chg)}%"

        updateRangeText(rangeTv, quote, quote.dayLow, quote.dayHigh)

        val decimals = decimalsFor(quote.symbol)
        sparkline.setDecimalPrecision(decimals)
        sparkline.visibility = View.INVISIBLE
        historyStatus.visibility = View.VISIBLE
        historyStatus.text = context.getString(R.string.market_detail_history_loading)

        setupConverterIfSupported(quote, converterBox, unitLabel, unitInput, tryInput)
        applyDetailDialogTheme(detailViews)

        val dialogTheme = ThemeRes.dialogThemeRes(context, isNightMode)
        val builder = if (dialogTheme != 0) AlertDialog.Builder(context, dialogTheme) else AlertDialog.Builder(context)
        val dialog = builder.setView(view).create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.setOnDismissListener {
            historyJob?.cancel()
            if (activeDetailDialog === dialog) {
                activeDetailDialog = null
                activeDetailViews = null
            }
        }
        btnClose.setOnClickListener { dialog.dismiss() }
        activeDetailDialog = dialog
        activeDetailViews = detailViews
        dialog.show()

        // 5 günlük / 1 saatlik sparkline geçmişini anında yükle.
        historyJob = scope.launch {
            when (val res = marketClient.fetchQuoteHistory(quote.symbol)) {
                is ApiResult.Success -> {
                    if (activeDetailDialog !== dialog) return@launch
                    sparkline.setDecimalPrecision(decimals)
                    sparkline.setValues(res.data.points)
                    sparkline.visibility = View.VISIBLE
                    historyStatus.visibility = View.GONE
                    updateRangeText(
                        rangeTv,
                        quote,
                        quote.dayLow ?: res.data.dayLow,
                        quote.dayHigh ?: res.data.dayHigh
                    )
                }
                is ApiResult.Offline, is ApiResult.Error -> {
                    if (activeDetailDialog !== dialog) return@launch
                    sparkline.visibility = View.INVISIBLE
                    historyStatus.visibility = View.VISIBLE
                    historyStatus.text = context.getString(R.string.market_detail_history_unavailable)
                }
            }
        }
    }

    private fun applyDetailDialogTheme(views: DetailDialogViews, themeRes: ThemeRes = ThemeRes) {
        val primaryColor = themeRes.color(context, R.attr.visionTextPrimary, isNightMode)
        val secondaryColor = themeRes.color(context, R.attr.visionTextSecondary, isNightMode)
        val mutedColor = themeRes.color(context, R.attr.visionTextMuted, isNightMode)
        val accentColor = themeRes.color(context, R.attr.visionAccent, isNightMode)
        val successColor = themeRes.color(context, R.attr.visionSuccess, isNightMode)
        val dangerColor = themeRes.color(context, R.attr.visionDanger, isNightMode)
        val dividerColor = themeRes.color(context, R.attr.visionDividerColor, isNightMode)

        views.root.background = themeRes.drawable(context, R.attr.visionDialogDrawable, isNightMode)
        views.titleTv.setTextColor(primaryColor)
        views.symbolTv.setTextColor(mutedColor)
        views.statusBadge.background = themeRes.drawable(context, R.attr.visionBadgeNeutralDrawable, isNightMode)
        views.statusBadge.setTextColor(if (views.quote.isMarketClosed) mutedColor else successColor)
        views.priceTv.setTextColor(primaryColor)

        val chg = views.quote.changePercent
        views.changeTv.setTextColor(
            when {
                chg > 0.005 -> successColor
                chg < -0.005 -> dangerColor
                else -> mutedColor
            }
        )
        views.rangeTv.setTextColor(secondaryColor)

        views.sparklineContainer.background = themeRes.drawable(context, R.attr.visionCardAltDrawable, isNightMode)
        views.sparkline.setLineColor(accentColor)
        views.sparkline.setFillColor(accentColor)
        views.sparkline.setGridColor(dividerColor)
        views.sparkline.setAxisTextColor(mutedColor)
        views.historyStatus.setTextColor(mutedColor)

        views.converterBox.background = themeRes.drawable(context, R.attr.visionCardAltDrawable, isNightMode)
        views.converterTitle.setTextColor(primaryColor)
        views.unitLabel.setTextColor(mutedColor)
        views.converterArrow.setTextColor(accentColor)
        views.tryLabel.setTextColor(mutedColor)
        views.unitInput.background = themeRes.drawable(context, R.attr.visionInputDrawable, isNightMode)
        views.unitInput.setTextColor(primaryColor)
        views.tryInput.background = themeRes.drawable(context, R.attr.visionInputDrawable, isNightMode)
        views.tryInput.setTextColor(primaryColor)

        views.btnClose.background = themeRes.drawable(context, R.attr.visionCardAltDrawable, isNightMode)
        views.btnClose.setTextColor(primaryColor)
    }

    private fun updateRangeText(rangeTv: TextView, quote: MarketQuote, low: Double?, high: Double?) {
        if (low != null && high != null && low > 0.0 && high > 0.0) {
            rangeTv.visibility = View.VISIBLE
            rangeTv.text = context.getString(
                R.string.market_detail_range_fmt,
                formatRawNumber(quote.symbol, low),
                formatRawNumber(quote.symbol, high)
            )
        } else {
            rangeTv.visibility = View.GONE
        }
    }

    private fun setupConverterIfSupported(
        quote: MarketQuote,
        converterBox: View,
        unitLabel: TextView,
        unitInput: EditText,
        tryInput: EditText
    ) {
        val sym = quote.symbol.uppercase(Locale.ROOT)
        val isTryRate = sym == MarketClient.SYMBOL_GRAM_ALTIN || sym.endsWith("TRY=X")
        if (!isTryRate || quote.price <= 0.0) {
            converterBox.visibility = View.GONE
            return
        }

        val rate = quote.price
        converterBox.visibility = View.VISIBLE
        unitLabel.text = when (sym) {
            MarketClient.SYMBOL_GRAM_ALTIN -> "Gram Altın"
            "USDTRY=X" -> "USD ($)"
            "EURTRY=X" -> "EUR (€)"
            "GBPTRY=X" -> "GBP (£)"
            else -> sym.removeSuffix("TRY=X")
        }

        var updating = false
        unitInput.setText("1")
        tryInput.setText(plainInputFmt.format(rate))

        unitInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (updating) return
                updating = true
                val amt = parseInputNumber(s?.toString())
                tryInput.setText(if (amt != null) plainInputFmt.format(amt * rate) else "")
                updating = false
            }
        })

        tryInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (updating) return
                updating = true
                val tryAmt = parseInputNumber(s?.toString())
                unitInput.setText(if (tryAmt != null) plainInputFmt.format(tryAmt / rate) else "")
                updating = false
            }
        })
    }

    private fun parseInputNumber(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        return raw.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it >= 0.0 }
    }

    private fun decimalsFor(symbol: String): Int {
        val sym = symbol.uppercase(Locale.ROOT)
        return if (sym == "BTC-USD" || sym == "XU100.IS" || sym == "XU030.IS") 0 else 2
    }

    private fun formatRawNumber(symbol: String, value: Double): String =
        if (decimalsFor(symbol) == 0) priceFmt0.format(value) else priceFmt2.format(value)

    private fun formatPrice(quote: MarketQuote): String {
        val sym = quote.symbol.uppercase(Locale.ROOT)
        val formatted = formatRawNumber(sym, quote.price)
        return when (quote.currency.uppercase(Locale.ROOT)) {
            "TRY" -> if (sym.startsWith("XU")) formatted else "$formatted ₺"
            "USD" -> "$$formatted"
            "EUR" -> "$formatted €"
            else -> formatted
        }
    }

    private fun dp(value: Float): Int = kotlin.math.round(value * context.resources.displayMetrics.density).toInt()
}
