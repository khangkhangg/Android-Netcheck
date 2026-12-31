package org.netcheck.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.netcheck.app.calls.CallChannel
import org.netcheck.app.calls.doNotCallDetails
import org.netcheck.app.calls.euFormDetails
import org.netcheck.app.calls.smsTo156
import org.netcheck.app.calls.smsTo33700
import org.netcheck.app.calls.smsTo7726
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.CallRecord
import org.netcheck.app.scan.AppReport
import org.netcheck.app.scan.loadAppReport
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Chips
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.theme.Net

private const val DO_NOT_CALL = "https://www.donotcall.gov/report.html"
private const val FORM_DE = "https://www.bundesnetzagentur.de/telefonwerbung-beschwerde.html"
private const val FORM_ES = "https://www.aepd.es/areas-de-actuacion/publicidad-no-deseada"
private const val GOOGLE_FORM =
    "https://docs.google.com/forms/d/e/1FAIpQLSermKk5xp5gBQf8p90439bQo1GUxsAkiyYPQll6xBPNh0eULw/viewform"

/** [onBlock] is null when the number is already blocked. */
@Composable
internal fun CallReportDialog(
    call: CallRecord, channels: List<CallChannel>, onBlock: (() -> Unit)?, onClose: () -> Unit,
) {
    val context = LocalContext.current
    val time = Instant.ofEpochMilli(call.time).atZone(ZoneId.systemDefault())
    var fraud by rememberSaveable { mutableStateOf(false) }
    ReportDialog("Report this number", onClose) {
        Heading("Block on this phone")
        if (onBlock == null) Note("Netcheck already blocks this number.")
        else {
            Note("A report does not block the number. This does, while call blocking is on.")
            NetButton("Block number", kind = Btn.DANGER, onClick = onBlock)
        }
        if (CallChannel.SMS_156 in channels) {
            val text = smsTo156(call.number, fraud, time)
            Heading("Text message to 156")
            Note("156 is Vietnam's official line for spam and fraud calls. A SIM from another country may not reach it.")
            Chips(listOf(false to "Spam", true to "Fraud"), fraud) { fraud = it }
            Text(text, color = Net.c.text, style = Net.body)
            Note(
                (if (fraud) "This means: suspected fraud call, with its time and date. " else "This means: spam call, with its time and date. ") +
                    "Your SMS app opens with this text. You can change it, and it goes out only when you press Send.",
            )
            NetButton("Open SMS app") {
                open(context, Intent(Intent.ACTION_SENDTO, "smsto:156".toUri()).putExtra("sms_body", text))
            }
        }
        if (CallChannel.SMS_33700 in channels) SmsReport(
            "33700", "33700 is the French service for unwanted calls and texts. Some phone companies may charge for this text.",
            smsTo33700(call.number),
        )
        if (CallChannel.SMS_7726 in channels) SmsReport(
            "7726", "7726 passes scam calls to your UK phone company. Some companies then ask for the number again.",
            smsTo7726(call.number),
        )
        if (CallChannel.FORM_DE in channels) FormReport(
            "German government form",
            "The Bundesnetzagentur takes complaints about sales calls you did not agree to. It asks for your name.",
            euFormDetails(call.number, 49, time), FORM_DE,
        )
        if (CallChannel.FORM_ES in channels) FormReport(
            "Spanish data protection agency",
            "The AEPD takes complaints about sales calls that go on after you told the company to stop. " +
                "Its page explains the steps and links to the form.",
            euFormDetails(call.number, 34, time), FORM_ES,
        )
        if (CallChannel.DO_NOT_CALL in channels) {
            FormReport(
                "US government form",
                "The form at donotcall.gov is for people with a US phone number, and it asks for that number.",
                doNotCallDetails(call.number, time), DO_NOT_CALL,
            )
        }
    }
}

@Composable
private fun SmsReport(to: String, about: String, text: String) {
    val context = LocalContext.current
    Heading("Text message to $to")
    Note(about)
    Text(text, color = Net.c.text, style = Net.body)
    Note("Your SMS app opens with this text, and it goes out only when you press Send.")
    NetButton("Open SMS app") {
        open(context, Intent(Intent.ACTION_SENDTO, "smsto:$to".toUri()).putExtra("sms_body", text))
    }
}

@Composable
private fun FormReport(title: String, about: String, text: String, url: String) {
    val context = LocalContext.current
    Heading(title)
    Note(about)
    Text(text, color = Net.c.text, style = Net.body)
    Note("Netcheck copies these details, so you can paste them into the form.")
    NetButton("Copy and open") {
        copy(context, text)
        open(context, Intent(Intent.ACTION_VIEW, url.toUri()))
    }
}

@Composable
internal fun AppReportDialog(app: AppInfo, onClose: () -> Unit) {
    val context = LocalContext.current
    var loading by remember(app.pkg) { mutableStateOf(true) }
    val report by produceState<AppReport?>(null, app.pkg) {
        value = withContext(Dispatchers.IO) { loadAppReport(context, app.pkg, app.name) }
        loading = false
    }
    ReportDialog("Report this app", onClose) {
        val r = report
        if (r == null) {
            Note(if (loading) "Reading the app file" else "The app file could not be read.")
            return@ReportDialog
        }
        Text(r.details, color = Net.c.text, style = Net.body)
        NetButton("Copy details") { copy(context, r.details) }
        Heading("Google malware form")
        Note("Google asks for your name and email address. Copy the details first, then paste them into the form.")
        NetButton("Open form") { open(context, Intent(Intent.ACTION_VIEW, GOOGLE_FORM.toUri())) }
        Heading("Stalkerware list on GitHub")
        Note("The issue is public and shows your GitHub account. GitHub gets this text when the page opens, before you submit it:")
        Text("${r.issueTitle}\n\n${r.issueBody}", color = Net.c.text, style = Net.body)
        NetButton("Open issue") { open(context, Intent(Intent.ACTION_VIEW, r.issueUrl.toUri())) }
    }
}

@Composable
private fun ReportDialog(title: String, onClose: () -> Unit, content: @Composable () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    confirmButton = { NetButton("Close", onClick = onClose) },
    title = { Text(title, style = Net.title) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) { content() }
    },
)

@Composable
private fun Heading(text: String) = Text(text, Modifier.semantics { heading() }, Net.c.accent, style = Net.label)

@Composable
private fun Note(text: String) = Text(text, color = Net.c.mute, style = Net.small)

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Report details", text))
    Toast.makeText(context, "Details copied", Toast.LENGTH_SHORT).show()
}

private fun open(context: Context, intent: Intent) = try {
    context.startActivity(intent)
} catch (_: ActivityNotFoundException) {
    Toast.makeText(context, "No app on this phone can open this.", Toast.LENGTH_LONG).show()
}
