package com.aditya.houseledger.ui.manage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.entities.CategoryEntity
import com.aditya.houseledger.manage.CategoryDraft
import com.aditya.houseledger.manage.CategoryRepository
import com.aditya.houseledger.session.AccountSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CategoriesUi(
    val loading: Boolean = true,
    val shown: List<CategoryEntity> = emptyList(),
    val hidden: List<CategoryEntity> = emptyList(),
    val error: String? = null,
)

/** Runs a category write; returns null when it worked, or the sentence to show. */
internal suspend fun categoryWrite(block: suspend () -> Unit): String? = manageWrite("Couldn't save the category. Try again.", block)

class CategoriesViewModel(session: AccountSession) : ViewModel() {
    private val categories = CategoryRepository(session)
    private val _state = MutableStateFlow(CategoriesUi())
    val state: StateFlow<CategoriesUi> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                session.db.categoryDao().observeAll().collect { all ->
                    val live = all.filter { it.sync.deletedAt == null }.sortedWith(compareBy({ it.sortOrder }, { it.id }))
                    _state.update { s -> s.copy(loading = false, shown = live.filter { !it.archived }, hidden = live.filter { it.archived }) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = "Couldn't load your categories. Go back and open this screen again.") }
            }
        }
    }

    /** Adds a category, or changes the one with [id]. Runs to the end even if the screen goes away meanwhile. */
    suspend fun save(id: String?, draft: CategoryDraft): String? = viewModelScope.async {
        categoryWrite { if (id == null) categories.add(draft) else categories.update(id, draft) }
    }.await()

    fun move(id: String, up: Boolean) {
        viewModelScope.launch {
            val error = categoryWrite { categories.move(id, up) }
            _state.update { it.copy(error = error) }
        }
    }

    fun setHidden(id: String, hidden: Boolean) {
        viewModelScope.launch {
            val error = categoryWrite { if (hidden) categories.archive(id) else categories.unarchive(id) }
            _state.update { it.copy(error = error) }
        }
    }
}
