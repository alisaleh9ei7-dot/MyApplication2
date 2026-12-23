package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.core.Money
import com.example.myapplication.data.v9.dao.CurrentInventoryReportRowV9
import com.example.myapplication.data.v9.dao.BatchExpiryReportRowV9
import com.example.myapplication.data.v9.dao.TodaySalesReportRowV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class V9ReportsData(
    val inventory: List<CurrentInventoryReportRowV9>,
    val expiring: List<BatchExpiryReportRowV9>,
    val expired: List<BatchExpiryReportRowV9>,
    val todaySales: List<TodaySalesReportRowV9>,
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
        inventory = dao.currentInventoryRows(),
        expiring = dao.expiringBatchRows(today.toEpochDay(), today.plusDays(expiryDays).toEpochDay()),
        expired = dao.expiredBatchRows(today.toEpochDay()),
        todaySales = dao.todaySalesRows(from, to),
        expiryAlertDays = expiryDays,
        todayEpochDay = today.toEpochDay()
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsScreenV9(database: PharmacyDatabaseV9) {
    val currencySymbol = rememberCurrencySymbolV9(database)
    var data by remember { mutableStateOf<V9ReportsData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(database, refresh) {
        try {
            data = loadV9ReportsData(database)
            error = null
        } catch (failure: Exception) {
            error = failure.message ?: "تعذر تحميل تقارير V9."
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("التقارير", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            TextButton(onClick = { refresh++ }) { Text("تحديث") }
        }
        ScrollableTabRow(selectedTabIndex = selectedTab) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("المخزون الحالي") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("قرب الانتهاء") })
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("المنتهية") })
            Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text("مبيعات اليوم") })
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val report = data
        if (report == null && error == null) {
            androidx.compose.material3.CircularProgressIndicator()
        } else if (report != null) {
            when (selectedTab) {
                0 -> InventoryReportV9(report.inventory)
                1 -> ExpiryReportV9(report.expiring, report.todayEpochDay, report.expiryAlertDays)
                2 -> ExpiredReportV9(report.expired)
                else -> TodaySalesReportV9(report.todaySales, currencySymbol)
            }
        }
    }
}

@Composable
private fun InventoryReportV9(rows: List<CurrentInventoryReportRowV9>) {
    if (rows.isEmpty()) {
        Text("لا توجد أصناف في المخزون.")
    } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            item { Text("عدد الأصناف: ${rows.size}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(rows, key = { it.itemId }) { row ->
                ReportCardV9 {
                    Text(row.tradeName, fontWeight = FontWeight.Bold)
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
        LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            items(rows, key = { it.batchId }) { row ->
                val expiry = LocalDate.ofEpochDay(row.expiryDate)
                val daysLeft = row.expiryDate - todayEpochDay
                ReportCardV9 {
                    Text(row.tradeName, fontWeight = FontWeight.Bold)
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
        LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            items(rows, key = { it.batchId }) { row ->
                ReportCardV9 {
                    Text(row.tradeName, fontWeight = FontWeight.Bold)
                    if (row.strength.isNotBlank()) {
                        Text(row.strength, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("الدفعة #${row.batchId} • المتبقي: ${row.qtyRemaining} علبة")
                    Text(
                        "انتهت الصلاحية: ${LocalDate.ofEpochDay(row.expiryDate)}",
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
        LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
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
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            content()
        }
    }
}
