package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.core.Money
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import java.time.LocalDate
import java.time.ZoneId

data class V9DashboardSummary(
    val sales: Long,
    val profit: Long,
    val purchases: Long,
    val expenses: Long,
    val inventoryCost: Long,
    val salesCount: Int,
    val lowStockCount: Int,
    val expiringBatchCount: Int
)

suspend fun loadV9DashboardSummary(database: PharmacyDatabaseV9): V9DashboardSummary {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val from = today.atStartOfDay(zone).toInstant().toEpochMilli()
    val to = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val todayEpoch = today.toEpochDay()
    val expiryDays = database.settingDao().getValue("expiry_alert_days")?.toLongOrNull()?.coerceIn(1L, 365L) ?: 90L
    val lowStockDefault = database.settingDao().getValue("low_stock_threshold")?.toLongOrNull()?.coerceIn(1L, 100000L) ?: 2L
    val expiryCutoff = today.plusDays(expiryDays).toEpochDay()
    val dao = database.reportDao()
    return V9DashboardSummary(
        sales = dao.salesTotal(from, to),
        profit = dao.salesProfit(from, to),
        purchases = dao.purchaseTotal(from, to),
        expenses = dao.expenseTotal(from, to),
        inventoryCost = dao.inventoryCostValue(),
        salesCount = dao.confirmedSalesCount(from, to),
        lowStockCount = dao.lowStockCount(lowStockDefault),
        expiringBatchCount = dao.expiringBatchCount(todayEpoch, expiryCutoff)
    )
}

@Composable
fun ReportsScreenV9(database: PharmacyDatabaseV9) {
    var summary by remember { mutableStateOf<V9DashboardSummary?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }

    LaunchedEffect(database, refresh) {
        try {
            summary = loadV9DashboardSummary(database)
            error = null
        } catch (failure: Exception) {
            error = failure.message ?: "تعذر تحميل تقارير V9."
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("التقارير", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("ملخص اليوم وقيمة المخزون من قاعدة V9", color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.material3.TextButton(onClick = { refresh++ }) { Text("تحديث التقارير") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val value = summary
        if (value == null && error == null) {
            androidx.compose.material3.CircularProgressIndicator()
        } else if (value != null) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { ReportValueCardV9("مبيعات اليوم", value.sales) }
                item { ReportValueCardV9("ربح المبيعات اليوم", value.profit) }
                item { ReportValueCardV9("مشتريات اليوم", value.purchases) }
                item { ReportValueCardV9("مصاريف اليوم", value.expenses) }
                item { ReportValueCardV9("تكلفة المخزون المتبقي", value.inventoryCost) }
                item { ReportCountCardV9("فواتير بيع اليوم", value.salesCount) }
                item { ReportCountCardV9("أصناف عند حد إعادة الطلب", value.lowStockCount) }
                item { ReportCountCardV9("دفعات ضمن فترة تنبيه الصلاحية", value.expiringBatchCount) }
            }
        }
    }
}

@Composable
private fun ReportValueCardV9(label: String, value: Long) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(modifier = Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label)
            Text("${Money.format(value)} ل.س", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ReportCountCardV9(label: String, value: Int) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(modifier = Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label)
            Text(value.toString(), fontWeight = FontWeight.Bold)
        }
    }
}
