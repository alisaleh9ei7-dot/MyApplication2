package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.core.Money
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.dao.SaleLineDetailV9
import com.example.myapplication.data.v9.entity.SaleStatus
import com.example.myapplication.data.v9.service.SaleCancellationServiceV9
import com.example.myapplication.data.v9.service.SaleServiceV9
import com.example.myapplication.data.v9.service.SaleConfirmationResultV9
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun SalesHistoryScreenV9(database: PharmacyDatabaseV9) {
    val invoices by database.salesDao().observeInvoices().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var selectedSaleId by rememberSaveable { mutableStateOf<Long?>(null) }
    var detailSaleId by rememberSaveable { mutableStateOf<Long?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedDetails by remember { mutableStateOf<List<SaleLineDetailV9>>(emptyList()) }
    var detailsLoading by remember { mutableStateOf(false) }
    var cancelReason by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by rememberSaveable { mutableStateOf(false) }

    val selected = invoices.firstOrNull { it.saleId == selectedSaleId }
    val detailInvoice = invoices.firstOrNull { it.saleId == detailSaleId }
    val filteredInvoices = invoices.filter { invoice ->
        val query = searchQuery.trim()
        query.isEmpty() || invoice.displayNo.contains(query, ignoreCase = true) ||
            (invoice.customerName?.contains(query, ignoreCase = true) == true)
    }

    if (detailInvoice != null) {
        AlertDialog(
            onDismissRequest = { detailSaleId = null },
            title = { Text("تفاصيل الفاتورة ${detailInvoice.displayNo}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(detailInvoice.customerName?.takeIf { it.isNotBlank() } ?: "زبون نقدي")
                    Text("الإجمالي: ${Money.format(detailInvoice.netTotal)} ل.س", fontWeight = FontWeight.SemiBold)
                    when {
                        detailsLoading -> Text("جارٍ تحميل الأصناف...")
                        selectedDetails.isEmpty() -> Text("لا توجد بنود مسجلة لهذه الفاتورة.")
                        else -> LazyColumn(modifier = Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(selectedDetails, key = { it.lineId }) { line ->
                                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                                    Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(line.itemName, fontWeight = FontWeight.Bold)
                                        Text("الكمية: ${line.qty} علبة")
                                        Text("سعر العلبة: ${Money.format(line.unitPrice)} ل.س")
                                        Text("إجمالي البند: ${Money.format(line.lineTotal)} ل.س")
                                    }
                                }
                            }
                        }
                    }
                    Text("اسم الصنف مأخوذ من بياناته الحالية؛ أما الكمية والأسعار فمن بند الفاتورة المحفوظ.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = { detailSaleId = null }) { Text("إغلاق") } }
        )
    }
    if (selected != null) {
        AlertDialog(
            onDismissRequest = { selectedSaleId = null },
            title = { Text("إلغاء الفاتورة ${selected.displayNo}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("سيتم إلغاء الفاتورة كاملة وإعادة كمياتها إلى الدفعات الأصلية.")
                    OutlinedTextField(
                        value = cancelReason,
                        onValueChange = { cancelReason = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("سبب الإلغاء (اختياري)") }
                    )
                    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            when (val result = SaleCancellationServiceV9(database).cancelConfirmedSale(
                                selected.saleId,
                                cancelReason.trim().ifEmpty { null }
                            )) {
                                is com.example.myapplication.data.v9.service.SaleCancellationResultV9.Cancelled -> {
                                    message = "تم إلغاء الفاتورة وإرجاع المخزون."
                                    selectedSaleId = null
                                    cancelReason = ""
                                }
                                else -> message = when (result) {
                                    com.example.myapplication.data.v9.service.SaleCancellationResultV9.AlreadyCancelled -> "الفاتورة ملغاة مسبقاً."
                                    com.example.myapplication.data.v9.service.SaleCancellationResultV9.NotConfirmed -> "لا يمكن إلغاء فاتورة غير مؤكدة."
                                    com.example.myapplication.data.v9.service.SaleCancellationResultV9.HasCustomerReturn -> "لا يمكن إلغاء فاتورة لها مرتجع."
                                    com.example.myapplication.data.v9.service.SaleCancellationResultV9.InvalidSaleLedger -> "تعذر التحقق من سجل الفاتورة."
                                    com.example.myapplication.data.v9.service.SaleCancellationResultV9.PurchaseCorrectionBlocksCancellation -> SaleCancellationServiceV9.PURCHASE_CORRECTION_BLOCK_MESSAGE
                                    else -> "تعذر إلغاء الفاتورة."
                                }
                            }
                        } catch (failure: Exception) {
                            message = failure.message ?: "حدث خطأ أثناء إلغاء الفاتورة."
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(if (busy) "جارٍ الإلغاء..." else "تأكيد الإلغاء") }
            },
            dismissButton = { TextButton(onClick = { selectedSaleId = null; message = null }) { Text("رجوع") } }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("سجل المبيعات", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("بحث برقم الفاتورة أو اسم الزبون") }
        )
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        if (invoices.isEmpty()) {
            Text("لا توجد فواتير مبيعات في قاعدة V9.")
        } else if (filteredInvoices.isEmpty()) {
            Text("لا توجد فواتير مطابقة للبحث.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filteredInvoices, key = { it.saleId }) { invoice ->
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable {
                            detailSaleId = invoice.saleId
                            selectedDetails = emptyList()
                            detailsLoading = true
                            scope.launch {
                                try {
                                    selectedDetails = database.salesDao().lineDetailsFor(invoice.saleId)
                                } catch (failure: Exception) {
                                    message = failure.message ?: "تعذر تحميل تفاصيل الفاتورة."
                                    detailSaleId = null
                                } finally {
                                    detailsLoading = false
                                }
                            }
                        },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(invoice.displayNo, fontWeight = FontWeight.Bold)
                                Text(
                                    when (invoice.status) {
                                        SaleStatus.PENDING -> "معلقة"
                                        SaleStatus.CONFIRMED -> "مؤكدة"
                                        SaleStatus.CANCELLED -> "ملغاة"
                                    },
                                    color = when (invoice.status) {
                                        SaleStatus.CONFIRMED -> MaterialTheme.colorScheme.primary
                                        SaleStatus.CANCELLED -> MaterialTheme.colorScheme.error
                                        SaleStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                            Text(invoice.customerName ?: "زبون نقدي", style = MaterialTheme.typography.bodySmall)
                            Text("الإجمالي: ${Money.format(invoice.netTotal)} ل.س", fontWeight = FontWeight.SemiBold)
                            val timestamp = invoice.confirmedAt ?: invoice.cancelledAt
                            if (timestamp != null) {
                                Text(
                                    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                                        .withZone(ZoneId.systemDefault())
                                        .format(Instant.ofEpochMilli(timestamp)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (invoice.status == SaleStatus.CONFIRMED) {
                                Button(onClick = {
                                    selectedSaleId = invoice.saleId
                                    cancelReason = ""
                                    message = null
                                }) { Text("إلغاء الفاتورة كاملة") }
                            } else if (invoice.status == SaleStatus.PENDING) {
                                Button(enabled = !busy, onClick = {
                                    busy = true
                                    scope.launch {
                                        try {
                                            when (val result = SaleServiceV9(database).confirmPendingSale(invoice.saleId)) {
                                                is SaleConfirmationResultV9.Confirmed -> message = "تم تأكيد الفاتورة " + invoice.displayNo + "."
                                                is SaleConfirmationResultV9.InsufficientStock -> message = "المخزون غير كافٍ؛ المتاح " + result.availableBaseQty + " علبة."
                                                else -> message = "تعذر تأكيد الفاتورة المعلقة: " + result::class.simpleName
                                            }
                                        } catch (failure: Exception) {
                                            message = failure.message ?: "حدث خطأ أثناء تأكيد الفاتورة."
                                        } finally {
                                            busy = false
                                        }
                                    }
                                }) { Text("إعادة محاولة تأكيد البيع") }
                            }
                        }
                    }
                }
            }
        }
    }
}
