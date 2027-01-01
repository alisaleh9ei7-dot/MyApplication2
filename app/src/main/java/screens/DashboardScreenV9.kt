package com.example.myapplication.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Inventory2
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
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.core.dayRangeContaining
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ItemEntity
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
    val monthlySalesNet: BigInteger,
    val monthlyBasicProfit: BigInteger,
    val monthlyLiquidationProfit: BigInteger,
    val monthlyExpensesTotal: Long,
    val monthlyDailySales: List<BigInteger>
)

@Composable
fun DashboardScreenV9(
    database: PharmacyDatabaseV9,
    onNavigate: (String) -> Unit,
    onScanActionReady: ((() -> Unit) -> Unit)
) {
    val context = LocalContext.current
    val showSummaryCards = rememberSummaryCardsVisibilityV9()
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
                val monthSalesRows = reportDao.confirmedSalesRowsByConfirmationDate(monthStart, nextMonthStart)
                val dailySales = MutableList(currentMonth.lengthOfMonth()) { BigInteger.ZERO }
                monthSalesRows.forEach { invoice ->
                    val localDate = Instant.ofEpochMilli(invoice.confirmedAt).atZone(zoneId).toLocalDate()
                    val dayIndex = localDate.dayOfMonth - 1
                    if (dayIndex in dailySales.indices) {
                        dailySales[dayIndex] = dailySales[dayIndex].add(BigInteger.valueOf(invoice.netTotal))
                    }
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
                    monthlySalesNet = monthlyNetSales,
                    monthlyBasicProfit = monthlyNetSales.subtract(monthlyReferenceCost),
                    monthlyLiquidationProfit = monthlyReferenceCost.subtract(monthlyActualCost),
                    monthlyExpensesTotal = monthlyProfit.expensesTotal,
                    monthlyDailySales = dailySales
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
            Text("ملخص اليوم والشهر الحالي", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            OutlinedButton(
                onClick = { refresh++ },
                shape = RoundedCornerShape(12.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) { Text("تحديث") }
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
            if (showSummaryCards) {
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
            DashboardSalesChartV9(data.monthlyDailySales, currencySymbol)

            if (showSummaryCards) {
            DashboardSectionTitleV9("تنبيهات تحتاج متابعة", Icons.Outlined.Inventory2)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                DashboardMetricCardV9(
                    "نواقص المخزون",
                    data.lowStockItemCount.toString(),
                    Modifier.weight(1f),
                    onClick = { onNavigate("shortages") },
                    compact = true,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    labelColor = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.78f),
                    valueColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
                DashboardMetricCardV9(
                    "صلاحية خلال ${data.expiryAlertDays} يوماً",
                    data.expiringBatchCount.toString(),
                    Modifier.weight(1f),
                    onClick = { onNavigate("inventory") },
                    compact = true,
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    labelColor = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.78f),
                    valueColor = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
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

    }
}



@Composable
private fun DashboardSalesChartV9(values: List<BigInteger>, currencySymbol: String) {
    var selectedDay by remember(values.size) {
        mutableIntStateOf(values.indexOfLast { it > BigInteger.ZERO }.coerceAtLeast(0))
    }
    val selectedAmount = values.getOrNull(selectedDay) ?: BigInteger.ZERO
    val maxAmount = values.maxOrNull() ?: BigInteger.ZERO
    val dayCount = values.size
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val lineColor = MaterialTheme.colorScheme.primary
    val pointColor = MaterialTheme.colorScheme.tertiary

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text("المبيعات اليومية – الشهر الحالي", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "اليوم ${selectedDay + 1}: ${formatDashboardAmountV9(selectedAmount, currencySymbol)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            Canvas(
                modifier = Modifier.fillMaxWidth().height(150.dp)
                    .pointerInput(values) {
                        detectTapGestures { tap ->
                            if (dayCount > 1) {
                                val sidePadding = 12.dp.toPx()
                                val usableWidth = (size.width - sidePadding * 2).coerceAtLeast(1f)
                                val fraction = ((tap.x - sidePadding) / usableWidth).coerceIn(0f, 1f)
                                selectedDay = (fraction * (dayCount - 1)).toInt().coerceIn(0, dayCount - 1)
                            }
                        }
                    }
            ) {
                val left = 12.dp.toPx()
                val right = size.width - 12.dp.toPx()
                val top = 10.dp.toPx()
                val bottom = size.height - 10.dp.toPx()
                val chartHeight = (bottom - top).coerceAtLeast(1f)
                val chartWidth = (right - left).coerceAtLeast(1f)
                val maxValue = maxAmount.toDouble().takeIf { it > 0.0 } ?: 1.0
                for (line in 0..3) {
                    val y = top + chartHeight * line / 3f
                    drawLine(gridColor, Offset(left, y), Offset(right, y), strokeWidth = 1.dp.toPx())
                }
                val points = values.mapIndexed { index, amount ->
                    val x = if (dayCount <= 1) left else left + chartWidth * index / (dayCount - 1)
                    val ratio = (amount.toDouble() / maxValue).coerceIn(0.0, 1.0).toFloat()
                    Offset(x, bottom - chartHeight * ratio)
                }
                points.zipWithNext().forEach { (start, end) ->
                    drawLine(lineColor, start, end, strokeWidth = 2.5.dp.toPx())
                }
                points.forEachIndexed { index, point ->
                    drawCircle(
                        color = if (index == selectedDay) pointColor else lineColor,
                        radius = if (index == selectedDay) 5.dp.toPx() else 2.5.dp.toPx(),
                        center = point
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val labels = listOf(1, ((dayCount - 1) / 3 + 1), ((dayCount - 1) * 2 / 3 + 1), dayCount).distinct()
                labels.forEach { day ->
                    Text(day.toString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text("اضغط على المخطط لعرض مبيعات أي يوم.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    valueColor: Color? = null,
    compact: Boolean = false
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
        modifier = modifier
            .defaultMinSize(minHeight = if (compact) 64.dp else 88.dp)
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
            modifier = Modifier.fillMaxWidth().padding(if (compact) 6.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 5.dp)
            ) {
                Text(
                    label,
                    style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                    color = labelColor ?: MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    value,
                    style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = contentColor
                )
            }
        }
    }
}
