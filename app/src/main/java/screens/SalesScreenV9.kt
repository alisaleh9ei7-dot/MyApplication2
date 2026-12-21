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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.core.Money
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.service.SaleConfirmationResultV9
import com.example.myapplication.data.v9.service.SaleDraftResultV9
import com.example.myapplication.data.v9.service.SaleDraftServiceV9
import com.example.myapplication.data.v9.service.SaleLineDraftV9
import com.example.myapplication.data.v9.service.SaleServiceV9
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import java.util.UUID

@Composable
fun SalesScreenV9(database: PharmacyDatabaseV9) {
    val catalogItems by database.itemDao().observeAll().collectAsState(initial = emptyList())
    val activeItems = remember(catalogItems) { catalogItems.filter { it.isActive } }
    val scope = rememberCoroutineScope()

    var selectedItem by remember { mutableStateOf<ItemEntity?>(null) }
    var showItemPicker by rememberSaveable { mutableStateOf(false) }
    var quantityText by rememberSaveable { mutableStateOf("1") }
    var customerName by rememberSaveable { mutableStateOf("") }
    var cart by remember { mutableStateOf<List<SaleLineDraftV9>>(emptyList()) }
    var cartUuid by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var pendingSaleId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingInvoiceNo by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by rememberSaveable { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }

    val total = remember(cart) {
        cart.fold(java.math.BigInteger.ZERO) { acc, line ->
            acc.add(java.math.BigInteger.valueOf(line.qty).multiply(java.math.BigInteger.valueOf(line.unitPrice)))
        }
    }

    if (showItemPicker) {
        AlertDialog(
            onDismissRequest = { showItemPicker = false },
            title = { Text("اختر الصنف") },
            text = {
                LazyColumn {
                    items(activeItems, key = { it.itemId }) { item ->
                        TextButton(
                            onClick = {
                                selectedItem = item
                                showItemPicker = false
                                message = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(item.tradeName, fontWeight = FontWeight.Bold)
                                Text(
                                    "سعر العلبة: ${item.boxSalePrice?.let(Money::format) ?: "غير محدد"}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showItemPicker = false }) { Text("إغلاق") } }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("المبيعات", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = customerName,
            onValueChange = { if (pendingSaleId == null) customerName = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = pendingSaleId == null,
            label = { Text("اسم الزبون (اختياري)") }
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showItemPicker = true }, enabled = pendingSaleId == null) {
                Text(selectedItem?.tradeName ?: "اختيار صنف")
            }
            OutlinedTextField(
                value = quantityText,
                onValueChange = { quantityText = it.filter(Char::isDigit).take(9) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                enabled = pendingSaleId == null,
                label = { Text("عدد العلب") }
            )
            Button(
                onClick = {
                    val item = selectedItem
                    val qty = quantityText.toLongOrNull()
                    val price = item?.boxSalePrice
                    if (item == null || qty == null || qty <= 0L || price == null || price < 0L) {
                        message = "اختر صنفاً له سعر بيع صحيح وأدخل كمية علب موجبة."
                    } else if (cart.any { it.itemId == item.itemId }) {
                        message = "الصنف موجود في الفاتورة بالفعل."
                    } else {
                        cart = cart + SaleLineDraftV9(item.itemId, qty, price)
                        selectedItem = null
                        quantityText = "1"
                        message = null
                    }
                },
                enabled = pendingSaleId == null
            ) { Text("إضافة") }
        }
        Text("بنود الفاتورة", fontWeight = FontWeight.Bold)
        if (cart.isEmpty()) {
            Text("لم تتم إضافة أصناف بعد.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(cart, key = { it.itemId }) { line ->
                    val item = activeItems.firstOrNull { it.itemId == line.itemId }
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item?.tradeName ?: "صنف غير متاح", fontWeight = FontWeight.Bold)
                                Text(
                                    "${line.qty} علبة × ${Money.format(line.unitPrice)} = ${runCatching { Money.format(Math.multiplyExact(line.qty, line.unitPrice)) }.getOrDefault("—")}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            TextButton(
                                enabled = pendingSaleId == null,
                                onClick = { cart = cart.filterNot { it.itemId == line.itemId } }
                            ) { Text("حذف") }
                        }
                    }
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("الإجمالي", fontWeight = FontWeight.Bold)
            Text(
                if (total <= java.math.BigInteger.valueOf(Long.MAX_VALUE)) "${Money.format(total.toLong())} ل.س" else "تجاوز الحد",
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            modifier = Modifier.fillMaxWidth(),
            enabled = cart.isNotEmpty() && !busy,
            onClick = {
                busy = true
                message = null
                scope.launch {
                    try {
                        val saleId = pendingSaleId ?: run {
                            when (val created = SaleDraftServiceV9(database).createPendingSale(
                                cartUuid = cartUuid,
                                customerName = customerName,
                                lines = cart
                            )) {
                                is SaleDraftResultV9.Created -> {
                                    pendingInvoiceNo = created.displayNo
                                    pendingSaleId = created.saleId
                                    created.saleId
                                }
                                is SaleDraftResultV9.AlreadyCreated -> {
                                    pendingInvoiceNo = created.displayNo
                                    pendingSaleId = created.saleId
                                    created.saleId
                                }
                                else -> {
                                    message = when (created) {
                                        SaleDraftResultV9.InvalidCartUuid -> "معرّف الفاتورة غير صالح."
                                        SaleDraftResultV9.InvalidCustomerName -> "اسم الزبون غير صالح."
                                        SaleDraftResultV9.EmptySale -> "الفاتورة فارغة."
                                        SaleDraftResultV9.DuplicateItem -> "يوجد صنف مكرر."
                                        SaleDraftResultV9.InvalidQuantity -> "الكمية غير صحيحة."
                                        SaleDraftResultV9.InvalidPrice -> "سعر البيع غير محدد أو غير صالح."
                                        SaleDraftResultV9.InvalidDiscount -> "الخصم غير صالح."
                                        SaleDraftResultV9.ItemUnavailable -> "أحد الأصناف غير متاح."
                                        is SaleDraftResultV9.InsufficientStock -> "المخزون غير كافٍ. المتاح: " + created.available + " علبة."
                                        SaleDraftResultV9.ArithmeticOverflow -> "تجاوزت قيمة الفاتورة الحد المسموح."
                                        SaleDraftResultV9.InvoiceNumberExhausted -> "تم بلوغ الحد الشهري لأرقام الفواتير."
                                        SaleDraftResultV9.RequestKeyConflict -> "تعذر مطابقة محاولة البيع السابقة؛ لا تعاود إدخال الفاتورة."
                                        SaleDraftResultV9.InvalidClock -> "وقت الجهاز غير صالح."
                                        else -> "تعذر إنشاء الفاتورة."
                                    }
                                    null
                                }
                            }
                        }
                        if (saleId != null) {
                            when (val result = SaleServiceV9(database).confirmPendingSale(saleId)) {
                                is SaleConfirmationResultV9.Confirmed, SaleConfirmationResultV9.AlreadyConfirmed -> {
                                    message = "تم تأكيد الفاتورة ${pendingInvoiceNo ?: ""} بنجاح."
                                    cart = emptyList()
                                    customerName = ""
                                    pendingSaleId = null
                                    pendingInvoiceNo = null
                                    cartUuid = UUID.randomUUID().toString()
                                }
                                is SaleConfirmationResultV9.InsufficientStock ->
                                    message = "المخزون غير كافٍ. المتاح: ${result.availableBaseQty} علبة."
                                is SaleConfirmationResultV9.ItemUnavailable ->
                                    message = "الصنف رقم ${result.itemId} غير متاح للبيع."
                                else -> message = "لم يتم تأكيد البيع: ${result::class.simpleName}."
                            }
                        }
                    } catch (failure: Exception) {
                        message = failure.message ?: "حدث خطأ أثناء تأكيد البيع."
                    } finally {
                        busy = false
                    }
                }
            }
        ) {
            Text(if (busy) "جارٍ التأكيد..." else if (pendingSaleId != null) "إعادة محاولة تأكيد البيع" else "تأكيد البيع")
        }
        pendingInvoiceNo?.let {
            Text("الفاتورة المعلقة: $it", style = MaterialTheme.typography.bodySmall)
        }
    }
}
