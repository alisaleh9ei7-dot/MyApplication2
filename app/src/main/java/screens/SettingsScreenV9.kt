package com.example.myapplication.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.SettingEntity
import kotlinx.coroutines.flow.flowOf
import com.example.myapplication.data.v9.service.SettingsServiceV9
import com.example.myapplication.utils.BackupManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SettingsScreenV9(database: PharmacyDatabaseV9?, safeModeMessage: String? = null) {
    val context = LocalContext.current
    val settingsFlow = remember(database) {
        if (database == null) flowOf(emptyList<SettingEntity>()) else database.settingDao().observeAll()
    }
    val settings by settingsFlow.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    var pharmacyName by rememberSaveable { mutableStateOf("") }
    var pharmacyPhone by rememberSaveable { mutableStateOf("") }
    var pharmacyAddress by rememberSaveable { mutableStateOf("") }
    var currencySymbol by rememberSaveable { mutableStateOf("ل.س") }
    var lowStockThreshold by rememberSaveable { mutableStateOf("2") }
    var expiryAlertDays by rememberSaveable { mutableStateOf("90") }
    var saving by rememberSaveable { mutableStateOf(false) }
    var backingUp by rememberSaveable { mutableStateOf(false) }
    var restoring by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(settings) {
        pharmacyName = settings.find { it.key == "pharmacy_name" }?.value.orEmpty()
        pharmacyPhone = settings.find { it.key == "pharmacy_phone" }?.value.orEmpty()
        pharmacyAddress = settings.find { it.key == "pharmacy_address" }?.value.orEmpty()
        currencySymbol = settings.find { it.key == "currency_symbol" }?.value ?: "ل.س"
        lowStockThreshold = settings.find { it.key == "low_stock_threshold" }?.value ?: "2"
        expiryAlertDays = settings.find { it.key == "expiry_alert_days" }?.value ?: "90"
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            restoring = true
            scope.launch {
                val success = runCatching { BackupManager.restoreBackupV9(context, uri) }.getOrDefault(false)
                restoring = false
                if (success) {
                    Toast.makeText(context, "تمت استعادة قاعدة V9. سيُعاد تشغيل التطبيق.", Toast.LENGTH_LONG).show()
                    delay(1200)
                    BackupManager.restartApp(context)
                } else {
                    Toast.makeText(context, "فشلت استعادة V9؛ لم تُقبل النسخة.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("الإعدادات", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        safeModeMessage?.let {
            Text("الوضع الآمن: تعذر فتح قاعدة V9. يمكنك استعادة نسخة احتياطية سليمة فقط.", color = MaterialTheme.colorScheme.error)
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("بيانات الصيدلية", fontWeight = FontWeight.Bold)
                OutlinedTextField(pharmacyName, { pharmacyName = it }, modifier = Modifier.fillMaxWidth(), label = { Text("اسم الصيدلية") }, singleLine = true)
                OutlinedTextField(pharmacyPhone, { pharmacyPhone = it }, modifier = Modifier.fillMaxWidth(), label = { Text("الهاتف") }, singleLine = true)
                OutlinedTextField(pharmacyAddress, { pharmacyAddress = it }, modifier = Modifier.fillMaxWidth(), label = { Text("العنوان") })
                OutlinedTextField(currencySymbol, { currencySymbol = it }, modifier = Modifier.fillMaxWidth(), label = { Text("رمز العملة") }, singleLine = true)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("التنبيهات", fontWeight = FontWeight.Bold)
                OutlinedTextField(lowStockThreshold, { lowStockThreshold = it.filter(Char::isDigit) }, modifier = Modifier.fillMaxWidth(), label = { Text("حد النواقص الافتراضي") }, singleLine = true)
                OutlinedTextField(expiryAlertDays, { expiryAlertDays = it.filter(Char::isDigit) }, modifier = Modifier.fillMaxWidth(), label = { Text("تنبيه الصلاحية بالأيام") }, singleLine = true)
            }
        }
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = !saving && database != null,
            onClick = {
                val activeDatabase = database ?: return@Button
                val lowStockValue = lowStockThreshold.toLongOrNull()
                val expiryDaysValue = expiryAlertDays.toLongOrNull()
                if (lowStockValue == null || lowStockValue !in 1L..100000L ||
                    expiryDaysValue == null || expiryDaysValue !in 1L..365L
                ) {
                    Toast.makeText(context, "حد النواقص يجب أن يكون بين 1 و100000، وتنبيه الصلاحية بين 1 و365 يوماً.", Toast.LENGTH_SHORT).show()
                } else {
                    saving = true
                    scope.launch {
                        try {
                            SettingsServiceV9(activeDatabase).saveAll(
                                mapOf(
                                    "pharmacy_name" to pharmacyName,
                                    "pharmacy_phone" to pharmacyPhone,
                                    "pharmacy_address" to pharmacyAddress,
                                    "currency_symbol" to currencySymbol,
                                    "low_stock_threshold" to lowStockThreshold,
                                    "expiry_alert_days" to expiryAlertDays
                                )
                            )
                            Toast.makeText(context, "تم حفظ إعدادات V9.", Toast.LENGTH_SHORT).show()
                        } catch (failure: Exception) {
                            Toast.makeText(context, failure.message ?: "تعذر حفظ الإعدادات.", Toast.LENGTH_LONG).show()
                        } finally {
                            saving = false
                        }
                    }
                }
            }
        ) { Text(if (saving) "جارٍ الحفظ..." else "حفظ الإعدادات") }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("النسخ الاحتياطي والاستعادة", fontWeight = FontWeight.Bold)
                Text("هذه العمليات تخص قاعدة V9 فقط. لا تخلط النسخة مع قاعدة V7.")
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !backingUp && !restoring && database != null,
                    onClick = {
                        backingUp = true
                        scope.launch {
                            try {
                                val uri = BackupManager.createBackupV9(context)
                                if (uri != null) {
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/zip"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "حفظ نسخة V9 الاحتياطية"))
                                } else {
                                    Toast.makeText(context, "فشل إنشاء نسخة V9 الاحتياطية.", Toast.LENGTH_LONG).show()
                                }
                            } catch (failure: Exception) {
                                Toast.makeText(context, failure.message ?: "تعذر إنشاء النسخة.", Toast.LENGTH_LONG).show()
                            } finally {
                                backingUp = false
                            }
                        }
                    }
                ) { Text(if (backingUp) "جارٍ إنشاء النسخة..." else "إنشاء نسخة V9") }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !backingUp && !restoring,
                    onClick = { restoreLauncher.launch("application/zip") }
                ) { Text(if (restoring) "جارٍ الاستعادة..." else "استعادة نسخة V9") }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
