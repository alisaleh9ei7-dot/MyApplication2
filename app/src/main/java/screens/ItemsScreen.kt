package com.example.myapplication.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.example.myapplication.core.Money
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.service.ItemActiveResultV9
import com.example.myapplication.data.v9.service.ItemDraftV9
import com.example.myapplication.data.v9.service.ItemSaveResultV9
import com.example.myapplication.ui.ItemsViewModel

private enum class ItemFilter { ALL, ACTIVE, INACTIVE }

@Composable
fun ItemsScreen(viewModel: ItemsViewModel, database: PharmacyDatabaseV9) {
    val currencySymbol = rememberCurrencySymbolV9(database)
    val showSummaryCards = rememberSummaryCardsVisibilityV9()
    val allItems by viewModel.items.collectAsState()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ItemFilter.ACTIVE) }
    var editingItem by remember { mutableStateOf<ItemEntity?>(null) }
    var detailsItem by remember { mutableStateOf<ItemEntity?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var scannedItemBarcode by remember { mutableStateOf<String?>(null) }
    val itemBarcodeLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        scannedItemBarcode = result.contents?.trim()?.takeIf { it.isNotEmpty() }
    }

    val visibleItems = allItems.filter { item ->
        val matchesFilter = when (filter) {
            ItemFilter.ALL -> true
            ItemFilter.ACTIVE -> item.isActive
            ItemFilter.INACTIVE -> !item.isActive
        }
        val q = query.trim()
        val matchesQuery = q.isEmpty() || listOf(
            item.tradeName, item.activeIngredient, item.strength,
            item.dosageForm, item.company, item.barcode.orEmpty()
        ).any { it.contains(q, ignoreCase = true) }
        matchesFilter && matchesQuery
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = {
                editingItem = null
                feedback = null
                showEditor = true
            }) {
                Icon(Icons.Default.Add, contentDescription = "إضافة صنف")
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                label = { Text("ابحث بالاسم أو المادة أو الباركود", style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = filter == ItemFilter.ACTIVE,
                    onClick = { filter = ItemFilter.ACTIVE },
                    label = { Text("النشطة", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.height(32.dp),
                )
                FilterChip(
                    selected = filter == ItemFilter.INACTIVE,
                    onClick = { filter = ItemFilter.INACTIVE },
                    label = { Text("الموقوفة", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.height(32.dp),
                )
                FilterChip(
                    selected = filter == ItemFilter.ALL,
                    onClick = { filter = ItemFilter.ALL },
                    label = { Text("الكل", style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.height(32.dp),
                )
            }
            if (showSummaryCards) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("عدد الأصناف الظاهرة", color = MaterialTheme.colorScheme.onSecondaryContainer)
                    Text(
                        visibleItems.size.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
            }
            if (visibleItems.isEmpty()) {
                val emptyMessage = when {
                    allItems.isEmpty() -> "لا توجد أصناف بعد. اضغط + لإضافة أول صنف."
                    query.isNotBlank() -> "لا توجد نتائج تطابق البحث ضمن التصفية الحالية."
                    filter == ItemFilter.ACTIVE -> "لا توجد أصناف نشطة."
                    filter == ItemFilter.INACTIVE -> "لا توجد أصناف موقوفة."
                    else -> "لا توجد أصناف مطابقة."
                }
                Text(
                    emptyMessage,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items(visibleItems, key = { it.itemId }) { item ->
                        ItemCard(
                            item = item,
                            currencySymbol = currencySymbol,
                            onClick = { detailsItem = item }
                        )
                    }
                }
            }
        }
    }

    detailsItem?.let { item ->
        ItemDetailsDialog(
            item = item,
            currencySymbol = currencySymbol,
            onDismiss = { detailsItem = null },
            onEdit = {
                detailsItem = null
                editingItem = item
                feedback = null
                showEditor = true
            },
            onToggleActive = {
                val newActive = !item.isActive
                viewModel.setActive(item.itemId, newActive) { result ->
                    feedback = when (result) {
                        ItemActiveResultV9.Updated -> if (newActive) "تم تفعيل الصنف." else "تم إيقاف الصنف."
                        ItemActiveResultV9.Unchanged -> "حالة الصنف لم تتغير."
                        ItemActiveResultV9.ItemNotFound -> "الصنف غير موجود."
                    }
                }
                detailsItem = null
            }
        )
    }

    if (showEditor) {
        ItemEditorDialog(
            item = editingItem,
            feedback = feedback,
            scannedBarcode = scannedItemBarcode,
            onBarcodeHandled = { scannedItemBarcode = null },
            onScanBarcode = {
                itemBarcodeLauncher.launch(
                    ScanOptions().apply {
                        setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
                        setPrompt("امسح باركود الصنف")
                        setBeepEnabled(false)
                        setOrientationLocked(true)
                    }
                )
            },
            onDismiss = { showEditor = false },
            onSave = { draft ->
                viewModel.save(editingItem?.itemId, draft) { result ->
                    when (result) {
                        is ItemSaveResultV9.Saved -> {
                            feedback = "تم حفظ الصنف."
                            showEditor = false
                        }
                        ItemSaveResultV9.ItemNotFound -> feedback = "الصنف غير موجود."
                        ItemSaveResultV9.InvalidName -> feedback = "اسم الصنف مطلوب."
                        ItemSaveResultV9.InvalidReorderLevel -> feedback = "حد الطلب يجب أن يكون صفراً أو أكبر."
                        ItemSaveResultV9.InvalidSalePrice -> feedback = "سعر البيع يجب أن يكون أكبر من صفر."
                        ItemSaveResultV9.DuplicateNaturalKey -> feedback = "يوجد صنف مطابق بالاسم والمادة والتركيز والشكل والشركة."
                        ItemSaveResultV9.DuplicateBarcode -> feedback = "هذا الباركود مستخدم لصنف آخر."
                        ItemSaveResultV9.InvalidClock -> feedback = "تعذر قراءة وقت الجهاز."
                    }
                }
            }
        )
    }

    if (feedback != null && !showEditor) {
        AlertDialog(
            onDismissRequest = { feedback = null },
            title = { Text("حالة الصنف") },
            text = { Text(feedback.orEmpty()) },
            confirmButton = { TextButton(onClick = { feedback = null }) { Text("حسناً") } }
        )
    }
}

@Composable
private fun ItemCard(
    item: ItemEntity,
    currencySymbol: String,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    item.tradeName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    item.strength.ifBlank { item.dosageForm.ifBlank { "—" } },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    item.boxSalePrice?.let { formatCurrencyV9(it, currencySymbol) } ?: "السعر غير محدد",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (item.isActive) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.errorContainer
            ) {
                Text(
                    if (item.isActive) "نشط" else "موقوف",
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (item.isActive) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Text(
                "التفاصيل",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ItemDetailsDialog(
    item: ItemEntity,
    currencySymbol: String,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onToggleActive: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.tradeName, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                ItemDetailRowV9("المادة الفعالة", item.activeIngredient)
                ItemDetailRowV9("التركيز", item.strength)
                ItemDetailRowV9("الشكل الدوائي", item.dosageForm)
                ItemDetailRowV9("الشركة", item.company)
                ItemDetailRowV9("التصنيف", item.category)
                ItemDetailRowV9("الموقع", item.location ?: "—")
                ItemDetailRowV9("سعر بيع العلبة", item.boxSalePrice?.let { formatCurrencyV9(it, currencySymbol) } ?: "غير محدد")
                ItemDetailRowV9("حد إعادة الطلب", "${item.reorderLevel} علبة")
                ItemDetailRowV9("الباركود", item.barcode ?: "—")
                ItemDetailRowV9("يتطلب وصفة", if (item.requiresPrescription) "نعم" else "لا")
                ItemDetailRowV9("يتطلب متابعة الصلاحية", if (item.requiresExpiry) "نعم" else "لا")
                ItemDetailRowV9("الحالة", if (item.isActive) "نشط" else "موقوف")
            }
        },
        confirmButton = {
            TextButton(onClick = onEdit) {
                Icon(Icons.Default.Edit, contentDescription = null)
                Text("تعديل")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onToggleActive) {
                    Text(if (item.isActive) "إيقاف الصنف" else "تفعيل الصنف")
                }
                TextButton(onClick = onDismiss) { Text("إغلاق") }
            }
        }
    )
}

@Composable
private fun ItemDetailRowV9(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ItemEditorDialog(
    item: ItemEntity?,
    feedback: String?,
    scannedBarcode: String?,
    onBarcodeHandled: () -> Unit,
    onScanBarcode: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (ItemDraftV9) -> Unit
) {
    var tradeName by remember(item?.itemId) { mutableStateOf(item?.tradeName.orEmpty()) }
    var activeIngredient by remember(item?.itemId) { mutableStateOf(item?.activeIngredient.orEmpty()) }
    var strength by remember(item?.itemId) { mutableStateOf(item?.strength.orEmpty()) }
    var dosageForm by remember(item?.itemId) { mutableStateOf(item?.dosageForm.orEmpty()) }
    var company by remember(item?.itemId) { mutableStateOf(item?.company.orEmpty()) }
    var category by remember(item?.itemId) { mutableStateOf(item?.category.orEmpty()) }
    var location by remember(item?.itemId) { mutableStateOf(item?.location.orEmpty()) }
    var barcode by remember(item?.itemId) { mutableStateOf(item?.barcode.orEmpty()) }
    var salePrice by remember(item?.itemId) { mutableStateOf(item?.boxSalePrice?.let(Money::format).orEmpty()) }
    var reorderLevel by remember(item?.itemId) { mutableStateOf(item?.reorderLevel?.toString() ?: "0") }
    var requiresPrescription by remember(item?.itemId) { mutableStateOf(item?.requiresPrescription ?: false) }
    var requiresExpiry by remember(item?.itemId) { mutableStateOf(item?.requiresExpiry ?: false) }
    var localError by remember(item?.itemId) { mutableStateOf<String?>(null) }

    LaunchedEffect(scannedBarcode) {
        scannedBarcode?.let { barcode = it }
        if (scannedBarcode != null) onBarcodeHandled()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (item == null) "إضافة صنف" else "تعديل الصنف") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Text("بيانات الصنف", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(value = tradeName, onValueChange = { tradeName = it }, label = { Text("الاسم التجاري *") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = activeIngredient, onValueChange = { activeIngredient = it }, label = { Text("المادة الفعالة") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = strength, onValueChange = { strength = it }, label = { Text("التركيز") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = dosageForm, onValueChange = { dosageForm = it }, label = { Text("الشكل الدوائي") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = company, onValueChange = { company = it }, label = { Text("الشركة") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = category, onValueChange = { category = it }, label = { Text("التصنيف") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("التعريف والموقع", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = barcode,
                    onValueChange = { barcode = it },
                    label = { Text("الباركود") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onScanBarcode) {
                                Icon(Icons.Default.CameraAlt, contentDescription = "مسح الباركود بالكاميرا")
                            }
                            if (barcode.isNotEmpty()) {
                                IconButton(onClick = { barcode = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = "مسح الباركود")
                                }
                            }
                        }
                    }
                )
                OutlinedTextField(value = location, onValueChange = { location = it }, label = { Text("الموقع") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("البيع والتنبيهات", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = salePrice, onValueChange = { salePrice = it },
                    label = { Text("سعر بيع العلبة") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = reorderLevel, onValueChange = { reorderLevel = it },
                    label = { Text("حد إعادة الطلب (علب)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = requiresExpiry, onCheckedChange = { requiresExpiry = it })
                    Text("يتطلب تاريخ صلاحية")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = requiresPrescription, onCheckedChange = { requiresPrescription = it })
                    Text("يتطلب وصفة طبية")
                }
                if (localError != null || feedback != null) {
                    Text(localError ?: feedback.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(colors = successButtonColors(), onClick = {
                val parsedPrice = if (salePrice.isBlank()) null else Money.parse(salePrice)
                val parsedReorder = reorderLevel.trim().toLongOrNull()
                when {
                    tradeName.isBlank() -> localError = "اسم الصنف مطلوب."
                    salePrice.isNotBlank() && parsedPrice == null -> localError = "صيغة السعر غير صحيحة."
                    reorderLevel.isBlank() || parsedReorder == null -> localError = "أدخل حد طلب صحيحاً بوحدة العلبة."
                    else -> {
                        localError = null
                        onSave(
                            ItemDraftV9(
                                tradeName = tradeName,
                                activeIngredient = activeIngredient,
                                strength = strength,
                                dosageForm = dosageForm,
                                company = company,
                                category = category,
                                location = location,
                                barcode = barcode,
                                requiresPrescription = requiresPrescription,
                                boxSalePrice = parsedPrice,
                                reorderLevel = parsedReorder,
                                requiresExpiry = requiresExpiry
                            )
                        )
                    }
                }
            }) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } }
    )
}
