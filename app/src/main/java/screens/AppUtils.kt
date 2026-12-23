package com.example.myapplication.ui.screens

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.runtime.Composable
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
