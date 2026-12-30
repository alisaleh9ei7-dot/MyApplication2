package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.DatabaseVerifierV9
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.DatabaseReadinessGate
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.entity.BatchEntity
import com.example.myapplication.data.v9.entity.BatchSource
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.entity.MovementType
import com.example.myapplication.data.v9.entity.StockMovementEntity
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate

/**
 * Pilot-only CSV importer. It has no UI entry point and refuses to write unless the
 * supplied V9 database is empty. Call preview() first; apply() rechecks the plan.
 */
@ConsistentCopyVisibility
data class CsvOpeningStockPreviewV9 internal constructor(
    val itemCount: Int,
    val batchCount: Int,
    val totalQtyBoxes: Long,
    val totalCostRemaining: Long,
    val errors: List<String>,
    val warnings: List<String>,
    internal val items: List<CsvItemV9>,
    internal val batches: List<CsvBatchV9>
) {
    val canImport: Boolean get() = errors.isEmpty() && items.isNotEmpty() && batches.isNotEmpty()
}

data class CsvOpeningStockImportResultV9(
    val importedItems: Int,
    val importedBatches: Int,
    val totalQtyBoxes: Long,
    val totalCostRemaining: Long
)

internal data class CsvItemV9(
    val sourceId: String,
    val tradeName: String,
    val dosageForm: String,
    val company: String,
    val category: String,
    val barcode: String?,
    val requiresPrescription: Boolean,
    val boxSalePrice: Long,
    val reorderLevel: Long,
    val requiresExpiry: Boolean,
    val expectedQty: Long
)

internal data class CsvBatchV9(
    val sourceId: String,
    val itemSourceId: String,
    val qtyBoxes: Long,
    val remainingCost: Long,
    val sourceUnitCost: Long,
    val salePrice: Long,
    val expiryEpochDay: Long
)

class CsvOpeningStockImporterV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    fun preview(itemsCsv: String, batchesCsv: String): CsvOpeningStockPreviewV9 {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val items = parseItems(itemsCsv, errors)
        val batches = parseBatches(batchesCsv, errors)

        if (items.map { it.sourceId }.distinct().size != items.size) {
            errors += "يوجد معرف صنف مكرر في ملف الأصناف."
        }
        if (batches.map { it.sourceId }.distinct().size != batches.size) {
            errors += "يوجد معرف دفعة مكرر في ملف الدفعات."
        }
        if (items.map { listOf(it.tradeName, "", "", it.dosageForm, it.company) }.distinct().size != items.size) {
            errors += "يوجد مفتاح صنف مكرر (الاسم/الشكل/الشركة)."
        }
        if (items.mapNotNull { it.barcode }.distinct().size != items.count { it.barcode != null }) {
            errors += "يوجد باركود مكرر."
        }

        val itemById = items.associateBy { it.sourceId }
        batches.forEach { batch ->
            if (batch.itemSourceId !in itemById) {
                errors += "الدفعة ${batch.sourceId}: معرف الصنف غير موجود."
            }
            if (batch.qtyBoxes <= 0L) errors += "الدفعة ${batch.sourceId}: الكمية يجب أن تكون علبة واحدة على الأقل."
            if (batch.remainingCost < 0L) {
                errors += "الدفعة ${batch.sourceId}: التكلفة المتبقية لا يمكن أن تكون سالبة."
            }
            if (batch.sourceUnitCost < 0L) {
                errors += "الدفعة ${batch.sourceId}: تكلفة العلبة المصدرية لا يمكن أن تكون سالبة."
            }
        }

        items.forEach { item ->
            if (item.boxSalePrice <= 0L) {
                errors += "الصنف ${item.tradeName}: سعر البيع يجب أن يكون أكبر من صفر."
            }
            if (item.reorderLevel < 0L || item.expectedQty <= 0L) {
                errors += "الصنف ${item.tradeName}: حد إعادة الطلب أو الرصيد المتوقع غير صالح."
            }
            val related = batches.filter { it.itemSourceId == item.sourceId }
            if (related.isEmpty()) {
                errors += "الصنف ${item.tradeName}: لا توجد له دفعات في ملف الدفعات."
            } else {
                val sum = related.sumOf { it.qtyBoxes }
                if (sum != item.expectedQty) {
                    errors += "الصنف ${item.tradeName}: رصيد الأصناف (${item.expectedQty}) لا يساوي مجموع الدفعات ($sum)."
                }
                if (related.any { it.salePrice != item.boxSalePrice }) {
                    errors += "الصنف ${item.tradeName}: سعر البيع في الدفعات لا يطابق سعر الصنف."
                }
            }
        }
        batches.filter { it.itemSourceId !in itemById }.forEach {
            errors += "الدفعة ${it.sourceId}: لا يمكن ربطها بصنف."
        }

