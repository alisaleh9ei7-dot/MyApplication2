package com.example.myapplication.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.foundation.text.KeyboardOptions
import com.example.myapplication.core.Money
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.PurchaseInvoiceEntity
import com.example.myapplication.data.v9.service.PurchaseDraftServiceV9
import com.example.myapplication.data.v9.service.PurchaseLineDraftV9
import com.example.myapplication.data.v9.service.PurchaseDraftResultV9
import com.example.myapplication.data.v9.service.PurchaseServiceV9
import com.example.myapplication.data.v9.service.PurchaseConfirmationResultV9
import com.example.myapplication.data.v9.service.SupplierSetupDraftV9
import com.example.myapplication.data.v9.service.SupplierSetupServiceV9
import com.example.myapplication.data.v9.service.SupplierSetupResultV9
import com.example.myapplication.data.v9.service.ItemDraftV9
import com.example.myapplication.data.v9.service.ItemSaveResultV9
import com.example.myapplication.data.v9.service.ItemServiceV9
import kotlinx.coroutines.launch
import java.math.BigInteger
import java.time.LocalDate
import kotlin.math.roundToInt
import com.example.myapplication.utils.ExpiryDatePolicy
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PurchasesScreenV9(database: PharmacyDatabaseV9) {
    val scope = rememberCoroutineScope()
    val suppliers by database.supplierDao().observeActiveSuppliers().collectAsState(initial = emptyList())
    val items by database.itemDao().observeAll().collectAsState(initial = emptyList())
    val drafts by database.purchaseDao().observeDrafts().collectAsState(initial = emptyList())
    val currencySymbol = rememberCurrencySymbolV9(database)
    val draftService = remember(database) { PurchaseDraftServiceV9(database) }
    val purchaseService = remember(database) { PurchaseServiceV9(database) }
    val supplierService = remember(database) { SupplierSetupServiceV9(database) }
    val itemService = remember(database) { ItemServiceV9(database) }

    var selectedSupplierId by remember { mutableStateOf<Long?>(null) }
    var purchaseSummaryExpanded by remember { mutableStateOf(false) }
    var selectedDraftId by remember { mutableStateOf<Long?>(null) }
    var invoiceNo by remember { mutableStateOf("") }
    var duplicateSupplierInvoiceNo by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(emptyList<com.example.myapplication.data.v9.entity.PurchaseLineEntity>()) }
    var showSupplierDialog by remember { mutableStateOf(false) }
    var showNewItemDialog by remember { mutableStateOf(false) }
    var newItemError by remember { mutableStateOf<String?>(null) }
    var editingLine by remember { mutableStateOf<com.example.myapplication.data.v9.entity.PurchaseLineEntity?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var paidAmountText by remember { mutableStateOf("0") }
    var showConfirmPurchaseDialog by remember { mutableStateOf(false) }
    var showDeleteDraftDialog by remember { mutableStateOf(false) }
    var purchaseLineEntryExpanded by remember(selectedDraftId) { mutableStateOf(true) }
    var scannedPurchaseBarcode by remember { mutableStateOf<String?>(null) }
    var scannedNewItemBarcode by remember { mutableStateOf<String?>(null) }
    val newItemBarcodeLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        scannedNewItemBarcode = result.contents?.trim()?.takeIf { it.isNotEmpty() }
    }
    val purchaseBarcodeLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        scannedPurchaseBarcode = result.contents?.trim()?.takeIf { it.isNotEmpty() }
    }

    LaunchedEffect(selectedDraftId) {
        lines = selectedDraftId?.let { database.purchaseDao().linesFor(it) }.orEmpty()
        paidAmountText = "0"
    }
    LaunchedEffect(drafts, selectedDraftId) {
        if (selectedDraftId == null && drafts.isNotEmpty()) selectedDraftId = drafts.first().purchaseId
        if (selectedDraftId != null && drafts.none { it.purchaseId == selectedDraftId }) {
            selectedDraftId = drafts.firstOrNull()?.purchaseId
        }
    }

    val currentDraft: PurchaseInvoiceEntity? = drafts.firstOrNull { it.purchaseId == selectedDraftId }
    LaunchedEffect(currentDraft?.purchaseId) {
        if (currentDraft == null) {
            selectedSupplierId = null
            invoiceNo = ""
        } else {
            selectedSupplierId = currentDraft.supplierId
            invoiceNo = currentDraft.supplierInvoiceNo.orEmpty()
        }
    }
    LaunchedEffect(selectedSupplierId, invoiceNo, selectedDraftId) {
        val supplierId = selectedSupplierId
        val normalizedInvoiceNo = invoiceNo.trim()
        duplicateSupplierInvoiceNo = if (supplierId != null && selectedDraftId != null && normalizedInvoiceNo.isNotEmpty()) {
            database.purchaseDao().hasSupplierInvoiceNumber(
                supplierId = supplierId,
                invoiceNo = normalizedInvoiceNo,
                excludePurchaseId = selectedDraftId!!
            )
        } else false
    }
    val paidBoxesTotal = lines.fold(BigInteger.ZERO) { acc, line ->
        acc + BigInteger.valueOf(line.paidBoxes)
    }
    val freeBoxesTotal = lines.fold(BigInteger.ZERO) { acc, line ->
        acc + BigInteger.valueOf(line.freeBoxes)
    }
    val totalBoxes = paidBoxesTotal + freeBoxesTotal
    val total = lines.fold(BigInteger.ZERO) { acc, line -> acc + BigInteger.valueOf(line.lineTotal) }
    val totalLabel = runCatching { formatCurrencyV9(total.longValueExact(), currencySymbol) }.getOrElse { "تجاوز الحد المسموح" }
    val parsedPaidAmount = if (paidAmountText.isBlank()) 0L else Money.parse(paidAmountText)
    val balanceAfterPaymentLabel = parsedPaidAmount?.let { paid ->
        runCatching {
            formatCurrencyV9(total.subtract(BigInteger.valueOf(paid)).longValueExact(), currencySymbol)
        }.getOrElse { "تجاوز الحد المسموح" }
    } ?: "أدخل مبلغاً صحيحاً"

    // Space already taken below this screen (bottom navigation). The keyboard covers
    // that area first, so only the remaining part of the IME needs padding here.
    val density = LocalDensity.current
    var spaceBelowScreenPx by remember { mutableIntStateOf(0) }

    Box(Modifier.fillMaxSize()) {
        Column(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                val rootHeight = coordinates.findRootCoordinates().size.height
                val screenBottom = coordinates.positionInRoot().y + coordinates.size.height
                spaceBelowScreenPx = (rootHeight - screenBottom).roundToInt().coerceAtLeast(0)
            }
            .consumeWindowInsets(PaddingValues(bottom = with(density) { spaceBelowScreenPx.toDp() }))
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("بيانات الفاتورة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    var supplierExpanded by remember { mutableStateOf(false) }
                    ExposedDropdownMenuBox(
                        expanded = supplierExpanded,
                        onExpandedChange = { supplierExpanded = it },
                        modifier = Modifier.weight(1.2f)
                    ) {
                        OutlinedTextField(
                            shape = RoundedCornerShape(14.dp),
                            value = suppliers.firstOrNull { it.supplierId == selectedSupplierId }?.name.orEmpty(),
                            onValueChange = {}, readOnly = true, label = { Text("اختيار المورد") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = supplierExpanded) },
                            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
                            singleLine = true
                        )
                        ExposedDropdownMenu(expanded = supplierExpanded, onDismissRequest = { supplierExpanded = false }) {
                            suppliers.forEach { supplier ->
                                DropdownMenuItem(text = { Text(supplier.name) }, onClick = {
                                    supplierExpanded = false
                                    if (supplier.supplierId != selectedSupplierId || currentDraft == null) {
                                        busy = true
                                        scope.launch {
                                            when (val result = draftService.createDraft(supplier.supplierId, System.currentTimeMillis(), null)) {
                                                is PurchaseDraftResultV9.Created -> {
                                                    selectedSupplierId = supplier.supplierId
                                                    selectedDraftId = result.purchaseId
                                                    invoiceNo = ""
                                                    message = "بدأت مسودة شراء جديدة"
                                                }
                                                else -> message = "تعذر بدء مسودة الشراء: $result"
                                            }
                                            busy = false
                                        }
                                    }
                                })
                            }
                        }
                    }
                    OutlinedTextField(
                        shape = RoundedCornerShape(14.dp),
                        value = invoiceNo,
                        onValueChange = { value ->
                            invoiceNo = value
                            selectedDraftId?.let { id ->
                                scope.launch { draftService.updateSupplierInvoiceNo(id, value) }
                            }
                        },
                        label = { Text("رقم الفاتورة") },
                        modifier = Modifier.weight(1f), singleLine = true,
                        enabled = selectedDraftId != null && !busy
                    )
                }
                if (duplicateSupplierInvoiceNo) {
                    Text(
                        "تنبيه: رقم الفاتورة مستخدم مسبقاً لدى هذا المورد. تحقق من الفاتورة؛ يمكنك المتابعة رغم ذلك.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                OutlinedButton(shape = RoundedCornerShape(12.dp), onClick = { showSupplierDialog = true }, enabled = !busy, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    Text("مورد +")
                }
            }
        }

        if (drafts.isNotEmpty()) {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("تفاصيل مسودة الشراء", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (currentDraft != null) {
                        Text(
                            "المسودة #${currentDraft.purchaseId} • ${suppliers.firstOrNull { it.supplierId == currentDraft.supplierId }?.name ?: "مورد"}",
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (drafts.size > 1) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            drafts.forEach { draft ->
                                TextButton(shape = RoundedCornerShape(12.dp), enabled = !busy, onClick = { selectedDraftId = draft.purchaseId }) {
                                    Text("مسودة #${draft.purchaseId}")
                                }
                            }
                        }
                    }
                    if (currentDraft != null) {
                        OutlinedButton(
                            shape = RoundedCornerShape(14.dp),
                            onClick = {
                                newItemError = null
                                showNewItemDialog = true
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("صنف جديد") }

                        if (purchaseLineEntryExpanded) {
                            key(lines.size) {
                                PurchaseLineDialog(
                                    items = items.filter { it.isActive },
                                    database = database,
                                    currencySymbol = currencySymbol,
                                    inline = true,
                                    busy = busy,
                                    scannedBarcode = scannedPurchaseBarcode,
                                    onBarcodeHandled = { scannedPurchaseBarcode = null },
                                    onDismiss = {},
                                    onSave = { itemId, paid, free, purchasePrice, salePrice, expiry ->
                                        scope.launch {
                                            busy = true
                                            try {
                                                val draftLine = PurchaseLineDraftV9(itemId, paid, free, purchasePrice, expiry, salePrice)
                                                val result = draftService.addLine(currentDraft.purchaseId, draftLine)
                                                if (result is PurchaseDraftResultV9.Updated) {
                                                    lines = database.purchaseDao().linesFor(currentDraft.purchaseId)
                                                    purchaseLineEntryExpanded = false
                                                    message = "تمت إضافة الصنف إلى المسودة"
                                                } else {
                                                    message = "تعذرت إضافة الصنف: $result"
                                                }
                                            } catch (_: Exception) {
                                                message = "تعذرت إضافة الصنف. حاول مرة أخرى."
                                            } finally {
                                                busy = false
                                            }
                                        }
                                    }
                                )
                            }
                        } else {
                            OutlinedButton(
                                shape = RoundedCornerShape(14.dp),
                                enabled = !busy,
                                onClick = { purchaseLineEntryExpanded = true },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("إضافة صنف") }
                        }

                        if (lines.isEmpty()) Text("لا توجد أصناف في هذه المسودة بعد.")
                        lines.forEach { line ->
                            val item = items.firstOrNull { it.itemId == line.itemId }
                            Card(
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(
                                            item?.tradeName ?: "صنف #${line.itemId}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            "مدفوع: ${line.paidBoxes} • مجاني: ${line.freeBoxes} • سعر الشراء: ${formatCurrencyV9(line.unitPurchasePrice, currencySymbol)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            "الإجمالي: ${formatCurrencyV9(line.lineTotal, currencySymbol)}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Column(
                                        horizontalAlignment = Alignment.End,
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        OutlinedButton(shape = RoundedCornerShape(12.dp), 
                                            enabled = !busy,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 3.dp),
                                            onClick = { editingLine = line }
                                        ) { Text("تعديل", style = MaterialTheme.typography.labelMedium) }
                                        OutlinedButton(shape = RoundedCornerShape(12.dp), 
                                            enabled = !busy,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 3.dp),
                                            colors = dangerOutlinedButtonColors(),
                                            onClick = {
                                                scope.launch {
                                                    val result = draftService.removeLine(currentDraft.purchaseId, line.lineId)
                                                    if (result is PurchaseDraftResultV9.Updated) {
                                                        lines = database.purchaseDao().linesFor(currentDraft.purchaseId)
                                                        message = "تم حذف الصنف من المسودة"
                                                    } else {
                                                        message = "تعذر حذف الصنف: $result"
                                                    }
                                                }
                                            }
                                        ) { Text("حذف", style = MaterialTheme.typography.labelMedium) }
                                    }
                                }
                            }
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    OutlinedButton(shape = RoundedCornerShape(12.dp), onClick = { purchaseSummaryExpanded = !purchaseSummaryExpanded }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                                        Text(if (purchaseSummaryExpanded) "إخفاء تفاصيل الكميات ↑" else "إظهار تفاصيل الكميات ↓")
                                    }
                                }
                                AnimatedVisibility(visible = purchaseSummaryExpanded) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text("الكمية المدفوعة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                            Text(paidBoxesTotal.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text("الكمية المجانية", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                            Text(freeBoxesTotal.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text("إجمالي العلب", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                            Text(totalBoxes.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                        }
                                    }
    
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.18f))
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("إجمالي قيمة الفاتورة", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f))
                                    Text(
                                        totalLabel,
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.18f))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "المتبقي / رصيد المورد",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Text(
                                        balanceAfterPaymentLabel,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            shape = RoundedCornerShape(14.dp),
                            value = paidAmountText,
                            onValueChange = { paidAmountText = it },
                            label = { Text("المدفوع الآن") },
                            supportingText = null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy
                        )
                        Button(
                            colors = successButtonColors(),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            enabled = !busy && lines.isNotEmpty(),
                            onClick = {
                                val paidAmount = if (paidAmountText.isBlank()) 0L else Money.parse(paidAmountText)
                                if (paidAmount == null || paidAmount < 0L) {
                                    message = "أدخل مبلغاً مدفوعاً صحيحاً يساوي صفراً أو أكثر."
                                } else {
                                    showConfirmPurchaseDialog = true
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("تأكيد الشراء") }
                        TextButton(shape = RoundedCornerShape(12.dp), 
                            colors = dangerTextButtonColors(),
                            enabled = !busy,
                            onClick = { showDeleteDraftDialog = true },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("حذف المسودة") }
                    }
                }
            }
        }
        message?.let { Text(
            it,
            color = if (it.startsWith("تم ")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        ) }
        }

        if (purchaseLineEntryExpanded && currentDraft != null &&
            editingLine == null && !showNewItemDialog && !showSupplierDialog
        ) {
            FloatingActionButton(
                shape = RoundedCornerShape(18.dp),
                onClick = {
                    purchaseBarcodeLauncher.launch(
                        ScanOptions().apply {
                            setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
                            setPrompt("امسح باركود الصنف")
                            setBeepEnabled(false)
                            setOrientationLocked(true)
                        }
                    )
                },
                modifier = Modifier.align(AbsoluteAlignment.BottomRight).padding(16.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(
                    imageVector = Icons.Filled.CameraAlt,
                    contentDescription = "مسح باركود الصنف"
                )
            }
        }
    }


    if (showConfirmPurchaseDialog && currentDraft != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) showConfirmPurchaseDialog = false },
            title = { Text("مراجعة الشراء قبل التأكيد") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("المورد: ${suppliers.firstOrNull { it.supplierId == currentDraft.supplierId }?.name ?: "غير معروف"}")
                    Text("رقم الفاتورة: ${currentDraft.supplierInvoiceNo?.takeIf { it.isNotBlank() } ?: "غير محدد"}")
                    if (duplicateSupplierInvoiceNo) {
                        Text(
                            "تنبيه: رقم الفاتورة مكرر لدى هذا المورد. يمكنك التأكيد إذا تحققت من أنه ليس إدخالاً مكرراً.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Text("إجمالي الفاتورة: $totalLabel", fontWeight = FontWeight.SemiBold)
                    val reviewPaidAmount = if (paidAmountText.isBlank()) 0L else Money.parse(paidAmountText)
                    Text(
                        "المدفوع الآن: ${reviewPaidAmount?.let { formatCurrencyV9(it, currencySymbol) } ?: "مبلغ غير صالح"}",
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "راجع البيانات قبل التأكيد النهائي.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(shape = RoundedCornerShape(12.dp), 
                    colors = successTextButtonColors(),
                    enabled = !busy && lines.isNotEmpty(),
                    onClick = {
                        val paidAmount = if (paidAmountText.isBlank()) 0L else Money.parse(paidAmountText)
                        if (paidAmount == null || paidAmount < 0L) {
                            showConfirmPurchaseDialog = false
                            message = "أدخل مبلغاً مدفوعاً صحيحاً يساوي صفراً أو أكثر."
                        } else {
                            showConfirmPurchaseDialog = false
                            busy = true
                            scope.launch {
                                when (val result = purchaseService.confirmDraftPurchase(currentDraft.purchaseId, paidAmount)) {
                                    is PurchaseConfirmationResultV9.Confirmed -> {
                                        message = "تم تأكيد الشراء. الإجمالي: ${formatCurrencyV9(result.netTotal, currencySymbol)} • المدفوع: ${formatCurrencyV9(paidAmount, currencySymbol)}"
                                        selectedDraftId = null
                                    }
                                    PurchaseConfirmationResultV9.InvalidPaidAmount ->
                                        message = "مبلغ الدفع غير صحيح."
                                    PurchaseConfirmationResultV9.ExistingPaymentArtifact ->
                                        message = "توجد دفعة مرتبطة بهذه الفاتورة مسبقاً؛ أوقفنا التأكيد لتجنب التكرار."
                                    is PurchaseConfirmationResultV9.ExpiryExpired ->
                                        message = "تعذر تأكيد الشراء: صلاحية الصنف #${result.itemId} منتهية (${ExpiryDatePolicy.formatEpochDay(result.expiryDate)})."
                                    is PurchaseConfirmationResultV9.ExpiryRequired ->
                                        message = "تعذر تأكيد الشراء: يجب إدخال صلاحية الصنف #${result.itemId}."
                                    else -> message = "لم يتم تأكيد الشراء: $result"
                                }
                                busy = false
                            }
                        }
                    }
                ) { Text("تأكيد نهائي") }
            },
            dismissButton = {
                TextButton(shape = RoundedCornerShape(12.dp), enabled = !busy, onClick = { showConfirmPurchaseDialog = false }) {
                    Text("رجوع")
                }
            }
        )
    }

    if (showDeleteDraftDialog && currentDraft != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) showDeleteDraftDialog = false },
            title = { Text("تأكيد حذف المسودة") },
            text = { Text("هل تريد حذف مسودة الشراء رقم ${currentDraft.purchaseId}؟ لا يمكن التراجع عن هذا الإجراء.") },
            confirmButton = {
                TextButton(shape = RoundedCornerShape(12.dp), 
                    colors = dangerTextButtonColors(),
                    enabled = !busy,
                    onClick = {
                        showDeleteDraftDialog = false
                        busy = true
                        scope.launch {
                            val result = draftService.deleteDraft(currentDraft.purchaseId)
                            if (result is PurchaseDraftResultV9.Updated) {
                                selectedDraftId = null
                                message = "تم حذف المسودة"
                            } else {
                                message = "تعذر حذف المسودة: $result"
                            }
                            busy = false
                        }
                    }
                ) { Text("حذف المسودة") }
            },
            dismissButton = {
                TextButton(shape = RoundedCornerShape(12.dp), enabled = !busy, onClick = { showDeleteDraftDialog = false }) {
                    Text("إبقاء المسودة")
                }
            }
        )
    }

    if (showNewItemDialog) {
        NewPurchaseItemDialog(
            busy = busy,
            error = newItemError,
            scannedBarcode = scannedNewItemBarcode,
            onBarcodeHandled = { scannedNewItemBarcode = null },
            onScanBarcode = {
                newItemBarcodeLauncher.launch(
                    ScanOptions().apply {
                        setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
                        setPrompt("امسح باركود الصنف")
                        setBeepEnabled(false)
                        setOrientationLocked(true)
                    }
                )
            },
            onDismiss = {
                if (!busy) {
                    showNewItemDialog = false
                    newItemError = null
                }
            },
            onSave = { draft ->
                busy = true
                newItemError = null
                scope.launch {
                    try {
                        when (val result = itemService.create(draft)) {
                            is ItemSaveResultV9.Saved -> {
                                message = "تم حفظ الصنف بنجاح. يمكنك البحث عنه الآن."
                                showNewItemDialog = false
                            }
                            ItemSaveResultV9.InvalidName ->
                                newItemError = "اسم الصنف مطلوب."
                            ItemSaveResultV9.InvalidReorderLevel ->
                                newItemError = "حد إعادة الطلب غير صحيح."
                            ItemSaveResultV9.InvalidSalePrice ->
                                newItemError = "سعر البيع يجب أن يكون أكبر من صفر."
                            ItemSaveResultV9.DuplicateNaturalKey ->
                                newItemError = "يوجد صنف مطابق بالاسم والمادة والتركيز والشكل والشركة."
                            ItemSaveResultV9.DuplicateBarcode ->
                                newItemError = "هذا الباركود مستخدم لصنف آخر."
                            ItemSaveResultV9.InvalidClock ->
                                newItemError = "تعذر قراءة وقت الجهاز."
                            ItemSaveResultV9.ItemNotFound ->
                                newItemError = "تعذر العثور على الصنف."
                        }
                    } catch (_: Exception) {
                        newItemError = "تعذر حفظ الصنف. حاول مرة أخرى."
                    } finally {
                        busy = false
                    }
                }
            }
        )
    }

    if (showSupplierDialog) {
        SupplierCreateDialog(
            onDismiss = { showSupplierDialog = false },
            onSave = { name, phone, opening ->
                scope.launch {
                    when (val result = supplierService.create(SupplierSetupDraftV9(name, phone, openingBalance = opening))) {
                        is SupplierSetupResultV9.Created -> {
                            showSupplierDialog = false
                            busy = true
                            when (val draftResult = draftService.createDraft(result.supplierId, System.currentTimeMillis(), null)) {
                                is PurchaseDraftResultV9.Created -> {
                                    selectedSupplierId = result.supplierId
                                    selectedDraftId = draftResult.purchaseId
                                    invoiceNo = ""
                                    message = "تمت إضافة المورد وبدأت مسودة الشراء"
                                }
                                else -> message = "تمت إضافة المورد، لكن تعذر بدء مسودة الشراء: $draftResult"
                            }
                            busy = false
                        }
                        else -> message = "تعذرت إضافة المورد: $result"
                    }
                }
            }
        )
    }

    if (editingLine != null && currentDraft != null) {
        val lineBeingEdited = editingLine
        PurchaseLineDialog(
            items = items.filter { it.isActive },
            database = database,
            currencySymbol = currencySymbol,
            initialLine = lineBeingEdited,
            busy = busy,
            onDismiss = {
                editingLine = null
            },
            onSave = { itemId, paid, free, purchasePrice, salePrice, expiry ->
                scope.launch {
                    busy = true
                    val draftLine = PurchaseLineDraftV9(itemId, paid, free, purchasePrice, expiry, salePrice)
                    val result = if (lineBeingEdited != null) {
                        draftService.updateLine(currentDraft.purchaseId, lineBeingEdited.lineId, draftLine)
                    } else {
                        draftService.addLine(currentDraft.purchaseId, draftLine)
                    }
                    if (result is PurchaseDraftResultV9.Updated) {
                        lines = database.purchaseDao().linesFor(currentDraft.purchaseId)
                        message = if (lineBeingEdited != null) "تم تحديث الصنف في المسودة" else "تمت إضافة الصنف إلى المسودة"
                        editingLine = null
                    } else {
                        message = if (lineBeingEdited != null) "تعذر تعديل الصنف: $result" else "تعذرت إضافة الصنف: $result"
                    }
                    busy = false
                }
            }
        )
    }
}


