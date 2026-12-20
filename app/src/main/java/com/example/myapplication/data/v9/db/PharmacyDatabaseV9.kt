package com.example.myapplication.data.v9.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.myapplication.data.v9.dao.BatchDaoV9
import com.example.myapplication.data.v9.dao.ItemDaoV9
import com.example.myapplication.data.v9.dao.PurchaseDaoV9
import com.example.myapplication.data.v9.dao.SalesDaoV9
import com.example.myapplication.data.v9.dao.StockMovementDaoV9
import com.example.myapplication.data.v9.dao.SupplierDaoV9
import com.example.myapplication.data.v9.entity.*
import com.example.myapplication.data.v9.dao.PurchaseCorrectionDaoV9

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
    version = 11,
    exportSchema = true
)
abstract class PharmacyDatabaseV9 : RoomDatabase() {
    abstract fun itemDao(): ItemDaoV9
    abstract fun batchDao(): BatchDaoV9
    abstract fun salesDao(): SalesDaoV9
    abstract fun purchaseDao(): PurchaseDaoV9
    abstract fun purchaseCorrectionDao(): PurchaseCorrectionDaoV9
    abstract fun stockMovementDao(): StockMovementDaoV9
    abstract fun supplierDao(): SupplierDaoV9

    companion object {
        const val DATABASE_NAME = "pharmacy_v9.db"

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE supplier_entries ADD COLUMN requestUuid TEXT DEFAULT NULL")
                database.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_supplier_entries_requestUuid " +
                        "ON supplier_entries(requestUuid)"
                )
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE purchase_corrections ADD COLUMN previewedAt INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewQtyReceived INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewQtyRemaining INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewCostRemaining INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewUnitCost INTEGER")
                database.execSQL("ALTER TABLE purchase_correction_lines ADD COLUMN previewLastMovementId INTEGER")
            }
        }

        @Volatile
        private var INSTANCE: PharmacyDatabaseV9? = null

        fun getDatabase(context: Context): PharmacyDatabaseV9 =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: run {
                    when (val preflight = DatabasePreflightV9.verify(context.applicationContext)) {
                        DatabasePreflightV9.Result.FreshDatabase,
                        is DatabasePreflightV9.Result.VerifiedExisting -> Unit
                        is DatabasePreflightV9.Result.Rejected -> throw IllegalStateException(
                            "V9 database preflight rejected: ${preflight.reason}"
                        )
                    }
                    Room.databaseBuilder(
                        context.applicationContext,
                        PharmacyDatabaseV9::class.java,
                        DATABASE_NAME
                    ).addMigrations(MIGRATION_9_10, MIGRATION_10_11).build()
                        .also { INSTANCE = it }
                }
            }
    }
}
