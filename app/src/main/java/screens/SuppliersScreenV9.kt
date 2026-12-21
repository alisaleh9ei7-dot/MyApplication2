package com.example.myapplication.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.core.Money
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.domain.SupplierBalanceV9
import com.example.myapplication.data.v9.entity.SupplierEntity
import com.example.myapplication.data.v9.service.SupplierPaymentResultV9
import com.example.myapplication.data.v9.service.SupplierPaymentServiceV9
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun SuppliersScreenV9(database: PharmacyDatabaseV9) {
    val suppliers by database.supplierDao().observeActiveSuppliers().collectAsState(initial = emptyList())
    val balances = remember { mutableStateMapOf<Long, SupplierBalanceV9>() }
    val scope = rememberCoroutineScope()
    var selectedSupplier by remember { mutableStateOf<SupplierEntity?>(null) }
    var amountText by rememberSaveable { mutableStateOf("") }
    var referenceText by rememberSaveable { mutableStateOf("") }
    var noteText by rememberSaveable { mutableStateOf("") }
    var paymentRequestUuid by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by rememberSaveable { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(suppliers) {
        val service = SupplierPaymentServiceV9(database)
        suppliers.forEach { supplier ->
            when (val result = service.getBalance(supplier.supplierId)) {
                is SupplierPaymentResultV9.Balance -> balances[supplier.supplierId] = result.value
                else -> Unit
            }
        }
    }

    if (selectedSupplier != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) selectedSupplier = null },
            title = { Text("تسجيل دفعة إلى ${selectedSupplier!!.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("المبلغ") }
                    )
                    OutlinedTextField(
                        value = referenceText,
                        onValueChange = { referenceText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("رقم مرجعي (اختياري)") }
                    )
                    OutlinedTextField(
                        value = noteText,
                        onValueChange = { noteText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("ملاحظة (اختيارية)") }
                    )
                    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    val supplier = selectedSupplier ?: return@TextButton
                    val amount = Money.parse(amountText)
                    if (amount == null || amount <= 0L) {
                        message = "أدخل مبلغاً صحيحاً أكبر من صفر."
                        return@TextButton
                    }
                    busy = true
                    scope.launch {
                        try {
                            when (val result = SupplierPaymentServiceV9(database).recordPayment(
                                supplierId = supplier.supplierId,
                                requestUuid = paymentRequestUuid,
                                amount = amount,
                                entryDate = SystemAppClock.nowMillis(),
                                reference = referenceText,
                                note = noteText
                            )) {
                                is SupplierPaymentResultV9.Recorded -> {
                                    balances[supplier.supplierId] = result.balanceAfter
                                    selectedSupplier = null
                                    amountText = ""
                                    referenceText = ""
                                    noteText = ""
                                    paymentRequestUuid = UUID.randomUUID().toString()
                                    message = "تم تسجيل الدفعة."
                                }
                                is SupplierPaymentResultV9.AlreadyProcessed -> {
                                    balances[supplier.supplierId] = result.currentBalance
                                    message = "الدفعة مسجلة مسبقاً."
                                }
                                else -> message = "تعذر تسجيل الدفعة: ${result::class.simpleName}."
                            }
                        } catch (failure: Exception) {
                            message = failure.message ?: "حدث خطأ أثناء تسجيل الدفعة."
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(if (busy) "جارٍ الحفظ..." else "حفظ الدفعة") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { selectedSupplier = null; message = null }) { Text("إلغاء") } }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("الموردون", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        if (suppliers.isEmpty()) {
            Text("لا يوجد موردون نشطون. يمكنك إضافة مورد من صفحة المشتريات.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(suppliers, key = { it.supplierId }) { supplier ->
                    val balance = balances[supplier.supplierId]
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(supplier.name, fontWeight = FontWeight.Bold)
                            supplier.phone?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("الرصيد", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    balance?.let { "${Money.format(it.balance)} ل.س" } ?: "جارٍ الحساب...",
                                    fontWeight = FontWeight.Bold,
                                    color = if ((balance?.balance ?: 0L) > 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                )
                            }
                            Button(onClick = {
                                selectedSupplier = supplier
                                paymentRequestUuid = UUID.randomUUID().toString()
                                amountText = ""
                                referenceText = ""
                                noteText = ""
                                message = null
                            }) { Text("تسجيل دفعة") }
                        }
                    }
                }
            }
        }
    }
}
