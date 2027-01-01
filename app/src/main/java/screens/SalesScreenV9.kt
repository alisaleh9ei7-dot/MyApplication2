package com.example.myapplication.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Remove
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
import com.example.myapplication.data.v9.entity.BatchSource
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

/**
 * In-memory sale state owned by AppMainShell. It survives screen navigation,
 * but is intentionally not persisted across Activity/process recreation.
 */
class SalesScreenStateV9 {
    val cart = mutableStateOf<List<SaleLineDraftV9>>(emptyList())
    val cartUuid = mutableStateOf(UUID.randomUUID().toString())
    val pendingSaleId = mutableStateOf<Long?>(null)
    val pendingInvoiceNo = mutableStateOf<String?>(null)
}

@Composable
fun SalesScreenV9(database: PharmacyDatabaseV9, state: SalesScreenStateV9? = null) {
    val screenState = state ?: remember { SalesScreenStateV9() }
    val catalogItems by database.itemDao().observeAll().collectAsState(initial = emptyList())
    val currencySymbol = rememberCurrencySymbolV9(database)
    val activeItems = remember(catalogItems) { catalogItems.filter { it.isActive } }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedItem by remember { mutableStateOf<ItemEntity?>(null) }
    var cart by screenState.cart
    var profitEstimates by remember { mutableStateOf<Map<Long, Pair<Long, Boolean>>>(emptyMap()) }
    var cartUuid by screenState.cartUuid
    var pendingSaleId by screenState.pendingSaleId
    var pendingInvoiceNo by screenState.pendingInvoiceNo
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
                var referenceCost = BigInteger.ZERO
                var estimated = false
                database.batchDao().sellableFefo(line.itemId, today).forEach { batch ->
                    if (qtyLeft > 0L) {
                        val take = minOf(qtyLeft, batch.qtyRemaining)
                        val batchReferenceCost = when (batch.source) {
                            BatchSource.PURCHASE -> database.purchaseDao()
                                .unitPurchasePriceForBatch(batch.batchId)
                                ?.let { BigInteger.valueOf(it).multiply(BigInteger.valueOf(take)) }
                            BatchSource.OPENING -> BatchCostAllocatorV9.allocate(
                                batch.costRemaining, batch.qtyRemaining, take
                            )?.let(BigInteger::valueOf)
                            else -> null
                        }
                        if (batchReferenceCost != null && batchReferenceCost.signum() >= 0) {
                            referenceCost = referenceCost.add(batchReferenceCost)
                            estimated = estimated || batch.costIsEstimated
                            qtyLeft -= take
                        } else {
                            qtyLeft = -1L
                        }
                    }
                }
                if (qtyLeft == 0L) {
                    val revenue = BigInteger.valueOf(line.qty).multiply(BigInteger.valueOf(line.unitPrice))
                    val profit = revenue.subtract(referenceCost)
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
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.medium
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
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
                        colors = successButtonColors(),
                        shape = RoundedCornerShape(12.dp),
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
                                            customerName = null,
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
            modifier = Modifier.fillMaxSize().padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                singleLine = true,
                enabled = !pending && !busy,
                shape = MaterialTheme.shapes.small,
                label = { Text("بحث عن صنف") }
            )

            if (scannerOpen && !pending && !busy) {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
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
                                                                Toast.makeText(context, "تمت إضافة ${item.tradeName} إلى الفاتورة", Toast.LENGTH_SHORT).show()
                                                            }
                                                            else -> {
                                                                cart = cart.map {
                                                                    if (it.itemId == item.itemId) it.copy(qty = nextQty) else it
                                                                }
                                                                Toast.makeText(context, "زادت كمية ${item.tradeName} إلى $nextQty علبة", Toast.LENGTH_SHORT).show()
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


            if (searchQuery.isNotBlank()) {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 190.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    if (filteredItems.isEmpty()) {
                        Text("لا توجد نتائج", modifier = Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyColumn {
                            items(filteredItems, key = { it.itemId }) { item ->
                                TextButton(
                        shape = RoundedCornerShape(12.dp),
                                    onClick = {
                                        scope.launch {
                                            try {
                                                val price = item.boxSalePrice
                                                val requestedQty = 1L
                                                val available = database.batchDao().totalRemainingForItem(item.itemId)
                                                val existing = cart.firstOrNull { it.itemId == item.itemId }
                                                val nextQty = try {
                                                    Math.addExact(existing?.qty ?: 0L, requestedQty)
                                                } catch (_: ArithmeticException) {
                                                    null
                                                }
                                                when {
                                                    price == null || price <= 0L -> message = "سعر بيع العلبة غير محدد للصنف ${item.tradeName}."
                                                    available <= 0L -> message = "لا توجد كمية متاحة من ${item.tradeName}."
                                                    nextQty == null -> message = "تجاوزت كمية الصنف الحد المسموح."
                                                    nextQty > available -> message = "المتاح من ${item.tradeName}: $available علبة."
                                                    existing == null -> cart = cart + SaleLineDraftV9(item.itemId, requestedQty, price)
                                                    else -> cart = cart.map { if (it.itemId == item.itemId) it.copy(qty = nextQty) else it }
                                                }
                                                if (price != null && price > 0L && available > 0L && nextQty != null && nextQty <= available) {
                                                    Toast.makeText(context, "تمت إضافة ${item.tradeName} إلى الفاتورة", Toast.LENGTH_SHORT).show()
                                                    searchQuery = ""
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

            Text("سلة الفاتورة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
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
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items(cart, key = { it.itemId }) { line ->
                        val item = activeItems.firstOrNull { it.itemId == line.itemId }
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                            shape = MaterialTheme.shapes.medium
                        ) {
                            var availableQty by remember(line.itemId) { mutableStateOf<Long?>(null) }
                            var lastPurchasePrice by remember(line.itemId) { mutableStateOf<Long?>(null) }
                            LaunchedEffect(line.itemId) {
                                availableQty = database.batchDao().totalRemainingForItem(line.itemId)
                                lastPurchasePrice = database.purchaseDao().lastConfirmedUnitPurchasePrice(line.itemId)
                            }
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        item?.tradeName ?: "صنف غير متاح",
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text("المتاح", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            availableQty?.let { "$it علبة" } ?: "جارٍ التحميل",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                                item?.let {
                                    val details = listOf(it.dosageForm, it.strength, it.company)
                                        .filter(String::isNotBlank)
                                        .joinToString(" • ")
                                    if (details.isNotBlank()) {
                                        Text(
                                            details,
                                            modifier = Modifier.fillMaxWidth(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("سعر البيع", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            formatCurrencyV9(line.unitPrice, currencySymbol),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("آخر سعر شراء مؤكد", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            lastPurchasePrice?.let { formatCurrencyV9(it, currencySymbol) } ?: "غير متاح",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                                androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        IconButton(
                                            enabled = !pending && !busy && line.qty > 1L,
                                            onClick = {
                                                cart = cart.map { if (it.itemId == line.itemId) it.copy(qty = line.qty - 1L) else it }
                                            }
                                        ) { Icon(Icons.Default.Remove, contentDescription = "تقليل الكمية") }
                                        Text(line.qty.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                        IconButton(
                                            enabled = !pending && !busy && availableQty != null && line.qty < availableQty!!,
                                            onClick = {
                                                cart = cart.map { if (it.itemId == line.itemId) it.copy(qty = line.qty + 1L) else it }
                                            }
                                        ) { Icon(Icons.Default.Add, contentDescription = "زيادة الكمية") }
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        horizontalAlignment = Alignment.End,
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text("الإجمالي", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            runCatching { formatCurrencyV9(Math.multiplyExact(line.qty, line.unitPrice), currencySymbol) }.getOrDefault("—"),
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    val profitEstimate = profitEstimates[line.itemId]
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        horizontalAlignment = Alignment.End,
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text("الربح", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            profitEstimate?.let { (profit, estimated) ->
                                                formatCurrencyV9(profit, currencySymbol) + if (estimated) " (تقديري)" else ""
                                            } ?: "غير متاح",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = profitEstimate?.first?.let {
                                                if (it >= 0L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                            } ?: MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TextButton(
                                        colors = dangerTextButtonColors(),
                                        shape = RoundedCornerShape(12.dp),
                                        enabled = !pending && !busy,
                                        onClick = { cart = cart.filterNot { it.itemId == line.itemId } },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                    ) { Text("حذف") }
                                }
                            }
                        }
                    }
                }
            }

            message?.let { currentMessage ->
                val isConfirmation = currentMessage.startsWith("تم تأكيد الفاتورة")
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (isConfirmation) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium
                ) {
                    Text(
                        text = currentMessage,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                        color = if (isConfirmation) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (isConfirmation) FontWeight.Medium else FontWeight.Normal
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