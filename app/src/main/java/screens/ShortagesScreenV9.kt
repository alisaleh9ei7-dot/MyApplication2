package com.example.myapplication.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.myapplication.core.Money
import com.example.myapplication.core.PharmacyPdfHeaderV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ItemEntity
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class PurchaseOrderLineV9(
    val itemId: Long,
    val tradeName: String,
    val company: String,
    val quantityText: String = "1",
    val priceText: String = ""
) {
    fun quantity(): Long? = quantityText.toLongOrNull()?.takeIf { it > 0L }
    fun unitPrice(): Long? = Money.parse(priceText)?.takeIf { it > 0L }
    fun total(): BigInteger? {
        val qty = quantity() ?: return null
        val price = unitPrice() ?: return null
        return BigInteger.valueOf(qty).multiply(BigInteger.valueOf(price))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShortagesScreenV9(database: PharmacyDatabaseV9) {
    val context = LocalContext.current
    val inventory by remember(database) { database.batchDao().observeInventory() }.collectAsState(initial = emptyList())
    val allItems by remember(database) { database.itemDao().observeAll() }.collectAsState(initial = emptyList())
    val settings by remember(database) { database.settingDao().observeAll() }.collectAsState(initial = emptyList())
    val currencySymbol = currencySymbolFromSettingsV9(settings)
    val pharmacyPdfHeader = remember(settings) {
        PharmacyPdfHeaderV9(
            name = settings.firstOrNull { it.key == "pharmacy_name" }?.value.orEmpty(),
            phone = settings.firstOrNull { it.key == "pharmacy_phone" }?.value.orEmpty(),
            address = settings.firstOrNull { it.key == "pharmacy_address" }?.value.orEmpty()
        )
    }
    val scope = rememberCoroutineScope()
    val cart = remember { mutableStateListOf<PurchaseOrderLineV9>() }

    val defaultThreshold = settings.firstOrNull { it.key == "low_stock_threshold" }?.value
        ?.toLongOrNull()?.coerceIn(1L, 100000L) ?: 2L
    val activeItems = remember(allItems) { allItems.filter { it.isActive } }
    val companyNames = remember(activeItems) {
        activeItems.map { it.company.trim() }.filter { it.isNotEmpty() }
            .distinct().sortedBy { it.lowercase(Locale.ROOT) }
    }
    var selectedCompany by rememberSaveable { mutableStateOf("كل الشركات") }
    var companyMenuExpanded by remember { mutableStateOf(false) }
    var showAddItemDialog by remember { mutableStateOf(false) }
    var showCartSheet by remember { mutableStateOf(false) }
    var showClearCartConfirmation by remember { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var addingItemId by remember { mutableStateOf<Long?>(null) }
    var addingAllShortages by remember { mutableStateOf(false) }

    val shortages = remember(inventory, defaultThreshold, selectedCompany) {
        inventory.filter { row ->
            val threshold = row.reorderLevel
            row.qtyRemaining <= threshold &&
                (selectedCompany == "كل الشركات" || row.company.equals(selectedCompany, ignoreCase = true))
        }
    }
    val filteredAddItems = remember(activeItems, searchQuery) {
        if (searchQuery.isBlank()) activeItems else activeItems.filter { item ->
            item.tradeName.contains(searchQuery.trim(), ignoreCase = true) ||
                item.activeIngredient.contains(searchQuery.trim(), ignoreCase = true) ||
                item.company.contains(searchQuery.trim(), ignoreCase = true)
        }
    }
    val cartTotal = cart.fold(BigInteger.ZERO) { sum, line -> sum.add(line.total() ?: BigInteger.ZERO) }
    val cartValid = cart.isNotEmpty() && cart.all { it.quantity() != null && it.unitPrice() != null }
    val totalFitsLong = cartTotal <= BigInteger.valueOf(Long.MAX_VALUE)
    val pendingShortagesCount = shortages.count { row ->
        activeItems.any { it.itemId == row.itemId } && cart.none { it.itemId == row.itemId }
    }

    fun addItem(item: ItemEntity) {
        if (cart.any { it.itemId == item.itemId }) {
            message = "الصنف موجود بالفعل في الطلبية."
            return
        }
        addingItemId = item.itemId
        scope.launch {
            try {
                val lastPrice = database.purchaseDao().lastConfirmedUnitPurchasePrice(item.itemId)
                cart.add(
                    PurchaseOrderLineV9(
                        itemId = item.itemId,
                        tradeName = item.tradeName,
                        company = item.company,
                        priceText = lastPrice?.takeIf { it > 0L }?.let(Money::format) ?: ""
                    )
                )
                message = if (lastPrice != null && lastPrice > 0L) {
                    "أضيف الصنف مع آخر سعر شراء مؤكد."
                } else {
                    "أضيف الصنف؛ لا يوجد سعر شراء سابق، أدخله يدوياً."
                }
            } catch (failure: Exception) {
                message = failure.message ?: "تعذرت قراءة آخر سعر شراء."
            } finally {
                addingItemId = null
            }
        }
    }

    fun addAllShortages() {
        if (addingAllShortages || addingItemId != null) return
        val candidates = shortages.mapNotNull { row ->
            activeItems.firstOrNull { it.itemId == row.itemId }
        }.distinctBy { it.itemId }.filterNot { item -> cart.any { it.itemId == item.itemId } }
        if (candidates.isEmpty()) {
            message = "كل الأصناف الناقصة مضافة بالفعل إلى الطلبية."
            return
        }
        addingAllShortages = true
        scope.launch {
            var addedCount = 0
            var missingPriceCount = 0
            try {
                candidates.forEach { item ->
                    if (cart.any { it.itemId == item.itemId }) return@forEach
                    val lastPrice = try {
                        database.purchaseDao().lastConfirmedUnitPurchasePrice(item.itemId)
                    } catch (_: Exception) {
                        null
                    }
                    if (lastPrice == null || lastPrice <= 0L) missingPriceCount += 1
                    cart.add(
                        PurchaseOrderLineV9(
                            itemId = item.itemId,
                            tradeName = item.tradeName,
                            company = item.company,
                            priceText = lastPrice?.takeIf { it > 0L }?.let(Money::format) ?: ""
                        )
                    )
                    addedCount += 1
                }
                message = if (missingPriceCount == 0) {
                    "أضيفت $addedCount أصناف إلى الطلبية مع أسعار الشراء السابقة."
                } else {
                    "أضيفت $addedCount أصناف؛ $missingPriceCount منها يحتاج إدخال سعر شراء."
                }
            } finally {
                addingAllShortages = false
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = RoundedCornerShape(18.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("حد النقص الافتراضي", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                Text(
                    "$defaultThreshold علبة",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(18.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
            Text("الشركة:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
            OutlinedButton(onClick = { companyMenuExpanded = true }, shape = RoundedCornerShape(12.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp), modifier = Modifier.heightIn(min = 34.dp)) { Text(selectedCompany, style = MaterialTheme.typography.labelSmall) }
            DropdownMenu(expanded = companyMenuExpanded, onDismissRequest = { companyMenuExpanded = false }) {
                DropdownMenuItem(text = { Text("كل الشركات") }, onClick = {
                    selectedCompany = "كل الشركات"
                    companyMenuExpanded = false
                })
                companyNames.forEach { company ->
                    DropdownMenuItem(text = { Text(company) }, onClick = {
                        selectedCompany = company
                        companyMenuExpanded = false
                    })
                }
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(shape = RoundedCornerShape(12.dp), onClick = { showAddItemDialog = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp), modifier = Modifier.heightIn(min = 36.dp)) { Text("إضافة صنف", style = MaterialTheme.typography.labelSmall) }
            }
        }

        Button(
            onClick = ::addAllShortages,
            enabled = pendingShortagesCount > 0 && !addingAllShortages && addingItemId == null,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)
        ) {
            Text(
                if (addingAllShortages) "جارٍ إضافة الأصناف..." else "إضافة كل النواقص للطلبية (" + pendingShortagesCount + ")",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = MaterialTheme.shapes.large
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("الأصناف الناقصة", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Text(
                    shortages.size.toString(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
        if (shortages.isEmpty()) {
            Text("لا توجد أصناف عند حد إعادة الطلب لهذه الشركة.")
            Spacer(Modifier.weight(1f))
        } else {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                items(shortages, key = { it.itemId }) { row ->
                    val threshold = row.reorderLevel
                    val canAdd = activeItems.any { it.itemId == row.itemId }
                    val alreadyAdded = cart.any { it.itemId == row.itemId }
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(row.tradeName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                                Text(row.company, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("المخزون: " + row.qtyRemaining + " علبة", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                                    Text("حد الطلب: " + threshold, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Button(
                                shape = RoundedCornerShape(12.dp),
                                enabled = !addingAllShortages && canAdd && !alreadyAdded && addingItemId != row.itemId,
                                onClick = { activeItems.firstOrNull { it.itemId == row.itemId }?.let(::addItem) }
                            ) {
                                Text(
                                    when {
                                        alreadyAdded -> "مضاف"
                                        addingItemId == row.itemId -> "جارٍ..."
                                        else -> "إضافة"
                                    },
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.large
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("أصناف الطلبية: " + cart.size, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Button(shape = RoundedCornerShape(12.dp), onClick = { showCartSheet = true }) { Text("عرض الطلبية") }
            }
        }
        message?.let {
            Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
        }
    }

    if (showAddItemDialog) {
        AlertDialog(
            onDismissRequest = { showAddItemDialog = false; searchQuery = "" },
            title = { Text("إضافة صنف محفوظ إلى الطلبية") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        label = { Text("ابحث بالاسم أو المادة الفعالة أو الشركة", style = MaterialTheme.typography.bodySmall) }
                    )
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(filteredAddItems, key = { it.itemId }) { item ->
                            val alreadyAdded = cart.any { it.itemId == item.itemId }
                            TextButton(
                                enabled = !addingAllShortages && !alreadyAdded && addingItemId != item.itemId,
                                onClick = {
                                    addItem(item)
                                    showAddItemDialog = false
                                    searchQuery = ""
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(item.tradeName, fontWeight = FontWeight.Bold)
                                    Text(
                                        item.company.ifBlank { "الشركة غير محددة" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(if (alreadyAdded) "مضاف" else "إضافة")
                            }
                        }
                    }
                    if (filteredAddItems.isEmpty()) Text("لا توجد أصناف مطابقة.")
                }
            },
            confirmButton = {
                TextButton(shape = RoundedCornerShape(12.dp), onClick = { showAddItemDialog = false; searchQuery = "" }) { Text("إغلاق") }
            }
        )
    }

    if (showClearCartConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearCartConfirmation = false },
            title = { Text("تفريغ نموذج الطلبية؟") },
            text = { Text("سيتم حذف جميع الأصناف والكميات والأسعار من النموذج الحالي فقط. لن يتأثر المخزون أو أي طلبية محفوظة.") },
            confirmButton = {
                TextButton(
                    colors = dangerTextButtonColors(),
                    onClick = {
                        cart.clear()
                        showClearCartConfirmation = false
                        message = "تم تفريغ نموذج الطلبية."
                    }
                ) { Text("تفريغ") }
            },
            dismissButton = {
                TextButton(onClick = { showClearCartConfirmation = false }) { Text("إلغاء") }
            }
        )
    }

    if (showCartSheet) {
        ModalBottomSheet(onDismissRequest = { showCartSheet = false }) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("الطلبية", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        enabled = cart.isNotEmpty() && !addingAllShortages && addingItemId == null,
                        colors = dangerTextButtonColors(),
                        onClick = { showClearCartConfirmation = true }
                    ) {
                        Text("تفريغ الطلبية")
                    }
                }
                if (cart.isEmpty()) {
                    Text("لم تضف أصنافاً إلى الطلبية بعد.")
                } else {
                    LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(cart, key = { it.itemId }) { line ->
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                                Column(
                                    Modifier.fillMaxWidth().padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(line.tradeName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                            Text(line.company, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        TextButton(shape = RoundedCornerShape(12.dp), colors = dangerTextButtonColors(), onClick = { cart.removeAll { it.itemId == line.itemId } }) { Text("حذف") }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedTextField(
                                            value = line.quantityText,
                                            onValueChange = { value ->
                                                val index = cart.indexOfFirst { it.itemId == line.itemId }
                                                if (index >= 0) cart[index] = cart[index].copy(quantityText = value)
                                            },
                                            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                                            shape = RoundedCornerShape(14.dp),
                                            singleLine = true,
                                            textStyle = MaterialTheme.typography.bodyMedium,
                                            label = { Text("الكمية بالعلبة", style = MaterialTheme.typography.labelSmall) },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                                        )
                                        OutlinedTextField(
                                            value = line.priceText,
                                            onValueChange = { value ->
                                                val index = cart.indexOfFirst { it.itemId == line.itemId }
                                                if (index >= 0) cart[index] = cart[index].copy(priceText = value)
                                            },
                                            modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                                            shape = RoundedCornerShape(14.dp),
                                            singleLine = true,
                                            textStyle = MaterialTheme.typography.bodyMedium,
                                            label = { Text("سعر شراء العلبة", style = MaterialTheme.typography.labelSmall) },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                                        )
                                    }
                                    val lineTotal = line.total()
                                    Text(
                                        if (lineTotal != null && lineTotal <= BigInteger.valueOf(Long.MAX_VALUE))
                                            "إجمالي البند: " + formatCurrencyV9(lineTotal.toLong(), currencySymbol)
                                        else "أدخل كمية وسعر شراء صحيحين ضمن المجال المسموح.",
                                        color = if (lineTotal != null && lineTotal <= BigInteger.valueOf(Long.MAX_VALUE))
                                            MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        "الإجمالي التقديري: " +
                            if (totalFitsLong) formatCurrencyV9(cartTotal.toLong(), currencySymbol) else "تجاوز الحد المسموح",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Button(
                        shape = RoundedCornerShape(12.dp),
                        enabled = cartValid && totalFitsLong && cart.all {
                            val value = it.total()
                            value != null && value <= BigInteger.valueOf(Long.MAX_VALUE)
                        },
                        onClick = {
                            try {
                                sharePurchaseOrderPdfV9(context, cart.toList(), cartTotal.longValueExact(), pharmacyPdfHeader, currencySymbol)
                                showCartSheet = false
                            } catch (failure: Exception) {
                                message = failure.message ?: "تعذر إنشاء ملف PDF أو مشاركته."
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("تصدير الطلبية PDF ومشاركتها") }
                }
            }
        }
    }
}

private fun sharePurchaseOrderPdfV9(
    context: Context,
    lines: List<PurchaseOrderLineV9>,
    total: Long,
    pharmacyHeader: PharmacyPdfHeaderV9,
    currencySymbol: String
) {
    require(lines.isNotEmpty()) { "الطلبية فارغة." }
    val document = PdfDocument()
    val pageWidth = 595
    val pageHeight = 842
    val margin = 38f
    val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f
        color = android.graphics.Color.BLACK
    }
    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 19f
        color = android.graphics.Color.BLACK
        isFakeBoldText = true
    }
    var pageNumber = 0
    var page: PdfDocument.Page? = null
    var y = 0f

    fun drawRtl(text: String, paint: TextPaint, top: Float): Int {
        val width = (pageWidth - margin * 2).toInt()
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_OPPOSITE)
            .setTextDirection(TextDirectionHeuristics.RTL)
            .setIncludePad(false)
            .build()
        page!!.canvas.save()
        page!!.canvas.translate(margin, top)
        layout.draw(page!!.canvas)
        page!!.canvas.restore()
        return layout.height
    }

    fun startPage() {
        pageNumber += 1
        val info = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
        page = document.startPage(info)
        y = 36f
        pharmacyHeader.displayLines().forEach { line ->
            y += drawRtl(line, bodyPaint, y) + 4f
        }
        if (pharmacyHeader.displayLines().isNotEmpty()) y += 4f
        y += drawRtl("طلبية مشتريات", titlePaint, y) + 8f
        y += drawRtl("التاريخ: " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date()), bodyPaint, y) + 8f
        y += drawRtl("الصفحة: " + pageNumber, bodyPaint, y) + 12f
    }

    try {
        startPage()
        lines.forEachIndexed { index, line ->
            val quantity = line.quantity() ?: error("كمية غير صالحة في الطلبية.")
            val price = line.unitPrice() ?: error("سعر شراء غير صالح في الطلبية.")
            val lineTotal = line.total() ?: error("تعذر حساب إجمالي البند.")
            val block = buildString {
                append((index + 1).toString() + ". " + line.tradeName)
                if (line.company.isNotBlank()) append(" - " + line.company)
                append("\nالكمية: " + quantity + " علبة")
                append(" | سعر العلبة: " + formatCurrencyV9(price, currencySymbol))
                append("\nإجمالي البند: " + formatCurrencyV9(lineTotal.longValueExact(), currencySymbol))
            }
            val blockLayout = StaticLayout.Builder.obtain(
                block, 0, block.length, bodyPaint, (pageWidth - margin * 2).toInt()
            ).setAlignment(Layout.Alignment.ALIGN_OPPOSITE)
                .setTextDirection(TextDirectionHeuristics.RTL)
                .setIncludePad(false)
                .build()
            if (y + blockLayout.height + 18f > pageHeight - margin) {
                document.finishPage(page!!)
                startPage()
            }
            y += drawRtl(block, bodyPaint, y) + 18f
        }
        if (y + 50f > pageHeight - margin) {
            document.finishPage(page!!)
            startPage()
        }
        y += 8f
        y += drawRtl("الإجمالي الكلي: " + formatCurrencyV9(total, currencySymbol), titlePaint, y)
        document.finishPage(page!!)

        val file = File(context.cacheDir, "PurchaseOrderV9_" + System.currentTimeMillis() + ".pdf")
        FileOutputStream(file).use { output -> document.writeTo(output) }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(sendIntent, "مشاركة طلبية الشراء"))
        Toast.makeText(context, "تم تجهيز ملف الطلبية PDF.", Toast.LENGTH_SHORT).show()
    } finally {
        document.close()
    }
}
