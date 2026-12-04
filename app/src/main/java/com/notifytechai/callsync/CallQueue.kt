package com.notifytechai.callsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.provider.CallLog
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Durable, app-private outbox; never mark sent before the server acknowledges the entire batch. */
class CallQueue(context: Context) : SQLiteOpenHelper(context, "call_outbox.db", null, 1), java.io.Closeable {
    // SQLiteOpenHelper only implements AutoCloseable on newer Android releases.
    // An explicit Closeable contract keeps Kotlin use{} safe on Android 8/9 too.
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE outbox (id TEXT PRIMARY KEY, payload TEXT NOT NULL, sent INTEGER NOT NULL DEFAULT 0, date INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    fun clear() { writableDatabase.delete("outbox", null, null) }
    fun count(): Long = android.database.DatabaseUtils.longForQuery(readableDatabase, "SELECT COUNT(*) FROM outbox WHERE sent=0", null)
    fun capture(context: Context, s: Settings) {
        check(s.active && SimAccounts.verified(context, s)) { "SIM configuration cannot be verified" }
        val accounts = s.selectedAccounts
        val from = maxOf(s.since, s.prefs.getLong("scan", s.since) - 48L * 3600_000L)
        val columns = arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.DURATION,
            CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.PHONE_ACCOUNT_ID, CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME)
        val selection = accounts.joinToString(" OR ") { "(${CallLog.Calls.PHONE_ACCOUNT_ID}=? AND ${CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME} IN (?,?))" }
        val args = mutableListOf(from.toString())
        accounts.forEach {
            args.add(it.id); args.add(it.component)
            args.add(android.content.ComponentName.unflattenFromString(it.component)!!.flattenToShortString())
        }
        var latest = from
        val db = writableDatabase
        db.beginTransaction()
        try {
            context.contentResolver.query(CallLog.Calls.CONTENT_URI, columns,
                "${CallLog.Calls.DATE} >= ? AND ($selection)", args.toTypedArray(), "${CallLog.Calls.DATE} ASC")?.use { cursor ->
                while (cursor.moveToNext()) {
                    // Defense in depth after provider filtering: validate exact account + canonical component.
                    val accountId = cursor.getString(5).orEmpty()
                    val component = SimAccounts.component(cursor.getString(6).orEmpty()) ?: continue
                    if (!SharingRules.allows(accountId, component, accounts.map { it.id to it.component }.toSet())) continue
                    val date = cursor.getLong(4)
                    val id = "${cursor.getString(0)}:$date"
                    val type = when (cursor.getInt(3)) {
                        CallLog.Calls.INCOMING_TYPE -> "INCOMING"
                        CallLog.Calls.OUTGOING_TYPE -> "OUTGOING"
                        CallLog.Calls.MISSED_TYPE -> "MISSED"
                        CallLog.Calls.REJECTED_TYPE -> "REJECTED"
                        CallLog.Calls.BLOCKED_TYPE -> "BLOCKED"
                        CallLog.Calls.VOICEMAIL_TYPE -> "VOICEMAIL"
                        CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> "ANSWERED_EXTERNALLY"
                        else -> "UNKNOWN"
                    }
                    val payload = JSONObject().put("external_id", id)
                        .put("number", cursor.getString(1).orEmpty()).put("duration", cursor.getLong(2))
                        .put("type", type).put("started_at", Instant.ofEpochMilli(date).toString())
                        .put("sim_account", accountId).put("sim_component", component)
                    db.insertWithOnConflict("outbox", null, ContentValues().apply {
                        put("id", id); put("payload", payload.toString()); put("date", date)
                    }, SQLiteDatabase.CONFLICT_IGNORE)
                    // If the provider finalizes a not-yet-uploaded entry later, refresh its payload.
                    db.update("outbox", ContentValues().apply { put("payload", payload.toString()) }, "id=? AND sent=0", arrayOf(id))
                    latest = maxOf(latest, date)
                }
            } ?: throw IllegalStateException("Call log provider unavailable; will retry")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        // Crash before this checkpoint only causes a safe duplicate local scan.
        s.prefs.edit().putLong("scan", latest).commit()
        db.delete("outbox", "sent=1 AND date<?", arrayOf((System.currentTimeMillis()-30L*86400_000L).toString()))
    }
    fun batch(): Pair<List<String>, JSONArray> {
        val ids = mutableListOf<String>(); val calls = JSONArray()
        readableDatabase.rawQuery("SELECT id,payload FROM outbox WHERE sent=0 ORDER BY date LIMIT 200", null).use { cursor ->
            while (cursor.moveToNext()) { ids.add(cursor.getString(0)); calls.put(JSONObject(cursor.getString(1))) }
        }
        return ids to calls
    }
    fun acknowledge(ids: List<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (id in ids) db.execSQL("UPDATE outbox SET sent=1,payload='{}' WHERE id=?", arrayOf(id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
}
