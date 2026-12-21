package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9

@Composable
fun ShortagesScreenV9(database: PharmacyDatabaseV9) {
    val inventory by remember(database) { database.batchDao().observeInventory() }.collectAsState(initial = emptyList())
    val settings by remember(database) { database.settingDao().observeAll() }.collectAsState(initial = emptyList())
    val defaultThreshold = settings.firstOrNull { it.key == "low_stock_threshold" }?.value?.toLongOrNull()?.coerceIn(1L, 100000L) ?: 2L
    val shortages = remember(inventory, defaultThreshold) {
        inventory.filter { item ->
            val threshold = if (item.reorderLevel > 0L) item.reorderLevel else defaultThreshold
            item.qtyRemaining <= threshold
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("نواقص المخزون", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("حد النقص الافتراضي: $defaultThreshold علبة", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (shortages.isEmpty()) {
            Text("لا توجد أصناف عند حد إعادة الطلب.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shortages, key = { it.itemId }) { item ->
                    val threshold = if (item.reorderLevel > 0L) item.reorderLevel else defaultThreshold
                    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(modifier = Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.tradeName, fontWeight = FontWeight.Bold)
                                Text(item.company, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("حد إعادة الطلب: $threshold علبة", style = MaterialTheme.typography.bodySmall)
                            }
                            Text("${item.qtyRemaining} علبة", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}