@Composable
private fun NewPurchaseItemDialog(
    busy: Boolean,
    error: String?,
    scannedBarcode: String?,
    onBarcodeHandled: () -> Unit,
    onScanBarcode: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (ItemDraftV9) -> Unit
) {
    var tradeName by remember { mutableStateOf("") }
    var activeIngredient by remember { mutableStateOf("") }
    var strength by remember { mutableStateOf("") }
    var dosageForm by remember { mutableStateOf("") }
    var company by remember { mutableStateOf("") }
    var barcode by remember { mutableStateOf("") }

    LaunchedEffect(scannedBarcode) {
        scannedBarcode?.let { barcode = it }
        if (scannedBarcode != null) onBarcodeHandled()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إضافة صنف جديد") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = tradeName,
                    onValueChange = { tradeName = it },
                    label = { Text("الاسم التجاري *") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = activeIngredient,
                    onValueChange = { activeIngredient = it },
                    label = { Text("المادة الفعالة") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = strength,
                    onValueChange = { strength = it },
                    label = { Text("التركيز") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = dosageForm,
                    onValueChange = { dosageForm = it },
                    label = { Text("الشكل الدوائي") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = company,
                    onValueChange = { company = it },
                    label = { Text("الشركة") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = barcode,
                    onValueChange = { barcode = it },
                    label = { Text("الباركود (اختياري)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(onClick = onScanBarcode) {
                            Icon(Icons.Filled.CameraAlt, contentDescription = "مسح الباركود بالكاميرا")
                        }
                    }
                )
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(shape = RoundedCornerShape(12.dp), 
                colors = successTextButtonColors(),
                enabled = !busy && tradeName.isNotBlank(),
                onClick = {
                    onSave(
                        ItemDraftV9(
                            tradeName = tradeName,
                            activeIngredient = activeIngredient,
                            strength = strength,
                            dosageForm = dosageForm,
                            company = company,
                            barcode = barcode.ifBlank { null }
                        )
                    )
                }
            ) { Text(if (busy) "جارٍ الحفظ..." else "حفظ الصنف") }
        },
        dismissButton = {
            TextButton(shape = RoundedCornerShape(12.dp), enabled = !busy, onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
private fun SupplierCreateDialog(
    onDismiss: () -> Unit,
    onSave: (String, String?, Long) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var opening by remember { mutableStateOf("0") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إضافة مورد") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("اسم المورد *") }, singleLine = true)
                OutlinedTextField(phone, { phone = it }, label = { Text("الهاتف (اختياري)") }, singleLine = true)
                OutlinedTextField(opening, { opening = it }, label = { Text("الرصيد الافتتاحي (اختياري)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true)
            }
        },
        confirmButton = {
            TextButton(shape = RoundedCornerShape(12.dp), colors = successTextButtonColors(), onClick = {
                val amount = Money.parse(opening, allowNegative = true) ?: 0L
                if (name.isNotBlank()) onSave(name, phone.ifBlank { null }, amount)
            }) { Text("حفظ") }
        },
        dismissButton = { TextButton(shape = RoundedCornerShape(12.dp), onClick = onDismiss) { Text("إلغاء") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PurchaseLineDialog(
    items: List<ItemEntity>,
    database: PharmacyDatabaseV9,
    currencySymbol: String,
    initialLine: com.example.myapplication.data.v9.entity.PurchaseLineEntity? = null,
    inline: Boolean = false,
    busy: Boolean = false,
    scannedBarcode: String? = null,
    onBarcodeHandled: () -> Unit = {},
    onDismiss: () -> Unit,
    onSave: (Long, Long, Long, Long, Long?, Long?) -> Unit
) {
    var selectedItemId by remember(initialLine) { mutableStateOf(initialLine?.itemId) }
    var itemSearchQuery by remember(initialLine) {
        mutableStateOf(initialLine?.let { line -> items.firstOrNull { it.itemId == line.itemId }?.tradeName }.orEmpty())
    }
    var expanded by remember { mutableStateOf(false) }
    var paid by remember(initialLine) { mutableStateOf(initialLine?.paidBoxes?.toString() ?: "1") }
    var free by remember(initialLine) { mutableStateOf(initialLine?.freeBoxes?.toString() ?: "0") }
    var purchasePrice by remember(initialLine) { mutableStateOf(initialLine?.let { Money.format(it.unitPurchasePrice) }.orEmpty()) }
    var lastPurchasePriceHint by remember { mutableStateOf<String?>(null) }
    var salePrice by remember(initialLine) {
        mutableStateOf(
            initialLine?.let { line ->
                (line.proposedBoxSalePrice ?: items.firstOrNull { it.itemId == line.itemId }?.boxSalePrice)
                    ?.let { Money.format(it) }
            }.orEmpty()
        )
    }
    val lookupScope = rememberCoroutineScope()
    var expiryDate by remember(initialLine) { mutableStateOf<Long?>(initialLine?.expiryDate) }
    var expiryMonthYear by remember(initialLine) { mutableStateOf(TextFieldValue(initialLine?.expiryDate?.let(ExpiryDatePolicy::formatEpochDay).orEmpty())) }
    var barcodeScanMessage by remember { mutableStateOf<String?>(null) }
    val selectedItem = items.firstOrNull { it.itemId == selectedItemId }

    val selectItem: (ItemEntity) -> Unit = { item ->
        selectedItemId = item.itemId
        itemSearchQuery = item.tradeName
        salePrice = item.boxSalePrice?.let { Money.format(it) }.orEmpty()
        purchasePrice = ""
        lastPurchasePriceHint = "جارٍ البحث عن آخر سعر شراء..."
        barcodeScanMessage = null
        expanded = false
        expiryDate = null
        expiryMonthYear = TextFieldValue("")
        lookupScope.launch {
            val previousPrice = runCatching {
                database.purchaseDao().lastConfirmedUnitPurchasePrice(item.itemId)
            }.getOrNull()
            if (selectedItemId == item.itemId) {
                purchasePrice = previousPrice?.let { Money.format(it) }.orEmpty()
                lastPurchasePriceHint = previousPrice?.let {
                    "آخر سعر شراء مسجل: ${formatCurrencyV9(it, currencySymbol)}"
                } ?: "لا توجد فاتورة شراء مؤكدة سابقة لهذا الصنف."
            }
        }
    }

    LaunchedEffect(scannedBarcode, items) {
        val barcode = scannedBarcode
        if (!barcode.isNullOrEmpty()) {
            val match = items.firstOrNull { it.barcode?.trim() == barcode }
            if (match == null) {
                barcodeScanMessage = "لا يوجد صنف نشط محفوظ بهذا الباركود."
            } else {
                selectItem(match)
            }
            onBarcodeHandled()
        }
    }

    val saveLine: () -> Unit = {
        val item = selectedItem
        val paidQty = paid.toLongOrNull()
        val freeQty = free.toLongOrNull()
        val purchase = Money.parse(purchasePrice)
        val sale = if (salePrice.isBlank()) null else Money.parse(salePrice)
        if (item != null && paidQty != null && freeQty != null && purchase != null &&
            (salePrice.isBlank() || sale != null) && (!item.requiresExpiry || expiryDate != null)
        ) onSave(item.itemId, paidQty, freeQty, purchase, sale, expiryDate)
    }

    val fields: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().then(if (inline) Modifier else Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (initialLine == null) {
                val matchingItems = remember(items, itemSearchQuery) {
                    val query = itemSearchQuery.trim()
                    if (query.isBlank()) {
                        emptyList()
                    } else {
                        items.filter { item ->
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ExposedDropdownMenuBox(
                        expanded = expanded,
                        onExpandedChange = { expanded = it && itemSearchQuery.isNotBlank() },
                        modifier = Modifier.weight(1f)
                    ) {
                        OutlinedTextField(
                            value = itemSearchQuery,
                            onValueChange = { query ->
                                itemSearchQuery = query
                                selectedItemId = null
                                purchasePrice = ""
                                salePrice = ""
                                lastPurchasePriceHint = null
                                expiryDate = null
                                expanded = query.isNotBlank()
                            },
                            label = { Text("ابحث عن صنف") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).menuAnchor(MenuAnchorType.PrimaryEditable),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium,
                            enabled = !busy
                        )
                        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            if (matchingItems.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("لا توجد نتائج مطابقة") },
                                    enabled = false,
                                    onClick = {}
                                )
                            } else {
                                matchingItems.forEach { item ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(item.tradeName, fontWeight = FontWeight.SemiBold)
                                                val details = listOf(item.activeIngredient, item.strength, item.company)
                                                    .filter { it.isNotBlank() }
                                                    .joinToString(" • ")
                                                if (details.isNotBlank()) {
                                                    Text(details, style = MaterialTheme.typography.bodySmall)
                                                }
                                            }
                                        },
                                        onClick = { selectItem(item) }
                                    )
                                }
                            }
                        }
                    }
                }
                barcodeScanMessage?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                OutlinedTextField(
                    value = selectedItem?.tradeName.orEmpty(),
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("الصنف") },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    paid, { paid = it }, label = { Text("الكمية المدفوعة") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true, enabled = !busy, modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    free, { free = it }, label = { Text("الكمية المجانية") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true, enabled = !busy, modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    purchasePrice, { purchasePrice = it }, label = { Text("سعر الشراء") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true, enabled = !busy, modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    salePrice, { salePrice = it }, label = { Text("سعر البيع") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true, enabled = !busy, modifier = Modifier.weight(1f)
                )
            }
            lastPurchasePriceHint?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (selectedItem?.requiresExpiry == true) {
                OutlinedTextField(
                    value = expiryMonthYear,
                    onValueChange = { value ->
                        val digitsBeforeCursor = value.text.take(value.selection.start).count(Char::isDigit)
                        val digits = value.text.filter(Char::isDigit).take(6)
                        val formatted = if (digits.length > 2) {
                            "${digits.take(2)}/${digits.drop(2)}"
                        } else {
                            digits
                        }
                        val cursor = (digitsBeforeCursor + if (digitsBeforeCursor > 2) 1 else 0)
                            .coerceIn(0, formatted.length)
                        expiryMonthYear = TextFieldValue(formatted, TextRange(cursor))
                        expiryDate = if (digits.length == 6) {
                            ExpiryDatePolicy.parseExpiryDateToEpochDay(formatted)
                        } else null
                    },
                    label = { Text("الصلاحية MM/YYYY") },
                    placeholder = { Text("032027") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = !busy
                )
            }
            Text("الإجمالي = الكمية المدفوعة × سعر الشراء. المجاني لا يضيف تكلفة.", style = MaterialTheme.typography.bodySmall)
        }
    }

    if (inline) {
        Card(
            shape = RoundedCornerShape(14.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(7.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text("إضافة صنف إلى الفاتورة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                fields()
                Button(
                    colors = successButtonColors(),
                    enabled = !busy,
                    onClick = saveLine,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (busy) "جارٍ الإضافة..." else "إضافة إلى الفاتورة") }
            }
        }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("تعديل صنف في المسودة") },
            text = { fields() },
            confirmButton = {
                TextButton(shape = RoundedCornerShape(12.dp), colors = successTextButtonColors(), enabled = !busy, onClick = saveLine) { Text(if (busy) "جارٍ الحفظ..." else "حفظ التعديل") }
            },
            dismissButton = { TextButton(shape = RoundedCornerShape(12.dp), enabled = !busy, onClick = onDismiss) { Text("إلغاء") } }
        )
    }

}
