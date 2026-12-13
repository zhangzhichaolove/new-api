package peak.chao.newapi

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import peak.chao.newapi.data.*
import peak.chao.newapi.ui.AppRoot
import peak.chao.newapi.ui.theme.NewApiTheme

class MainActivity : ComponentActivity() {
    private val app by viewModels<ConsoleModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { NewApiTheme { AppRoot(app) } }
    }
}

class ConsoleModel(application: Application) : AndroidViewModel(application) {
    private val store = SessionStore(application)
    var api by mutableStateOf<Gateway?>(null)
        private set
    var site by mutableStateOf<Site?>(null)
        private set
    var account by mutableStateOf<Account?>(null)
        private set
    var editing by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var verifying by mutableStateOf(false)
        private set
    var error by mutableStateOf<Throwable?>(null)
        private set
    var tested by mutableStateOf<String?>(null)
        private set
    var signedOutOffline by mutableStateOf(false)
        private set
    val chat = Conversation()

    init {
        val saved = store.address?.let { Server.parse(it, BuildConfig.DEBUG) }
        if (saved == null) editing = true else {
            api = client(saved)
            reconnect()
        }
    }

    private fun client(server: Server): Gateway {
        lateinit var next: Gateway
        next = Gateway(server, { store.save(server, it) }) {
            viewModelScope.launch {
                if (api === next) {
                    reset(server)
                    error = ApiError(Problem.EXPIRED)
                }
            }
        }
        return next
    }

    private fun reset(server: Server) {
        api?.close()
        account = null
        verifying = false
        chat.clear()
        api = client(server)
        tested = null
        error = null
        signedOutOffline = false
    }

    private fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        signedOutOffline = false
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e }
            finally { busy = false }
        }
    }

    fun reconnect() = runAction {
        val active = api ?: return@runAction
        val metadata = active.status()
        restoreSession(active)
        site = metadata
    }

    private suspend fun restoreSession(active: Gateway) {
        val saved = withContext(Dispatchers.IO) { store.load(active.server) }
        if (saved != null) {
            try { account = active.restore(saved) }
            catch (e: ApiError) {
                if (e.problem != Problem.EXPIRED && e.problem != Problem.PERMISSION) throw e
                withContext(Dispatchers.IO) { store.save(active.server, null) }
                error = ApiError(Problem.EXPIRED)
            }
        }
    }

    fun edit(value: Boolean) {
        if (busy) return
        tested = null
        error = null
        verifying = false
        api?.cancelChallenge()
        editing = value
        if (!value && site == null && api != null) reconnect()
    }

    fun changed() { tested = null; error = null }

    fun connect(server: Server, save: Boolean) = runAction {
        tested = null
        // Probe anonymously. An untrusted candidate never receives the current session.
        val metadata = Gateway(server).use { it.status() }
        if (!save) {
            tested = metadata.name
            return@runAction
        }
        if (api?.server?.address != server.address) {
            val previous = api
            val revoked = previous == null || revoke(previous)
            try {
                withContext(Dispatchers.IO) { store.select(server) }
            } catch (e: ApiError) {
                if (previous != null) reset(previous.server)
                throw e
            }
            reset(server)
            signedOutOffline = !revoked
        } else if (site == null) {
            restoreSession(requireNotNull(api))
        }
        site = metadata
        editing = false
    }

    fun signIn(name: String, password: String, pat: Boolean) = runAction {
        val active = api ?: return@runAction
        try {
            account = when {
                verifying -> active.verify(password)
                pat -> active.personalLogin(password.trim())
                else -> active.login(requireNotNull(site), name, password)
            }
            verifying = account == null
        } catch (e: ApiError) {
            if (e.problem == Problem.EXPIRED) {
                active.cancelChallenge()
                verifying = false
                throw ApiError(Problem.LOGIN)
            }
            throw e
        }
    }

    private suspend fun revoke(active: Gateway): Boolean = try {
        withTimeoutOrNull(5000) {
            val saved = if (account == null) withContext(Dispatchers.IO) { store.load(active.server) } else null
            active.logout(saved)
            true
        } == true
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        false
    }

    fun logout() = runAction {
        val active = api ?: return@runAction
        val revoked = revoke(active)
        active.close()
        try { withContext(Dispatchers.IO) { store.save(active.server, null) } }
        finally { reset(active.server); signedOutOffline = !revoked }
    }

    suspend fun refreshSettings(active: Gateway) {
        val metadata = active.status()
        val user = active.account()
        if (api === active && user.id == account?.id) {
            site = metadata
            account = user
        }
    }

    fun updateAccount(active: Gateway, user: Account) {
        if (active === api && user.id == account?.id) account = user
    }

    fun send(text: String) {
        val active = api ?: return
        val selected = chat.model
        if (chat.sending || selected.isBlank() || text.isBlank()) return
        chat.draft = ""
        chat.error = null
        chat.messages.add(Message("user", text))
        val history = chat.messages.toList()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val reply = active.chat(selected, history)
                ensureActive()
                chat.messages.add(Message("assistant", reply, selected))
            } catch (e: Exception) {
                if (active === api && chat.messages.lastOrNull() === history.last()) {
                    chat.messages.removeAt(chat.messages.lastIndex)
                    chat.draft = text
                    if (e !is CancellationException) chat.error = e
                }
            } finally { if (chat.job === coroutineContext.job) chat.job = null }
        }
        chat.job = job
        job.start()
    }

    override fun onCleared() { api?.close() }
}

class Conversation {
    var model by mutableStateOf("")
    var draft by mutableStateOf("")
    var job by mutableStateOf<Job?>(null)
    val sending get() = job != null
    var error by mutableStateOf<Throwable?>(null)
    val messages = mutableStateListOf<Message>()
    fun clear() {
        job?.cancel()
        job = null
        model = ""
        draft = ""
        error = null
        messages.clear()
    }
}
