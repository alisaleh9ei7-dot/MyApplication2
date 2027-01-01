package com.example.myapplication.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.myapplication.core.Money
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ExpenseEntity
import com.example.myapplication.data.v9.entity.RecordStatus
import com.example.myapplication.data.v9.service.ExpenseResultV9
import com.example.myapplication.data.v9.service.ExpenseServiceV9
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ExpensesScreenV9(
    database: PharmacyDatabaseV9,
    addExpenseRequest: Int = 0,
    onAddExpenseRequestHandled: () -> Unit = {}
) {
    val currencySymbol = rememberCurrencySymbolV9(database)
    val showSummaryCards = rememberSummaryCardsVisibilityV9()
    val expenses by database.expenseDao().observeAll().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var amountText by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var selectedExpenseDate by rememberSaveable { mutableStateOf(System.currentTimeMillis()) }
    var showExpenseDatePicker by remember { mutableStateOf(false) }
    var showAddForm by rememberSaveable { mutableStateOf(false) }
    var selectedForCancel by remember { mutableStateOf<ExpenseEntity?>(null) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedFilterMonthText by rememberSaveable {
        mutableStateOf(YearMonth.now(ZoneId.systemDefault()).toString())
    }
    val selectedFilterMonth = remember(selectedFilterMonthText) {
        runCatching { YearMonth.parse(selectedFilterMonthText) }
            .getOrElse { YearMonth.now(ZoneId.systemDefault()) }
    }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var selectedStatusFilter by rememberSaveable { mutableStateOf("all") }

    LaunchedEffect(addExpenseRequest) {
        if (addExpenseRequest > 0) {
            showAddForm = true
            onAddExpenseRequestHandled()
        }
    }

    val zone = ZoneId.systemDefault()
    val datePickerState = rememberDatePickerState(initialSelectedDateMillis = selectedExpenseDate.toDatePickerMillis(zone))
    val normalizedSearch = searchQuery.trim().lowercase()
    val filteredExpenses = expenses.filter { expense ->
        val expenseMonth = YearMonth.from(Instant.ofEpochMilli(expense.expenseDate).atZone(zone))
        val matchesMonth = expenseMonth == selectedFilterMonth
        val matchesSearch = normalizedSearch.isEmpty() ||
            expense.category.lowercase().contains(normalizedSearch) ||
            expense.description.orEmpty().lowercase().contains(normalizedSearch)
        val matchesStatus = when (selectedStatusFilter) {
            "active" -> expense.status == RecordStatus.ACTIVE
            "cancelled" -> expense.status == RecordStatus.CANCELLED
            else -> true
        }
        matchesMonth && matchesSearch && matchesStatus
    }
    val monthTotal = expenses.filter {
        it.status == RecordStatus.ACTIVE &&
            YearMonth.from(Instant.ofEpochMilli(it.expenseDate).atZone(zone)) == selectedFilterMonth
    }.fold(java.math.BigInteger.ZERO) { acc, expense ->
        acc.add(java.math.BigInteger.valueOf(expense.amount))
    }

    if (showExpenseDatePicker) {
        DatePickerDialog(
            onDismissRequest = { showExpenseDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { selectedExpenseDate = it.toLocalExpenseDateMillis(zone) }
                    showExpenseDatePicker = false
                }) { Text("اختيار") }
            },
            dismissButton = { TextButton(onClick = { showExpenseDatePicker = false }) { Text("إلغاء") } }
        ) { DatePicker(state = datePickerState) }
    }

    if (selectedForCancel != null) {
        AlertDialog(
            onDismissRequest = { selectedForCancel = null },
            title = { Text("إلغاء المصروف") },
            text = { Text("سيُحتفظ بسجل المصروف ويُعلَّم كملغى، دون حذفه من قاعدة البيانات.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    val expense = selectedForCancel ?: return@TextButton
                    busy = true
                    scope.launch {
                        try {
                            when (ExpenseServiceV9(database).cancel(expense.expenseId)) {
                                ExpenseResultV9.Cancelled -> {
                                    message = "تم إلغاء المصروف."
                                    selectedForCancel = null
                                }
                                else -> message = "المصروف ملغى مسبقاً أو غير موجود."
                            }
                        } catch (failure: Exception) {
                            message = failure.message ?: "تعذر إلغاء المصروف."
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("تأكيد الإلغاء") }
            },
            dismissButton = { TextButton(onClick = { selectedForCancel = null }) { Text("رجوع") } }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text("بحث في المصاريف", style = MaterialTheme.typography.labelSmall) },
                shape = RoundedCornerShape(14.dp)
            )
            OutlinedButton(
                onClick = { showFilters = !showFilters },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 36.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(if (showFilters) "إخفاء" else "الفلاتر" + if (
                        selectedFilterMonth != YearMonth.now(zone) || selectedStatusFilter != "all"
                    ) " • نشطة" else "")
                    androidx.compose.material3.Icon(
                        imageVector = if (showFilters) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (showFilters) "إخفاء خيارات التصفية" else "إظهار خيارات التصفية"
                    )
                }
            }
        }

        AnimatedVisibility(visible = showFilters) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            modifier = Modifier.weight(1f).heightIn(min = 36.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            onClick = { selectedFilterMonthText = selectedFilterMonth.minusMonths(1).toString() }
                        ) { Text("الشهر السابق", maxLines = 1) }
                        Button(
                            modifier = Modifier.weight(1f).heightIn(min = 36.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            onClick = { selectedFilterMonthText = YearMonth.now(zone).toString() }
                        ) { Text(selectedFilterMonth.toString(), maxLines = 1) }
                        OutlinedButton(
                            modifier = Modifier.weight(1f).heightIn(min = 36.dp),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            onClick = { selectedFilterMonthText = selectedFilterMonth.plusMonths(1).toString() }
                        ) { Text("الشهر التالي", maxLines = 1) }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("all" to "الكل", "active" to "النشطة", "cancelled" to "الملغاة")
                            .forEach { (value, label) ->
                                val selected = selectedStatusFilter == value
                                if (selected) {
                                    Button(
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.weight(1f),
                                        onClick = { selectedStatusFilter = value },
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 3.dp, vertical = 4.dp)
                                    ) { Text(label, maxLines = 1) }
                                } else {
                                    OutlinedButton(
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.weight(1f),
                                        onClick = { selectedStatusFilter = value },
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 3.dp, vertical = 4.dp)
                                    ) { Text(label, maxLines = 1) }
                                }
                            }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Text(
                            "النتائج: ${filteredExpenses.size} من ${expenses.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(
                            onClick = {
                                searchQuery = ""
                                selectedFilterMonthText = YearMonth.now(zone).toString()
                                selectedStatusFilter = "all"
                            },
                            enabled = searchQuery.isNotEmpty() ||
                                selectedFilterMonth != YearMonth.now(zone) || selectedStatusFilter != "all"
                        ) { Text("مسح") }
                    }
                }
            }
        }

        if (showSummaryCards) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            shape = MaterialTheme.shapes.large
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text(
                    "إجمالي مصاريف الشهر",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    if (monthTotal <= java.math.BigInteger.valueOf(Long.MAX_VALUE))
                        formatCurrencyV9(monthTotal.toLong(), currencySymbol) else "تجاوز الحد",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
        }

        AnimatedVisibility(visible = showAddForm) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                shape = MaterialTheme.shapes.large
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Text("مصروف جديد", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { showAddForm = false }) { Text("إغلاق") }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = category,
                            onValueChange = { category = it },
                            modifier = Modifier.weight(1f).heightIn(min = 54.dp),
                            shape = RoundedCornerShape(12.dp),
                            singleLine = true,
                            label = { Text("التصنيف", style = MaterialTheme.typography.labelSmall) }
                        )
                        OutlinedTextField(
                            value = description,
                            onValueChange = { description = it },
                            modifier = Modifier.weight(1f).heightIn(min = 54.dp),
                            singleLine = true,
                            label = { Text("الوصف (اختياري)", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = amountText,
                            onValueChange = { amountText = it },
                            modifier = Modifier.weight(1f).heightIn(min = 54.dp),
                            singleLine = true,
                            label = { Text("المبلغ", style = MaterialTheme.typography.labelSmall) }
                        )
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                datePickerState.selectedDateMillis = selectedExpenseDate.toDatePickerMillis(zone)
                                showExpenseDatePicker = true
                            }
                        ) {
                            Text(
                                "التاريخ: " + DateTimeFormatter.ofPattern("yyyy-MM-dd")
                                    .withZone(zone).format(Instant.ofEpochMilli(selectedExpenseDate)),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        enabled = !busy,
                        onClick = {
                            val amount = Money.parse(amountText)
                            if (amount == null || amount <= 0L || category.isBlank()) {
                                message = "أدخل تصنيفاً ومبلغاً صحيحاً أكبر من صفر."
                            } else {
                                busy = true
                                scope.launch {
                                    try {
                                        when (ExpenseServiceV9(database).add(amount, category, description, selectedExpenseDate)) {
                                            is ExpenseResultV9.Saved -> {
                                                amountText = ""
                                                category = ""
                                                description = ""
                                                selectedExpenseDate = System.currentTimeMillis()
                                                showAddForm = false
                                                message = "تم حفظ المصروف."
                                            }
                                            else -> message = "تعذر حفظ المصروف؛ تحقق من التصنيف والمبلغ."
                                        }
                                    } catch (failure: Exception) {
                                        message = failure.message ?: "حدث خطأ أثناء حفظ المصروف."
                                    } finally {
                                        busy = false
                                    }
                                }
                            }
                        }
                    ) {
                        Text(
                            if (busy) "جارٍ الحفظ..." else "حفظ المصروف",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        message?.let { text ->
            val isErrorMessage = text.startsWith("أدخل") ||
                text.startsWith("تعذر") ||
                text.startsWith("حدث") ||
                text.startsWith("المصروف ملغى")
            Text(
                text,
                color = if (isErrorMessage) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (filteredExpenses.isEmpty()) {
                item {
                    Text(
                        "لا توجد مصاريف مطابقة للفلاتر.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            }
            items(filteredExpenses, key = { it.expenseId }) { expense ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (expense.status == RecordStatus.CANCELLED)
                            MaterialTheme.colorScheme.surfaceVariant
                        else MaterialTheme.colorScheme.surface
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                    shape = MaterialTheme.shapes.large
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(expense.category, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            expense.description?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text(
                                    DateTimeFormatter.ofPattern("yyyy-MM-dd")
                                        .withZone(zone).format(Instant.ofEpochMilli(expense.expenseDate)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (expense.status == RecordStatus.CANCELLED) {
                                    Text(
                                        " • ملغى",
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                            Text(
                                formatCurrencyV9(expense.amount, currencySymbol),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (expense.status == RecordStatus.CANCELLED)
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.primary
                            )
                            if (expense.status == RecordStatus.ACTIVE) {
                                TextButton(
                                    onClick = { selectedForCancel = expense },
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) { Text("إلغاء") }
                            }
                        }
                    }
                }
            }
        }
    }
}


private fun Long.toDatePickerMillis(zone: ZoneId): Long =
    Instant.ofEpochMilli(this).atZone(zone).toLocalDate()
        .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun Long.toLocalExpenseDateMillis(zone: ZoneId): Long =
    Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
        .atStartOfDay(zone).toInstant().toEpochMilli()
