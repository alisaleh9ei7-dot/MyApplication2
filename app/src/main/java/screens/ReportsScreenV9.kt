package com.example.myapplication.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.myapplication.core.PharmacyPdfHeaderV9
import com.example.myapplication.utils.ExpiryDatePolicy
import com.example.myapplication.data.v9.dao.BatchExpiryReportRowV9
import com.example.myapplication.data.v9.dao.ItemMovementReportRowV9
import com.example.myapplication.data.v9.dao.MonthlySummaryReportV9
import com.example.myapplication.data.v9.dao.MonthlyProfitReportV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.YearMonth
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger

data class V9ReportsData(
    val expiring: List<BatchExpiryReportRowV9>,
    val expired: List<BatchExpiryReportRowV9>,
    val expiryAlertDays: Long,
    val todayEpochDay: Long
)

suspend fun loadV9ReportsData(database: PharmacyDatabaseV9): V9ReportsData {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val expiryDays = database.settingDao().getValue("expiry_alert_days")
        ?.toLongOrNull()?.coerceIn(1L, 365L) ?: 90L
    val from = today.atStartOfDay(zone).toInstant().toEpochMilli()
    val to = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val dao = database.reportDao()
    return V9ReportsData(
        expiring = dao.expiringBatchRows(today.toEpochDay(), today.plusDays(expiryDays).toEpochDay()),
        expired = dao.expiredBatchRows(today.toEpochDay()),
        expiryAlertDays = expiryDays,
        todayEpochDay = today.toEpochDay()
    )
}

