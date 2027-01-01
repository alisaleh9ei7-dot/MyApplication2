package com.example.myapplication.ui.screens

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

private const val SUMMARY_CARDS_PREFERENCES = "ui_preferences_v9"
private const val SHOW_SUMMARY_CARDS_KEY = "show_summary_cards"

@Composable
fun rememberSummaryCardsVisibilityV9(): Boolean {
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences(SUMMARY_CARDS_PREFERENCES, Context.MODE_PRIVATE)
    }
    var visible by remember(preferences) {
        mutableStateOf(preferences.getBoolean(SHOW_SUMMARY_CARDS_KEY, true))
    }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SHOW_SUMMARY_CARDS_KEY) {
                visible = preferences.getBoolean(SHOW_SUMMARY_CARDS_KEY, true)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return visible
}

fun setSummaryCardsVisibilityV9(context: Context, visible: Boolean) {
    context.getSharedPreferences(SUMMARY_CARDS_PREFERENCES, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(SHOW_SUMMARY_CARDS_KEY, visible)
        .apply()
}
