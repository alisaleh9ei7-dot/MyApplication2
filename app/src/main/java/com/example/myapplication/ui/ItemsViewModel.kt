package com.example.myapplication.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.myapplication.data.v9.db.PharmacyDatabaseV9
import com.example.myapplication.data.v9.entity.ItemEntity
import com.example.myapplication.data.v9.service.ItemActiveResultV9
import com.example.myapplication.data.v9.service.ItemDraftV9
import com.example.myapplication.data.v9.service.ItemSaveResultV9
import com.example.myapplication.data.v9.service.ItemServiceV9
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ItemsViewModel(
    database: PharmacyDatabaseV9
) : ViewModel() {
    private val itemDao = database.itemDao()
    private val itemService = ItemServiceV9(database)

    val items: StateFlow<List<ItemEntity>> =
        itemDao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun save(itemId: Long?, draft: ItemDraftV9, onResult: (ItemSaveResultV9) -> Unit) {
        viewModelScope.launch {
            onResult(if (itemId == null) itemService.create(draft) else itemService.update(itemId, draft))
        }
    }

    fun setActive(itemId: Long, active: Boolean, onResult: (ItemActiveResultV9) -> Unit) {
        viewModelScope.launch { onResult(itemService.setActive(itemId, active)) }
    }
}

class ItemsViewModelFactory(
    private val database: PharmacyDatabaseV9
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(ItemsViewModel::class.java)) {
            return ItemsViewModel(database) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
