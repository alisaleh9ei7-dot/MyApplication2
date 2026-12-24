package com.example.myapplication.ui.screens

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.runtime.Composable
import androidx.compose.material3.OutlinedTextField as Material3OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.example.myapplication.core.Money
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.SettingEntity

private const val DEFAULT_CURRENCY_SYMBOL_V9 = "ل.س"

@Composable
fun rememberCurrencySymbolV9(database: PharmacyDatabaseV9): String {
    val settings by remember(database) { database.settingDao().observeAll() }
        .collectAsState(initial = emptyList())
    return currencySymbolFromSettingsV9(settings)
}

fun currencySymbolFromSettingsV9(settings: List<SettingEntity>): String =
    settings.firstOrNull { it.key == "currency_symbol" }
        ?.value?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CURRENCY_SYMBOL_V9

fun formatCurrencyV9(amount: Long, currencySymbol: String): String =
    "${Money.format(amount)} ${currencySymbol.trim().ifEmpty { DEFAULT_CURRENCY_SYMBOL_V9 }}"

fun appendCurrencySymbolV9(amount: String, currencySymbol: String): String =
    "$amount ${currencySymbol.trim().ifEmpty { DEFAULT_CURRENCY_SYMBOL_V9 }}"

fun vibratePhone(context: Context) {
    val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        vibrator.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE))
    } else {
        @Suppress("DEPRECATION")
        vibrator.vibrate(100)
    }
}


/**
 * App-wide outlined input field.
 *
 * Enter/IME Next moves to the next editable field. At the end of the form,
 * focus is cleared and the software keyboard is hidden without submitting.
 */
@Composable
fun OutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    label: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    singleLine: Boolean = false,
    shape: Shape = OutlinedTextFieldDefaults.shape
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val moveToNextField = {
        if (!focusManager.moveFocus(FocusDirection.Next)) {
            focusManager.clearFocus()
            keyboardController?.hide()
        }
    }

    val fieldModifier = modifier
        .focusProperties { canFocus = enabled && !readOnly }
        .onPreviewKeyEvent { event ->
            if (enabled && !readOnly &&
                event.type == KeyEventType.KeyDown &&
                event.key == Key.Enter
            ) {
                moveToNextField()
                true
            } else {
                false
            }
        }

    Material3OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = fieldModifier,
        enabled = enabled,
        readOnly = readOnly,
        label = label,
        supportingText = supportingText,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        keyboardOptions = keyboardOptions.copy(imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { moveToNextField() }),
        singleLine = singleLine,
        shape = shape
    )
}
