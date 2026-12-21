package com.example.myapplication.data.v9.service

import androidx.room.withTransaction
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.SettingEntity

class SettingsServiceV9(private val database: PharmacyDatabaseV9) {
    suspend fun save(key: String, value: String?, description: String? = null) {
        val cleanKey = key.trim()
        require(cleanKey.isNotEmpty())
        database.withTransaction {
            database.settingDao().upsert(
                SettingEntity(
                    key = cleanKey,
                    value = value?.trim(),
                    description = description
                )
            )
        }
    }
}
