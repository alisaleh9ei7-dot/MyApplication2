package com.example.myapplication.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.PointOfSale
import androidx.compose.material.icons.outlined.Receipt
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.core.dayRangeContaining
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.service.SupplierPaymentResultV9
import com.example.myapplication.data.v9.service.SupplierPaymentServiceV9
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigInteger
import java.text.DateFormat
import java.util.Date
import java.time.Instant
import java.time.YearMonth
import java.util.TimeZone

private data class DashboardSummaryV9(
    val todaySalesTotal: BigInteger,
    val todayInvoiceCount: Int,
    val lowStockItemCount: Int,
    val expiringBatchCount: Int,
    val expiryAlertDays: Long,
    val activeSupplierCount: Int,
    val suppliersNetBalance: BigInteger,
    val monthlySalesNet: BigInteger,
    val monthlyBasicProfit: BigInteger,
    val monthlyLiquidationProfit: BigInteger,
    val monthlyExpensesTotal: Long
)

@Composable
fun DashboardScreenV9(
    database: PharmacyDatabaseV9,
    onNavigate: (String) -> Unit,
    onScanActionReady: ((() -> Unit) -> Unit)
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currencySymbol = rememberCurrencySymbolV9(database)
    var scannedItem by remember { mutableStateOf<ItemEntity?>(null) }
    var scannedQuantity by remember { mutableStateOf(0L) }
    var showDetailsDialog by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf<DashboardSummaryV9?>(null) }
    var summaryError by remember { mutableStateOf<String?>(null) }
    var lastUpdatedAt by remember { mutableStateOf<Long?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(database, refresh) {
        try {
            val loaded = withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val zone = TimeZone.getDefault()
                val dayRange = dayRangeContaining(now, zone)
                val todayEpochDay = Instant.ofEpochMilli(now)
                    .atZone(zone.toZoneId())
                    .toLocalDate()
                    .toEpochDay()
                val zoneId = zone.toZoneId()
                val currentMonth = YearMonth.from(Instant.ofEpochMilli(now).atZone(zoneId))
                val monthStart = currentMonth.atDay(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                val nextMonthStart = currentMonth.plusMonths(1).atDay(1)
                    .atStartOfDay(zoneId).toInstant().toEpochMilli()

                val reportDao = database.reportDao()
                val settings = database.settingDao().observeAll().first()
                val lowStockThreshold = settings.firstOrNull { it.key == "low_stock_threshold" }?.value
                    ?.toLongOrNull()?.coerceIn(1L, 100000L) ?: 2L
                val expiryAlertDays = settings.firstOrNull { it.key == "expiry_alert_days" }?.value
                    ?.toLongOrNull()?.coerceIn(1L, 365L) ?: 90L
                val expiringCutoffEpochDay = todayEpochDay + expiryAlertDays
                val todaySales = reportDao.todaySalesRows(
                    dayRange.startInclusive,
                    dayRange.endExclusive
                )
                val activeSuppliers = database.supplierDao().observeActiveSuppliers().first()
                val supplierBalanceService = SupplierPaymentServiceV9(database)
                val suppliersNetBalance = activeSuppliers.fold(BigInteger.ZERO) { total, supplier ->
                    val result = supplierBalanceService.getBalance(supplier.supplierId)
                    val balance = (result as? SupplierPaymentResultV9.Balance)?.value
                        ?: throw IllegalStateException("تعذر حساب أرصدة الموردين.")
                    total.add(BigInteger.valueOf(balance.balance))
                }
                val monthlyProfit = reportDao.monthlyProfitSummary(monthStart, nextMonthStart)
                val monthlyNetSales = BigInteger.valueOf(monthlyProfit.salesTotal)
                    .subtract(BigInteger.valueOf(monthlyProfit.cancellationsTotal))
                val monthlyReferenceCost = BigInteger.valueOf(monthlyProfit.referenceCostOfSales)
                val monthlyActualCost = BigInteger.valueOf(monthlyProfit.actualCostOfSales)

                DashboardSummaryV9(
                    todaySalesTotal = todaySales.fold(BigInteger.ZERO) { total, invoice ->
                        total.add(BigInteger.valueOf(invoice.netTotal))
                    },
                    todayInvoiceCount = todaySales.size,
                    lowStockItemCount = reportDao.lowStockCount(defaultThreshold = lowStockThreshold),
                    expiringBatchCount = reportDao.expiringBatchCount(todayEpochDay, expiringCutoffEpochDay),
                    expiryAlertDays = expiryAlertDays,
                    activeSupplierCount = activeSuppliers.size,
                    suppliersNetBalance = suppliersNetBalance,
                    monthlySalesNet = monthlyNetSales,
                    monthlyBasicProfit = monthlyNetSales.subtract(monthlyReferenceCost),
                    monthlyLiquidationProfit = monthlyReferenceCost.subtract(monthlyActualCost),
                    monthlyExpensesTotal = monthlyProfit.expensesTotal
                )
            }
            summary = loaded
            lastUpdatedAt = System.currentTimeMillis()
            summaryError = null
        } catch (failure: Exception) {
            summaryError = failure.message ?: "تعذر تحميل ملخص لوحة التحكم."
        }
    }

    val barcodeLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val barcode = result.contents?.trim().orEmpty()
        if (barcode.isNotEmpty()) {
            scope.launch {
                try {
                    val found = withContext(Dispatchers.IO) {
                        val item = database.itemDao().getActiveByBarcode(barcode)
                        item?.let { it to database.batchDao().totalRemainingForItem(it.itemId) }
                    }
                    if (found == null) {
                        Toast.makeText(context, "لم يتم العثور على صنف نشط بهذا الباركود.", Toast.LENGTH_SHORT).show()
                    } else {
                        scannedItem = found.first
                        scannedQuantity = found.second
                        showDetailsDialog = true
                    }
                } catch (_: Exception) {
                    Toast.makeText(context, "تعذر البحث عن الصنف. حاول مرة أخرى.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val scanAction = remember(barcodeLauncher) {
        {
            val options = ScanOptions().apply {
                setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
                setPrompt("امسح باركود الصنف")
                setBeepEnabled(false)
                setOrientationLocked(true)
            }
            barcodeLauncher.launch(options)
        }
    }
    LaunchedEffect(scanAction) {
        onScanActionReady(scanAction)
    }

    if (showDetailsDialog && scannedItem != null) {
        val item = scannedItem!!
        AlertDialog(
            onDismissRequest = { showDetailsDialog = false },
            title = { Text(item.tradeName, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("الشركة: ${item.company.ifBlank { "-" }}")
                    Text("الشكل الدوائي: ${item.dosageForm.ifBlank { "-" }}")
                    if (item.strength.isNotBlank()) Text("التركيز: ${item.strength}")
                    Text(
                        "الكمية المتبقية: $scannedQuantity علبة",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showDetailsDialog = false }) { Text("إغلاق") }
            }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("ملخص اليوم", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            TextButton(onClick = { refresh++ }) { Text("تحديث") }
        }

        summaryError?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
        }
        val data = summary
        if (data == null && summaryError == null) {
            Text("جارٍ تحميل الملخص…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (data != null) {
            val salesText = if (data.todaySalesTotal <= BigInteger.valueOf(Long.MAX_VALUE)) {
                formatCurrencyV9(data.todaySalesTotal.toLong(), currencySymbol)
            } else {
                "—"
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                DashboardMetricCardV9(
                    "مبيعات اليوم",
                    salesText,
                    Modifier.weight(1f),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    labelColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                    valueColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
                DashboardMetricCardV9(
                    "فواتير اليوم",
                    data.todayInvoiceCount.toString(),
                    Modifier.weight(1f),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    valueColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            DashboardSectionTitleV9("تنبيهات تحتاج متابعة", Icons.Outlined.Inventory2)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                DashboardMetricCardV9(
                    "نواقص المخزون",
                    data.lowStockItemCount.toString(),
                    Modifier.weight(1f),
                    onClick = { onNavigate("shortages") },
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    labelColor = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.78f),
                    valueColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
                DashboardMetricCardV9(
                    "صلاحية خلال ${data.expiryAlertDays} يوماً",
                    data.expiringBatchCount.toString(),
                    Modifier.weight(1f),
                    onClick = { onNavigate("inventory") },
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    labelColor = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.78f),
                    valueColor = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            val supplierBalanceText = if (
                data.suppliersNetBalance >= BigInteger.valueOf(Long.MIN_VALUE) &&
                data.suppliersNetBalance <= BigInteger.valueOf(Long.MAX_VALUE)
            ) {
                formatCurrencyV9(data.suppliersNetBalance.toLong(), currencySymbol)
            } else {
                "—"
            }
            DashboardSectionTitleV9("ملخص الموردين", Icons.Outlined.LocalShipping)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                DashboardMetricCardV9(
                    "الموردون النشطون",
                    data.activeSupplierCount.toString(),
                    Modifier.weight(1f),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    valueColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                DashboardMetricCardV9(
                    "صافي أرصدة الموردين",
                    supplierBalanceText,
                    Modifier.weight(1f),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    valueColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            DashboardSectionTitleV9("لمحة عامة عن الشهر الحالي", Icons.Outlined.Payments)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                DashboardMetricCardV9(
                    "صافي المبيعات",
                    formatDashboardAmountV9(data.monthlySalesNet, currencySymbol),
                    Modifier.weight(1f),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    labelColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                    valueColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
                DashboardMetricCardV9(
                    "الربح الأساسي",
                    formatDashboardAmountV9(data.monthlyBasicProfit, currencySymbol),
                    Modifier.weight(1f),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    labelColor = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.78f),
                    valueColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                DashboardMetricCardV9(
                    "أرباح التصفية",
                    formatDashboardAmountV9(data.monthlyLiquidationProfit, currencySymbol),
                    Modifier.weight(1f),
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    labelColor = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.78f),
                    valueColor = MaterialTheme.colorScheme.onTertiaryContainer
                )
                DashboardMetricCardV9(
                    "المصاريف",
                    formatCurrencyV9(data.monthlyExpensesTotal, currencySymbol),
                    Modifier.weight(1f),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    valueColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        lastUpdatedAt?.let { timestamp ->
            val formattedTime = remember(timestamp) {
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(Date(timestamp))
            }
            Text(
                "آخر تحديث: $formattedTime",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text("الوصول السريع", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Button(shape = RoundedCornerShape(12.dp), onClick = { onNavigate("suppliers") }, modifier = Modifier.weight(1f)) { Text("الموردون") }
            Button(shape = RoundedCornerShape(12.dp), onClick = { onNavigate("reports") }, modifier = Modifier.weight(1f)) { Text("التقارير") }
        }
    }
}


private fun formatDashboardAmountV9(amount: BigInteger, currencySymbol: String): String {
    return if (
        amount >= BigInteger.valueOf(Long.MIN_VALUE) &&
        amount <= BigInteger.valueOf(Long.MAX_VALUE)
    ) {
        formatCurrencyV9(amount.toLong(), currencySymbol)
    } else {
        "—"
    }
}

@Composable
private fun DashboardSectionTitleV9(title: String, icon: ImageVector) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(21.dp)
        )
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DashboardMetricCardV9(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color? = null,
    labelColor: Color? = null,
    valueColor: Color? = null
) {
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val entryProgress by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = 260),
        label = "dashboard-card-entry"
    )
    val cardShape = RoundedCornerShape(16.dp)
    val cardColor = containerColor ?: MaterialTheme.colorScheme.surface
    val contentColor = valueColor ?: MaterialTheme.colorScheme.onSurface

    Card(
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .defaultMinSize(minHeight = 88.dp)
            .graphicsLayer {
                alpha = entryProgress
                translationY = (1f - entryProgress) * 10.dp.toPx()
            }
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                shape = cardShape
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = cardShape,
        colors = CardDefaults.cardColors(containerColor = cardColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = labelColor ?: MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    value,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = contentColor
                )
            }
        }
    }
}
