package com.example.myapplication.data.v9.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.myapplication.data.v9.dao.BatchDaoV9
import com.example.myapplication.data.v9.dao.ItemDaoV9
import com.example.myapplication.data.v9.dao.PurchaseDaoV9
import com.example.myapplication.data.v9.dao.SalesDaoV9
import com.example.myapplication.data.v9.dao.StockMovementDaoV9
import com.example.myapplication.data.v9.dao.SupplierDaoV9
import com.example.myapplication.data.v9.entity.*

/** Independent clean Room 9 database. V8/V7 are not referenced or migrated. */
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
    abstract fun itemDao(): ItemDaoV9
    abstract fun batchDao(): BatchDaoV9
    abstract fun salesDao(): SalesDaoV9
    abstract fun purchaseDao(): PurchaseDaoV9
    abstract fun stockMovementDao(): StockMovementDaoV9
    abstract fun supplierDao(): SupplierDaoV9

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
