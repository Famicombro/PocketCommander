package com.famicombro.pocketcommander.filesystem

import android.content.Context
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Менеджер для работы с SAF (Storage Access Framework).
 */
class SafManager(private val context: Context) {
    
    companion object {
        private const val PREFS_NAME = "saf_prefs"
        private const val KEY_SELECTED_TREE_URI = "selected_tree_uri"
        private const val TAG = "SafManager"
    }
    
    // Хранит текущий выбранный URI дерева
    private val _currentTreeUri = MutableStateFlow<String?>(null)
    val currentTreeUri: StateFlow<String?> = _currentTreeUri
    
    /**
     * Инициализирует менеджер, загружая сохранённый URI.
     */
    fun initialize() {
        loadSavedTreeUri()
    }
    
    /**
     * Сохраняет URI выбранного дерева.
     */
    fun saveTreeUri(treeUri: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        with(prefs.edit()) {
            putString(KEY_SELECTED_TREE_URI, treeUri)
            apply()
        }
        _currentTreeUri.value = treeUri
    }
    
    /**
     * Загружает сохранённый URI дерева.
     */
    private fun loadSavedTreeUri() {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedUri = prefs.getString(KEY_SELECTED_TREE_URI, null)
        _currentTreeUri.value = savedUri
    }
    
    /**
     * Очищает сохранённый URI дерева.
     */
    fun clearSavedTreeUri() {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        with(prefs.edit()) {
            remove(KEY_SELECTED_TREE_URI)
            apply()
        }
        _currentTreeUri.value = null
    }
    
    /**
     * Создаёт контракт для выбора дерева через SAF.
     */
    fun getOpenDocumentTreeContract(): ActivityResultContracts.OpenDocumentTree {
        return ActivityResultContracts.OpenDocumentTree()
    }
}