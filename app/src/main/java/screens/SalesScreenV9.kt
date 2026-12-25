package com.example.myapplication.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.core.Money
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.domain.BatchCostAllocatorV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.service.SaleConfirmationResultV9
import com.example.myapplication.data.v9.service.SaleDraftResultV9
import com.example.myapplication.data.v9.service.SaleDraftServiceV9
import com.example.myapplication.data.v9.service.SaleLineDraftV9
import com.example.myapplication.data.v9.service.SaleServiceV9
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import java.math.BigInteger
import java.time.Instant
import java.util.UUID

@Composable
fun SalesScreenV9(database: PharmacyDatabaseV9) {
    val catalogItems by database.itemDao().observeAll().collectAsState(initial = emptyList())
    val currencySymbol = rememberCurrencySymbolV9(database)
    val activeItems = remember(catalogItems) { catalogItems.filter { it.isActive } }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedItem by remember { mutableStateOf<ItemEntity?>(null) }
    var quantityText by rememberSaveable { mutableStateOf("1") }
    var customerName by rememberSaveable { mutableStateOf("") }
    var showCustomerField by rememberSaveable { mutableStateOf(false) }
    var cart by remember { mutableStateOf<List<SaleLineDraftV9>>(emptyList()) }
    var profitEstimates by remember { mutableStateOf<Map<Long, Pair<Long, Boolean>>>(emptyMap()) }
    var showProfitDetails by rememberSaveable { mutableStateOf(false) }
    // The cart itself is not restored after process recreation, so its request key
    // and in-memory pending pointer must not outlive that cart either.
    var cartUuid by remember { mutableStateOf(UUID.randomUUID().toString()) }
    var pendingSaleId by remember { mutableStateOf<Long?>(null) }
    var pendingInvoiceNo by remember { mutableStateOf<String?>(null) }
    var busy by rememberSaveable { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var scannerOpen by remember { mutableStateOf(false) }
    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        cameraGranted = granted
        if (granted) {
            scannerOpen = true
        } else {
            message = "يلزم السماح بالكاميرا لاستخدام ماسح الباركود."
        }
    }

    val pending = pendingSaleId != null
    val filteredItems = remember(activeItems, searchQuery) {
        val query = searchQuery.trim()
        if (query.isEmpty()) {
            emptyList()
        } else {
            activeItems.filter { item ->
                listOf(
                    item.tradeName,
                    item.activeIngredient,
                    item.strength,
                    item.dosageForm,
                    item.company,
                    item.barcode.orEmpty()
                ).any { field -> field.contains(query, ignoreCase = true) }
            }
        }
    }
    val total = remember(cart) {
        cart.fold(BigInteger.ZERO) { acc, line ->
            acc.add(BigInteger.valueOf(line.qty).multiply(BigInteger.valueOf(line.unitPrice)))
        }
    }
    val totalText = if (total <= BigInteger.valueOf(Long.MAX_VALUE)) formatCurrencyV9(total.toLong(), currencySymbol) else "تجاوز الحد"

    LaunchedEffect(cart) {
        val estimates = mutableMapOf<Long, Pair<Long, Boolean>>()
        val now = SystemAppClock.nowMillis()
        if (now >= 0L) {
            val today = Instant.ofEpochMilli(now).atZone(SystemAppClock.timeZone().toZoneId()).toLocalDate().toEpochDay()
            cart.forEach { line ->
                var qtyLeft = line.qty
                var cost = BigInteger.ZERO
                var estimated = false
                database.batchDao().sellableFefo(line.itemId, today).forEach { batch ->
                    if (qtyLeft > 0L) {
                        val take = minOf(qtyLeft, batch.qtyRemaining)
                        val allocated = BatchCostAllocatorV9.allocate(batch.costRemaining, batch.qtyRemaining, take)
                        if (allocated != null) {
                            cost = cost.add(BigInteger.valueOf(allocated))
                            estimated = estimated || batch.costIsEstimated
                            qtyLeft -= take
                        }
                    }
                }
                if (qtyLeft == 0L) {
                    val revenue = BigInteger.valueOf(line.qty).multiply(BigInteger.valueOf(line.unitPrice))
                    val profit = revenue.subtract(cost)
                    if (profit >= BigInteger.valueOf(Long.MIN_VALUE) && profit <= BigInteger.valueOf(Long.MAX_VALUE)) {
                        estimates[line.itemId] = profit.toLong() to estimated
                    }
                }
            }
        }
        profitEstimates = estimates
    }

    Scaffold(
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TextButton(
                            enabled = !pending && !busy,
                            onClick = { showCustomerField = !showCustomerField },
                            contentPadding = PaddingValues(horizontal = 4.dp)
                        ) {
                            Text(if (showCustomerField) "إخفاء بيانات الزبون" else "+ إضافة زبون (اختياري)")
                        }
                        if (showCustomerField) {
                            OutlinedTextField(
                                value = customerName,
                                onValueChange = { customerName = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                enabled = !pending && !busy,
                                shape = MaterialTheme.shapes.small,
                                label = { Text("اسم الزبون (اختياري)") }
                            )
                        }
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.medium
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("إجمالي الفاتورة", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text(
                                totalText,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                    Button(
                        onClick = {
                            if (cart.isEmpty() || busy) return@Button
                            scannerOpen = false
                            busy = true
                            message = null
                            scope.launch {
                                try {
                                    val saleId = pendingSaleId ?: run {
                                        when (val created = SaleDraftServiceV9(database).createPendingSale(
                                            cartUuid = cartUuid,
                                            customerName = customerName.trim().takeIf { it.isNotEmpty() },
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
                                                    is SaleDraftResultV9.InsufficientStock -> "المخزون غير كافٍ. المتاح: ${created.available} علبة."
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
                                                showCustomerField = false
                                                showProfitDetails = false
                                                selectedItem = null
                                                searchQuery = ""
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
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        enabled = cart.isNotEmpty() && !busy,
                        shape = MaterialTheme.shapes.medium
                    ) {
                        Text(
                            when {
                                busy -> "جارٍ التأكيد..."
                                pending -> "إعادة محاولة تأكيد البيع"
                                else -> "تأكيد البيع"
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    ) { paddingValues ->
        Box(Modifier.fillMaxSize().padding(paddingValues)) {
        Column(
            modifier = Modifier.fillMaxSize().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (scannerOpen && !pending && !busy) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("وجّه الكاميرا نحو باركود الصنف.")
                        Box(modifier = Modifier.fillMaxWidth().height(180.dp)) {
                            SalesBarcodeScannerV9 { barcode ->
                                    scope.launch {
                                        try {
                                            val item = database.itemDao().getActiveByBarcode(barcode)
                                            if (item == null) {
                                                message = "لا يوجد صنف نشط محفوظ بهذا الباركود."
                                            } else {
                                                val available = database.batchDao().totalRemainingForItem(item.itemId)
                                                val price = item.boxSalePrice
                                                when {
                                                    available <= 0L -> message = "الصنف ${item.tradeName} لا يملك كمية متبقية."
                                                    price == null || price < 0L -> message = "سعر بيع العلبة غير محدد للصنف ${item.tradeName}."
                                                    else -> {
                                                        val existing = cart.firstOrNull { it.itemId == item.itemId }
                                                        val nextQty = try {
                                                            Math.addExact(existing?.qty ?: 0L, 1L)
                                                        } catch (_: ArithmeticException) {
                                                            null
                                                        }
                                                        when {
                                                            nextQty == null -> message = "تجاوزت كمية الصنف الحد المسموح."
                                                            nextQty > available -> message = "الكمية المتبقية من ${item.tradeName}: $available علبة."
                                                            existing == null -> {
                                                                cart = cart + SaleLineDraftV9(item.itemId, 1L, price)
                                                                message = "تمت إضافة ${item.tradeName} إلى السلة."
                                                            }
                                                            else -> {
                                                                cart = cart.map {
                                                                    if (it.itemId == item.itemId) it.copy(qty = nextQty) else it
                                                                }
                                                                message = "زادت كمية ${item.tradeName} إلى $nextQty علبة."
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        } catch (failure: Exception) {
                                            message = failure.message ?: "تعذرت قراءة الصنف من قاعدة البيانات."
                                        }
                                    }
                                }
                        }
                        Text(
                            "المسح مستمر تلقائياً. أبعد كل صنف عن الكاميرا قبل توجيهها إلى الصنف التالي.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = { scannerOpen = false }) { Text("إغلاق") }
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                shape = MaterialTheme.shapes.large
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("إضافة صنف إلى الفاتورة", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                            singleLine = true,
                            enabled = !pending && !busy,
                            shape = MaterialTheme.shapes.small,
                            label = { Text("بحث عن صنف") }
                        )
                        OutlinedTextField(
                            value = quantityText,
                            onValueChange = { quantityText = it.filter(Char::isDigit).take(9) },
                            modifier = Modifier.width(132.dp).align(Alignment.End),
                            singleLine = true,
                            enabled = !pending && !busy,
                            shape = MaterialTheme.shapes.small,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            label = { Text("الكمية بالعلب") }
                        )
                    }
                }
            }

            if (searchQuery.isNotBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 190.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    if (filteredItems.isEmpty()) {
                        Text("لا توجد نتائج", modifier = Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyColumn {
                            items(filteredItems, key = { it.itemId }) { item ->
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            try {
                                                val price = item.boxSalePrice
                                                val requestedQty = quantityText.toLongOrNull()
                                                val available = database.batchDao().totalRemainingForItem(item.itemId)
                                                val existing = cart.firstOrNull { it.itemId == item.itemId }
                                                val nextQty = if (requestedQty != null && requestedQty > 0L) {
                                                    try { Math.addExact(existing?.qty ?: 0L, requestedQty) } catch (_: ArithmeticException) { null }
                                                } else null
                                                when {
                                                    requestedQty == null || requestedQty <= 0L -> message = "أدخل كمية علب صحيحة."
                                                    price == null || price <= 0L -> message = "سعر بيع العلبة غير محدد للصنف ${item.tradeName}."
                                                    available <= 0L -> message = "لا توجد كمية متاحة من ${item.tradeName}."
                                                    nextQty == null -> message = "تجاوزت كمية الصنف الحد المسموح."
                                                    nextQty > available -> message = "المتاح من ${item.tradeName}: $available علبة."
                                                    existing == null -> cart = cart + SaleLineDraftV9(item.itemId, requestedQty, price)
                                                    else -> cart = cart.map { if (it.itemId == item.itemId) it.copy(qty = nextQty) else it }
                                                }
                                                if (requestedQty != null && requestedQty > 0L && price != null && price > 0L && available > 0L && nextQty != null && nextQty <= available) {
                                                    message = "تمت إضافة ${item.tradeName} إلى الفاتورة."
                                                    searchQuery = ""
                                                    quantityText = "1"
                                                }
                                            } catch (failure: Exception) { message = failure.message ?: "تعذرت إضافة الصنف." }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Text(item.tradeName, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                                        Text(
                                            "سعر العلبة: ${item.boxSalePrice?.let { formatCurrencyV9(it, currencySymbol) } ?: "غير محدد"}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("سلة الفاتورة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                if (cart.isNotEmpty()) {
                    TextButton(onClick = { showProfitDetails = !showProfitDetails }) {
                        Text(if (showProfitDetails) "إخفاء الربح" else "عرض الربح")
                    }
                }
            }
            if (cart.isEmpty()) {
                Column(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("السلة فارغة", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(cart, key = { it.itemId }) { line ->
                        val item = activeItems.firstOrNull { it.itemId == line.itemId }
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                            shape = MaterialTheme.shapes.medium
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(item?.tradeName ?: "صنف غير متاح", modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    TextButton(
                                        enabled = !pending && !busy,
                                        onClick = { cart = cart.filterNot { it.itemId == line.itemId } },
                                        contentPadding = PaddingValues(horizontal = 8.dp)
                                    ) { Text("حذف") }
                                }
                                var quantityDraft by remember(line.itemId, line.qty) {
                                    mutableStateOf(line.qty.toString())
                                }
                                LaunchedEffect(quantityDraft, line.itemId) {
                                    val requestedQty = quantityDraft.toLongOrNull()
                                    if (requestedQty != null && requestedQty > 0L) {
                                        val available = database.batchDao().totalRemainingForItem(line.itemId)
                                        if (requestedQty > available) {
                                            message = "الكمية المتاحة: $available علبة."
                                        } else {
                                            cart = cart.map {
                                                if (it.itemId == line.itemId) it.copy(qty = requestedQty) else it
                                            }
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedTextField(
                                        value = quantityDraft,
                                        onValueChange = { raw ->
                                            quantityDraft = raw.filter(Char::isDigit).take(9)
                                        },
                                        modifier = Modifier.width(104.dp),
                                        singleLine = true,
                                        enabled = !pending && !busy,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        label = { Text("الكمية") }
                                    )
                                    Text("علبة × ${formatCurrencyV9(line.unitPrice, currencySymbol)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(
                                    "الإجمالي: ${runCatching { formatCurrencyV9(Math.multiplyExact(line.qty, line.unitPrice), currencySymbol) }.getOrDefault("—")}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (showProfitDetails) {
                                    profitEstimates[line.itemId]?.let { (profit, estimated) ->
                                        Text("الربح التقديري${if (estimated) " (بعض التكاليف تقديرية)" else ""}: ${formatCurrencyV9(profit, currencySymbol)}", style = MaterialTheme.typography.bodySmall, color = if (profit >= 0L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                                    } ?: Text("الربح التقديري غير متاح حالياً", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            message?.let { currentMessage ->
                val isSuccess = currentMessage.startsWith("تم تأكيد الفاتورة") ||
                    currentMessage.startsWith("تمت إضافة") ||
                    currentMessage.startsWith("زادت كمية")
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (isSuccess) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium
                ) {
                    Text(
                        text = currentMessage,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        color = if (isSuccess) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (isSuccess) FontWeight.Medium else FontWeight.Normal
                    )
                }
            }
            pendingInvoiceNo?.let {
                Text("الفاتورة المعلقة: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
            Box(modifier = Modifier.align(AbsoluteAlignment.BottomRight).padding(16.dp)) {
                FloatingActionButton(
                    onClick = {
                        if (!pending && !busy) {
                            if (scannerOpen) {
                                scannerOpen = false
                            } else if (cameraGranted) {
                                scannerOpen = true
                            } else {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Icon(
                        imageVector = Icons.Filled.CameraAlt,
                        contentDescription = if (scannerOpen) "إغلاق ماسح الباركود" else "فتح ماسح الباركود"
                    )
                }
            }
        }
    }
}