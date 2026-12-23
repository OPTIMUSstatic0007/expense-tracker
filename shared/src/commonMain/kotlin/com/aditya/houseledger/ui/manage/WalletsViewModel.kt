package com.aditya.houseledger.ui.manage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.entities.WalletEntity
import com.aditya.houseledger.manage.WalletDraft
import com.aditya.houseledger.manage.WalletRepository
import com.aditya.houseledger.session.AccountSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WalletsUi(
    val shown: List<WalletEntity> = emptyList(),
    val hidden: List<WalletEntity> = emptyList(),
    /** Balance per wallet id, from SQL. */
    val balances: Map<String, Long> = emptyMap(),
    val error: String? = null,
)

class WalletsViewModel(private val session: AccountSession) : ViewModel() {
    private val wallets = WalletRepository(session)
    private val _state = MutableStateFlow(WalletsUi())
    val state: StateFlow<WalletsUi> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                // Emits on every write to entries or wallets.
                session.ledger.observeChanges().collect {
                    val live = session.db.walletDao().getAll().filter { it.sync.deletedAt == null }.sortedWith(compareBy({ it.sortOrder }, { it.name }))
                    val balances = live.associate { it.id to session.db.ledgerDao().walletBalance(it.id) }
                    _state.update { s -> s.copy(shown = live.filter { !it.archived }, hidden = live.filter { it.archived }, balances = balances) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = "Couldn't load your wallets. Go back and open this screen again.") }
            }
        }
    }

    /** Adds a wallet, or changes the one with [id]. Runs to the end even if the screen goes away meanwhile. */
    suspend fun save(id: String?, draft: WalletDraft): String? = viewModelScope.async {
        manageWrite(FAILED) { if (id == null) wallets.add(draft) else wallets.update(id, draft) }
    }.await()

    fun setHidden(id: String, hidden: Boolean) = write { if (hidden) wallets.archive(id) else wallets.unarchive(id) }

    fun move(id: String, up: Boolean) = write { wallets.move(id, up) }

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            val error = manageWrite(FAILED, block)
            _state.update { it.copy(error = error) }
        }
    }

    private companion object {
        const val FAILED = "Couldn't save the wallet. Try again."
    }
}
