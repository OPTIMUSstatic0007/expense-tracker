package com.aditya.houseledger.ui.household

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aditya.houseledger.data.entities.HouseholdEntity
import com.aditya.houseledger.data.entities.MemberEntity
import com.aditya.houseledger.entries.InvalidEntry
import com.aditya.houseledger.household.HalfDone
import com.aditya.houseledger.household.HouseholdService
import com.aditya.houseledger.household.InviteCodes
import com.aditya.houseledger.household.JoinMode
import com.aditya.houseledger.household.JoinPreview
import com.aditya.houseledger.session.AccountSession
import com.aditya.houseledger.sync.CloudError
import com.aditya.houseledger.sync.Invite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The sentence for a failed household action; [fallback] when nothing better is known. */
internal fun householdError(e: Exception, fallback: String): String = when (e) {
    is InvalidEntry -> e.reason
    is CloudError.InviteNotFound -> "No household uses that code. Check it and try again."
    is CloudError.InviteExpired -> "That code has expired. Ask for a new one."
    is CloudError.NotAMember -> "You're no longer a member of this household."
    is HalfDone -> "You're in, but not everything has arrived yet. Check your connection and try again. Your entries are safe on this phone."
    else -> fallback
}

data class HouseholdUi(
    val loaded: Boolean = false,
    val name: String = "",
    val isOwner: Boolean = false,
    val myUid: String = "",
    val members: List<MemberEntity> = emptyList(),
    val invite: Invite? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

class HouseholdViewModel(private val session: AccountSession, private val service: HouseholdService = HouseholdService(session)) : ViewModel() {
    private val _state = MutableStateFlow(HouseholdUi(myUid = session.user.uid))
    val state: StateFlow<HouseholdUi> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(session.db.householdDao().observeAll(), session.db.memberDao().observeAll()) { homes, members ->
                val home: HouseholdEntity? = homes.minWithOrNull(compareBy({ it.createdAt }, { it.id }))
                home to members.filter { it.householdId == home?.id }.sortedBy { it.joinedAt }
            }.collect { (home, members) ->
                _state.update { it.copy(loaded = home != null, name = home?.name.orEmpty(), isOwner = home?.ownerUid == session.user.uid, members = members) }
            }
        }
        viewModelScope.launch {
            // What is on the phone is shown either way.
            try { session.engine.refreshHousehold() } catch (e: CancellationException) { throw e } catch (e: Exception) { }
        }
    }

    fun invite() = work("Couldn't make an invite. Check your connection and try again.") {
        val made = service.invite()
        _state.update { it.copy(invite = made) }
    }

    fun closeInvite() = _state.update { it.copy(invite = null) }

    fun remove(uid: String) = work("Couldn't remove them. Check your connection and try again.") { service.removeMember(uid) }

    /** Null when it worked, else what to show. */
    suspend fun rename(name: String): String? = viewModelScope.async {
        try {
            service.rename(name)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            householdError(e, "Couldn't rename it. Check your connection and try again.")
        }
    }.await()

    private fun work(failure: String, block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val error = try {
                block()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                householdError(e, failure)
            }
            _state.update { it.copy(busy = false, error = error) }
        }
    }
}

data class JoinUi(
    val typed: String = "",
    val preview: JoinPreview? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val joined: Boolean = false,
)

class JoinViewModel(session: AccountSession, private val service: HouseholdService = HouseholdService(session)) : ViewModel() {
    private val _state = MutableStateFlow(JoinUi())
    val state: StateFlow<JoinUi> = _state.asStateFlow()

    fun type(text: String) = _state.update { if (it.busy) it else it.copy(typed = text.take(12), preview = null, error = null) }

    fun check() {
        val code = InviteCodes.normalise(_state.value.typed)
        if (code == null) {
            _state.update { it.copy(error = "That code isn't valid. It has 6 letters and numbers.") }
            return
        }
        work("Couldn't check the code. Check your connection and try again.") {
            val preview = service.previewJoin(code)
            _state.update { it.copy(preview = preview) }
        }
    }

    fun join() {
        val code = InviteCodes.normalise(_state.value.typed) ?: return
        val preview = _state.value.preview ?: return
        work("Couldn't join. Nothing has changed. Check your connection and try again.") {
            service.join(code, if (preview.bringsData) JoinMode.MERGE else JoinMode.MOVE_EMPTY)
            _state.update { it.copy(joined = true) }
        }
    }

    fun cancel() = _state.update { if (it.busy) it else it.copy(preview = null, error = null) }

    private fun work(failure: String, block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val error = try {
                block()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                householdError(e, failure)
            }
            _state.update { it.copy(busy = false, error = error) }
        }
    }
}

data class RemovedUi(val householdName: String = "", val busy: Boolean = false, val error: String? = null)

class RemovedViewModel(private val session: AccountSession, private val service: HouseholdService = HouseholdService(session)) : ViewModel() {
    private val _state = MutableStateFlow(RemovedUi())
    val state: StateFlow<RemovedUi> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val name = session.db.householdDao().getAll().firstOrNull()?.name.orEmpty()
            _state.update { it.copy(householdName = name) }
        }
    }

    fun startOwn() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val error = try {
                service.startOwn()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                householdError(e, "Couldn't do that. Nothing has changed. Check your connection and try again.")
            }
            _state.update { it.copy(busy = false, error = error) }
        }
    }
}
