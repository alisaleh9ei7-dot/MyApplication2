package com.example.myapplication.ui.screens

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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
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
import com.example.myapplication.data.v9.dao.SupplierInvoiceSummaryV9
import com.example.myapplication.data.v9.domain.SupplierBalanceV9
import com.example.myapplication.data.v9.entity.RecordStatus
import com.example.myapplication.data.v9.entity.SupplierEntryType
import com.example.myapplication.data.v9.entity.SupplierEntity
import com.example.myapplication.data.v9.service.SupplierPaymentResultV9
import com.example.myapplication.data.v9.service.SupplierPaymentServiceV9
import com.example.myapplication.data.v9.service.SupplierSetupServiceV9
import com.example.myapplication.data.v9.service.SupplierUpdateDraftV9
import com.example.myapplication.data.v9.service.SupplierUpdateResultV9
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

@Composable
fun SuppliersScreenV9(database: PharmacyDatabaseV9) {
    val currencySymbol = rememberCurrencySymbolV9(database)
    val showSummaryCards = rememberSummaryCardsVisibilityV9()
    val suppliers by database.supplierDao().observeActiveSuppliers().collectAsState(initial = emptyList())
    val balances = remember { mutableStateMapOf<Long, SupplierBalanceV9>() }
    var invoiceSummaries by remember { mutableStateOf<Map<Long, SupplierInvoiceSummaryV9>>(emptyMap()) }
    var invoiceSummariesLoaded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var selectedSupplier by remember { mutableStateOf<SupplierEntity?>(null) }
    var editingSupplier by remember { mutableStateOf<SupplierEntity?>(null) }
    var editNameText by rememberSaveable { mutableStateOf("") }
    var editPhoneText by rememberSaveable { mutableStateOf("") }
    var editNotesText by rememberSaveable { mutableStateOf("") }
    var editError by rememberSaveable { mutableStateOf<String?>(null) }
    var editBusy by rememberSaveable { mutableStateOf(false) }
    var amountText by rememberSaveable { mutableStateOf("") }
    var referenceText by rememberSaveable { mutableStateOf("") }
    var noteText by rememberSaveable { mutableStateOf("") }
    var paymentRequestUuid by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var paymentRequestDate by rememberSaveable { mutableStateOf(SystemAppClock.nowMillis()) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedBalanceFilter by rememberSaveable { mutableStateOf("ALL") }
    var summaryExpanded by rememberSaveable { mutableStateOf(false) }
    var historySupplier by remember { mutableStateOf<SupplierEntity?>(null) }
    var historyItems by remember { mutableStateOf<List<SupplierHistoryDisplayItem>>(emptyList()) }
    var historyLoading by remember { mutableStateOf(false) }
    var historyError by remember { mutableStateOf<String?>(null) }

    val filteredSuppliers = suppliers.filter { supplier ->
        val matchesName = supplier.name.contains(searchQuery.trim(), ignoreCase = true)
        val balance = balances[supplier.supplierId]?.balance
        val matchesBalance = when (selectedBalanceFilter) {
            "DUE" -> balance == null || balance > 0L
            "CREDIT" -> balance == null || balance < 0L
            "ZERO" -> balance == null || balance == 0L
            else -> true
        }
        matchesName && matchesBalance
    }
    val balancesReady = suppliers.isNotEmpty() && suppliers.all { balances.containsKey(it.supplierId) }
    val activeBalances = suppliers.mapNotNull { balances[it.supplierId] }
    val totalPurchases = activeBalances.fold(BigInteger.ZERO) { total, value ->
        total.add(BigInteger.valueOf(value.confirmedPurchases))
    }
    val totalPayments = activeBalances.fold(BigInteger.ZERO) { total, value ->
        total.add(BigInteger.valueOf(value.activePayments))
    }
    val netBalance = activeBalances.fold(BigInteger.ZERO) { total, value ->
        total.add(BigInteger.valueOf(value.balance))
    }

    androidx.compose.runtime.LaunchedEffect(suppliers) {
        val service = SupplierPaymentServiceV9(database)
        suppliers.forEach { supplier ->
            when (val result = service.getBalance(supplier.supplierId)) {
                is SupplierPaymentResultV9.Balance -> balances[supplier.supplierId] = result.value
                else -> Unit
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(database) {
        invoiceSummariesLoaded = false
        invoiceSummaries = runCatching {
            database.supplierDao().confirmedInvoiceSummaries().associateBy { it.supplierId }
        }.getOrDefault(emptyMap())
        invoiceSummariesLoaded = true
    }

    androidx.compose.runtime.LaunchedEffect(historySupplier?.supplierId) {
        val supplierId = historySupplier?.supplierId ?: return@LaunchedEffect
        historyLoading = true
        historyError = null
        historyItems = emptyList()
        try {
            val dao = database.supplierDao()
            val purchases = dao.confirmedPurchaseHistory(supplierId)
            val entries = dao.entriesHistory(supplierId)
            val corrections = dao.confirmedCorrectionHistory(supplierId)

            historyItems = buildList {
                purchases.forEach { purchase ->
                    add(
                        SupplierHistoryDisplayItem(
                            key = "purchase-${purchase.purchaseId}",
                            date = purchase.invoiceDate,
                            title = "فاتورة شراء",
                            details = purchase.supplierInvoiceNo?.takeIf { it.isNotBlank() }
                                ?: "رقم الفاتورة الداخلي: ${purchase.purchaseId}",
                            amountLabel = "+${formatCurrencyV9(purchase.netTotal, currencySymbol)}"
                        )
                    )
                }
                entries.forEach { entry ->
                    val title = when (entry.type) {
                        SupplierEntryType.OPENING -> "رصيد افتتاحي"
                        SupplierEntryType.PAYMENT -> "دفعة"
                        SupplierEntryType.RECEIPT -> "إيصال"
                    }
                    val details = listOfNotNull(
                        entry.reference?.takeIf { it.isNotBlank() }?.let { "المرجع: $it" },
                        entry.note?.takeIf { it.isNotBlank() },
                        entry.cancelReason?.takeIf { it.isNotBlank() }?.let { "سبب الإلغاء: $it" }
                    ).joinToString(" • ").ifBlank { null }
                    val amountLabel = when (entry.type) {
                        SupplierEntryType.OPENING -> "${formatCurrencyV9(entry.amount, currencySymbol)}"
                        SupplierEntryType.PAYMENT -> if (entry.status == RecordStatus.ACTIVE) {
                            "-${formatCurrencyV9(entry.amount, currencySymbol)}"
                        } else {
                            "${formatCurrencyV9(entry.amount, currencySymbol)}"
                        }
                        SupplierEntryType.RECEIPT -> "${formatCurrencyV9(entry.amount, currencySymbol)}"
                    }
                    add(
                        SupplierHistoryDisplayItem(
                            key = "entry-${entry.entryId}",
                            date = entry.entryDate,
                            title = title,
                            details = details,
                            amountLabel = amountLabel,
                            statusLabel = if (entry.status == RecordStatus.CANCELLED) "ملغاة" else null,
                            isCancelled = entry.status == RecordStatus.CANCELLED
                        )
                    )
                }
                corrections.forEach { correction ->
                    val delta = correction.supplierAmountDelta
                    val title = when {
                        delta > 0L -> "زيادة مستحقات المورد"
                        delta < 0L -> "تخفيض مستحقات المورد"
                        else -> "تصحيح دون أثر مالي"
                    }
                    val amount = when {
                        delta > 0L -> "+${formatCurrencyV9(delta, currencySymbol)}"
                        else -> "${formatCurrencyV9(delta, currencySymbol)}"
                    }
                    add(
                        SupplierHistoryDisplayItem(
                            key = "correction-${correction.correctionId}",
                            date = correction.correctionDate,
                            title = title,
                            details = "فاتورة الشراء #${correction.purchaseId} • ${correction.reason}",
                            amountLabel = amount,
                            statusLabel = "مؤكدة"
                        )
                    )
                }
            }.sortedWith(
                compareByDescending<SupplierHistoryDisplayItem> { it.date }
                    .thenByDescending { it.key }
            )
        } catch (failure: Exception) {
            historyError = failure.message ?: "تعذر تحميل سجل حركات المورد."
        } finally {
            historyLoading = false
        }
    }

    if (editingSupplier != null) {
        AlertDialog(
            onDismissRequest = { if (!editBusy) editingSupplier = null },
            title = { Text("تعديل بيانات المورد") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editNameText,
                        onValueChange = { editNameText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("اسم المورد") }
                    )
                    OutlinedTextField(
                        value = editPhoneText,
                        onValueChange = { editPhoneText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("رقم الهاتف (اختياري)") }
                    )
                    OutlinedTextField(
                        value = editNotesText,
                        onValueChange = { editNotesText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("ملاحظات (اختيارية)") }
                    )
                    editError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(colors = successTextButtonColors(), enabled = !editBusy, onClick = {
                    val supplier = editingSupplier ?: return@TextButton
                    editBusy = true
                    editError = null
                    scope.launch {
                        try {
                            when (SupplierSetupServiceV9(database).update(
                                supplierId = supplier.supplierId,
                                draft = SupplierUpdateDraftV9(
                                    name = editNameText,
                                    phone = editPhoneText,
                                    notes = editNotesText
                                )
                            )) {
                                is SupplierUpdateResultV9.Updated -> {
                                    editingSupplier = null
                                    message = "تم تحديث بيانات المورد."
                                }
                                SupplierUpdateResultV9.InvalidName ->
                                    editError = "اسم المورد مطلوب."
                                SupplierUpdateResultV9.DuplicateName ->
                                    editError = "يوجد مورد آخر بهذا الاسم."
                                SupplierUpdateResultV9.SupplierNotFound ->
                                    editError = "تعذر العثور على المورد."
                            }
                        } catch (failure: Exception) {
                            editError = failure.message ?: "حدث خطأ أثناء تحديث بيانات المورد."
                        } finally {
                            editBusy = false
                        }
                    }
                }) { Text(if (editBusy) "جارٍ الحفظ..." else "حفظ التعديلات") }
            },
            dismissButton = {
                TextButton(enabled = !editBusy, onClick = { editingSupplier = null }) {
                    Text("إلغاء")
                }
            }
        )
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
                TextButton(colors = successTextButtonColors(), enabled = !busy, onClick = {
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
                                entryDate = paymentRequestDate,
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
                                    paymentRequestDate = SystemAppClock.nowMillis()
                                    message = "تم تسجيل الدفعة."
                                }
                                is SupplierPaymentResultV9.AlreadyProcessed -> {
                                    balances[supplier.supplierId] = result.currentBalance
                                    selectedSupplier = null
                                    amountText = ""
                                    referenceText = ""
                                    noteText = ""
                                    paymentRequestUuid = UUID.randomUUID().toString()
                                    paymentRequestDate = SystemAppClock.nowMillis()
                                    message = if (result.status == RecordStatus.ACTIVE) {
                                        "الدفعة مسجلة مسبقاً."
                                    } else {
                                        "الدفعة مسجلة مسبقاً لكنها ملغاة."
                                    }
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

    if (historySupplier != null) {
        AlertDialog(
            onDismissRequest = { historySupplier = null },
            title = { Text("سجل حركات ${historySupplier!!.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        historyLoading -> Text("جارٍ تحميل سجل الحركات...")
                        historyError != null -> Text(historyError!!, color = MaterialTheme.colorScheme.error)
                        historyItems.isEmpty() -> Text("لا توجد حركات مسجلة لهذا المورد.")
                        else -> LazyColumn(
                            modifier = Modifier.heightIn(max = 420.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(historyItems, key = { it.key }) { item ->
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                                    )
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(item.title, fontWeight = FontWeight.Bold)
                                            Text(
                                                item.amountLabel,
                                                fontWeight = FontWeight.Bold,
                                                color = if (item.isCancelled) {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                } else {
                                                    MaterialTheme.colorScheme.primary
                                                }
                                            )
                                        }
                                        Text(
                                            formatSupplierHistoryDate(item.date),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        item.details?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                        item.statusLabel?.let {
                                            Text(
                                                it,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (item.isCancelled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { historySupplier = null }) { Text("إغلاق") }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    label = { Text("ابحث باسم المورد", style = MaterialTheme.typography.bodySmall) },
                    shape = RoundedCornerShape(14.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
            listOf(
                "ALL" to "الكل",
                "DUE" to "مستحق",
                "CREDIT" to "دائن",
                "ZERO" to "صفر"
            ).forEach { (filter, label) ->
                TextButton(
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(34.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 2.dp, vertical = 2.dp),
                    onClick = { selectedBalanceFilter = filter }
                ) {
                    Text(
                        if (selectedBalanceFilter == filter) "✓ $label" else label,
                        maxLines = 1,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selectedBalanceFilter == filter) FontWeight.Bold else FontWeight.Normal
                    )
                }
                }
            }
        }
    }

        if (showSummaryCards) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SupplierSummaryCard(
                title = "عدد الموردين",
                value = suppliers.size.toString(),
                modifier = Modifier.weight(1f)
            )
            SupplierSummaryCard(
                title = "صافي أرصدة الموردين",
                value = if (balancesReady || suppliers.isEmpty()) "${appendCurrencySymbolV9(formatSupplierAggregate(netBalance), currencySymbol)}" else "جارٍ الحساب...",
                modifier = Modifier.weight(1f),
                highlighted = true
            )
        }
        TextButton(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 2.dp),
            onClick = { summaryExpanded = !summaryExpanded }
        ) {
            Text(
                if (summaryExpanded) "إخفاء تفاصيل الحسابات ↑" else "إظهار إجمالي المشتريات والدفعات ↓",
                style = MaterialTheme.typography.labelMedium
            )
        }
        AnimatedVisibility(visible = summaryExpanded) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SupplierSummaryCard(
                    title = "إجمالي المشتريات",
                    value = if (balancesReady) "${appendCurrencySymbolV9(formatSupplierAggregate(totalPurchases), currencySymbol)}" else "جارٍ الحساب...",
                    modifier = Modifier.weight(1f)
                )
                SupplierSummaryCard(
                    title = "إجمالي الدفعات",
                    value = if (balancesReady || suppliers.isEmpty()) "${appendCurrencySymbolV9(formatSupplierAggregate(totalPayments), currencySymbol)}" else "جارٍ الحساب...",
                    modifier = Modifier.weight(1f)
                )
            }
        }
        }
        Text(
            "الرصيد الموجب: مبلغ مستحق للمورد على الصيدلية • الرصيد السالب: رصيد دائن للصيدلية.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (suppliers.isEmpty()) {
            Text("لا يوجد موردون نشطون. يمكنك إضافة مورد من صفحة المشتريات.")
        } else if (filteredSuppliers.isEmpty()) {
            Text("لا توجد نتائج مطابقة للبحث أو فلتر الرصيد.")
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(filteredSuppliers, key = { it.supplierId }) { supplier ->
                    val balance = balances[supplier.supplierId]
                    Card(
                        onClick = { historySupplier = supplier },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        supplier.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    supplier.phone?.takeIf { it.isNotBlank() }?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                Column(
                                    horizontalAlignment = androidx.compose.ui.Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        balance?.let { formatCurrencyV9(it.balance, currencySymbol) } ?: "جارٍ الحساب...",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = when {
                                            balance == null -> MaterialTheme.colorScheme.onSurface
                                            balance.balance > 0L -> MaterialTheme.colorScheme.error
                                            balance.balance < 0L -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.onSurface
                                        }
                                    )
                                    Text(
                                        when {
                                            balance == null -> "جارٍ حساب الرصيد..."
                                            balance.balance > 0L -> "مستحق للمورد"
                                            balance.balance < 0L -> "رصيد دائن للصيدلية"
                                            else -> "لا يوجد رصيد مستحق"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            val invoiceSummary = invoiceSummaries[supplier.supplierId]
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "آخر فاتورة: " + if (!invoiceSummariesLoaded) "جارٍ التحميل..." else
                                        invoiceSummary?.latestInvoiceDate?.let {
                                            DateTimeFormatter.ofPattern("yyyy-MM-dd")
                                                .withZone(ZoneId.systemDefault())
                                                .format(Instant.ofEpochMilli(it))
                                        } ?: "لا توجد",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "الفواتير المؤكدة: ${if (invoiceSummariesLoaded) invoiceSummary?.invoiceCount ?: 0 else "—"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                TextButton(
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 1.dp, vertical = 2.dp),
                                    onClick = {
                                        selectedSupplier = supplier
                                        paymentRequestUuid = UUID.randomUUID().toString()
                                        paymentRequestDate = SystemAppClock.nowMillis()
                                        amountText = ""
                                        referenceText = ""
                                        noteText = ""
                                        message = null
                                    }
                                ) { Text("دفعة", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                                TextButton(
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f),
                                    enabled = balance != null && balance.balance > 0L,
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 1.dp, vertical = 2.dp),
                                    onClick = {
                                        val currentBalance = balance?.balance ?: return@TextButton
                                        if (currentBalance <= 0L) return@TextButton
                                        selectedSupplier = supplier
                                        paymentRequestUuid = UUID.randomUUID().toString()
                                        paymentRequestDate = SystemAppClock.nowMillis()
                                        amountText = BigDecimal.valueOf(currentBalance)
                                            .movePointLeft(3)
                                            .stripTrailingZeros()
                                            .toPlainString()
                                        referenceText = ""
                                        noteText = "تسديد كامل الرصيد"
                                        message = null
                                    }
                                ) { Text("تسديد", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                                TextButton(
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 1.dp, vertical = 2.dp),
                                    onClick = { historySupplier = supplier }
                                ) { Text("السجل", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                                TextButton(
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 1.dp, vertical = 2.dp),
                                    onClick = {
                                        editingSupplier = supplier
                                        editNameText = supplier.name
                                        editPhoneText = supplier.phone.orEmpty()
                                        editNotesText = supplier.notes.orEmpty()
                                        editError = null
                                    }
                                ) { Text("تعديل", style = MaterialTheme.typography.labelMedium, maxLines = 1) }
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun SupplierSummaryCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

private fun formatSupplierAggregate(amount: BigInteger): String =
    BigDecimal(amount).movePointLeft(3).stripTrailingZeros().toPlainString()


private data class SupplierHistoryDisplayItem(
    val key: String,
    val date: Long,
    val title: String,
    val details: String?,
    val amountLabel: String,
    val statusLabel: String? = null,
    val isCancelled: Boolean = false
)

private fun formatSupplierHistoryDate(timestamp: Long): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(timestamp))
