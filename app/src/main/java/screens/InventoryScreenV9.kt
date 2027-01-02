package com.example.myapplication.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.ui.window.DialogProperties
import com.example.myapplication.ui.ItemsViewModel
import com.example.myapplication.data.v9.service.ItemDraftV9
import com.example.myapplication.data.v9.service.ItemSaveResultV9
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import com.example.myapplication.core.Money
import com.example.myapplication.ui.theme.ErrorRed
import com.example.myapplication.ui.theme.SuccessGreen
import com.example.myapplication.ui.theme.WarningAmber
import com.example.myapplication.utils.ExpiryDatePolicy
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.dao.InventoryBatchDetailRowV9
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.MovementType
import com.example.myapplication.data.v9.service.OpeningStockResultV9
import com.example.myapplication.data.v9.service.OpeningStockServiceV9
import com.example.myapplication.data.v9.service.StockOutReasonV9
import com.example.myapplication.data.v9.service.StockOutResultV9
import com.example.myapplication.data.v9.service.StockOutServiceV9
import com.example.myapplication.data.v9.service.BatchEditResultV9
import com.example.myapplication.data.v9.service.BatchEditServiceV9
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class InventoryTopBarAction { OPENING_STOCK, STOCK_OUT, TOGGLE_MOVEMENT_HISTORY }

