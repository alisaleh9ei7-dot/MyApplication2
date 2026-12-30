package com.example.myapplication.data.v9.service

import com.example.myapplication.core.AppClock
import com.example.myapplication.core.SystemAppClock
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.db.withReadyTransaction
import com.example.myapplication.data.v9.entity.InvoiceCounterEntity
import com.example.myapplication.data.v9.entity.SaleStatus
import com.example.myapplication.data.v9.entity.SalesInvoiceEntity
import com.example.myapplication.data.v9.entity.SalesLineEntity
import com.example.myapplication.data.v9.entity.UnitType
import java.math.BigInteger
import java.time.Instant
import java.util.Locale
import java.util.UUID

data class SaleLineDraftV9(
    val itemId: Long,
    val qty: Long,
    val unitPrice: Long,
    val lineDiscount: Long = 0L
)

sealed interface SaleDraftResultV9 {
    data class Created(val saleId: Long, val displayNo: String) : SaleDraftResultV9
    data class AlreadyCreated(val saleId: Long, val displayNo: String) : SaleDraftResultV9
    data object InvalidCartUuid : SaleDraftResultV9
    data object InvalidCustomerName : SaleDraftResultV9
    data object EmptySale : SaleDraftResultV9
    data object DuplicateItem : SaleDraftResultV9
    data object InvalidQuantity : SaleDraftResultV9
    data object InvalidPrice : SaleDraftResultV9
    data object InvalidDiscount : SaleDraftResultV9
    data object ItemUnavailable : SaleDraftResultV9
    data class InsufficientStock(val itemId: Long, val requested: Long, val available: Long) : SaleDraftResultV9
    data object ArithmeticOverflow : SaleDraftResultV9
    data object InvoiceNumberExhausted : SaleDraftResultV9
    data object RequestKeyConflict : SaleDraftResultV9
    data object InvalidClock : SaleDraftResultV9
}

/**
 * Creates an immutable-numbered PENDING sale header and its lines in one transaction.
 * Retrying with the same cartUuid and identical payload returns the original invoice.
 */
