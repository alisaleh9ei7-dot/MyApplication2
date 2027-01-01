package com.example.myapplication.ui.screens

import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

private val ActionGreen = Color(0xFF2E6B4F)
private val ActionRed = Color(0xFFB3261E)
private val LightGreenText = Color(0xFF256344)
private val DarkGreenText = Color(0xFF8FD3A8)
private val LightRedText = Color(0xFFB3261E)
private val DarkRedText = Color(0xFFFF8A80)

@Composable
internal fun successButtonColors() = ButtonDefaults.buttonColors(
    containerColor = ActionGreen,
    contentColor = Color.White
)

@Composable
internal fun dangerButtonColors() = ButtonDefaults.buttonColors(
    containerColor = ActionRed,
    contentColor = Color.White
)

@Composable
internal fun successTextButtonColors() = TextButtonDefaults.textButtonColors(
    contentColor = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) DarkGreenText else LightGreenText
)

@Composable
internal fun dangerTextButtonColors() = TextButtonDefaults.textButtonColors(
    contentColor = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) DarkRedText else LightRedText
)

@Composable
internal fun dangerOutlinedButtonColors() = ButtonDefaults.outlinedButtonColors(
    contentColor = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) DarkRedText else LightRedText
)
