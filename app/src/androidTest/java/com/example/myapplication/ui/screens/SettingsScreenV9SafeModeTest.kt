package com.example.myapplication.ui.screens

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsScreenV9SafeModeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun safeMode_showsRecoveryActionsAndHidesNormalSettingsAndBackup() {
        composeRule.setContent {
            MaterialTheme {
                SettingsScreenV9(
                    database = null,
                    safeModeMessage = "E_SAFE_MODE: test-only startup failure",
                    isDarkTheme = false,
                    onDarkThemeChange = {}
                )
            }
        }

        composeRule.onNodeWithText(
            "الوضع الآمن: تعذر فتح قاعدة V9. يمكنك تصدير نسخة إنقاذ خام أو استعادة نسخة احتياطية سليمة فقط."
        ).assertExists()
        composeRule.onNodeWithText("E_SAFE_MODE: test-only startup failure").assertExists()

        composeRule.onNodeWithText("تصدير نسخة خام للإنقاذ").assertExists().assertIsEnabled()
        composeRule.onNodeWithText("استعادة نسخة V9").assertExists().assertIsEnabled()
        composeRule.onNodeWithText(
            "نسخة الإنقاذ الخام غير متحقق من سلامتها، وقد لا تكون متسقة. لا تستخدمها عبر زر الاستعادة العادي."
        ).assertExists()

        composeRule.onNodeWithText("بيانات الصيدلية").assertDoesNotExist()
        composeRule.onNodeWithText("التنبيهات").assertDoesNotExist()
        composeRule.onNodeWithText("استيراد الأصناف والرصيد الافتتاحي (CSV)").assertDoesNotExist()
        composeRule.onNodeWithText("حالة النسخ التلقائي").assertDoesNotExist()
        composeRule.onNodeWithText("إنشاء نسخة V9").assertDoesNotExist()
    }

    @Test
    fun normalSettings_keepsNormalBackupAndHidesRawRecoveryAction() {
        composeRule.setContent {
            MaterialTheme {
                SettingsScreenV9(
                    database = null,
                    safeModeMessage = null,
                    isDarkTheme = false,
                    onDarkThemeChange = {}
                )
            }
        }

        composeRule.onNodeWithText("تصدير نسخة خام للإنقاذ").assertDoesNotExist()
        composeRule.onNodeWithText("حالة النسخ التلقائي").assertExists()
        composeRule.onNodeWithText("إنشاء نسخة V9").assertExists().assertIsNotEnabled()
        composeRule.onNodeWithText("استعادة نسخة V9").assertExists().assertIsEnabled()
    }
}
