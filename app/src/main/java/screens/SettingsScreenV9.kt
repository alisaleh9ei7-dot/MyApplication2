package com.example.myapplication.ui.screens

import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.example.myapplication.data.v9.service.CsvOpeningStockImporterV9
import com.example.myapplication.data.v9.service.CsvOpeningStockPreviewV9
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import com.example.myapplication.data.v9.service.SettingsServiceV9
import com.example.myapplication.utils.BackupManager
import com.example.myapplication.utils.DailyBackupStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.text.DateFormat
import java.util.Date

@Composable
fun SettingsScreenV9(
    database: PharmacyDatabaseV9?,
    safeModeMessage: String? = null,
    homeScreen: String,
    onHomeScreenChange: (String) -> Unit,
    isDarkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val showSummaryCards = rememberSummaryCardsVisibilityV9()
    val settingsFlow = remember(database) {
        if (database == null) flowOf(emptyList<SettingEntity>()) else database.settingDao().observeAll()
    }
    val settings by settingsFlow.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val backupStatusPreferences = remember(context) {
        context.getSharedPreferences(DailyBackupStatus.PREFERENCES_NAME, android.content.Context.MODE_PRIVATE)
    }
    var backupStatus by remember(backupStatusPreferences) {
        mutableStateOf(DailyBackupStatus.read(backupStatusPreferences))
    }
    DisposableEffect(backupStatusPreferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            backupStatus = DailyBackupStatus.read(backupStatusPreferences)
        }
        backupStatusPreferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { backupStatusPreferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    fun formatBackupTime(timestamp: Long): String =
        if (timestamp <= 0L) "—" else DateFormat.getDateTimeInstance(
            DateFormat.MEDIUM,
            DateFormat.SHORT
        ).format(Date(timestamp))

    var pharmacyName by rememberSaveable { mutableStateOf("") }
    var pharmacyPhone by rememberSaveable { mutableStateOf("") }
    var pharmacyAddress by rememberSaveable { mutableStateOf("") }
    var currencySymbol by rememberSaveable { mutableStateOf("ل.س") }
    var lowStockThreshold by rememberSaveable { mutableStateOf("2") }
    var expiryAlertDays by rememberSaveable { mutableStateOf("90") }
    var saving by rememberSaveable { mutableStateOf(false) }
    var backingUp by rememberSaveable { mutableStateOf(false) }
    var restoring by rememberSaveable { mutableStateOf(false) }

    var itemsCsvText by remember { mutableStateOf("") }
    var batchesCsvText by remember { mutableStateOf("") }
    var csvPreview by remember { mutableStateOf<CsvOpeningStockPreviewV9?>(null) }
    var csvBusy by remember { mutableStateOf(false) }
    var csvImporting by remember { mutableStateOf(false) }
    var csvConfirming by remember { mutableStateOf(false) }
    var csvError by remember { mutableStateOf<String?>(null) }
    var csvResult by remember { mutableStateOf<String?>(null) }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }

    fun loadCsv(uri: Uri, onLoaded: (String) -> Unit) {
        csvBusy = true
        csvError = null
        scope.launch {
            try {
                val content = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("تعذر فتح ملف CSV.")
                }
                onLoaded(content)
                csvPreview = null
                csvResult = null
            } catch (failure: Exception) {
                csvError = failure.message ?: "تعذر قراءة ملف CSV."
            } finally {
                csvBusy = false
            }
        }
    }

    val itemsCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) loadCsv(uri) { itemsCsvText = it } }

    val batchesCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) loadCsv(uri) { batchesCsvText = it } }

    fun formatScaledMoney(value: Long): String =
        BigDecimal.valueOf(value, 3).stripTrailingZeros().toPlainString()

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
        if (uri != null) pendingRestoreUri = uri
    }

    pendingRestoreUri?.let { restoreUri ->
        AlertDialog(
            onDismissRequest = { pendingRestoreUri = null },
            title = { Text("تأكيد استعادة نسخة V9") },
            text = {
                Text(
                    "ستُستبدل بيانات قاعدة V9 الحالية بمحتوى النسخة الاحتياطية التي اخترتها، ثم سيُعاد تشغيل التطبيق. " +
                        "تأكد من اختيار النسخة الصحيحة، وأنشئ نسخة احتياطية من البيانات الحالية إذا كنت تحتاج إلى الاحتفاظ بها."
                )
            },
            confirmButton = {
                TextButton(
                colors = successTextButtonColors(),
                shape = RoundedCornerShape(12.dp),
                    enabled = !restoring && !backingUp,
                    onClick = {
                        pendingRestoreUri = null
                        restoring = true
                        scope.launch {
                            val success = runCatching {
                                BackupManager.restoreBackupV9(context, restoreUri)
                            }.getOrDefault(false)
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
                ) { Text("تأكيد الاستعادة") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestoreUri = null }) { Text("إلغاء") }
            }
        )
    }

    if (safeModeMessage == null && csvConfirming) {
        AlertDialog(
            onDismissRequest = { csvConfirming = false },
            title = { Text("تأكيد استيراد CSV") },
            text = { Text("سيُنشئ التطبيق نسخة احتياطية من قاعدة V9 أولاً، ثم يستورد الأصناف والدفعات في معاملة واحدة. لن يتم الاستيراد إذا فشل النسخ الاحتياطي أو لم تعد القاعدة فارغة.") },
            confirmButton = {
                TextButton(
                colors = successTextButtonColors(),
                shape = RoundedCornerShape(12.dp),
                    enabled = !csvImporting,
                    onClick = {
                        csvConfirming = false
                        val activeDatabase = database
                        val activePreview = csvPreview
                        if (activeDatabase != null && activePreview != null && activePreview.canImport) {
                            csvImporting = true
                            csvError = null
                            scope.launch {
                                try {
                                    val backup = BackupManager.createBackupV9(context)
                                    check(backup != null) { "فشل إنشاء نسخة V9 الاحتياطية؛ أُلغي الاستيراد." }
                                    val result = CsvOpeningStockImporterV9(activeDatabase).apply(activePreview)
                                    check(result.importedItems == activePreview.itemCount &&
                                        result.importedBatches == activePreview.batchCount &&
                                        result.totalQtyBoxes == activePreview.totalQtyBoxes &&
                                        result.totalCostRemaining == activePreview.totalCostRemaining
                                    ) { "تقرير المطابقة بعد الاستيراد لا يطابق المعاينة." }
                                    csvResult = "اكتمل الاستيراد والتحقق: ${result.importedItems} أصناف، ${result.importedBatches} دفعات، ${result.totalQtyBoxes} علبة، تكلفة متبقية ${formatScaledMoney(result.totalCostRemaining)}."
                                    csvPreview = null
                                    itemsCsvText = ""
                                    batchesCsvText = ""
                                } catch (failure: Exception) {
                                    csvError = failure.message ?: "فشل الاستيراد؛ لم تُقبل العملية."
                                } finally {
                                    csvImporting = false
                                }
                            }
                        }
                    }
                ) { Text(if (csvImporting) "جارٍ الاستيراد..." else "تأكيد") }
            },
            dismissButton = { TextButton(onClick = { csvConfirming = false }) { Text("إلغاء") } }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (safeModeMessage == null) {
        Text("المظهر", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Card(
                shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("الوضع الليلي", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        if (isDarkTheme) "مفعّل" else "غير مفعّل",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = isDarkTheme,
                    onCheckedChange = onDarkThemeChange
                )
            }
        }
        Card(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("الصفحة الرئيسية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "تُفتح هذه الصفحة عند تشغيل التطبيق في المرة القادمة.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (homeScreen == "dashboard") {
                        Button(onClick = { onHomeScreenChange("dashboard") }, modifier = Modifier.weight(1f)) { Text("لوحة التحكم") }
                    } else {
                        OutlinedButton(onClick = { onHomeScreenChange("dashboard") }, modifier = Modifier.weight(1f)) { Text("لوحة التحكم") }
                    }
                    if (homeScreen == "items") {
                        Button(onClick = { onHomeScreenChange("items") }, modifier = Modifier.weight(1f)) { Text("الأصناف") }
                    } else {
                        OutlinedButton(onClick = { onHomeScreenChange("items") }, modifier = Modifier.weight(1f)) { Text("الأصناف") }
                    }
                    if (homeScreen == "sales") {
                        Button(onClick = { onHomeScreenChange("sales") }, modifier = Modifier.weight(1f)) { Text("المبيعات") }
                    } else {
                        OutlinedButton(onClick = { onHomeScreenChange("sales") }, modifier = Modifier.weight(1f)) { Text("المبيعات") }
                    }
                }
            }
        }
        Card(
                shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("بطاقات الملخص", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        if (showSummaryCards) "ظاهرة في الصفحات" else "مخفية من الصفحات",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = showSummaryCards,
                    onCheckedChange = { setSummaryCardsVisibilityV9(context, it) }
                )
            }
        }
        Card(
                shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("بيانات الصيدلية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        pharmacyName,
                        { pharmacyName = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("اسم الصيدلية") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        pharmacyPhone,
                        { pharmacyPhone = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("الهاتف") },
                        singleLine = true
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        pharmacyAddress,
                        { pharmacyAddress = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("العنوان") }
                    )
                    OutlinedTextField(
                        currencySymbol,
                        { currencySymbol = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("رمز العملة") },
                        singleLine = true
                    )
                }
            }
        }
        Card(
                shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("التنبيهات", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        lowStockThreshold,
                        { lowStockThreshold = it.filter(Char::isDigit) },
                        modifier = Modifier.weight(1f),
                        label = { Text("حد النواقص الافتراضي") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        expiryAlertDays,
                        { expiryAlertDays = it.filter(Char::isDigit) },
                        modifier = Modifier.weight(1f),
                        label = { Text("تنبيه الصلاحية بالأيام") },
                        singleLine = true
                    )
                }
            }
        }
        Button(
            colors = successButtonColors(),
                shape = RoundedCornerShape(12.dp),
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

        Text("إدارة البيانات", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Card(
                shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("استيراد الأصناف والرصيد الافتتاحي (CSV)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "استيراد لمرة واحدة إلى قاعدة V9 الفارغة فقط. اختر الملفين، ثم راجع المعاينة قبل التأكيد.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "شرط مهم: وجود أي بيانات محفوظة في V9، حتى إعدادات الصيدلية، يمنع الاستيراد. لا يؤثر هذا على V7 أو V8.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium
                )
                OutlinedButton(
                shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = database != null && !csvBusy && !csvImporting,
                    onClick = { itemsCsvLauncher.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel")) }
                ) { Text(if (itemsCsvText.isBlank()) "اختيار ملف الأصناف CSV" else "تم تحميل ملف الأصناف ✓") }
                OutlinedButton(
                shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = database != null && !csvBusy && !csvImporting,
                    onClick = { batchesCsvLauncher.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel")) }
                ) { Text(if (batchesCsvText.isBlank()) "اختيار ملف الدفعات CSV" else "تم تحميل ملف الدفعات ✓") }
                Button(
                shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = database != null && !csvBusy && !csvImporting &&
                        itemsCsvText.isNotBlank() && batchesCsvText.isNotBlank(),
                    onClick = {
                        val activeDatabase = database ?: return@Button
                        val importer = CsvOpeningStockImporterV9(activeDatabase)
                        val emptyError = importer.emptyDatabaseError()
                        if (emptyError != null) {
                            csvPreview = null
                            csvError = emptyError
                        } else {
                            csvError = null
                            csvPreview = importer.preview(itemsCsvText, batchesCsvText)
                        }
                    }
                ) { Text(if (csvBusy) "جارٍ قراءة الملفات..." else "معاينة والتحقق دون كتابة") }
                csvError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                csvPreview?.let { preview ->
                    Text("نتيجة المعاينة", fontWeight = FontWeight.Bold)
                    Text("الأصناف: ${preview.itemCount}  |  الدفعات: ${preview.batchCount}")
                    Text("إجمالي الكمية: ${preview.totalQtyBoxes} علبة")
                    Text("إجمالي التكلفة المتبقية: ${appendCurrencySymbolV9(formatScaledMoney(preview.totalCostRemaining), currencySymbol)}")
                    if (preview.errors.isNotEmpty()) {
                        Text("أخطاء مانعة:", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                        preview.errors.forEach { Text("• $it", color = MaterialTheme.colorScheme.error) }
                    }
                    preview.warnings.forEach { Text("• $it", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Button(
                shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = preview.canImport && !csvImporting && !csvBusy,
                        onClick = { csvConfirming = true }
                    ) { Text("نسخة احتياطية ثم تأكيد الاستيراد") }
                }
                csvResult?.let { Text(it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) }
            }
        }
        } else {
            Text(
                "الوضع الآمن: تعذر فتح قاعدة V9. يمكنك تصدير نسخة إنقاذ خام أو استعادة نسخة احتياطية سليمة فقط.",
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Bold
            )
            Text(
                safeModeMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Card(
                shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("النسخ الاحتياطي والاستعادة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("هذه العمليات تخص قاعدة V9 فقط. لا تخلط النسخة مع قاعدة V7.")
                Card(
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                ) {
                    Text(
                        if (safeModeMessage == null) {
                            "تنبيه: الاستعادة تستبدل بيانات V9 الحالية بمحتوى النسخة المختارة. راجع اختيارك وأنشئ نسخة احتياطية من بياناتك الحالية قبل المتابعة. سيطلب التطبيق تأكيداً قبل البدء."
                        } else {
                            "الوضع الآمن: الاستعادة تستبدل قاعدة V9 الحالية. اختر نسخة احتياطية سليمة ومعروفة فقط؛ لا يمكن إنشاء نسخة احتياطية عادية من القاعدة المتعذر فتحها."
                        },
                        modifier = Modifier.padding(8.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium
                    )
                }
                if (safeModeMessage == null) {
                Text("حالة النسخ التلقائي", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text("آخر نسخة ناجحة: ${formatBackupTime(backupStatus.lastSuccessAt)}")
                Text("آخر محاولة: ${formatBackupTime(backupStatus.lastAttemptAt)}")
                val attemptResultText = when (backupStatus.lastAttemptSucceeded) {
                    true -> "ناجحة"
                    false -> "فاشلة"
                    null -> "لم تُسجل محاولة بعد"
                }
                Text(
                    "نتيجة آخر محاولة: $attemptResultText",
                    color = if (backupStatus.lastAttemptSucceeded == false) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                Button(
                shape = RoundedCornerShape(12.dp),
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
                } else {
                    OutlinedButton(
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !backingUp && !restoring,
                        onClick = {
                            backingUp = true
                            scope.launch {
                                try {
                                    val uri = BackupManager.exportRawV9RecoveryCopy(context)
                                    if (uri != null) {
                                        val intent = Intent(Intent.ACTION_SEND).apply {
                                            type = "application/zip"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(
                                            Intent.createChooser(intent, "حفظ نسخة الإنقاذ الخام لقاعدة V9")
                                        )
                                    } else {
                                        Toast.makeText(
                                            context,
                                            "تعذر تصدير ملفات قاعدة V9. لم يتم تعديل القاعدة الأصلية.",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                } catch (failure: Exception) {
                                    Toast.makeText(
                                        context,
                                        failure.message ?: "تعذر تصدير نسخة الإنقاذ.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                } finally {
                                    backingUp = false
                                }
                            }
                        }
                    ) {
                        Text(if (backingUp) "جارٍ تصدير نسخة الإنقاذ..." else "تصدير نسخة خام للإنقاذ")
                    }
                    Text(
                        "نسخة الإنقاذ الخام غير متحقق من سلامتها، وقد لا تكون متسقة. لا تستخدمها عبر زر الاستعادة العادي.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                OutlinedButton(
                shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !backingUp && !restoring,
                    onClick = { restoreLauncher.launch("application/zip") }
                ) { Text(if (restoring) "جارٍ الاستعادة..." else "استعادة نسخة V9") }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
