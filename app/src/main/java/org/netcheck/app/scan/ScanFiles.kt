package org.netcheck.app.scan

import android.util.AtomicFile
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.Risk
import org.netcheck.app.core.RiskReason
import org.netcheck.app.core.ScanCheck
import org.netcheck.app.core.ScanReport

/** [trackers] is null when the tracker list was not loaded yet. */
internal class Analysis(val stamp: String, val sha256: List<String>, val trackers: List<String>?, val time: Long)

/** Only the identity and the scan result are filled in. Traffic and block state live in Store.apps. */
internal fun foundApp(pkg: String, uid: Int, name: String, system: Boolean, reasons: List<RiskReason>) = AppInfo(
    pkg = pkg, uid = uid, name = name, system = system, risk = Risk.HIGH, reasons = reasons,
    countries = emptyList(), trackers = emptyList(), sent = 0, received = 0, connections = 0, unencrypted = 0,
    blocked = false, kept = false, wifi = true, mobile = true, blockTrackers = false,
)

internal fun readJson(file: File): JSONObject? =
    try { JSONObject(String(AtomicFile(file).readFully())) } catch (_: Exception) { null }

internal fun writeJson(file: File, json: JSONObject) {
    val atomic = AtomicFile(file)
    val output = atomic.startWrite()
    try {
        output.write(json.toString().toByteArray())
        atomic.finishWrite(output)
    } catch (e: Exception) {
        atomic.failWrite(output)
        throw e
    }
}

internal fun cacheToJson(cache: Map<String, Analysis>) = JSONObject().apply {
    cache.forEach { (pkg, a) ->
        put(pkg, JSONObject().put("stamp", a.stamp).put("sha256", JSONArray(a.sha256)).put("time", a.time)
            .apply { a.trackers?.let { put("trackers", JSONArray(it)) } })
    }
}

internal fun cacheFromJson(json: JSONObject): Map<String, Analysis> = json.keys().asSequence().associateWith { pkg ->
    val a = json.getJSONObject(pkg)
    Analysis(a.getString("stamp"), a.getJSONArray("sha256").strings(), a.optJSONArray("trackers")?.strings(), a.getLong("time"))
}

internal fun reportToJson(report: ScanReport) = JSONObject()
    .put("time", report.time)
    .put("appsChecked", report.appsChecked)
    .put("checks", JSONArray(report.checks.map {
        JSONObject().put("kind", it.kind.name).put("title", it.title).put("matches", JSONArray(it.matches))
    }))
    .put("found", JSONArray(report.found.map { app ->
        JSONObject().put("pkg", app.pkg).put("uid", app.uid).put("name", app.name).put("system", app.system)
            .put("reasons", JSONArray(app.reasons.map {
                JSONObject().put("kind", it.kind.name).put("title", it.title).put("detail", it.detail)
            }))
    }))

internal fun reportFromJson(json: JSONObject) = ScanReport(
    time = json.getLong("time"),
    appsChecked = json.getInt("appsChecked"),
    checks = json.getJSONArray("checks").objects().map {
        ScanCheck(RiskReason.Kind.valueOf(it.getString("kind")), it.getString("title"), it.getJSONArray("matches").strings())
    },
    found = json.getJSONArray("found").objects().map { app ->
        foundApp(app.getString("pkg"), app.getInt("uid"), app.getString("name"), app.getBoolean("system"),
            app.getJSONArray("reasons").objects().map {
                RiskReason(RiskReason.Kind.valueOf(it.getString("kind")), it.getString("title"), it.getString("detail"))
            })
    },
)

private fun JSONArray.strings() = List(length()) { getString(it) }
private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
