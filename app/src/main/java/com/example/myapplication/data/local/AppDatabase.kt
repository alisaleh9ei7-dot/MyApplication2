package com.example.myapplication.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.myapplication.data.local.dao.*
import com.example.myapplication.data.local.entity.*

@Database(
    entities = [
        ItemEntity::class,
        BatchEntity::class,
        SaleHistoryEntity::class,
        StockMovementEntity::class,
        SupplierLedgerEntity::class,
        ExpenseEntity::class,
        SettingEntity::class,
        CompanyEntity::class,
        AuditLogEntity::class
    ],
    version = AppDatabase.DB_VERSION,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun itemDao(): ItemDao
    abstract fun batchDao(): BatchDao
    abstract fun saleDao(): SaleDao
    abstract fun stockMovementDao(): StockMovementDao
    abstract fun supplierLedgerDao(): SupplierLedgerDao
    abstract fun expenseDao(): ExpenseDao
    abstract fun settingDao(): SettingDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun dashboardDao(): DashboardDao
    abstract fun companyDao(): CompanyDao
    abstract fun reportDao(): ReportDao

    companion object {
        const val DB_NAME = "my_pharmacy_db"
        const val DB_VERSION = 7

        /** ترحيل محافظ من Room 6 إلى Room 7؛ السجلات القديمة تبقى بقيمة NULL. */
        @JvmField
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE `sales_history` ADD COLUMN `listAmount` REAL"
                )
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            INSTANCE?.let { return it }
            return synchronized(this) {
                INSTANCE ?: buildDatabase(context.applicationContext).also { created ->
                    INSTANCE = created
                }
            }
        }

        private fun buildDatabase(appContext: Context): AppDatabase =
            Room.databaseBuilder(appContext, AppDatabase::class.java, DB_NAME)
                .addMigrations(MIGRATION_6_7)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        // نفّذ التهيئة ضمن فتح اتصال Room نفسه، دون كتابة خلفية قد تتسابق
                        // مع إغلاق القاعدة أو checkpoint أو استعادة النسخة الاحتياطية.
                        db.execSQL(
                            "INSERT OR IGNORE INTO companies (companyName) " +
                                "SELECT DISTINCT company FROM items " +
                                "WHERE company IS NOT NULL AND company != ''"
                        )
                    }
                })
                // لا fallbackToDestructiveMigration: أي تغيير في المخطط يحتاج Migration صريح
                .build()

        /** يغلق القاعدة ويصفّر النسخة، ليُعاد بناؤها عند أول getDatabase() تالٍ. */
        fun closeAndReset() {
            synchronized(this) {
                INSTANCE?.let { if (it.isOpen) it.close() }
                INSTANCE = null
            }
        }
    }
}