val V9_REPORT_TITLES = listOf(
    "قرب الانتهاء",
    "المنتهية",
    "حركة الأصناف",
    "الملخص الشهري والأرباح",
    "الأكثر مبيعاً"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsScreenV9(
    database: PharmacyDatabaseV9,
    selectedTab: Int = 0,
    refreshRequest: Int = 0
) {
    val context = LocalContext.current
    val settings by database.settingDao().observeAll().collectAsState(initial = emptyList())
    val currencySymbol = remember(settings) { currencySymbolFromSettingsV9(settings) }
    val pharmacyPdfHeader = remember(settings) {
        PharmacyPdfHeaderV9(
            name = settings.firstOrNull { it.key == "pharmacy_name" }?.value.orEmpty(),
            phone = settings.firstOrNull { it.key == "pharmacy_phone" }?.value.orEmpty(),
            address = settings.firstOrNull { it.key == "pharmacy_address" }?.value.orEmpty()
        )
    }
    var selectedMovementMonthText by rememberSaveable {
        mutableStateOf(YearMonth.now(ZoneId.systemDefault()).toString())
    }
    val selectedMovementMonth = remember(selectedMovementMonthText) {
        runCatching { YearMonth.parse(selectedMovementMonthText) }.getOrElse { YearMonth.now() }
    }
    var movementRows by remember { mutableStateOf<List<ItemMovementReportRowV9>>(emptyList()) }
    var movementLoading by remember { mutableStateOf(false) }
    var movementError by remember { mutableStateOf<String?>(null) }
    var movementMessage by remember { mutableStateOf<String?>(null) }
    var movementSortBySales by rememberSaveable { mutableStateOf(false) }
    var selectedTopSellingMonthText by rememberSaveable {
        mutableStateOf(YearMonth.now(ZoneId.systemDefault()).toString())
    }
    val selectedTopSellingMonth = remember(selectedTopSellingMonthText) {
        runCatching { YearMonth.parse(selectedTopSellingMonthText) }
            .getOrElse { YearMonth.now(ZoneId.systemDefault()) }
    }
    var topSellingRows by remember { mutableStateOf<List<ItemMovementReportRowV9>>(emptyList()) }
    var topSellingLoading by remember { mutableStateOf(false) }
    var topSellingError by remember { mutableStateOf<String?>(null) }
    var selectedMonthlyReportMonthText by rememberSaveable { mutableStateOf(YearMonth.now(ZoneId.systemDefault()).toString()) }
    val selectedMonthlyReportMonth = remember(selectedMonthlyReportMonthText) {
        runCatching { YearMonth.parse(selectedMonthlyReportMonthText) }
            .getOrElse { YearMonth.now(ZoneId.systemDefault()) }
    }
    var monthlySummary by remember { mutableStateOf<MonthlySummaryReportV9?>(null) }
    var monthlyProfit by remember { mutableStateOf<MonthlyProfitReportV9?>(null) }
    var monthlyReportLoading by remember { mutableStateOf(false) }
    var monthlyReportError by remember { mutableStateOf<String?>(null) }
    var data by remember { mutableStateOf<V9ReportsData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(database, refreshRequest) {
        try {
            data = loadV9ReportsData(database)
            error = null
        } catch (failure: Exception) {
            error = failure.message ?: "تعذر تحميل تقارير V9."
        }
    }

    LaunchedEffect(database, selectedMonthlyReportMonthText, refreshRequest) {
        monthlyReportLoading = true
        try {
            val zone = ZoneId.systemDefault()
            val from = selectedMonthlyReportMonth.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val to = selectedMonthlyReportMonth.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            monthlySummary = database.reportDao().monthlySummary(from, to)
            monthlyProfit = database.reportDao().monthlyProfitSummary(from, to)
            monthlyReportError = null
        } catch (failure: Exception) {
            monthlyReportError = failure.message ?: "تعذر تحميل الملخص الشهري والأرباح."
        } finally {
            monthlyReportLoading = false
        }
    }

    LaunchedEffect(database, selectedMovementMonthText, refreshRequest) {
        movementLoading = true
        try {
            val zone = ZoneId.systemDefault()
            val from = selectedMovementMonth.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val to = selectedMovementMonth.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            movementRows = database.reportDao().itemMovementRows(from, to)
            movementError = null
        } catch (failure: Exception) {
            movementError = failure.message ?: "تعذر تحميل تقرير حركة الأصناف."
        } finally {
            movementLoading = false
        }
    }

    LaunchedEffect(database, selectedTopSellingMonthText, refreshRequest) {
        topSellingLoading = true
        try {
            val zone = ZoneId.systemDefault()
            val from = selectedTopSellingMonth.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val to = selectedTopSellingMonth.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            topSellingRows = database.reportDao().itemMovementRows(from, to)
                .filter { it.quantity > 0L }
                .sortedWith(
                    compareByDescending<ItemMovementReportRowV9> { it.quantity }
                        .thenBy { it.tradeName.lowercase() }
                        .thenBy { it.itemId }
                )
            topSellingError = null
        } catch (failure: Exception) {
            topSellingError = failure.message ?: "تعذر تحميل تقرير الأكثر مبيعاً."
        } finally {
            topSellingLoading = false
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val report = data
        if (report == null && error == null) {
            androidx.compose.material3.CircularProgressIndicator()
        } else if (report != null) {
            when (selectedTab) {
                0 -> ExpiryReportV9(report.expiring, report.todayEpochDay, report.expiryAlertDays)
                1 -> ExpiredReportV9(report.expired)
                2 -> ItemMovementReportV9(
                    rows = movementRows,
                    month = selectedMovementMonth,
                    loading = movementLoading,
                    error = movementError,
                    message = movementMessage,
                    sortBySales = movementSortBySales,
                    currencySymbol = currencySymbol,
                    onPreviousMonth = {
                        selectedMovementMonthText = selectedMovementMonth.minusMonths(1).toString()
                        movementMessage = null
                    },
                    onNextMonth = {
                        selectedMovementMonthText = selectedMovementMonth.plusMonths(1).toString()
                        movementMessage = null
                    },
                    onCurrentMonth = {
                        selectedMovementMonthText = YearMonth.now(ZoneId.systemDefault()).toString()
                        movementMessage = null
                    },
                    onToggleSort = { movementSortBySales = !movementSortBySales },
                    onSharePdf = {
                        try {
                            shareItemMovementReportPdfV9(
                                context, movementRows, selectedMovementMonth, pharmacyPdfHeader, currencySymbol, movementSortBySales
                            )
                            movementMessage = "تم تجهيز تقرير حركة الأصناف PDF للمشاركة."
                        } catch (failure: Exception) {
                            movementMessage = failure.message ?: "تعذر إنشاء ملف التقرير PDF."
                        }
                    }
                )
                3 -> MonthlySummaryAndProfitReportV9(
                    month = selectedMonthlyReportMonth,
                    summary = monthlySummary,
                    profit = monthlyProfit,
                    loading = monthlyReportLoading,
                    error = monthlyReportError,
                    currencySymbol = currencySymbol,
                    onPreviousMonth = { selectedMonthlyReportMonthText = selectedMonthlyReportMonth.minusMonths(1).toString() },
                    onNextMonth = { selectedMonthlyReportMonthText = selectedMonthlyReportMonth.plusMonths(1).toString() },
                    onCurrentMonth = { selectedMonthlyReportMonthText = YearMonth.now(ZoneId.systemDefault()).toString() }
                )
                4 -> TopSellingItemsReportV9(
                    rows = topSellingRows,
                    month = selectedTopSellingMonth,
                    loading = topSellingLoading,
                    error = topSellingError,
                    onPreviousMonth = {
                        selectedTopSellingMonthText = selectedTopSellingMonth.minusMonths(1).toString()
                    },
                    onNextMonth = {
                        selectedTopSellingMonthText = selectedTopSellingMonth.plusMonths(1).toString()
                    },
                    onCurrentMonth = {
                        selectedTopSellingMonthText = YearMonth.now(ZoneId.systemDefault()).toString()
                    }
                )
            }
        }
    }
}

@Composable
private fun MonthlySummaryAndProfitReportV9(
    month: YearMonth,
    summary: MonthlySummaryReportV9?,
    profit: MonthlyProfitReportV9?,
    loading: Boolean,
    error: String?,
    currencySymbol: String,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onCurrentMonth: () -> Unit
) {
    fun money(value: BigInteger): String =
        if (value >= BigInteger.valueOf(Long.MIN_VALUE) && value <= BigInteger.valueOf(Long.MAX_VALUE)) {
            formatCurrencyV9(value.toLong(), currencySymbol)
        } else "—"

    val purchaseTotal = remember(summary) {
        summary?.let { BigInteger.valueOf(it.purchasesTotal).add(BigInteger.valueOf(it.correctionDelta)) } ?: BigInteger.ZERO
    }
    val netSales = remember(profit) {
        profit?.let { BigInteger.valueOf(it.salesTotal).subtract(BigInteger.valueOf(it.cancellationsTotal)) } ?: BigInteger.ZERO
    }
    val referenceCost = BigInteger.valueOf(profit?.referenceCostOfSales ?: 0L)
    val actualCost = BigInteger.valueOf(profit?.actualCostOfSales ?: 0L)
    val basicProfit = netSales.subtract(referenceCost)
    val promotionEffect = referenceCost.subtract(actualCost)
    val finalProfit = netSales.subtract(actualCost)

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(shape = RoundedCornerShape(12.dp), onClick = onPreviousMonth) { Text("الشهر السابق") }
            Text(month.toString(), fontWeight = FontWeight.Bold)
            TextButton(shape = RoundedCornerShape(12.dp), onClick = onNextMonth) { Text("الشهر التالي") }
        }
        TextButton(shape = RoundedCornerShape(12.dp), onClick = onCurrentMonth) { Text("هذا الشهر", style = MaterialTheme.typography.labelLarge) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (loading) {
            androidx.compose.material3.CircularProgressIndicator()
        } else if (summary != null && profit != null && error == null) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                item {
                    ReportCardV9 {
                        Text("الملخص الشهري", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("المبيعات", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(money(BigInteger.valueOf(summary.salesTotal)), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text("عدد فواتير المبيعات: ${summary.salesCount}", style = MaterialTheme.typography.bodySmall)
                        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("المشتريات بعد التصحيحات", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(money(purchaseTotal), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("فواتير الشراء: ${summary.purchasesCount}")
                        Text("أثر التصحيحات: ${formatCurrencyV9(summary.correctionDelta, currencySymbol)}")
                        Text("عدد التصحيحات المؤكدة: ${summary.correctionCount}", style = MaterialTheme.typography.bodySmall)
                        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("المصاريف", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(money(BigInteger.valueOf(summary.expensesTotal)), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("عدد المصاريف: ${summary.expensesCount}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                item {
                    ReportCardV9 {
                        Text("الأرباح الشهرية", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("صافي المبيعات: ${money(netSales)}")
                        Text("الربح النهائي", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(money(finalProfit), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("تفاصيل حساب الربح", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text("المبيعات المؤكدة: ${money(BigInteger.valueOf(profit.salesTotal))}")
                        Text("عدد الفواتير: ${profit.salesCount}", style = MaterialTheme.typography.bodySmall)
                        Text("إلغاءات الفواتير: ${money(BigInteger.valueOf(profit.cancellationsTotal))}")
                        Text("عدد الإلغاءات: ${profit.cancellationCount}", style = MaterialTheme.typography.bodySmall)
                        Text("تكلفة المبيعات المرجعية: ${money(referenceCost)}")
                        Text("الربح الأساسي: ${money(basicProfit)}", fontWeight = FontWeight.SemiBold)
                        Text("أثر العرض المحقق: ${money(promotionEffect)}")
                        Text("التكلفة الفعلية للمبيعات: ${money(actualCost)}")
                        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text("بنود مستقلة", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text("خسائر الشطب بالتكلفة الفعلية: ${money(BigInteger.valueOf(profit.writeOffLoss))}")
                        Text("المصاريف: ${money(BigInteger.valueOf(profit.expensesTotal))}")
                        Text("لا تُخصم خسائر الشطب أو المصاريف مرة ثانية من الربح النهائي.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthlySummaryReportV9Screen(
    month: YearMonth,
    summary: MonthlySummaryReportV9?,
    loading: Boolean,
    error: String?,
    currencySymbol: String,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onCurrentMonth: () -> Unit
) {
    val purchaseTotal = remember(summary) {
        summary?.let { BigInteger.valueOf(it.purchasesTotal).add(BigInteger.valueOf(it.correctionDelta)) } ?: BigInteger.ZERO
    }
    fun money(value: BigInteger): String =
        if (value >= BigInteger.valueOf(Long.MIN_VALUE) && value <= BigInteger.valueOf(Long.MAX_VALUE)) formatCurrencyV9(value.toLong(), currencySymbol) else "—"
    var showSummaryDetails by rememberSaveable { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(shape = RoundedCornerShape(12.dp), onClick = onPreviousMonth) { Text("الشهر السابق") }
            Text(month.toString(), fontWeight = FontWeight.Bold)
            TextButton(shape = RoundedCornerShape(12.dp), onClick = onNextMonth) { Text("الشهر التالي") }
        }
        TextButton(shape = RoundedCornerShape(12.dp), onClick = onCurrentMonth) { Text("هذا الشهر", style = MaterialTheme.typography.labelLarge) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (loading) { androidx.compose.material3.CircularProgressIndicator() }
        else if (summary != null && error == null) {
            ReportDetailsToggleV9(
                expanded = showSummaryDetails,
                onToggle = { showSummaryDetails = !showSummaryDetails },
                label = "تفاصيل الملخص الشهري"
            )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                item { ReportCardV9 {
                    Text("المبيعات", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        money(BigInteger.valueOf(summary.salesTotal)),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    AnimatedVisibility(visible = showSummaryDetails, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        Text("عدد الفواتير: ${summary.salesCount}", style = MaterialTheme.typography.bodySmall)
                    }
                } }
                item { ReportCardV9 {
                    Text("المشتريات بعد التصحيحات", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        money(purchaseTotal),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    AnimatedVisibility(visible = showSummaryDetails, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("فواتير الشراء: ${summary.purchasesCount}", style = MaterialTheme.typography.bodySmall)
                            Text("أثر التصحيحات: ${formatCurrencyV9(summary.correctionDelta, currencySymbol)}", style = MaterialTheme.typography.bodySmall)
                            Text("عدد التصحيحات المؤكدة: ${summary.correctionCount}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                } }
                item { ReportCardV9 {
                    Text("المصاريف", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        money(BigInteger.valueOf(summary.expensesTotal)),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    AnimatedVisibility(visible = showSummaryDetails, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        Text("عدد المصاريف: ${summary.expensesCount}", style = MaterialTheme.typography.bodySmall)
                    }
                } }
            }
        }
    }
}

@Composable
private fun MonthlyProfitReportV9Screen(
    month:YearMonth, summary:MonthlyProfitReportV9?, loading:Boolean, error:String?,
    currencySymbol:String, onPreviousMonth:()->Unit, onNextMonth:()->Unit, onCurrentMonth:()->Unit
) {
    val netSales=remember(summary){summary?.let{BigInteger.valueOf(it.salesTotal).subtract(BigInteger.valueOf(it.cancellationsTotal))}?:BigInteger.ZERO}
    val reference=BigInteger.valueOf(summary?.referenceCostOfSales?:0L)
    val actual=BigInteger.valueOf(summary?.actualCostOfSales?:0L)
    val basic=netSales.subtract(reference)
    val promotion=reference.subtract(actual)
    val finalProfit=netSales.subtract(actual)
    fun money(v:BigInteger)=if(v>=BigInteger.valueOf(Long.MIN_VALUE)&&v<=BigInteger.valueOf(Long.MAX_VALUE))formatCurrencyV9(v.toLong(),currencySymbol) else "—"
    var showProfitDetails by rememberSaveable { mutableStateOf(false) }
    Column(modifier=Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(5.dp)){
        Row(modifier=Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            TextButton(shape = RoundedCornerShape(12.dp), onClick=onPreviousMonth){Text("الشهر السابق")}
            Text(month.toString(),fontWeight=FontWeight.Bold)
            TextButton(shape = RoundedCornerShape(12.dp), onClick=onNextMonth){Text("الشهر التالي")}
        }
        TextButton(shape = RoundedCornerShape(12.dp), onClick=onCurrentMonth){Text("هذا الشهر", style = MaterialTheme.typography.labelLarge)}
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        if(loading) androidx.compose.material3.CircularProgressIndicator()
        else if(summary!=null&&error==null) {
            ReportDetailsToggleV9(
                expanded = showProfitDetails,
                onToggle = { showProfitDetails = !showProfitDetails },
                label = "تفاصيل حساب الربح"
            )
            LazyColumn(verticalArrangement=Arrangement.spacedBy(5.dp)){
                item{ReportCardV9{
                    Text("حساب الربح الشهري",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                    Text(
                        "صافي المبيعات: ${money(netSales)}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        "الربح النهائي: ${money(finalProfit)}",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    AnimatedVisibility(visible = showProfitDetails, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("المبيعات المؤكدة: ${money(BigInteger.valueOf(summary.salesTotal))}")
                            Text("عدد الفواتير: ${summary.salesCount}",style=MaterialTheme.typography.bodySmall)
                            Text("إلغاءات الفواتير: ${money(BigInteger.valueOf(summary.cancellationsTotal))}")
                            Text("عدد الإلغاءات: ${summary.cancellationCount}",style=MaterialTheme.typography.bodySmall)
                            Text("تكلفة المبيعات المرجعية: ${money(reference)}")
                            Text("الربح الأساسي: ${money(basic)}",fontWeight=FontWeight.SemiBold)
                            Text("أثر العرض المحقق: ${money(promotion)}")
                            Text("التكلفة الفعلية للمبيعات: ${money(actual)}")
                        }
                    }
                }}
                item {
                    AnimatedVisibility(visible = showProfitDetails, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        ReportCardV9 {
                            Text("بنود مستقلة",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                            Text("خسائر الشطب بالتكلفة الفعلية: ${money(BigInteger.valueOf(summary.writeOffLoss))}")
                            Text("المصاريف: ${money(BigInteger.valueOf(summary.expensesTotal))}")
                            Text("لا تُخصم خسائر الشطب أو المصاريف مرة ثانية من الربح النهائي.")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportDetailsToggleV9(
    expanded: Boolean,
    onToggle: () -> Unit,
    label: String
) {
    TextButton(shape = RoundedCornerShape(12.dp), onClick = onToggle, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(if (expanded) "إخفاء $label" else "إظهار $label")
            androidx.compose.material3.Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null
            )
        }
    }
}

@Composable
private fun TopSellingItemsReportV9(
    rows: List<ItemMovementReportRowV9>,
    month: YearMonth,
    loading: Boolean,
    error: String?,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onCurrentMonth: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(shape = RoundedCornerShape(12.dp), onClick = onPreviousMonth) { Text("الشهر السابق") }
            Text(month.toString(), fontWeight = FontWeight.Bold)
            TextButton(shape = RoundedCornerShape(12.dp), onClick = onNextMonth) { Text("الشهر التالي") }
        }
        TextButton(shape = RoundedCornerShape(12.dp), onClick = onCurrentMonth) { Text("هذا الشهر", style = MaterialTheme.typography.labelLarge) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (loading) {
            androidx.compose.material3.CircularProgressIndicator()
        } else if (error == null && rows.isEmpty()) {
            Text("لا توجد أصناف حققت مبيعاً خلال هذا الشهر.")
        } else if (error == null) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                item {
                    Text("عدد الأصناف التي حققت مبيعاً: ${rows.size}", fontWeight = FontWeight.Bold)
                }
                itemsIndexed(rows, key = { _, row -> row.itemId }) { index, row ->
                    ReportCardV9 {
                        Text(row.tradeName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        val details = listOf(row.strength, row.company)
                            .filter { it.isNotBlank() }.joinToString(" • ")
                        if (details.isNotBlank()) {
                            Text(details, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("الترتيب: ${index + 1}")
                            Text("الكمية المباعة: ${row.quantity} علبة", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InventoryReportV9(rows: List<CurrentInventoryReportRowV9>) {
    if (rows.isEmpty()) {
        Text("لا توجد أصناف في المخزون.")
    } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            item { Text("عدد الأصناف: ${rows.size}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(rows, key = { it.itemId }) { row ->
                ReportCardV9 {
                    Text(row.tradeName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val details = listOf(row.strength, row.company).filter { it.isNotBlank() }.joinToString(" • ")
                    if (details.isNotBlank()) Text(details, style = MaterialTheme.typography.bodySmall)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("الرصيد: ${row.qtyRemaining} علبة")
                        Text("الدفعات: ${row.batchCount}")
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpiryReportV9(
    rows: List<BatchExpiryReportRowV9>,
    todayEpochDay: Long,
    expiryAlertDays: Long
) {
    Text("الفترة: ${expiryAlertDays} يوماً", color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (rows.isEmpty()) {
        Text("لا توجد دفعات ضمن فترة تنبيه الصلاحية.")
    } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(rows, key = { it.batchId }) { row ->
                val expiry = ExpiryDatePolicy.formatEpochDay(row.expiryDate)
                val daysLeft = row.expiryDate - todayEpochDay
                ReportCardV9 {
                    Text(row.tradeName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("الدفعة #${row.batchId} • ${row.qtyRemaining} علبة")
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("الصلاحية: $expiry")
                        Text("متبقي $daysLeft يوم", color = if (daysLeft <= 7L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpiredReportV9(rows: List<BatchExpiryReportRowV9>) {
    if (rows.isEmpty()) {
        Text("لا توجد دفعات منتهية الصلاحية ولديها رصيد متبقٍ.")
    } else {
        Text("عدد الدفعات المنتهية: ${rows.size}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(rows, key = { it.batchId }) { row ->
                ReportCardV9 {
                    Text(row.tradeName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (row.strength.isNotBlank()) {
                        Text(row.strength, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("الدفعة #${row.batchId} • المتبقي: ${row.qtyRemaining} علبة")
                    Text(
                        "انتهت الصلاحية: ${ExpiryDatePolicy.formatEpochDay(row.expiryDate)}",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun TodaySalesReportV9(rows: List<TodaySalesReportRowV9>, currencySymbol: String) {
    val total = rows.fold(java.math.BigInteger.ZERO) { acc, row -> acc.add(java.math.BigInteger.valueOf(row.netTotal)) }
    Text("الفواتير: ${rows.size} • إجمالي المبيعات: ${if (total <= java.math.BigInteger.valueOf(Long.MAX_VALUE)) formatCurrencyV9(total.toLong(), currencySymbol) else "—"}", fontWeight = FontWeight.Bold)
    if (rows.isEmpty()) {
        Text("لا توجد مبيعات مؤكدة اليوم.")
    } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(rows, key = { it.saleId }) { row ->
                ReportCardV9 {
                    Text(row.displayNo, fontWeight = FontWeight.Bold)
                    Text(row.customerName ?: "زبون نقدي", style = MaterialTheme.typography.bodySmall)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(row.confirmedAt)))
                        Text(formatCurrencyV9(row.netTotal, currencySymbol), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportCardV9(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            content()
        }
    }
}


@Composable
private fun ItemMovementReportV9(
    rows: List<ItemMovementReportRowV9>,
    month: YearMonth,
    loading: Boolean,
    error: String?,
    message: String?,
    sortBySales: Boolean,
    currencySymbol: String,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onCurrentMonth: () -> Unit,
    onToggleSort: () -> Unit,
    onSharePdf: () -> Unit
) {
    val sortedRows = remember(rows, sortBySales) {
        if (sortBySales) {
            rows.sortedWith(
                compareByDescending<ItemMovementReportRowV9> { it.sales }
                    .thenByDescending { it.quantity }
                    .thenBy { it.tradeName.lowercase() }
            )
        } else {
            rows.sortedWith(
                compareByDescending<ItemMovementReportRowV9> { it.quantity }
                    .thenByDescending { it.sales }
                    .thenBy { it.tradeName.lowercase() }
            )
        }
    }
    val totalSales = remember(rows) {
        rows.fold(BigInteger.ZERO) { total, row -> total.add(BigInteger.valueOf(row.sales)) }
    }
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(shape = RoundedCornerShape(12.dp), onClick = onPreviousMonth) { Text("الشهر السابق") }
            Text(month.toString(), fontWeight = FontWeight.Bold)
            TextButton(shape = RoundedCornerShape(12.dp), onClick = onNextMonth) { Text("الشهر التالي") }
        }
        TextButton(shape = RoundedCornerShape(12.dp), onClick = onCurrentMonth) { Text("هذا الشهر", style = MaterialTheme.typography.labelLarge) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(shape = RoundedCornerShape(12.dp), onClick = onToggleSort) {
                Text(if (sortBySales) "الترتيب: المبيعات" else "الترتيب: الكمية")
            }
            TextButton(shape = RoundedCornerShape(12.dp), enabled = rows.isNotEmpty() && !loading, onClick = onSharePdf) {
                Text("مشاركة PDF")
            }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (loading) {
            androidx.compose.material3.CircularProgressIndicator()
        } else if (error == null && sortedRows.isEmpty()) {
            Text("لا توجد مبيعات مؤكدة خلال هذا الشهر.")
        } else if (error == null) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                item {
                    val totalText = if (totalSales <= BigInteger.valueOf(Long.MAX_VALUE)) {
                        formatCurrencyV9(totalSales.toLong(), currencySymbol)
                    } else "—"
                    Text(
                        "عدد الأصناف: ${sortedRows.size} • إجمالي المبيعات: $totalText",
                        fontWeight = FontWeight.Bold
                    )
                }
                items(sortedRows, key = { it.itemId }) { row ->
                    ReportCardV9 {
                        Text(row.tradeName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        val details = listOf(row.strength, row.company)
                            .filter { it.isNotBlank() }.joinToString(" • ")
                        if (details.isNotBlank()) {
                            Text(details, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("الكمية: ${row.quantity} علبة")
                            Text("الدفعات: ${row.batchCount}")
                        }
                        Text("المبيعات: ${formatCurrencyV9(row.sales, currencySymbol)}", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

private fun shareItemMovementReportPdfV9(
    context: Context,
    rows: List<ItemMovementReportRowV9>,
    month: YearMonth,
    pharmacyHeader: PharmacyPdfHeaderV9,
    currencySymbol: String,
    sortBySales: Boolean
) {
    require(rows.isNotEmpty()) { "لا توجد بيانات لتصديرها." }
    val sortedRows = if (sortBySales) {
        rows.sortedWith(
            compareByDescending<ItemMovementReportRowV9> { it.sales }
                .thenByDescending { it.quantity }
                .thenBy { it.tradeName.lowercase() }
        )
    } else {
        rows.sortedWith(
            compareByDescending<ItemMovementReportRowV9> { it.quantity }
                .thenByDescending { it.sales }
                .thenBy { it.tradeName.lowercase() }
        )
    }
    val totalSales = rows.fold(BigInteger.ZERO) { total, row ->
        total.add(BigInteger.valueOf(row.sales))
    }
    val totalSalesText = if (totalSales <= BigInteger.valueOf(Long.MAX_VALUE)) {
        formatCurrencyV9(totalSales.toLong(), currencySymbol)
    } else "—"
    val document = PdfDocument()
    val pageWidth = 595
    val pageHeight = 842
    val margin = 38f
    val contentWidth = (pageWidth - margin * 2).toInt()
    val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f
        color = android.graphics.Color.BLACK
    }
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 20f
        color = android.graphics.Color.BLACK
        isFakeBoldText = true
    }
    val headingPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 14f
        color = android.graphics.Color.BLACK
        isFakeBoldText = true
    }
    var pageNumber = 0
    var page: PdfDocument.Page? = null
    var y = 0f

    fun layoutFor(text: String, paint: TextPaint): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_OPPOSITE)
            .setTextDirection(TextDirectionHeuristics.RTL)
            .setIncludePad(false)
            .build()

    fun drawText(text: String, paint: TextPaint) {
        val layout = layoutFor(text, paint)
        val activePage = page ?: error("صفحة PDF غير جاهزة.")
        activePage.canvas.save()
        activePage.canvas.translate(margin, y)
        layout.draw(activePage.canvas)
        activePage.canvas.restore()
        y += layout.height
    }

    fun startPage() {
        pageNumber += 1
        val info = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
        page = document.startPage(info)
        y = 34f
        pharmacyHeader.displayLines().forEach { drawText(it, bodyPaint) }
        if (pharmacyHeader.displayLines().isNotEmpty()) y += 6f
        drawText("تقرير حركة الأصناف", titlePaint)
        drawText("الشهر: $month", bodyPaint)
        drawText("الصفحة: $pageNumber", bodyPaint)
        if (pageNumber == 1) {
            drawText("عدد الأصناف: ${rows.size}", bodyPaint)
            drawText("إجمالي المبيعات: $totalSalesText", headingPaint)
        }
        y += 12f
    }

    try {
        startPage()
        sortedRows.forEachIndexed { index, row ->
            val details = listOf(row.strength, row.company)
                .filter { it.isNotBlank() }.joinToString(" • ")
            val block = buildString {
                append("${index + 1}. ${row.tradeName}")
                if (details.isNotBlank()) append("\n$details")
                append("\nالكمية المباعة: ${row.quantity} علبة")
                append("\nإجمالي المبيعات: ${formatCurrencyV9(row.sales, currencySymbol)}")
                append("\nعدد الدفعات المباعة: ${row.batchCount}")
            }
            val blockLayout = layoutFor(block, bodyPaint)
            if (y + blockLayout.height + 16f > pageHeight - margin) {
                document.finishPage(page ?: error("صفحة PDF غير جاهزة."))
                startPage()
            }
            drawText(block, bodyPaint)
            y += 16f
        }
        document.finishPage(page ?: error("صفحة PDF غير جاهزة."))

        val file = File(context.cacheDir, "ItemMovementV9_$month.pdf")
        FileOutputStream(file).use { output -> document.writeTo(output) }
        val uri = FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", file
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(sendIntent, "مشاركة تقرير حركة الأصناف"))
    } finally {
        document.close()
    }
}
