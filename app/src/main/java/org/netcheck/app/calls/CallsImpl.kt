package org.netcheck.app.calls

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import com.google.i18n.phonenumbers.ShortNumberInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.netcheck.app.core.CallAction
import org.netcheck.app.core.CallRecord
import org.netcheck.app.core.Calls
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind
import org.netcheck.app.lists.SPAM

private const val CHANNEL = "calls"
private const val HOUR = 60 * 60 * 1000L
private const val DAY = 24 * HOUR

private const val SHORT_RING_MS = 5000

private class LastCall(
    val id: Long, val time: Long, val caller: Caller, val verdict: Verdict, val failedVerification: Boolean,
)

class CallsImpl : Calls {
    override val history = MutableStateFlow<List<CallRecord>>(emptyList())
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val rules = MutableStateFlow<List<Rule>?>(null)
    private val historyLock = Mutex()
    @Volatile private var lastCall: LastCall? = null
    private lateinit var context: Context
    private lateinit var database: CallHistory

    override fun start(context: Context) {
        this.context = context.applicationContext
        database = CallHistory(this.context)
        this.context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Incoming calls", NotificationManager.IMPORTANCE_HIGH))
        scope.launch {
            Graph.store.rules.collect { all ->
                rules.value = all.filter { it.kind == RuleKind.NUMBER || it.kind == RuleKind.CALL_COUNTRY }
            }
        }
        scope.launch { Graph.settings.state.map { it.keepDays }.distinctUntilChanged().collect { changeHistory { } } }
    }

    override fun hasRole(context: Context) =
        context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_SCREENING)

    override fun requestRole(context: Context): Intent =
        context.getSystemService(RoleManager::class.java).createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)

    override suspend fun blockNumber(e164: String) {
        Graph.settings.update { it.copy(notSpam = it.notSpam - e164) }
        val rule = numberRule(e164)
        if (rule == null) Graph.store.addRule(RuleKind.NUMBER, e164, e164) else Graph.store.setRuleEnabled(rule.id, true)
    }

    override suspend fun markNotSpam(e164: String) {
        Graph.settings.update { it.copy(notSpam = it.notSpam + e164) }
        numberRule(e164)?.let { Graph.store.deleteRule(it.id) }
    }

    override suspend fun clearHistory() = changeHistory { it.clear() }

    private suspend fun numberRule(e164: String) =
        Graph.store.rules.first().find { it.kind == RuleKind.NUMBER && it.value == e164 }

    /** Null means that the rules did not load in time. */
    internal suspend fun check(raw: String): Pair<Caller, Verdict>? {
        withTimeoutOrNull(2000) {
            rules.filterNotNull().first()
            Graph.lists.sources.first { all -> all.any { it.id == SPAM && it.entries > 0 } }
        }
        val rules = rules.value ?: return null
        val prefs = Graph.settings.state.value
        val phone = context.getSystemService(TelephonyManager::class.java)
        val home = homeCountry()
        val caller = parseCaller(raw, home)
        val spam = caller.e164?.let(Graph.lists::spam)
        val hourAgo = System.currentTimeMillis() - HOUR
        val recent = history.value.count { it.number == caller.e164 && it.time >= hourAgo }
        return caller to decide(caller, prefs, rules, spam, home, isEmergency(phone, raw, home), recent)
    }

    private fun homeCountry(): String? {
        val phone = context.getSystemService(TelephonyManager::class.java)
        return listOf(Graph.settings.state.value.homeCountry, phone.simCountryIso, phone.networkCountryIso)
            .firstOrNull { !it.isNullOrEmpty() }?.uppercase()
    }

    internal fun isAbroad(caller: Caller): Boolean {
        val home = homeCountry()
        return home != null && caller.country != UNKNOWN_COUNTRY && caller.country != home
    }

    /** Warns when the last call was a short ring from abroad that nobody answered or declined. */
    internal suspend fun missed(number: String?) {
        val call = lastCall ?: return
        val rang = System.currentTimeMillis() - call.time
        if (parseCaller(number.orEmpty(), homeCountry()).e164 != call.caller.e164) return
        if (rang > SHORT_RING_MS || call.verdict.action == CallAction.BLOCKED || !isAbroad(call.caller)) return
        val note = listOfNotNull(call.verdict.note, SHORT_RING).joinToString(". ")
        changeHistory { it.setNote(call.id, note) }
        notify(call.caller, call.verdict.copy(note = note), call.failedVerification)
    }

    private fun isEmergency(phone: TelephonyManager, raw: String, home: String?) = try {
        phone.isEmergencyNumber(raw)
    } catch (_: RuntimeException) { // the phone service is not running
        home != null && ShortNumberInfo.getInstance().isEmergencyNumber(raw, home)
    }

    internal suspend fun record(caller: Caller, verdict: Verdict, failedVerification: Boolean) {
        val time = System.currentTimeMillis()
        changeHistory {
            val id = it.add(time, caller.e164 ?: caller.display, caller.country, caller.place, verdict)
            lastCall = LastCall(id, time, caller, verdict, failedVerification)
        }
    }

    private suspend fun changeHistory(change: (CallHistory) -> Unit) = withContext(Dispatchers.IO) {
        historyLock.withLock {
            change(database)
            database.prune(System.currentTimeMillis() - Graph.settings.state.value.keepDays * DAY)
            history.value = database.all()
        }
    }

    internal fun notify(caller: Caller, verdict: Verdict, failedVerification: Boolean) {
        val e164 = caller.e164 ?: return
        val spam = verdict.action == CallAction.SPAM
        val country = if (caller.country == UNKNOWN_COUNTRY) "Country unknown" else Graph.lists.countryName(caller.country)
        val where = listOf(country, caller.place).filter { it.isNotEmpty() }.joinToString()
        val warning = listOfNotNull(
            verdict.note?.let { "$it." },
            "The network could not confirm this number.".takeIf { failedVerification },
            "The number shown can be faked, so the real caller may be somewhere else.".takeIf { spam || failedVerification },
        ).joinToString(" ")
        val text = listOf(where, warning).filter { it.isNotEmpty() }.joinToString("\n")
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle(if (spam) "Likely spam ${caller.display}" else caller.display)
            .setContentText(listOfNotNull(verdict.note, where).joinToString(", "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(0, "Block number", action(CallActionReceiver.BLOCK, e164))
            .apply { if (spam) addAction(0, "Not spam", action(CallActionReceiver.NOT_SPAM, e164)) }
            .build()
        context.getSystemService(NotificationManager::class.java).notify(e164, CallActionReceiver.NOTIFICATION, notification)
    }

    private fun action(name: String, e164: String) = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, CallActionReceiver::class.java).setAction(name).setData(Uri.fromParts("tel", e164, null)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
