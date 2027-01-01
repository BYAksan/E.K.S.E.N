package com.vision.kiosk.ui

import android.content.Context
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.vision.kiosk.R
import com.vision.kiosk.data.AppShortcutsRegistry

/**
 * Kiosk uygulamasındaki tüm metin girişi ve doğrulama formları için ortak
 * `androidx.appcompat.app.AlertDialog` yardımcısı.
 *
 * - `ThemeRes.dialogThemeRes` ile tema (gece modunda gece teması) uyumlu açılır.
 * - `dp()` ölçekli dolgu, küçük/büyük harf uyumlu düğme metinleri (`isAllCaps = false`)
 *   ve `SOFT_INPUT_STATE_VISIBLE | SOFT_INPUT_ADJUST_RESIZE` pencere bayrakları uygular.
 * - Doğrulama başarısız olursa diyaloğu kapatmaz, ilgili `EditText.error` alanını doldurur
 *   ve kullanıcı yazmaya devam ettiğinde hatayı temizler.
 */
object KioskFormDialog {

    const val DEFAULT_FIELD_ID: String = "value"

    data class FieldSpec(
        val id: String,
        val initialValue: String = "",
        val hint: String? = null,
        val inputType: Int = InputType.TYPE_CLASS_TEXT,
        val secret: Boolean = false,
        val maxLines: Int? = null,
        val imeAction: Int? = null
    )

    fun showSingleField(
        context: Context,
        title: String,
        initialValue: String = "",
        hint: String? = null,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        secret: Boolean = false,
        @StringRes positiveTextRes: Int = R.string.set_ok,
        @StringRes negativeTextRes: Int = R.string.set_dismiss,
        validate: (String) -> String? = { null },
        night: Boolean = false,
        onSubmit: (String) -> Unit
    ): AlertDialog {
        val effectiveInputType = if (secret) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            inputType
        }
        return show(
            context = context,
            title = title,
            fields = listOf(
                FieldSpec(
                    id = DEFAULT_FIELD_ID,
                    initialValue = initialValue,
                    hint = hint,
                    inputType = effectiveInputType,
                    secret = secret
                )
            ),
            positiveTextRes = positiveTextRes,
            negativeTextRes = negativeTextRes,
            night = night,
            validate = { values ->
                val error = validate(values[DEFAULT_FIELD_ID].orEmpty())
                if (error != null) mapOf(DEFAULT_FIELD_ID to error) else emptyMap()
            },
            onSubmit = { values ->
                onSubmit(values[DEFAULT_FIELD_ID].orEmpty())
            }
        )
    }

    fun show(
        context: Context,
        title: String,
        fields: List<FieldSpec>,
        @StringRes positiveTextRes: Int = R.string.set_ok,
        @StringRes negativeTextRes: Int = R.string.set_dismiss,
        validate: (Map<String, String>) -> Map<String, String> = { emptyMap() },
        night: Boolean = false,
        onSubmit: (Map<String, String>) -> Unit
    ): AlertDialog {
        val builder = AlertDialog.Builder(
            context,
            ThemeRes.dialogThemeRes(context, night)
        ).setTitle(title)
        val dialogContext = builder.context
        val box = LinearLayout(dialogContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                KioskInputField.dp(dialogContext, 20),
                KioskInputField.dp(dialogContext, 8),
                KioskInputField.dp(dialogContext, 20),
                KioskInputField.dp(dialogContext, 4)
            )
        }

        val editTexts = LinkedHashMap<String, EditText>(fields.size)
        fields.forEachIndexed { index, spec ->
            val isLast = index == fields.lastIndex
            val effectiveInputType = if (spec.secret) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                spec.inputType
            }
            val isMultiLine = effectiveInputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
            val defaultImeAction = when {
                isMultiLine -> EditorInfo.IME_ACTION_UNSPECIFIED
                isLast -> EditorInfo.IME_ACTION_DONE
                else -> EditorInfo.IME_ACTION_NEXT
            }
            val field = EditText(dialogContext).apply {
                hint = spec.hint
                setText(spec.initialValue)
                setSelection(text?.length ?: 0)
            }
            KioskInputField.configure(
                editText = field,
                inputType = effectiveInputType,
                imeAction = spec.imeAction ?: defaultImeAction,
                singleLine = !isMultiLine,
                maxLines = spec.maxLines
            )
            field.doAfterTextChanged {
                if (field.error != null) {
                    field.error = null
                }
            }

            val lp = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                if (index > 0) topMargin = KioskInputField.dp(dialogContext, 8)
            }
            box.addView(field, lp)
            editTexts[spec.id] = field

            if (spec.secret) {
                val showCheck = CheckBox(dialogContext).apply {
                    setText(R.string.set_show)
                    minHeight = KioskInputField.dp(dialogContext, KioskInputField.MIN_TOUCH_HEIGHT_DP)
                    setOnCheckedChangeListener { _, shown ->
                        field.inputType = InputType.TYPE_CLASS_TEXT or
                            if (shown) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                            else InputType.TYPE_TEXT_VARIATION_PASSWORD
                        field.setSelection(field.text?.length ?: 0)
                    }
                }
                box.addView(showCheck, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
        }

        val container = FrameLayout(dialogContext).apply { addView(box) }
        val alert = builder
            .setView(container)
            .setPositiveButton(positiveTextRes, null)
            .setNegativeButton(negativeTextRes, null)
            .create()

        @Suppress("DEPRECATION")
        alert.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )

        alert.setOnShowListener {
            listOf(
                AlertDialog.BUTTON_POSITIVE,
                AlertDialog.BUTTON_NEGATIVE,
                AlertDialog.BUTTON_NEUTRAL
            ).forEach { which ->
                alert.getButton(which)?.isAllCaps = false
            }

            alert.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val values = LinkedHashMap<String, String>(editTexts.size)
                editTexts.forEach { (id, edit) ->
                    edit.error = null
                    values[id] = edit.text?.toString().orEmpty()
                }
                val errors = validate(values)
                if (errors.isNotEmpty()) {
                    var focusedFirst = false
                    errors.forEach { (id, message) ->
                        val target = editTexts[id]
                        if (target != null) {
                            target.error = message
                            if (!focusedFirst) {
                                target.requestFocus()
                                focusedFirst = true
                            }
                        }
                    }
                } else {
                    onSubmit(values)
                    alert.dismiss()
                }
            }

            editTexts.values.firstOrNull()?.requestFocus()
        }

        alert.show()
        return alert
    }
}

/**
 * Form doğrulama kuralları (saf Kotlin, birim testleriyle doğrudan doğrulanabilir).
 */
object KioskFormValidators {

    fun validateRequiredUrl(
        raw: String,
        emptyError: String,
        invalidError: String
    ): String? {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> emptyError
            !AppShortcutsRegistry.isAllowedUrl(trimmed) -> invalidError
            else -> null
        }
    }

    fun validateShortcutForm(
        title: String,
        url: String,
        titleFieldId: String,
        urlFieldId: String,
        titleEmptyError: String,
        invalidUrlError: String
    ): Map<String, String> {
        val errors = LinkedHashMap<String, String>()
        if (title.trim().isEmpty()) {
            errors[titleFieldId] = titleEmptyError
        }
        if (!AppShortcutsRegistry.isAllowedUrl(url.trim())) {
            errors[urlFieldId] = invalidUrlError
        }
        return errors
    }

    fun parseCoordinateInRange(raw: String, limit: Double): Double? {
        val number = raw.trim().replace(',', '.').toDoubleOrNull() ?: return null
        return if (number in -limit..limit) number else null
    }
}