@Composable
fun InventoryScreenV9(
    database: PharmacyDatabaseV9,
    viewModel: ItemsViewModel,
    topBarAction: InventoryTopBarAction? = null,
    onTopBarActionHandled: () -> Unit = {}
) {
    val showSummaryCards = rememberSummaryCardsVisibilityV9()
    val inventory by remember(database) { database.batchDao().observeInventory() }.collectAsState(initial = emptyList())
    val batches by remember(database) { database.batchDao().observeRemainingBatches() }.collectAsState(initial = emptyList())
    val batchDetails by remember(database) { database.batchDao().observeBatchDetails() }.collectAsState(initial = emptyList())
    val catalog by remember(database) { database.itemDao().observeAll() }.collectAsState(initial = emptyList())
    val settings by remember(database) { database.settingDao().observeAll() }.collectAsState(initial = emptyList())
    val currencySymbol = currencySymbolFromSettingsV9(settings)
    val movementHistory by remember(database) { database.stockMovementDao().observeHistory() }.collectAsState(initial = emptyList())
    val activeItems = remember(catalog) { catalog.filter { it.isActive } }
    val scope = rememberCoroutineScope()
    var scannedItemBarcode by remember { mutableStateOf<String?>(null) }
    val inventoryBarcodeLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        scannedItemBarcode = result.contents?.trim()?.takeIf { it.isNotEmpty() }
    }

    var editingItem by remember { mutableStateOf<ItemEntity?>(null) }
    var showItemEditor by rememberSaveable { mutableStateOf(false) }
    var itemEditorFeedback by remember { mutableStateOf<String?>(null) }

    var search by rememberSaveable { mutableStateOf("") }
    var selectedSort by rememberSaveable { mutableStateOf(InventorySortOptionV9.ALPHABETICAL) }
    var showMovementHistory by rememberSaveable { mutableStateOf(false) }
    var expandedItemId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showHistoricalBatches by rememberSaveable { mutableStateOf(false) }
    var showInventorySummary by rememberSaveable { mutableStateOf(true) }
    var showOpeningPicker by rememberSaveable { mutableStateOf(false) }
    var showOpeningForm by rememberSaveable { mutableStateOf(false) }
    var openingItem by remember { mutableStateOf<ItemEntity?>(null) }
    var openingQty by rememberSaveable { mutableStateOf("1") }
    var openingCost by rememberSaveable { mutableStateOf("") }
    var openingExpiry by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    var openingNote by rememberSaveable { mutableStateOf("") }

    var showStockOutPicker by rememberSaveable { mutableStateOf(false) }
    var showStockOutForm by rememberSaveable { mutableStateOf(false) }
    var selectedBatch by remember { mutableStateOf<BatchEntity?>(null) }
    var stockOutQty by rememberSaveable { mutableStateOf("1") }
    var stockOutReason by rememberSaveable { mutableStateOf(StockOutReasonV9.DAMAGED.name) }
    var stockOutNote by rememberSaveable { mutableStateOf("") }

    var editingBatch by remember { mutableStateOf<InventoryBatchDetailRowV9?>(null) }
    var showBatchEditor by rememberSaveable { mutableStateOf(false) }
    var batchExpiryInput by rememberSaveable { mutableStateOf("") }
    var batchUnitCostInput by rememberSaveable { mutableStateOf("") }
    var batchBasicPurchasePriceInput by rememberSaveable { mutableStateOf("") }
    var batchSalePriceInput by rememberSaveable { mutableStateOf("") }
    var batchQtyInput by rememberSaveable { mutableStateOf("") }
    var batchEditorFeedback by remember { mutableStateOf<String?>(null) }
    val openBatchEditor: (InventoryBatchDetailRowV9) -> Unit = { batch ->
        expandedItemId = null
        showHistoricalBatches = false
        editingBatch = batch
        batchExpiryInput = batch.expiryDate?.let { ExpiryDatePolicy.formatEpochDay(it) } ?: ""
        batchUnitCostInput = batch.unitCost.toString()
        batchBasicPurchasePriceInput = batch.basicPurchasePrice?.toString() ?: ""
        batchSalePriceInput = batch.salePrice?.toString() ?: ""
        batchQtyInput = batch.qtyRemaining.toString()
        batchEditorFeedback = null
        showBatchEditor = true
    }

    var busy by rememberSaveable { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(topBarAction) {
        when (topBarAction) {
            InventoryTopBarAction.OPENING_STOCK -> { showOpeningPicker = true; message = null }
            InventoryTopBarAction.STOCK_OUT -> { showStockOutPicker = true; message = null }
            InventoryTopBarAction.TOGGLE_MOVEMENT_HISTORY -> {
                showMovementHistory = !showMovementHistory
                search = ""
            }
            null -> Unit
        }
        if (topBarAction != null) onTopBarActionHandled()
    }

    val todayEpochDay = remember { LocalDate.now().toEpochDay() }
    val defaultThreshold = settings.firstOrNull { it.key == "low_stock_threshold" }?.value?.toLongOrNull()?.coerceIn(1L, 100000L) ?: 2L
    val totalBoxes = inventory.sumOf { it.qtyRemaining }
    val lowStockCount = inventory.count {
        val threshold = if (it.reorderLevel > 0L) it.reorderLevel else defaultThreshold
        it.qtyRemaining <= threshold
    }
    val inventoryValue = batchDetails.sumOf { batch ->
        val referenceBoxPrice = batch.unitPurchasePrice ?: batch.unitCost
        referenceBoxPrice * batch.qtyRemaining
    }
    val filtered = remember(inventory, catalog, search, selectedSort, defaultThreshold, todayEpochDay) {
        val query = search.trim()
        val matching = inventory.filter { stockItem ->
            val itemDetails = catalog.firstOrNull { it.itemId == stockItem.itemId }
            stockItem.tradeName.contains(query, ignoreCase = true) ||
                stockItem.strength.contains(query, ignoreCase = true) ||
                stockItem.company.contains(query, ignoreCase = true) ||
                (stockItem.location?.contains(query, ignoreCase = true) == true) ||
                (itemDetails?.activeIngredient?.contains(query, ignoreCase = true) == true) ||
                (itemDetails?.barcode?.contains(query, ignoreCase = true) == true)
        }
        when (selectedSort) {
            InventorySortOptionV9.ALPHABETICAL -> matching.sortedBy { it.tradeName.lowercase() }
            InventorySortOptionV9.LOWEST_STOCK -> matching.sortedBy { it.qtyRemaining }
            InventorySortOptionV9.HIGHEST_STOCK -> matching.sortedByDescending { it.qtyRemaining }
            InventorySortOptionV9.LOW_STOCK -> matching.filter {
                it.qtyRemaining <= (if (it.reorderLevel > 0L) it.reorderLevel else defaultThreshold)
            }.sortedBy { it.qtyRemaining }
            InventorySortOptionV9.EXPIRING_SOON -> matching.filter {
                it.earliestExpiryDate != null && it.earliestExpiryDate in todayEpochDay..(todayEpochDay + 30)
            }.sortedBy { it.earliestExpiryDate }
            InventorySortOptionV9.EXPIRED -> matching.filter {
                it.earliestExpiryDate != null && it.earliestExpiryDate < todayEpochDay
            }.sortedBy { it.earliestExpiryDate }
        }
    }
    val filteredMovements = remember(movementHistory, search) {
        val query = search.trim()
        if (query.isEmpty()) movementHistory else movementHistory.filter {
            it.itemName.contains(query, ignoreCase = true)
        }
    }

    if (showOpeningPicker) {
        AlertDialog(
            onDismissRequest = { showOpeningPicker = false },
            title = { Text("اختر صنفاً للرصيد الافتتاحي") },
            text = {
                if (activeItems.isEmpty()) {
                    Text(
                        "لا توجد أصناف نشطة. أضف صنفاً أولاً من صفحة الأصناف، ثم ارجع لتسجيل رصيده الافتتاحي.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn {
                        items(activeItems, key = { it.itemId }) { item ->
                            TextButton(onClick = {
                                openingItem = item
                                showOpeningPicker = false
                                showOpeningForm = true
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text(item.tradeName, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showOpeningPicker = false }) { Text("إغلاق") } }
        )
    }

    if (showOpeningForm && openingItem != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) showOpeningForm = false },
            title = { Text("رصيد افتتاحي: ${openingItem!!.tradeName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(openingQty, { openingQty = it.filter(Char::isDigit).take(9) }, label = { Text("الكمية بالعلب") }, singleLine = true)
                    OutlinedTextField(openingCost, { openingCost = it }, label = { Text("إجمالي تكلفة الكمية") }, singleLine = true)
                    Text(
                        "أدخل تكلفة جميع العلب في هذا الرصيد، وليس تكلفة العلبة الواحدة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = openingExpiry,
                        onValueChange = { value: TextFieldValue ->
                            val digitsBeforeCursor = value.text.take(value.selection.start).count(Char::isDigit)
                            val digits = value.text.filter(Char::isDigit).take(6)
                            val formatted = if (digits.length > 2) {
                                "${digits.take(2)}/${digits.drop(2)}"
                            } else {
                                digits
                            }
                            val cursor = (digitsBeforeCursor + if (digitsBeforeCursor > 2) 1 else 0)
                                .coerceIn(0, formatted.length)
                            openingExpiry = TextFieldValue(formatted, TextRange(cursor))
                        },
                        label = { Text("الصلاحية MM/YYYY (إن وجدت)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )
                    OutlinedTextField(openingNote, { openingNote = it }, label = { Text("ملاحظة (اختيارية)") })
                    if (openingItem!!.requiresExpiry) {
                        Text("هذا الصنف يتطلب إدخال تاريخ صلاحية.", color = MaterialTheme.colorScheme.error)
                    }
                    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(colors = successTextButtonColors(), enabled = !busy, onClick = {
                    val qty = openingQty.toLongOrNull()
                    val cost = Money.parse(openingCost)
                    val expiry = if (openingExpiry.text.isBlank()) null else ExpiryDatePolicy.parseExpiryDateToEpochDay(openingExpiry.text)
                    if (qty == null || qty <= 0L || cost == null || cost < 0L ||
                        (openingExpiry.text.isNotBlank() && expiry == null)
                    ) {
                        message = "تحقق من الكمية والتكلفة وتاريخ الصلاحية."
                        return@TextButton
                    }
                    busy = true
                    scope.launch {
                        try {
                            when (OpeningStockServiceV9(database).addOpeningStock(
                                itemId = openingItem!!.itemId,
                                qtyBoxes = qty,
                                remainingCost = cost,
                                expiryDate = expiry,
                                note = openingNote
                            )) {
                                is OpeningStockResultV9.Added -> {
                                    message = "تم تسجيل الرصيد الافتتاحي."
                                    showOpeningForm = false
                                    openingItem = null
                                    openingQty = "1"
                                    openingCost = ""
                                    openingExpiry = TextFieldValue("")
                                    openingNote = ""
                                }
                                else -> message = "تعذر تسجيل الرصيد الافتتاحي: تحقق من الصنف والكمية والتكلفة والصلاحية."
                            }
                        } catch (failure: Exception) {
                            message = failure.message ?: "حدث خطأ أثناء تسجيل الرصيد الافتتاحي."
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(if (busy) "جارٍ الحفظ..." else "حفظ الرصيد") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { showOpeningForm = false }) { Text("إلغاء") } }
        )
    }

    if (showStockOutPicker) {
        AlertDialog(
            onDismissRequest = { showStockOutPicker = false },
            title = { Text("اختر دفعة للشطب") },
            text = {
                if (batches.isEmpty()) {
                    Text("لا توجد دفعات متبقية للشطب.")
                } else {
                    LazyColumn {
                        items(batches, key = { it.batchId }) { batch ->
                            val itemName = catalog.firstOrNull { it.itemId == batch.itemId }?.tradeName ?: "صنف #${batch.itemId}"
                            TextButton(onClick = {
                                selectedBatch = batch
                                showStockOutPicker = false
                                showStockOutForm = true
                            }, modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(itemName, fontWeight = FontWeight.Bold)
                                    Text("المتبقي: ${batch.qtyRemaining} علبة • الدفعة #${batch.batchId}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showStockOutPicker = false }) { Text("إغلاق") } }
        )
    }

    if (showStockOutForm && selectedBatch != null) {
        val batch = selectedBatch!!
        val itemName = catalog.firstOrNull { it.itemId == batch.itemId }?.tradeName ?: "صنف #${batch.itemId}"
        AlertDialog(
            onDismissRequest = { if (!busy) showStockOutForm = false },
            title = { Text("شطب من: $itemName") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("المتاح في الدفعة: ${batch.qtyRemaining} علبة")
                    OutlinedTextField(stockOutQty, { stockOutQty = it.filter(Char::isDigit).take(9) }, label = { Text("الكمية بالعلب") }, singleLine = true)
                    Text("سبب الشطب")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { stockOutReason = StockOutReasonV9.EXPIRED.name }) { Text(if (stockOutReason == "EXPIRED") "✓ منتهي" else "منتهي") }
                        TextButton(onClick = { stockOutReason = StockOutReasonV9.DAMAGED.name }) { Text(if (stockOutReason == "DAMAGED") "✓ تالف" else "تالف") }
                        TextButton(onClick = { stockOutReason = StockOutReasonV9.ENTRY_ERROR.name }) { Text(if (stockOutReason == "ENTRY_ERROR") "✓ خطأ إدخال" else "خطأ إدخال") }
                    }
                    OutlinedTextField(stockOutNote, { stockOutNote = it }, label = { Text("ملاحظة (اختيارية)") })
                    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(colors = successTextButtonColors(), enabled = !busy, onClick = {
                    val qty = stockOutQty.toLongOrNull()
                    if (qty == null || qty <= 0L) {
                        message = "أدخل كمية علب صحيحة."
                        return@TextButton
                    }
                    busy = true
                    scope.launch {
                        try {
                            when (StockOutServiceV9(database).record(
                                batchId = batch.batchId,
                                qtyBoxes = qty,
                                reason = StockOutReasonV9.valueOf(stockOutReason),
                                note = stockOutNote
                            )) {
                                is StockOutResultV9.Recorded -> {
                                    message = "تم تسجيل حركة الشطب."
                                    showStockOutForm = false
                                    selectedBatch = null
                                    stockOutQty = "1"
                                    stockOutNote = ""
                                }
                                StockOutResultV9.ExpiryNotConfirmed -> message = "لا يمكن اختيار منتهي الصلاحية لهذه الدفعة؛ تحقق من تاريخها."
                                else -> message = "تعذر تسجيل الشطب؛ تحقق من الكمية والدفعة."
                            }
                        } catch (failure: Exception) {
                            message = failure.message ?: "حدث خطأ أثناء تسجيل الشطب."
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(if (busy) "جارٍ التسجيل..." else "تأكيد الشطب") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { showStockOutForm = false }) { Text("إلغاء") } }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        if (showSummaryCards) {
        OutlinedButton(
            onClick = { showInventorySummary = !showInventorySummary },
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(if (showInventorySummary) "إخفاء تفاصيل المخزون" else "إظهار تفاصيل المخزون")
                androidx.compose.material3.Icon(
                    imageVector = if (showInventorySummary) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null
                )
            }
        }
        AnimatedVisibility(
            visible = showInventorySummary,
            enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut()
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    InventoryStatCardV9("الأصناف", inventory.size.toString(), Modifier.weight(1f))
                    InventoryStatCardV9("الكميات بالعلب", totalBoxes.toString(), Modifier.weight(1f))
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text("قيمة المخزون بسعر الشراء الأساسي", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(formatCurrencyV9(inventoryValue, currencySymbol), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer, maxLines = 1)
                    }
                }
            }
        }
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        modifier = Modifier.weight(2.5f).heightIn(min = 56.dp),
                        singleLine = true,
                        label = { Text("اسم، مادة، شركة، موقع، باركود", style = MaterialTheme.typography.bodySmall) }
                    )
                    InventorySortDropdownV9(
                        selected = selectedSort,
                        onSelected = { selectedSort = it },
                        modifier = Modifier.weight(0.7f)
                    )
                }
            }
        }
        message?.let {
            Text(
                it,
                color = if (it.startsWith("تم ")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium
            )
        }
        if (showMovementHistory) {
            if (filteredMovements.isEmpty()) {
                Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceVariant) {
                    Text(
                        if (movementHistory.isEmpty()) "لا توجد حركات مخزون مسجلة." else "لا توجد حركات مطابقة للبحث.",
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filteredMovements, key = { it.movementId }) { movement ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(movement.itemName, fontWeight = FontWeight.Bold)
                                Text(
                                    "${movementTypeLabelV9(movement.type)} • ${formatMovementDateV9(movement.movementDate)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "الكمية: ${if (movement.qtyDelta > 0L) "+" else ""}${movement.qtyDelta} علبة",
                                    fontWeight = FontWeight.Medium
                                )
                                movement.reason?.let {
                                    Text("السبب: ${stockOutReasonLabelV9(it)}", style = MaterialTheme.typography.bodySmall)
                                }
                                movement.note?.takeIf { it.isNotBlank() }?.let {
                                    Text("ملاحظة: $it", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        } else if (filtered.isEmpty()) {
            Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceVariant) {
                Text(
                    if (inventory.isEmpty() && activeItems.isEmpty()) {
                        "لا توجد أصناف نشطة في صفحة الأصناف. أضف صنفاً أولاً، ثم سجّل رصيده الافتتاحي أو أضف كمية من خلال فاتورة شراء."
                    } else if (inventory.isEmpty()) {
                        "لا يوجد مخزون مسجل حالياً. يمكنك تسجيل رصيد افتتاحي أو تأكيد فاتورة شراء لإضافة الكميات."
                    } else {
                        "لا توجد أصناف مطابقة للبحث."
                    },
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(filtered, key = { it.itemId }) { item ->
                    val fullItem = catalog.firstOrNull { it.itemId == item.itemId }
                    val itemBatches = batchDetails.filter { it.itemId == item.itemId }
                    val remainingItemBatches = itemBatches.filter { it.qtyRemaining > 0L }
                    val historicalItemBatches = itemBatches.filter { it.qtyRemaining <= 0L }
                    val expanded = expandedItemId == item.itemId
                    val itemThreshold = if (item.reorderLevel > 0L) item.reorderLevel else defaultThreshold
                    val isExpired = item.earliestExpiryDate != null && item.earliestExpiryDate < todayEpochDay
                    val statusLabel = when {
                        item.qtyRemaining == 0L -> "نفد المخزون"
                        isExpired -> "توجد دفعة منتهية الصلاحية"
                        item.qtyRemaining <= itemThreshold -> "مخزون منخفض"
                        else -> "متوفر"
                    }
                    val statusColor = when {
                        item.qtyRemaining == 0L || isExpired -> ErrorRed
                        item.qtyRemaining <= itemThreshold -> WarningAmber
                        else -> SuccessGreen
                    }
                    val latestBatch = remainingItemBatches.firstOrNull() ?: itemBatches.firstOrNull()
                    Card(
                        onClick = {
                            expandedItemId = item.itemId
                            showHistoricalBatches = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = MaterialTheme.shapes.medium,
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            Box(
                                modifier = Modifier.width(5.dp).fillMaxHeight().background(statusColor)
                            )
                            Column(
                                modifier = Modifier.weight(1f).padding(7.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            item.tradeName,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val details = listOf(item.strength, item.company).filter { it.isNotBlank() }.joinToString(" • ")
                                        if (details.isNotBlank()) {
                                            Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                    item.earliestExpiryDate?.let { expiry ->
                                        Text(
                                            "الصلاحية: ${runCatching { ExpiryDatePolicy.formatEpochDay(expiry) }.getOrDefault("-")}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isExpired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
                                        )
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        InventoryMetricV9("الرصيد", "${item.qtyRemaining}", if (item.qtyRemaining <= itemThreshold) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                                        InventoryMetricV9("الطلب", "${itemThreshold}", MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                                    }
                                }
                                Surface(
                                    color = statusColor.copy(alpha = 0.12f),
                                    contentColor = statusColor,
                                    shape = MaterialTheme.shapes.small
                                ) {
                                    Text(
                                        statusLabel,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        InventoryMetricV9(
                                            "سعر الشراء",
                                            latestBatch?.takeIf { it.source == "PURCHASE" }?.unitPurchasePrice?.let { formatCurrencyV9(it, currencySymbol) } ?: "-",
                                            MaterialTheme.colorScheme.tertiary,
                                            Modifier.weight(1f)
                                        )
                                        InventoryMetricV9(
                                            if (latestBatch?.source == "PURCHASE") "سعر الصافي" else "التكلفة",
                                            latestBatch?.let { formatCurrencyV9(it.unitCost, currencySymbol) } ?: "-",
                                            MaterialTheme.colorScheme.tertiary,
                                            Modifier.weight(1f)
                                        )
                                        InventoryMetricV9(
                                            "البيع",
                                            fullItem?.boxSalePrice?.let { formatCurrencyV9(it, currencySymbol) } ?: "-",
                                            MaterialTheme.colorScheme.primary,
                                            Modifier.weight(1f)
                                        )
                                        OutlinedButton(
                                            onClick = { expandedItemId = if (expanded) null else item.itemId },
                                            shape = RoundedCornerShape(10.dp),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 3.dp)
                                        ) {
                                            Text("التفاصيل", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                                if (expanded && fullItem != null) {
                                    AlertDialog(
                                        onDismissRequest = {
                                            expandedItemId = null
                                            showHistoricalBatches = false
                                        },
                                        modifier = Modifier.fillMaxWidth(0.96f),
                                        properties = DialogProperties(usePlatformDefaultWidth = false),
                                        title = { Text(fullItem.tradeName, fontWeight = FontWeight.Bold) },
                                        text = {
                                            Column(
                                                modifier = Modifier.fillMaxWidth()
                                                    .heightIn(max = 680.dp)
                                                    .verticalScroll(rememberScrollState()),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                        Text("بيانات الصنف", fontWeight = FontWeight.Bold)
                                        val itemInfo = listOf(
                                            "الاسم التجاري" to fullItem.tradeName,
                                            "المادة الفعالة" to fullItem.activeIngredient,
                                            "التركيز" to fullItem.strength,
                                            "الشكل الدوائي" to fullItem.dosageForm,
                                            "الشركة" to fullItem.company,
                                            "التصنيف" to fullItem.category,
                                            "الموقع" to (fullItem.location ?: ""),
                                            "سعر بيع العلبة" to (fullItem.boxSalePrice?.let { formatCurrencyV9(it, currencySymbol) } ?: ""),
                                            "حد إعادة الطلب" to "${fullItem.reorderLevel} علبة",
                                            "الباركود" to (fullItem.barcode ?: ""),
                                            "يتطلب وصفة طبية" to if (fullItem.requiresPrescription) "نعم" else "لا",
                                            "يتطلب متابعة الصلاحية" to if (fullItem.requiresExpiry) "نعم" else "لا",
                                            "الحالة" to if (fullItem.isActive) "نشط" else "موقوف"
                                        )
                                        itemInfo.filter { (_, value) -> value.isNotBlank() }.chunked(2).forEach { pair ->
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                pair.forEach { (label, value) ->
                                                    InfoTileV9(label, value.ifBlank { "غير محدد" }, Modifier.weight(1f))
                                                }
                                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                                            }
                                        }
                                        Text("الدفعات المتبقية (${remainingItemBatches.size})", fontWeight = FontWeight.Bold)
                                        if (remainingItemBatches.isEmpty()) {
                                            Text("لا توجد دفعات لها رصيد متبقٍ.", style = MaterialTheme.typography.bodySmall)
                                        } else {
                                            remainingItemBatches.forEach { batch ->
                                                Card(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                                ) {
                                                    Column(
                                                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                                    ) {
                                                        Text("دفعة #${batch.batchId} • ${batchSourceLabelV9(batch.source)}", fontWeight = FontWeight.Bold)
                                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                            InfoTileV9("المستلم", "${batch.qtyReceived}", Modifier.weight(1f))
                                                            InfoTileV9("المتبقي", "${batch.qtyRemaining}", Modifier.weight(1f))
                                                        }
                                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                            InfoTileV9(
                                                                "الصلاحية",
                                                                batch.expiryDate?.let { runCatching { ExpiryDatePolicy.formatEpochDay(it) }.getOrDefault("-") } ?: "-",
                                                                Modifier.weight(1f)
                                                            )
                                                            if (batch.source == "PURCHASE") {
                                                                Column(
                                                                    modifier = Modifier.weight(1f),
                                                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                                                ) {
                                                                    InfoTileV9(
                                                                        "سعر الشراء المرجعي",
                                                                        batch.unitPurchasePrice?.let { formatCurrencyV9(it, currencySymbol) } ?: "-"
                                                                    )
                                                                    InfoTileV9(
                                                                        if (batch.costIsEstimated) "سعر الصافي • تقديري" else "سعر الصافي",
                                                                        formatCurrencyV9(batch.unitCost, currencySymbol)
                                                                    )
                                                                }
                                                            } else {
                                                                InfoTileV9(
                                                                    if (batch.costIsEstimated) "تكلفة العلبة • تقديرية" else "تكلفة العلبة",
                                                                    formatCurrencyV9(batch.unitCost, currencySymbol),
                                                                    Modifier.weight(1f)
                                                                )
                                                            }
                                                        }
                                                        if (batch.source == "PURCHASE") {
                                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                InfoTileV9("المورد", batch.supplierName ?: "-", Modifier.weight(1f))
                                                                InfoTileV9("فاتورة المورد", batch.supplierInvoiceNo ?: "-", Modifier.weight(1f))
                                                            }
                                                            batch.invoiceDate?.let { date ->
                                                                Text("تاريخ الفاتورة: ${runCatching { LocalDate.ofEpochDay(date).toString() }.getOrDefault("-")}", style = MaterialTheme.typography.bodySmall)
                                                            }
                                                        }
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.End
                                                        ) {
                                                            TextButton(onClick = { openBatchEditor(batch) }) {
                                                                Text("تعديل بيانات الدفعة")
                                                            }
                                                            TextButton(
                                                                enabled = !busy && batch.qtyRemaining > 0L,
                                                                onClick = {
                                                                    val selected = batches.firstOrNull { it.batchId == batch.batchId }
                                                                    if (selected != null) {
                                                                        expandedItemId = null
                                                                        selectedBatch = selected
                                                                        stockOutQty = "1"
                                                                        stockOutReason = StockOutReasonV9.DAMAGED.name
                                                                        stockOutNote = ""
                                                                        message = null
                                                                        showStockOutForm = true
                                                                    }
                                                                }
                                                            ) {
                                                                Text("شطب من هذه الدفعة")
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        if (historicalItemBatches.isNotEmpty()) {
                                            TextButton(onClick = { showHistoricalBatches = !showHistoricalBatches }) {
                                                Text(if (showHistoricalBatches) "إخفاء الدفعات السابقة" else "عرض الدفعات السابقة (${historicalItemBatches.size})")
                                            }
                                            if (showHistoricalBatches) {
                                                Text("دفعات سابقة", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                                                historicalItemBatches.forEach { batch ->
                                                    Card(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                                    ) {
                                                        Column(
                                                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                                        ) {
                                                            Text("دفعة #${batch.batchId} • ${batchSourceLabelV9(batch.source)}", fontWeight = FontWeight.Bold)
                                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                InfoTileV9("المستلم", "${batch.qtyReceived}", Modifier.weight(1f))
                                                                InfoTileV9("المتبقي", "${batch.qtyRemaining}", Modifier.weight(1f))
                                                            }
                                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                InfoTileV9(
                                                                    "الصلاحية",
                                                                    batch.expiryDate?.let { runCatching { ExpiryDatePolicy.formatEpochDay(it) }.getOrDefault("-") } ?: "-",
                                                                    Modifier.weight(1f)
                                                                )
                                                                if (batch.source == "PURCHASE") {
                                                                    Column(
                                                                        modifier = Modifier.weight(1f),
                                                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                                                    ) {
                                                                        InfoTileV9(
                                                                            "سعر الشراء الأساسي",
                                                                            batch.basicPurchasePrice?.let { formatCurrencyV9(it, currencySymbol) } ?: "غير معروف"
                                                                        )
                                                                        InfoTileV9(
                                                                            if (batch.costIsEstimated) "سعر الصافي • تقديري" else "سعر الصافي",
                                                                            formatCurrencyV9(batch.unitCost, currencySymbol)
                                                                        )
                                                                    }
                                                                } else {
                                                                    Column(
                                                                        modifier = Modifier.weight(1f),
                                                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                                                    ) {
                                                                        InfoTileV9(
                                                                            "سعر الشراء الأساسي",
                                                                            batch.basicPurchasePrice?.let { formatCurrencyV9(it, currencySymbol) } ?: "غير معروف"
                                                                        )
                                                                        InfoTileV9(
                                                                            if (batch.costIsEstimated) "تكلفة العلبة • تقديرية" else "تكلفة العلبة",
                                                                            formatCurrencyV9(batch.unitCost, currencySymbol)
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                            if (batch.source == "PURCHASE") {
                                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                    InfoTileV9("المورد", batch.supplierName ?: "-", Modifier.weight(1f))
                                                                    InfoTileV9("فاتورة المورد", batch.supplierInvoiceNo ?: "-", Modifier.weight(1f))
                                                                }
                                                                batch.invoiceDate?.let { date ->
                                                                    Text("تاريخ الفاتورة: ${runCatching { LocalDate.ofEpochDay(date).toString() }.getOrDefault("-")}", style = MaterialTheme.typography.bodySmall)
                                                                }
                                                            }
                                                            TextButton(
                                                                onClick = { openBatchEditor(batch) },
                                                                modifier = Modifier.align(Alignment.End)
                                                            ) {
                                                                Text("تعديل بيانات الدفعة")
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    
                                            }
                                        },
                                        confirmButton = {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                TextButton(onClick = {
                                                    editingItem = fullItem
                                                    itemEditorFeedback = null
                                                    expandedItemId = null
                                                    showHistoricalBatches = false
                                                    showItemEditor = true
                                                }) { Text("تعديل الصنف") }
                                                TextButton(onClick = {
                                                    expandedItemId = null
                                                    showHistoricalBatches = false
                                                }) { Text("إغلاق") }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showBatchEditor && editingBatch != null) {
        val batch = editingBatch!!
        val batchItem = catalog.firstOrNull { it.itemId == batch.itemId }
        AlertDialog(
            onDismissRequest = { if (!busy) showBatchEditor = false },
            title = { Text("تعديل بيانات الدفعة #${batch.batchId}") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(batchItem?.tradeName ?: "الصنف #${batch.itemId}", fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = batchExpiryInput,
                        onValueChange = { batchExpiryInput = it.filter { ch -> ch.isDigit() || ch == '/' }.take(7) },
                        label = { Text("الصلاحية (MM/YYYY)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = batchUnitCostInput,
                        onValueChange = { batchUnitCostInput = it.filter(Char::isDigit).take(12) },
                        label = { Text("تكلفة الشراء للوحدة") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(
                        value = batchBasicPurchasePriceInput,
                        onValueChange = { batchBasicPurchasePriceInput = it.filter(Char::isDigit).take(12) },
                        label = { Text("سعر الشراء الأساسي للعلبة (اتركه فارغاً إذا كان غير معروف)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(
                        value = batchSalePriceInput,
                        onValueChange = { batchSalePriceInput = it.filter(Char::isDigit).take(12) },
                        label = { Text("سعر البيع للوحدة (اتركه فارغاً لاستخدام سعر الصنف)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(
                        value = batchQtyInput,
                        onValueChange = { batchQtyInput = it.filter(Char::isDigit).take(12) },
                        label = { Text("الكمية المتبقية بالعلب") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    Text(
                        "زيادة الكمية تضيف تكلفة الوحدات المضافة بسعر الوحدة الجديد، وخفضها يخصم التكلفة المتبقية بالتوزيع النسبي. تغيير تكلفة الوحدة وحده لا يعيد تقييم المخزون أو الفواتير السابقة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "تعديل سعر الشراء الأساسي يؤثر على الدفعة والمبيعات المستقبلية فقط، ولا يغير تكلفة المخزون الفعلية أو أسعار المبيعات السابقة المجمدة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    batchEditorFeedback?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { showBatchEditor = false }) { Text("إلغاء") }
            },
            confirmButton = {
                TextButton(colors = successTextButtonColors(), enabled = !busy, onClick = {
                    val expiry = if (batchExpiryInput.isBlank()) null
                        else ExpiryDatePolicy.parseExpiryDateToEpochDay(batchExpiryInput)
                    val unitCost = batchUnitCostInput.toLongOrNull()
                    val basicPurchasePrice = if (batchBasicPurchasePriceInput.isBlank()) null else batchBasicPurchasePriceInput.toLongOrNull()
                    val salePrice = if (batchSalePriceInput.isBlank()) null else batchSalePriceInput.toLongOrNull()
                    val qty = batchQtyInput.toLongOrNull()
                    when {
                        batchExpiryInput.isNotBlank() && expiry == null ->
                            batchEditorFeedback = "أدخل تاريخ صلاحية صحيحاً بصيغة MM/YYYY."
                        unitCost == null || unitCost < 0L ->
                            batchEditorFeedback = "أدخل تكلفة وحدة صحيحة."
                        batchBasicPurchasePriceInput.isNotBlank() && (basicPurchasePrice == null || basicPurchasePrice < 0L) ->
                            batchEditorFeedback = "سعر الشراء الأساسي يجب أن يكون رقماً غير سالب أو يُترك فارغاً."
                        batchSalePriceInput.isNotBlank() && (salePrice == null || salePrice <= 0L) ->
                            batchEditorFeedback = "سعر البيع يجب أن يكون أكبر من صفر أو يُترك فارغاً."
                        qty == null || qty < 0L ->
                            batchEditorFeedback = "أدخل كمية متبقية صحيحة."
                        else -> {
                            busy = true
                            batchEditorFeedback = null
                            scope.launch {
                                try {
                                    when (BatchEditServiceV9(database).update(
                                        batchId = batch.batchId,
                                        expiryDate = expiry,
                                        unitCost = unitCost,
                                        salePrice = salePrice,
                                        qtyRemaining = qty,
                                        basicPurchasePrice = basicPurchasePrice
                                    )) {
                                        is BatchEditResultV9.Saved -> {
                                            message = "تم تعديل بيانات الدفعة."
                                            showBatchEditor = false
                                            editingBatch = null
                                        }
                                        BatchEditResultV9.BatchNotFound -> batchEditorFeedback = "الدفعة غير موجودة."
                                        BatchEditResultV9.ItemNotFound -> batchEditorFeedback = "الصنف المرتبط بالدفعة غير موجود."
                                        BatchEditResultV9.ExpiryRequired -> batchEditorFeedback = "هذا الصنف يتطلب تاريخ صلاحية."
                                        BatchEditResultV9.InvalidUnitCost -> batchEditorFeedback = "تكلفة الوحدة غير صحيحة."
                                        BatchEditResultV9.InvalidBasicPurchasePrice -> batchEditorFeedback = "سعر الشراء الأساسي غير صحيح."
                                        BatchEditResultV9.InvalidSalePrice -> batchEditorFeedback = "سعر البيع غير صحيح."
                                        BatchEditResultV9.InvalidQuantity -> batchEditorFeedback = "الكمية غير صحيحة."
                                        BatchEditResultV9.InvalidBalance -> batchEditorFeedback = "تعذر احتساب تكلفة تسوية الكمية."
                                        BatchEditResultV9.InvalidClock -> batchEditorFeedback = "تعذر قراءة وقت الجهاز."
                                        BatchEditResultV9.StaleBatch -> batchEditorFeedback = "تغيرت بيانات الدفعة؛ أغلق النافذة وافتحها مجدداً."
                                    }
                                } catch (_: Exception) {
                                    batchEditorFeedback = "تعذر حفظ التعديل؛ لم تُعتمد أي تغييرات."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                }) { Text("حفظ التعديلات") }
            }
        )
    }

    if (showItemEditor && editingItem != null) {
        ItemEditorDialog(
            item = editingItem,
            feedback = itemEditorFeedback,
            scannedBarcode = scannedItemBarcode,
            onBarcodeHandled = { scannedItemBarcode = null },
            onScanBarcode = {
                inventoryBarcodeLauncher.launch(
                    ScanOptions().apply {
                        setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
                        setPrompt("امسح باركود الصنف")
                        setBeepEnabled(false)
                        setOrientationLocked(true)
                    }
                )
            },
            onDismiss = {
                showItemEditor = false
                editingItem = null
            },
            onSave = { draft: ItemDraftV9 ->
                viewModel.save(editingItem!!.itemId, draft) { result ->
                    when (result) {
                        is ItemSaveResultV9.Saved -> {
                            message = "تم تعديل بيانات الصنف."
                            showItemEditor = false
                            editingItem = null
                        }
                        ItemSaveResultV9.ItemNotFound -> itemEditorFeedback = "الصنف غير موجود."
                        ItemSaveResultV9.InvalidName -> itemEditorFeedback = "اسم الصنف مطلوب."
                        ItemSaveResultV9.InvalidReorderLevel -> itemEditorFeedback = "حد الطلب يجب أن يكون صفراً أو أكبر."
                        ItemSaveResultV9.InvalidSalePrice -> itemEditorFeedback = "سعر البيع يجب أن يكون أكبر من صفر."
                        ItemSaveResultV9.DuplicateNaturalKey -> itemEditorFeedback = "يوجد صنف مطابق بالاسم والمادة والتركيز والشكل والشركة."
                        ItemSaveResultV9.DuplicateBarcode -> itemEditorFeedback = "هذا الباركود مستخدم لصنف آخر."
                        ItemSaveResultV9.InvalidClock -> itemEditorFeedback = "تعذر قراءة وقت الجهاز."
                    }
                }
            }
        )
    }
}

private fun batchSourceLabelV9(source: String): String = when (source) {
    "PURCHASE" -> "شراء"
    "OPENING" -> "رصيد افتتاحي"
    "CUSTOMER_RETURN" -> "مرتجع عميل"
    else -> source
}

private fun movementTypeLabelV9(type: MovementType): String = when (type) {
    MovementType.OPENING -> "رصيد افتتاحي"
    MovementType.PURCHASE -> "شراء"
    MovementType.SALE -> "بيع"
    MovementType.SALE_CANCEL -> "إلغاء بيع"
    MovementType.CUSTOMER_RETURN -> "مرتجع زبون"
    MovementType.STOCK_OUT -> "شطب"
    MovementType.PURCHASE_CORRECTION -> "تصحيح شراء"
    MovementType.BATCH_ADJUSTMENT -> "تسوية تعديل دفعة"
}

private fun stockOutReasonLabelV9(reason: String): String = when (reason) {
    "EXPIRED" -> "منتهي الصلاحية"
    "DAMAGED" -> "تالف"
    "ENTRY_ERROR" -> "خطأ إدخال"
    else -> reason
}

private fun formatMovementDateV9(millis: Long): String = runCatching {
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(millis))
}.getOrDefault("-")


@Composable
private fun InfoTileV9(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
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

private enum class InventorySortOptionV9(val label: String) {
    ALPHABETICAL("أبجدي (أ-ي)"),
    LOWEST_STOCK("الأقل كمية"),
    HIGHEST_STOCK("الأكثر كمية"),
    EXPIRING_SOON("قاربت على الانتهاء"),
    EXPIRED("منتهية الصلاحية"),
    LOW_STOCK("نواقص فقط")
}

@Composable
private fun InventorySortDropdownV9(
    selected: InventorySortOptionV9,
    onSelected: (InventorySortOptionV9) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        OutlinedTextField(
            value = selected.label,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("ترتيب / تصفية") },
            trailingIcon = {
                androidx.compose.material3.Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "إغلاق خيارات التصفية" else "فتح خيارات التصفية"
                )
            }
        )
        Box(modifier = Modifier.matchParentSize().clickable { expanded = true })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            InventorySortOptionV9.values().forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        onSelected(option)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun InventoryStatCardV9(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface
) {
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}

@Composable
private fun InventoryMetricV9(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = valueColor, maxLines = 1)
    }
}
