package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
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

@Composable
fun DashboardScreenV9(database: PharmacyDatabaseV9, onNavigate: (String) -> Unit) {
    var summary by remember { mutableStateOf<V9DashboardSummary?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(database) {
        try {
            summary = loadV9DashboardSummary(database)
            error = null
        } catch (failure: Exception) {
            error = failure.message ?: "تعذر تحميل لوحة التحكم V9."
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("لوحة التحكم", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("ملخص الصيدلية من قاعدة البيانات V9", color = MaterialTheme.colorScheme.onSurfaceVariant)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (summary == null && error == null) {
            androidx.compose.material3.CircularProgressIndicator()
        } else {
            summary?.let { value ->
                DashboardMetricV9("مبيعات اليوم", Money.format(value.sales))
                DashboardMetricV9("ربح اليوم", Money.format(value.profit))
                DashboardMetricV9("تكلفة المخزون", Money.format(value.inventoryCost))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DashboardMetricV9("نواقص المخزون", value.lowStockCount.toString(), Modifier.weight(1f))
                    DashboardMetricV9("قرب انتهاء الصلاحية", value.expiringBatchCount.toString(), Modifier.weight(1f))
                }
            }
        }
        Text("الوصول السريع", fontWeight = FontWeight.Bold)
        Button(onClick = { onNavigate("sales") }, modifier = Modifier.fillMaxWidth()) { Text("بيع جديد") }
        Button(onClick = { onNavigate("purchases") }, modifier = Modifier.fillMaxWidth()) { Text("شراء جديد") }
        Button(onClick = { onNavigate("inventory") }, modifier = Modifier.fillMaxWidth()) { Text("عرض المخزون") }
        Button(onClick = { onNavigate("reports") }, modifier = Modifier.fillMaxWidth()) { Text("التقارير") }
    }
}

@Composable
private fun DashboardMetricV9(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        }
    }
}