        val totalCost = try {
            batches.fold(0L) { sum, batch -> Math.addExact(sum, batch.remainingCost) }
        } catch (_: ArithmeticException) {
            errors += "إجمالي التكلفة المتبقية يتجاوز الحد المسموح."
            0L
        }
        val now = clock.nowMillis()
        if (now < 0L) {
            errors += "ساعة الجهاز غير صالحة."
        } else {
            val today = Instant.ofEpochMilli(now).atZone(clock.timeZone().toZoneId()).toLocalDate().toEpochDay()
            if (batches.any { it.expiryEpochDay < today }) {
                errors += "توجد دفعة بتاريخ صلاحية سابق لليوم."
            }
        }
        val total = try {
            batches.fold(0L) { sum, batch -> Math.addExact(sum, batch.qtyBoxes) }
        } catch (_: ArithmeticException) {
            errors += "إجمالي الكميات يتجاوز الحد المسموح."
            0L
        }
        if (items.isEmpty()) errors += "ملف الأصناف فارغ."
        if (batches.isEmpty()) errors += "ملف الدفعات فارغ."
        warnings += "ستُنشأ الدفعات كمخزون افتتاحي؛ لن تُنشأ فواتير شراء أو مبيعات تاريخية."
        warnings += "التكلفة المتبقية هي القيمة المحاسبية المعتمدة؛ تكلفة العلبة المعروضة تُشتق منها بقسمة صحيحة على الكمية."
        warnings += "تُحفظ أسعار البيع كما وردت في الملف دون تقريب تلقائي."
        warnings += "تُجرى تجربة أولاً على قاعدة اختبار منفصلة؛ ولا يُنفّذ الاستيراد التشغيلي إلا على قاعدة V9 الفارغة وبعد إنشاء نسخة احتياطية."
        return CsvOpeningStockPreviewV9(
            itemCount = items.size,
            batchCount = batches.size,
            totalQtyBoxes = total,
            totalCostRemaining = totalCost,
            errors = errors.distinct(),
            warnings = warnings,
            items = items,
            batches = batches
        )
    }

    suspend fun apply(preview: CsvOpeningStockPreviewV9): CsvOpeningStockImportResultV9 {
        DatabaseReadinessGate.requireReady()
        require(preview.canImport) { "CSV preview contains validation errors." }
        return database.withReadyTransaction {
            ensureEmptyDatabase()
            val now = clock.nowMillis()
            check(now >= 0L) { "Invalid application clock." }

            val ids = mutableMapOf<String, Long>()
            preview.items.forEach { row ->
                val itemId = database.itemDao().insert(
                    ItemEntity(
                        tradeName = row.tradeName,
                        dosageForm = row.dosageForm,
                        company = row.company,
                        category = row.category,
                        barcode = row.barcode,
                        requiresPrescription = row.requiresPrescription,
                        stripsPerBox = null,
                        boxSalePrice = row.boxSalePrice,
                        reorderLevel = row.reorderLevel,
                        createdAt = now,
                        requiresExpiry = row.requiresExpiry
                    )
                )
                ids[row.sourceId] = itemId
            }

            preview.batches.forEach { row ->
                val itemId = requireNotNull(ids[row.itemSourceId])
                val batchId = database.batchDao().insert(
                    BatchEntity(
                        itemId = itemId,
                        baseUnitsPerBox = 1L,
                        source = BatchSource.OPENING,
                        qtyReceived = row.qtyBoxes,
                        qtyRemaining = row.qtyBoxes,
                        costRemaining = row.remainingCost,
                        unitCost = BigInteger.valueOf(row.remainingCost)
                            .divide(BigInteger.valueOf(row.qtyBoxes))
                            .longValueExact(),
                        costIsEstimated = false,
                        salePrice = row.salePrice,
                        expiryDate = row.expiryEpochDay,
                        receivedAt = now,
                        isSellable = true
                    )
                )
                database.stockMovementDao().insert(
                    StockMovementEntity(
                        movementDate = now,
                        type = MovementType.OPENING,
                        batchId = batchId,
                        itemId = itemId,
                        qtyDelta = row.qtyBoxes,
                        costDelta = row.remainingCost,
                        reason = "OPENING",
                        note = "CSV pilot import"
                    )
                )
            }
            val verification = DatabaseVerifierV9.verify(database.openHelper.writableDatabase)
            check(verification.isValid) {
                "Imported pilot database failed verification: ${verification.errors.joinToString()}"
            }
            val actualTotals = database.openHelper.writableDatabase.query(
                """
                SELECT
                    (SELECT COUNT(*) FROM items),
                    (SELECT COUNT(*) FROM batches),
                    COALESCE((SELECT SUM(qtyRemaining) FROM batches), 0),
                    COALESCE((SELECT SUM(costRemaining) FROM batches), 0)
                """.trimIndent()
            ).use { cursor ->
                check(cursor.moveToFirst()) { "Could not read CSV import reconciliation totals." }
                longArrayOf(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2), cursor.getLong(3))
            }
            check(actualTotals[0] == preview.itemCount.toLong() &&
                actualTotals[1] == preview.batchCount.toLong() &&
                actualTotals[2] == preview.totalQtyBoxes &&
                actualTotals[3] == preview.totalCostRemaining
            ) { "CSV import reconciliation does not match the preview." }
            CsvOpeningStockImportResultV9(
                importedItems = actualTotals[0].toInt(),
                importedBatches = actualTotals[1].toInt(),
                totalQtyBoxes = actualTotals[2],
                totalCostRemaining = actualTotals[3]
            )
        }
    }

    /** Returns null only when every application table is empty. */
    fun emptyDatabaseError(): String? = try {
        ensureEmptyDatabase()
        null
    } catch (failure: Exception) {
        failure.message ?: "تعذر التحقق من خلو قاعدة V9."
    }

    /** Refuse import if any application table already contains data, not only stock tables. */
    private fun ensureEmptyDatabase() {
        val sqlite = database.openHelper.writableDatabase
        val internalTables = setOf("android_metadata", "room_master_table", "sqlite_sequence")
        val tables = sqlite.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name"
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)
                    if (name !in internalTables) add(name)
                }
            }
        }
        val populated = tables.filter { table -> count(table) > 0L }
        check(populated.isEmpty()) {
            "يتطلب استيراد CSV قاعدة V9 فارغة؛ الجداول غير الفارغة: ${populated.joinToString()}"
        }
    }

    private fun count(table: String): Long {
        val escapedTable = table.replace("\"", "\"\"")
        return database.openHelper.writableDatabase.query("SELECT COUNT(*) FROM \"$escapedTable\"").use {
            check(it.moveToFirst())
            it.getLong(0)
        }
    }

    private fun parseItems(csv: String, errors: MutableList<String>): List<CsvItemV9> {
        val rows = parseCsv(csv, "الأصناف", errors)
        if (rows.isEmpty()) return emptyList()
        val header = rows.first().map { it.trim() }
        val required = listOf(
            "source_item_id", "tradeName", "dosageForm", "company", "category", "barcode",
            "requiresPrescription", "stripsPerBox", "boxSalePrice_scaled", "reorderLevel_boxes",
            "requiresExpiry", "source_qty_boxes"
        )
        validateHeader(header, "الأصناف", required, errors)
        if (required.any { it !in header } || header.any { it.isBlank() } ||
            header.size != header.distinct().size
        ) return emptyList()
        return rows.drop(1).mapIndexedNotNull { index, values ->
            val rowNo = index + 2
            if (values.size != header.size) {
                errors += "ملف الأصناف، السطر $rowNo: عدد الأعمدة لا يطابق عدد أعمدة العنوان."
                return@mapIndexedNotNull null
            }
            val row = header.zip(values).toMap()
            fun long(key: String): Long? = row[key]?.trim()?.toLongOrNull()
            val id = row["source_item_id"].orEmpty().trim()
            val name = row["tradeName"].orEmpty().trim()
            val strips = row["stripsPerBox"].orEmpty().trim()
            val prescription = parseBoolean(row["requiresPrescription"])
            val expiryRequired = parseBoolean(row["requiresExpiry"])
            val price = long("boxSalePrice_scaled")
            val reorder = long("reorderLevel_boxes")
            val expectedQty = long("source_qty_boxes")
            if (id.isEmpty() || name.isEmpty() || strips.isNotEmpty() || prescription == null ||
                expiryRequired == null || price == null || reorder == null || expectedQty == null
            ) {
                errors += "ملف الأصناف، السطر $rowNo: بيانات ناقصة أو غير صالحة (ويجب أن يبقى stripsPerBox فارغاً)."
                null
            } else {
                CsvItemV9(
                    sourceId = id,
                    tradeName = name,
                    dosageForm = row["dosageForm"].orEmpty().trim(),
                    company = row["company"].orEmpty().trim(),
                    category = row["category"].orEmpty().trim(),
                    barcode = row["barcode"]?.trim()?.takeIf { it.isNotEmpty() },
                    requiresPrescription = prescription,
                    boxSalePrice = price,
                    reorderLevel = reorder,
                    requiresExpiry = expiryRequired,
                    expectedQty = expectedQty
                )
            }
        }
    }

    private fun parseBatches(csv: String, errors: MutableList<String>): List<CsvBatchV9> {
        val rows = parseCsv(csv, "الدفعات", errors)
        if (rows.isEmpty()) return emptyList()
        val header = rows.first().map { it.trim() }
        val required = listOf(
            "source_batch_id", "source_item_id", "qty_boxes", "remaining_cost_scaled",
            "expiry_date", "source_unit_cost", "source_sale_price"
        )
        validateHeader(header, "الدفعات", required, errors)
        if (required.any { it !in header } || header.any { it.isBlank() } ||
            header.size != header.distinct().size
        ) return emptyList()
        return rows.drop(1).mapIndexedNotNull { index, values ->
            val rowNo = index + 2
            if (values.size != header.size) {
                errors += "ملف الدفعات، السطر $rowNo: عدد الأعمدة لا يطابق عدد أعمدة العنوان."
                return@mapIndexedNotNull null
            }
            val row = header.zip(values).toMap()
            val id = row["source_batch_id"].orEmpty().trim()
            val itemId = row["source_item_id"].orEmpty().trim()
            val qty = row["qty_boxes"]?.trim()?.toLongOrNull()
            val cost = row["remaining_cost_scaled"]?.trim()?.toLongOrNull()
            val unitCost = row["source_unit_cost"]?.trim()?.toLongOrNull()
            val salePrice = row["source_sale_price"]?.trim()?.toLongOrNull()
            val expiry = runCatching { LocalDate.parse(row["expiry_date"]?.trim()) }.getOrNull()
            if (id.isEmpty() || itemId.isEmpty() || qty == null || cost == null ||
                unitCost == null || salePrice == null || expiry == null
            ) {
                errors += "ملف الدفعات، السطر $rowNo: بيانات ناقصة أو غير صالحة."
                null
            } else {
                CsvBatchV9(id, itemId, qty, cost, unitCost, salePrice, expiry.toEpochDay())
            }
        }
    }

    private fun validateHeader(
        header: List<String>,
        label: String,
        required: List<String>,
        errors: MutableList<String>
    ) {
        if (header.any { it.isBlank() }) {
            errors += "ملف $label: توجد تسمية عمود فارغة."
        }
        if (header.size != header.distinct().size) {
            errors += "ملف $label: توجد أسماء أعمدة مكررة."
        }
        required.filter { it !in header }.forEach {
            errors += "ملف $label: العمود المطلوب غير موجود: $it"
        }
    }

    private fun parseBoolean(value: String?): Boolean? = when (value?.trim()?.lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    private fun parseCsv(source: String, label: String, errors: MutableList<String>): List<List<String>> {
        val text = source.removePrefix("\uFEFF")
        val rows = mutableListOf<List<String>>()
        val row = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var afterClosingQuote = false
        var malformedRecord = false
        var recordNumber = 1

        fun finishField() {
            row += cell.toString()
            cell.setLength(0)
            afterClosingQuote = false
        }

        fun finishRecord() {
            finishField()
            if (!malformedRecord && row.any { it.isNotEmpty() }) rows += row.toList()
            row.clear()
            malformedRecord = false
            recordNumber++
        }

        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                inQuotes && ch == '"' && i + 1 < text.length && text[i + 1] == '"' -> {
                    cell.append('"')
                    i++
                }
                inQuotes && ch == '"' -> {
                    inQuotes = false
                    afterClosingQuote = true
                }
                inQuotes -> cell.append(ch)
                afterClosingQuote && ch == ',' -> finishField()
                afterClosingQuote && (ch == '\n' || ch == '\r') -> {
                    finishRecord()
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                }
                afterClosingQuote -> {
                    errors += "$label: السجل $recordNumber يحتوي أحرفاً بعد إغلاق حقل مقتبس."
                    malformedRecord = true
                    afterClosingQuote = false
                    cell.append(ch)
                }
                ch == ',' -> finishField()
                ch == '\n' || ch == '\r' -> {
                    finishRecord()
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                }
                ch == '"' && cell.isEmpty() -> inQuotes = true
                ch == '"' -> {
                    errors += "$label: السجل $recordNumber يحتوي اقتباساً داخل حقل غير مقتبس."
                    malformedRecord = true
                    cell.append(ch)
                }
                else -> cell.append(ch)
            }
            i++
        }

        if (inQuotes) {
            errors += "$label: السجل $recordNumber يحتوي اقتباس CSV غير مغلق."
            malformedRecord = true
        }
        if (cell.isNotEmpty() || row.isNotEmpty() || afterClosingQuote) finishRecord()
        if (rows.isEmpty()) errors += "$label: الملف فارغ."
        return rows
    }
}