class SaleDraftServiceV9(
    private val database: PharmacyDatabaseV9,
    private val clock: AppClock = SystemAppClock
) {
    suspend fun createPendingSale(
        cartUuid: String,
        customerName: String?,
        lines: List<SaleLineDraftV9>
    ): SaleDraftResultV9 = database.withReadyTransaction {
        val cleanUuid = cartUuid.trim().lowercase(Locale.ROOT)
        if (!isCanonicalUuid(cleanUuid)) return@withReadyTransaction SaleDraftResultV9.InvalidCartUuid
        val cleanCustomer = customerName?.trim()?.takeIf { it.isNotEmpty() }
        if (customerName != null && cleanCustomer == null) {
            return@withReadyTransaction SaleDraftResultV9.InvalidCustomerName
        }
        if (lines.isEmpty()) return@withReadyTransaction SaleDraftResultV9.EmptySale
        if (lines.map { it.itemId }.toSet().size != lines.size) {
            return@withReadyTransaction SaleDraftResultV9.DuplicateItem
        }

        val normalized = mutableListOf<ValidatedLine>()
        var gross = BigInteger.ZERO
        var discount = BigInteger.ZERO
        var net = BigInteger.ZERO
        for (line in lines) {
            if (line.itemId <= 0L || line.qty <= 0L) {
                return@withReadyTransaction SaleDraftResultV9.InvalidQuantity
            }
            if (line.unitPrice < 0L) return@withReadyTransaction SaleDraftResultV9.InvalidPrice
            if (line.lineDiscount < 0L) return@withReadyTransaction SaleDraftResultV9.InvalidDiscount
            val lineGross = BigInteger.valueOf(line.qty).multiply(BigInteger.valueOf(line.unitPrice))
            val lineNet = lineGross.subtract(BigInteger.valueOf(line.lineDiscount))
            if (lineNet.signum() < 0) return@withReadyTransaction SaleDraftResultV9.InvalidDiscount
            gross = gross.add(lineGross)
            discount = discount.add(BigInteger.valueOf(line.lineDiscount))
            net = net.add(lineNet)
            normalized += ValidatedLine(line, lineNet.longValueOrNull()
                ?: return@withReadyTransaction SaleDraftResultV9.ArithmeticOverflow)
        }
        val grossLong = gross.longValueOrNull() ?: return@withReadyTransaction SaleDraftResultV9.ArithmeticOverflow
        val discountLong = discount.longValueOrNull() ?: return@withReadyTransaction SaleDraftResultV9.ArithmeticOverflow
        val netLong = net.longValueOrNull() ?: return@withReadyTransaction SaleDraftResultV9.ArithmeticOverflow

        val dao = database.salesDao()
        val existing = dao.getInvoiceByCartUuid(cleanUuid)
        if (existing != null) {
            val existingLines = dao.linesFor(existing.saleId)
            val samePayload = existing.customerName == cleanCustomer &&
                existing.grossTotal == grossLong &&
                existing.discountTotal == discountLong &&
                existing.netTotal == netLong &&
                existingLines.size == normalized.size &&
                existingLines.zip(normalized).all { (stored, requested) ->
                    stored.itemId == requested.draft.itemId &&
                        stored.qty == requested.draft.qty &&
                        stored.unitPrice == requested.draft.unitPrice &&
                        stored.lineDiscount == requested.draft.lineDiscount &&
                        stored.lineTotal == requested.lineTotal &&
                        stored.unitType == UnitType.BOX &&
                        stored.stripsPerBoxFrozen == 1 &&
                        stored.baseQty == stored.qty
                }
            return@withReadyTransaction if (samePayload) {
                SaleDraftResultV9.AlreadyCreated(existing.saleId, existing.displayNo)
            } else {
                SaleDraftResultV9.RequestKeyConflict
            }
        }

        // Resolve an existing request key against its frozen payload before consulting mutable item state.
        for (line in normalized) {
            val item = database.itemDao().getById(line.draft.itemId)
                ?: return@withReadyTransaction SaleDraftResultV9.ItemUnavailable
            if (!item.isActive) return@withReadyTransaction SaleDraftResultV9.ItemUnavailable
            val price = item.boxSalePrice
                ?: return@withReadyTransaction SaleDraftResultV9.InvalidPrice
            if (price <= 0L || line.draft.unitPrice != price) {
                return@withReadyTransaction SaleDraftResultV9.InvalidPrice
            }
        }

        val now = clock.nowMillis()
        if (now < 0L) return@withReadyTransaction SaleDraftResultV9.InvalidClock
        val localDate = Instant.ofEpochMilli(now).atZone(clock.timeZone().toZoneId()).toLocalDate()
        val todayEpochDay = localDate.toEpochDay()
        for (line in normalized) {
            val available = database.batchDao().sellableFefo(line.draft.itemId, todayEpochDay)
                .fold(BigInteger.ZERO) { acc, batch -> acc.add(BigInteger.valueOf(batch.qtyRemaining)) }
            val availableLong = if (available > BigInteger.valueOf(Long.MAX_VALUE)) Long.MAX_VALUE else available.longValueExact()
            if (available < BigInteger.valueOf(line.draft.qty)) {
                return@withReadyTransaction SaleDraftResultV9.InsufficientStock(
                    itemId = line.draft.itemId,
                    requested = line.draft.qty,
                    available = availableLong
                )
            }
        }
        val yearMonth = localDate.year * 100 + localDate.monthValue
        val counter = dao.getInvoiceCounter(yearMonth)
        val nextNumber = if (counter == null) {
            1L
        } else {
            if (counter.lastNumber >= 999_999L) {
                return@withReadyTransaction SaleDraftResultV9.InvoiceNumberExhausted
            }
            counter.lastNumber + 1L
        }
        if (counter == null) {
            dao.insertInvoiceCounter(InvoiceCounterEntity(yearMonth, nextNumber))
        } else if (dao.advanceInvoiceCounter(yearMonth, counter.lastNumber, nextNumber) != 1) {
            return@withReadyTransaction SaleDraftResultV9.ArithmeticOverflow
        }

        val suffix = cleanUuid.replace("-", "").takeLast(4).uppercase(Locale.ROOT)
        val displayNo = "INV-$yearMonth-${nextNumber.toString().padStart(6, '0')}-$suffix"
        val saleId = dao.insertInvoice(
            SalesInvoiceEntity(
                displayNo = displayNo,
                status = SaleStatus.PENDING,
                customerName = cleanCustomer,
                grossTotal = grossLong,
                discountTotal = discountLong,
                netTotal = netLong,
                cartUuid = cleanUuid
            )
        )
        normalized.forEach { line ->
            dao.insertLine(
                SalesLineEntity(
                    saleId = saleId,
                    itemId = line.draft.itemId,
                    unitType = UnitType.BOX,
                    qty = line.draft.qty,
                    stripsPerBoxFrozen = 1,
                    baseQty = line.draft.qty,
                    unitPrice = line.draft.unitPrice,
                    lineDiscount = line.draft.lineDiscount,
                    lineTotal = line.lineTotal
                )
            )
        }
        SaleDraftResultV9.Created(saleId, displayNo)
    }

    private fun isCanonicalUuid(value: String): Boolean = try {
        UUID.fromString(value).toString().equals(value, ignoreCase = true)
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun BigInteger.longValueOrNull(): Long? =
        if (this < BigInteger.ZERO || this > BigInteger.valueOf(Long.MAX_VALUE)) null else longValueExact()

    private data class ValidatedLine(val draft: SaleLineDraftV9, val lineTotal: Long)
}
