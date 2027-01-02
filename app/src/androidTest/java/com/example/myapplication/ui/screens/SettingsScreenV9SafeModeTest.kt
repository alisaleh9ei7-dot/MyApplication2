package com.example.myapplication.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsScreenV9SafeModeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun assertTextExists(text: String) {
        assertTrue(
            "Expected text to exist: $text",
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        )
    }

    private fun assertTextDoesNotExist(text: String) {
        assertTrue(
            "Expected text not to exist: $text",
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()
        )
    }

    @Test
    fun safeMode_showsRecoveryActionsAndHidesNormalSettingsAndBackup() {
        composeRule.setContent {
            MaterialTheme {
                SettingsScreenV9(
                    database = null,
                    safeModeMessage = "E_SAFE_MODE: test-only startup failure",
                    homeScreen = "dashboard",
                    onHomeScreenChange = {},
                    isDarkTheme = false,
                    onDarkThemeChange = {}
                )
            }
        }

        assertTextExists(
            "الوضع الآمن: تعذر فتح قاعدة V9. يمكنك تصدير نسخة إنقاذ خام أو استعادة نسخة احتياطية سليمة فقط."
        )
        assertTextExists("E_SAFE_MODE: test-only startup failure")

        assertTextExists("تصدير نسخة خام للإنقاذ")
        composeRule.onNodeWithText("تصدير نسخة خام للإنقاذ").assertIsEnabled()
        assertTextExists("استعادة نسخة V9")
        composeRule.onNodeWithText("استعادة نسخة V9").assertIsEnabled()
        assertTextExists(
            "نسخة الإنقاذ الخام غير متحقق من سلامتها، وقد لا تكون متسقة. لا تستخدمها عبر زر الاستعادة العادي."
        )

        assertTextDoesNotExist("بيانات الصيدلية")
        assertTextDoesNotExist("التنبيهات")
        assertTextDoesNotExist("استيراد الأصناف والرصيد الافتتاحي (CSV)")
        assertTextDoesNotExist("حالة النسخ التلقائي")
        assertTextDoesNotExist("إنشاء نسخة V9")
    }

    @Test
    fun normalSettings_keepsNormalBackupAndHidesRawRecoveryAction() {
        composeRule.setContent {
            MaterialTheme {
                SettingsScreenV9(
                    database = null,
                    safeModeMessage = null,
                    homeScreen = "dashboard",
                    onHomeScreenChange = {},
                    isDarkTheme = false,
                    onDarkThemeChange = {}
                )
            }
        }

        assertTextDoesNotExist("تصدير نسخة خام للإنقاذ")
        assertTextExists("حالة النسخ التلقائي")
        assertTextExists("إنشاء نسخة V9")
        composeRule.onNodeWithText("إنشاء نسخة V9").assertIsNotEnabled()
        assertTextExists("استعادة نسخة V9")
        composeRule.onNodeWithText("استعادة نسخة V9").assertIsEnabled()
    }
}
