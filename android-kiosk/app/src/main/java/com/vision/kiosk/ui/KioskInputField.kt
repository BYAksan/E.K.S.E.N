package com.vision.kiosk.ui

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText

/**
 * Yatay tablet kiosk ortamındaki metin girişleri için ortak yapılandırma yardımcıları:
 * - Tam ekran klavye metin çıkarma modunu (`IME_FLAG_NO_EXTRACT_UI`) kapatır.
 * - En az `48dp` dokunma yüksekliği sağlar.
 * - Arama alanlarında `IME_ACTION_SEARCH` ile anlık arama ve klavye kapatma davranışını standartlaştırır.
 */
object KioskInputField {

    const val MIN_TOUCH_HEIGHT_DP: Int = 48

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    /** Verilen eylem bayrağını `IME_FLAG_NO_EXTRACT_UI` ile birleştirir. */
    fun noExtractImeOptions(action: Int = EditorInfo.IME_ACTION_UNSPECIFIED): Int =
        EditorInfo.IME_FLAG_NO_EXTRACT_UI or action

    /** Klavyedeki Ara / Tamam veya Enter tuşunun arama eylemini tetikleyip tetiklemeyeceğini döner. */
    fun isSearchEditorAction(
        actionId: Int,
        keyCode: Int? = null,
        keyAction: Int? = null
    ): Boolean {
        if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
            return true
        }
        return actionId == EditorInfo.IME_NULL &&
            keyCode == KeyEvent.KEYCODE_ENTER &&
            (keyAction == null || keyAction == KeyEvent.ACTION_DOWN)
    }

    /**
     * Bir `EditText` bileşenini kiosk kurallarına göre yapılandırır:
     * `minHeight >= 48dp`, `IME_FLAG_NO_EXTRACT_UI` ve tek/çok satır ayarı.
     */
    fun configure(
        editText: EditText,
        inputType: Int? = null,
        imeAction: Int = EditorInfo.IME_ACTION_UNSPECIFIED,
        singleLine: Boolean? = null,
        maxLines: Int? = null
    ): EditText {
        val targetMinHeight = dp(editText.context, MIN_TOUCH_HEIGHT_DP)
        if (editText.minimumHeight < targetMinHeight) {
            editText.minHeight = targetMinHeight
        }
        val effectiveInputType = inputType ?: editText.inputType
        val isMultiLine = effectiveInputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        if (inputType != null) {
            editText.inputType = inputType
        }
        val shouldBeSingleLine = singleLine ?: !isMultiLine
        if (shouldBeSingleLine && !isMultiLine) {
            editText.isSingleLine = true
        } else {
            editText.isSingleLine = false
            editText.maxLines = maxLines ?: 4
        }
        editText.imeOptions = noExtractImeOptions(imeAction)
        return editText
    }

    /**
     * Arama kutusuna `IME_FLAG_NO_EXTRACT_UI | IME_ACTION_SEARCH`, en az `48dp` yükseklik ve
     * klavyedeki Ara tuşuna basıldığında aramayı tetikleyip klavyeyi kapatan dinleyici bağlar.
     */
    fun attachSearchAction(
        editText: EditText,
        onSearch: (String) -> Unit
    ): EditText {
        configure(
            editText = editText,
            imeAction = EditorInfo.IME_ACTION_SEARCH,
            singleLine = true
        )
        editText.setOnEditorActionListener { view, actionId, event ->
            if (isSearchEditorAction(actionId, event?.keyCode, event?.action)) {
                hideKeyboard(view)
                onSearch(view.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
        return editText
    }

    fun hideKeyboard(view: View) {
        val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }
}
