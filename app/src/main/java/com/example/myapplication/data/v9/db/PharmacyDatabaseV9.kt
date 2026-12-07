package com.example.myapplication.data.v9.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.myapplication.data.v9.entity.*

/**
 * Independent clean Room 9 database.
 * V8/V7 are not referenced, migrated, renamed, or modified by this class.
 * DAO/service attachment and the single canonical trigger callback are added
 * in their planned later steps.
 */
@Database(
    entities = [
        ItemEntity::class, ItemChangeEntity::class,
        SupplierEntity::class, SupplierEntryEntity::class,
        PurchaseInvoiceEntity::class, PurchaseLineEntity::class,
        BatchEntity::class, StockMovementEntity::class,
        SalesInvoiceEntity::class, SalesLineEntity::class, SaleAllocationEntity::class,
        InvoiceCounterEntity::class,
        ExpenseEntity::class, CashEntryEntity::class,
        SettingEntity::class,
        CustomerReturnEntity::class, PurchaseCorrectionEntity::class,
        PurchaseCorrectionLineEntity::class
    ],
    version = 9,
    exportSchema = true
)
abstract class PharmacyDatabaseV9 : RoomDatabase() {
    companion object {
        const val DATABASE_NAME = "pharmacy_v9.db"

        @Volatile
        private var INSTANCE: PharmacyDatabaseV9? = null

        fun getDatabase(context: Context): PharmacyDatabaseV9 =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    PharmacyDatabaseV9::class.java,
                    DATABASE_NAME
                ).build().also { INSTANCE = it }
            }
    }
}
