package com.example.myapplication.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ItemEntity
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DashboardScreenV9(
    database: PharmacyDatabaseV9,
    onNavigate: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scannedItem by remember { mutableStateOf<ItemEntity?>(null) }
    var scannedQuantity by remember { mutableStateOf(0L) }
    var showDetailsDialog by remember { mutableStateOf(false) }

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

    if (showDetailsDialog && scannedItem != null) {
        val item = scannedItem!!
        AlertDialog(
            onDismissRequest = { showDetailsDialog = false },
            title = { Text(item.tradeName, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("الرئيسية", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("اختر العملية التي تريد تنفيذها.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = {
                val options = ScanOptions().apply {
                    setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
                    setPrompt("امسح باركود الصنف")
                    setBeepEnabled(false)
                    setOrientationLocked(true)
                }
                barcodeLauncher.launch(options)
            }) {
                Text("مسح باركود")
            }
        }
        Button(onClick = { onNavigate("sales") }, modifier = Modifier.fillMaxWidth()) { Text("بيع جديد") }
        Button(onClick = { onNavigate("purchases") }, modifier = Modifier.fillMaxWidth()) { Text("شراء جديد") }
        Button(onClick = { onNavigate("inventory") }, modifier = Modifier.fillMaxWidth()) { Text("المخزون") }
        Button(onClick = { onNavigate("items") }, modifier = Modifier.fillMaxWidth()) { Text("الأصناف") }
        Button(onClick = { onNavigate("suppliers") }, modifier = Modifier.fillMaxWidth()) { Text("الموردون") }
        Button(onClick = { onNavigate("reports") }, modifier = Modifier.fillMaxWidth()) { Text("التقارير الثلاثة") }
    }
}
