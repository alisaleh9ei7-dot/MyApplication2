package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import java.time.LocalDate

@Composable
fun InventoryScreenV9(database: PharmacyDatabaseV9) {
    val inventoryFlow = remember(database) { database.batchDao().observeInventory() }
    val inventory by inventoryFlow.collectAsState(initial = emptyList())
    var search by rememberSaveable { mutableStateOf("") }

    val filtered = remember(inventory, search) {
        val query = search.trim()
        if (query.isEmpty()) inventory else inventory.filter {
            it.tradeName.contains(query, ignoreCase = true) ||
                it.strength.contains(query, ignoreCase = true) ||
                it.company.contains(query, ignoreCase = true) ||
                (it.location?.contains(query, ignoreCase = true) == true)
        }
    }
    val totalBoxes = inventory.sumOf { it.qtyRemaining }
    val lowStockCount = inventory.count { it.reorderLevel > 0L && it.qtyRemaining <= it.reorderLevel }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("المخزون", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SummaryCardV9("الأصناف", inventory.size.toString(), Modifier.weight(1f))
            SummaryCardV9("إجمالي العلب", totalBoxes.toString(), Modifier.weight(1f))
            SummaryCardV9("نواقص", lowStockCount.toString(), Modifier.weight(1f))
        }
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("ابحث عن صنف") }
        )
        if (filtered.isEmpty()) {
            Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceVariant) {
                Text(
                    if (inventory.isEmpty()) "لا توجد أرصدة مخزون مسجلة في قاعدة V9." else "لا توجد أصناف مطابقة للبحث.",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.itemId }) { item ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.tradeName, fontWeight = FontWeight.Bold)
                                    val details = listOf(item.strength, item.company).filter { it.isNotBlank() }.joinToString(" • ")
                                    if (details.isNotBlank()) {
                                        Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Text(
                                    "${item.qtyRemaining} علبة",
                                    fontWeight = FontWeight.Bold,
                                    color = if (item.reorderLevel > 0L && item.qtyRemaining <= item.reorderLevel)
                                        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "الدفعات: ${item.batchCount}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                item.earliestExpiryDate?.let { expiry ->
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        "أقرب صلاحية: ${runCatching { LocalDate.ofEpochDay(expiry).toString() }.getOrDefault("-")}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (item.location != null) {
                                Text("الموقع: ${item.location}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (item.reorderLevel > 0L && item.qtyRemaining <= item.reorderLevel) {
                                Text("وصل إلى حد إعادة الطلب", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryCardV9(label: String, value: String, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(value, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
