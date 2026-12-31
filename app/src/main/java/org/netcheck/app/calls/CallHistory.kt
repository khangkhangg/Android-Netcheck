package org.netcheck.app.calls

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.netcheck.app.core.CallAction
import org.netcheck.app.core.CallRecord

internal class CallHistory(context: Context) : SQLiteOpenHelper(context, "calls.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) = db.execSQL(
        "CREATE TABLE calls(id INTEGER PRIMARY KEY, time INTEGER NOT NULL, number TEXT NOT NULL, " +
            "country TEXT NOT NULL, place TEXT NOT NULL, action TEXT NOT NULL, note TEXT)")

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun add(time: Long, number: String, country: String, place: String, verdict: Verdict): Long =
        writableDatabase.insertOrThrow("calls", null, ContentValues().apply {
            put("time", time)
            put("number", number)
            put("country", country)
            put("place", place)
            put("action", verdict.action.name)
            put("note", verdict.note)
        })

    fun setNote(id: Long, note: String) {
        writableDatabase.update("calls", ContentValues().apply { put("note", note) }, "id = ?", arrayOf(id.toString()))
    }

    fun prune(before: Long) {
        writableDatabase.delete("calls", "time < ?", arrayOf(before.toString()))
    }

    fun clear() {
        writableDatabase.delete("calls", null, null)
    }

    fun all(): List<CallRecord> = readableDatabase.rawQuery(
        "SELECT id, time, number, country, place, action, note FROM calls ORDER BY time DESC", null,
    ).use { row ->
        buildList {
            while (row.moveToNext()) add(CallRecord(
                id = row.getLong(0), time = row.getLong(1), number = row.getString(2), country = row.getString(3),
                place = row.getString(4), action = CallAction.valueOf(row.getString(5)), note = row.getString(6),
            ))
        }
    }
}
