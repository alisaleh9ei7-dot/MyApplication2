package com.example.myapplication.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.myapplication.core.Money
import com.example.myapplication.core.PharmacyPdfHeaderV9
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.core.dayRangeContaining
import com.example.myapplication.data.v9.dao.SaleLineDetailV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.SaleStatus
import com.example.myapplication.data.v9.entity.SalesInvoiceEntity
import com.example.myapplication.data.v9.service.SaleCancellationServiceV9
import com.example.myapplication.data.v9.service.SaleConfirmationResultV9
import com.example.myapplication.data.v9.service.SaleServiceV9
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SalesHistoryScreenV9(database: PharmacyDatabaseV9) {
    val context = LocalContext.current
    val showSummaryCards = rememberSummaryCardsVisibilityV9()
    val invoices by database.salesDao().observeInvoices().collectAsState(initial = emptyList())
    val settings by database.settingDao().observeAll().collectAsState(initial = emptyList())
    val currencySymbol = currencySymbolFromSettingsV9(settings)
    val pharmacyPdfHeader = remember(settings) {
        PharmacyPdfHeaderV9(
            name = settings.firstOrNull { it.key == "pharmacy_name" }?.value.orEmpty(),
            phone = settings.firstOrNull { it.key == "pharmacy_phone" }?.value.orEmpty(),
            address = settings.firstOrNull { it.key == "pharmacy_address" }?.value.orEmpty()
        )
    }
    val scope = rememberCoroutineScope()
    var selectedSaleId by rememberSaveable { mutableStateOf<Long?>(null) }
    var detailSaleId by rememberSaveable { mutableStateOf<Long?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var todayOnly by rememberSaveable { mutableStateOf(true) }
    var selectedDetails by remember { mutableStateOf<List<SaleLineDetailV9>>(emptyList()) }
    var detailsLoading by remember { mutableStateOf(false) }
    var cancelReason by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by rememberSaveable { mutableStateOf(false) }

    val todayRange = dayRangeContaining(SystemAppClock.nowMillis(), SystemAppClock.timeZone())
    val todayInvoices by database.salesDao().observeInvoicesForConfirmedAtRange(
        todayRange.startInclusive,
        todayRange.endExclusive
    ).collectAsState(initial = emptyList())

    val selected = invoices.firstOrNull { it.saleId == selectedSaleId }
    val detailInvoice = invoices.firstOrNull { it.saleId == detailSaleId }
    val todaySalesTotal = todayInvoices.asSequence()
        .filter { it.status == SaleStatus.CONFIRMED }
        .fold(BigInteger.ZERO) { total, invoice -> total.add(BigInteger.valueOf(invoice.netTotal)) }
    val todaySalesTotalFitsLong = todaySalesTotal <= BigInteger.valueOf(Long.MAX_VALUE)
    val todayConfirmedCount = todayInvoices.count { it.status == SaleStatus.CONFIRMED }
    val query = searchQuery.trim()
    val matchesSearch: (SalesInvoiceEntity) -> Boolean = { invoice ->
        query.isEmpty() || invoice.displayNo.contains(query, ignoreCase = true) ||
            (invoice.customerName?.contains(query, ignoreCase = true) == true)
    }
    val pendingInvoices = invoices.filter {
        it.status == SaleStatus.PENDING && matchesSearch(it)
    }
    val sourceInvoices = (if (todayOnly) todayInvoices else invoices)
        .filter { it.status != SaleStatus.PENDING }
    val filteredInvoices = sourceInvoices.filter(matchesSearch)

    if (detailInvoice != null) {
        AlertDialog(
            onDismissRequest = { detailSaleId = null },
            title = { Text("تفاصيل الفاتورة ${detailInvoice.displayNo}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(detailInvoice.customerName?.takeIf { it.isNotBlank() } ?: "زبون نقدي", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("الحالة: " + when (detailInvoice.status) {
                        SaleStatus.PENDING -> "معلقة"
                        SaleStatus.CONFIRMED -> "مؤكدة"
                        SaleStatus.CANCELLED -> "ملغاة"
                    })
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                        Text("الإجمالي: ${formatCurrencyV9(detailInvoice.netTotal, currencySymbol)}", modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.titleSmall)
                    }
                    when {
                        detailsLoading -> Text("جارٍ تحميل الأصناف...")
                        selectedDetails.isEmpty() -> Text("لا توجد بنود مسجلة لهذه الفاتورة.")
                        else -> LazyColumn(modifier = Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(selectedDetails, key = { it.lineId }) { line ->
                                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                                    Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(line.itemName, fontWeight = FontWeight.Bold)
                                        Text("الكمية: ${line.qty} علبة")
                                        Text("سعر العلبة: ${formatCurrencyV9(line.unitPrice, currencySymbol)}")
                                        Text("إجمالي البند: ${formatCurrencyV9(line.lineTotal, currencySymbol)}")
                                    }
                                }
                            }
                        }
                    }
                    Text("اسم الصنف مأخوذ من بياناته الحالية؛ أما الكمية والأسعار فمن بند الفاتورة المحفوظ.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        shape = RoundedCornerShape(12.dp),
                        enabled = !detailsLoading && selectedDetails.isNotEmpty(),
                        onClick = {
                            try {
                                shareSalesInvoicePdfV9(context, detailInvoice, selectedDetails, pharmacyPdfHeader, currencySymbol)
                                message = "تم تجهيز ملف الفاتورة PDF للمشاركة."
                            } catch (failure: Exception) {
                                message = failure.message ?: "تعذر إنشاء ملف الفاتورة PDF."
                            }
                        }
                    ) { Text("مشاركة PDF") }
                    Button(shape = RoundedCornerShape(12.dp), onClick = { detailSaleId = null }) { Text("إغلاق") }
                }
            }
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
                TextButton(shape = RoundedCornerShape(12.dp), colors = dangerTextButtonColors(), enabled = !busy, onClick = {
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
            dismissButton = { TextButton(shape = RoundedCornerShape(12.dp), onClick = { selectedSaleId = null; message = null }) { Text("رجوع") } }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (showSummaryCards) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            shape = RoundedCornerShape(18.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("إجمالي مبيعات اليوم", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(
                    if (todaySalesTotalFitsLong) formatCurrencyV9(todaySalesTotal.toLong(), currencySymbol)
                    else "تجاوز الإجمالي الحد المسموح للعرض",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text("$todayConfirmedCount فاتورة مؤكدة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (todayOnly) {
                TextButton(shape = RoundedCornerShape(12.dp), onClick = { todayOnly = false }, modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp)) { Text("كل المبيعات", style = MaterialTheme.typography.labelLarge) }
                Button(shape = RoundedCornerShape(12.dp), onClick = { todayOnly = true }, modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp)) { Text("مبيعات اليوم", style = MaterialTheme.typography.labelLarge) }
            } else {
                Button(shape = RoundedCornerShape(12.dp), onClick = { todayOnly = false }, modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp)) { Text("كل المبيعات", style = MaterialTheme.typography.labelLarge) }
                TextButton(shape = RoundedCornerShape(12.dp), onClick = { todayOnly = true }, modifier = Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 6.dp)) { Text("مبيعات اليوم", style = MaterialTheme.typography.labelLarge) }
            }
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(16.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 3.dp).heightIn(min = 56.dp),
                singleLine = true,
                label = { Text("بحث برقم الفاتورة أو اسم الزبون", style = MaterialTheme.typography.bodySmall) },
                shape = RoundedCornerShape(14.dp)
            )
        }
        message?.let {
            Text(it, color = if (it.startsWith("تم ")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
        }
        if (pendingInvoices.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "الفواتير المعلّقة (${pendingInvoices.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                LazyColumn(
                    modifier = Modifier.heightIn(max = 200.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items(pendingInvoices, key = { it.saleId }) { invoice ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                            shape = MaterialTheme.shapes.medium
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(7.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(invoice.displayNo, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small) {
                                        Text("معلّقة", modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                Text(invoice.customerName ?: "زبون نقدي", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "الإجمالي: ${formatCurrencyV9(invoice.netTotal, currencySymbol)}",
                                    fontWeight = FontWeight.SemiBold
                                )
                                Button(shape = RoundedCornerShape(12.dp), colors = successButtonColors(), enabled = !busy, onClick = {
                                    busy = true
                                    message = null
                                    scope.launch {
                                        try {
                                            when (val result = SaleServiceV9(database).confirmPendingSale(invoice.saleId)) {
                                                is SaleConfirmationResultV9.Confirmed,
                                                SaleConfirmationResultV9.AlreadyConfirmed ->
                                                    message = "تم تأكيد الفاتورة ${invoice.displayNo}."
                                                is SaleConfirmationResultV9.InsufficientStock ->
                                                    message = "المخزون غير كافٍ؛ المتاح ${result.availableBaseQty} علبة."
                                                is SaleConfirmationResultV9.ItemUnavailable ->
                                                    message = "الصنف رقم ${result.itemId} غير متاح للبيع."
                                                else ->
                                                    message = "تعذر تأكيد الفاتورة المعلّقة: ${result::class.simpleName}"
                                            }
                                        } catch (failure: Exception) {
                                            message = failure.message ?: "حدث خطأ أثناء تأكيد الفاتورة."
                                        } finally {
                                            busy = false
                                        }
                                    }
                                }) {
                                    Text(if (busy) "جارٍ التأكيد..." else "إعادة محاولة تأكيد البيع")
                                }
                            }
                        }
                    }
                }
            }
        }
        if (invoices.isEmpty() && !todayOnly) {
            Text("لا توجد فواتير مبيعات في قاعدة V9.")
        } else if (filteredInvoices.isEmpty()) {
            Text(
                when {
                    searchQuery.isNotBlank() -> "لا توجد فواتير مطابقة للبحث."
                    todayOnly -> "لا توجد فواتير مؤكدة اليوم."
                    pendingInvoices.isNotEmpty() -> "لا توجد فواتير أخرى للعرض."
                    else -> "لا توجد فواتير مبيعات في قاعدة V9."
                }
            )
        } else {
            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                items(filteredInvoices, key = { it.saleId }) { invoice ->
                    val openInvoiceDetails: () -> Unit = {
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
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(invoice.displayNo, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                Surface(
                                    color = when (invoice.status) {
                                        SaleStatus.CONFIRMED -> MaterialTheme.colorScheme.primaryContainer
                                        SaleStatus.CANCELLED -> MaterialTheme.colorScheme.errorContainer
                                        SaleStatus.PENDING -> MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    shape = MaterialTheme.shapes.small
                                ) {
                                    Text(
                                        when (invoice.status) {
                                            SaleStatus.PENDING -> "معلقة"
                                            SaleStatus.CONFIRMED -> "مؤكدة"
                                            SaleStatus.CANCELLED -> "ملغاة"
                                        },
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = when (invoice.status) {
                                            SaleStatus.CONFIRMED -> MaterialTheme.colorScheme.onPrimaryContainer
                                            SaleStatus.CANCELLED -> MaterialTheme.colorScheme.onErrorContainer
                                            SaleStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                            Text(invoice.customerName ?: "زبون نقدي", style = MaterialTheme.typography.bodySmall)
                            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                                Text("الإجمالي: ${formatCurrencyV9(invoice.netTotal, currencySymbol)}", modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.titleSmall)
                            }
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
                            when (invoice.status) {
                                SaleStatus.CONFIRMED -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(12.dp),
                                            onClick = openInvoiceDetails
                                        ) { Text("التفاصيل") }
                                        Button(
                                            colors = dangerButtonColors(),
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(12.dp),
                                            onClick = {
                                                selectedSaleId = invoice.saleId
                                                cancelReason = ""
                                                message = null
                                            }
                                        ) { Text("إلغاء الفاتورة") }
                                    }
                                }
                                SaleStatus.PENDING -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(12.dp),
                                            onClick = openInvoiceDetails
                                        ) { Text("التفاصيل") }
                                        Button(
                                            colors = successButtonColors(),
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(12.dp),
                                            enabled = !busy,
                                            onClick = {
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
                                            }
                                        ) { Text("إعادة محاولة تأكيد البيع") }
                                    }
                                }
                                SaleStatus.CANCELLED -> {
                                    OutlinedButton(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        onClick = openInvoiceDetails
                                    ) { Text("التفاصيل") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun shareSalesInvoicePdfV9(
    context: Context,
    invoice: SalesInvoiceEntity,
    lines: List<SaleLineDetailV9>,
    pharmacyHeader: PharmacyPdfHeaderV9,
    currencySymbol: String
) {
    require(lines.isNotEmpty()) { "لا يمكن إنشاء فاتورة PDF بلا أصناف." }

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

    fun drawText(text: String, paint: TextPaint): Int {
        val layout = layoutFor(text, paint)
        val activePage = page ?: error("صفحة PDF غير جاهزة.")
        activePage.canvas.save()
        activePage.canvas.translate(margin, y)
        layout.draw(activePage.canvas)
        activePage.canvas.restore()
        y += layout.height
        return layout.height
    }

    fun startPage() {
        pageNumber += 1
        val info = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
        page = document.startPage(info)
        y = 34f
        pharmacyHeader.displayLines().forEach { drawText(it, bodyPaint) }
        if (pharmacyHeader.displayLines().isNotEmpty()) y += 6f
        drawText("فاتورة مبيعات", titlePaint)
        y += 8f
        drawText("رقم الفاتورة: ${invoice.displayNo}", bodyPaint)
        val timestamp = invoice.confirmedAt ?: invoice.cancelledAt
        val dateText = timestamp?.let {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(it))
        } ?: "غير محدد"
        drawText("التاريخ: $dateText", bodyPaint)
        drawText("الزبون: ${invoice.customerName?.takeIf { it.isNotBlank() } ?: "زبون نقدي"}", bodyPaint)
        val statusText = when (invoice.status) {
            SaleStatus.PENDING -> "معلقة"
            SaleStatus.CONFIRMED -> "مؤكدة"
            SaleStatus.CANCELLED -> "ملغاة"
        }
        drawText("الحالة: $statusText", bodyPaint)
        drawText("الصفحة: $pageNumber", bodyPaint)
        y += 12f
        drawText("الأصناف:", headingPaint)
        y += 8f
    }

    try {
        startPage()
        lines.forEachIndexed { index, line ->
            val block = buildString {
                append((index + 1).toString())
                append(". ")
                append(line.itemName)
                append("\nالكمية: ${line.qty} علبة")
                append(" | سعر العلبة: ${formatCurrencyV9(line.unitPrice, currencySymbol)}")
                append("\nإجمالي البند: ${formatCurrencyV9(line.lineTotal, currencySymbol)}")
            }
            val blockLayout = layoutFor(block, bodyPaint)
            if (y + blockLayout.height + 16f > pageHeight - margin) {
                document.finishPage(page ?: error("صفحة PDF غير جاهزة."))
                startPage()
            }
            drawText(block, bodyPaint)
            y += 16f
        }

        val totalsText = buildString {
            append("الإجمالي قبل الخصم: ${formatCurrencyV9(invoice.grossTotal, currencySymbol)}\n")
            if (invoice.discountTotal > 0L) {
                append("الخصم: ${formatCurrencyV9(invoice.discountTotal, currencySymbol)}\n")
            }
            append("الإجمالي النهائي: ${formatCurrencyV9(invoice.netTotal, currencySymbol)}")
        }
        val totalsLayout = layoutFor(totalsText, headingPaint)
        if (y + totalsLayout.height + margin > pageHeight - 24f) {
            document.finishPage(page ?: error("صفحة PDF غير جاهزة."))
            startPage()
        }
        y += 8f
        drawText(totalsText, headingPaint)
        document.finishPage(page ?: error("صفحة PDF غير جاهزة."))

        val safeInvoiceNo = invoice.displayNo.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val file = File(context.cacheDir, "InvoiceV9_${safeInvoiceNo}_${System.currentTimeMillis()}.pdf")
        FileOutputStream(file).use { output -> document.writeTo(output) }

        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(sendIntent, "مشاركة فاتورة المبيعات"))
    } finally {
        document.close()
    }
}
