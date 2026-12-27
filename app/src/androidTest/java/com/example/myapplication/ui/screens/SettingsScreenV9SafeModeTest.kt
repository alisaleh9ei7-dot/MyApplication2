package com.example.myapplication.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsScreenV9SafeModeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun safeMode_showsEnabledRawRecoveryAndKeepsNormalBackupDisabled() {
        composeRule.setContent {
            MaterialTheme {
                SettingsScreenV9(
                    database = null,
                    safeModeMessage = "رسالة اختبار معزولة: تعذر فتح قاعدة V9",
                    isDarkTheme = true,
                    onDarkThemeChange = {}
                )
            }
        }

        composeRule.onNodeWithText("الوضع الآمن: تعذر فتح قاعدة V9. يمكنك استعادة نسخة احتياطية سليمة فقط.")
            .assertExists()
        composeRule.onNodeWithText("تصدير نسخة خام للإنقاذ")
            .assertExists()
            .assertIsEnabled()
        composeRule.onNodeWithText("إنشاء نسخة V9")
            .assertExists()
            .assertIsNotEnabled()
        composeRule.onNodeWithText("استعادة نسخة V9")
            .assertExists()
            .assertIsEnabled()
        composeRule.onNodeWithText("حفظ الإعدادات")
            .assertExists()
            .assertIsNotEnabled()
        composeRule.onNodeWithText("اختيار ملف الأصناف CSV")
            .assertExists()
            .assertIsNotEnabled()
        composeRule.onNodeWithText("اختيار ملف الدفعات CSV")
            .assertExists()
            .assertIsNotEnabled()
    }

    @Test
    fun normalSettings_doesNotShowRawRecoveryAction() {
        composeRule.setContent {
            MaterialTheme {
                SettingsScreenV9(
                    database = null,
                    safeModeMessage = null,
                    isDarkTheme = true,
                    onDarkThemeChange = {}
                )
            }
        }

        composeRule.onNodeWithText("تصدير نسخة خام للإنقاذ").assertDoesNotExist()
        composeRule.onNodeWithText("إنشاء نسخة V9")
            .assertExists()
            .assertIsNotEnabled()
        composeRule.onNodeWithText("استعادة نسخة V9")
            .assertExists()
            .assertIsEnabled()
    }
}
