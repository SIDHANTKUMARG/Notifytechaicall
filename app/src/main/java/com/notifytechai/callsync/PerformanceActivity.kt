package com.notifytechai.callsync

import android.app.DatePickerDialog
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/** Bearer-scoped aggregate data only. No employee ID is accepted from the UI. */
class PerformanceActivity : AppCompatActivity() {
    private lateinit var body: LinearLayout
    private lateinit var results: LinearLayout
    private lateinit var status: TextView
    private lateinit var startButton: Button
    private lateinit var endButton: Button
    private var start = LocalDate.now(ZoneId.of("Asia/Kolkata"))
    private var end = start
    private var requestNumber = 0
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun text(parent: LinearLayout, value: String, size: Float = 15f, bold: Boolean = false): TextView {
        val t = TextView(this).apply {
            this.text = value; textSize = size; setTextColor(Color.rgb(35,65,47))
            if (bold) setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0,dp(9),0,dp(9))
        }
        parent.addView(t); return t
    }
    private fun button(parent: LinearLayout, label: String, action: () -> Unit): Button {
        val b=Button(this).apply { text=label; setOnClickListener { action() } }
        parent.addView(b,ViewGroup.LayoutParams(-1,-2));return b
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val scroll=ScrollView(this).apply { fitsSystemWindows=true;setBackgroundColor(Color.rgb(245,247,240)) }
        body=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(24),dp(20),dp(24),dp(28)) }
        scroll.addView(body);setContentView(scroll)
        button(body,"← Back to sharing") { finish() }
        text(body,"My performance",27f,true)
        text(body,"Your report only · India Standard Time. Targets use server-synced calls, not pending uploads. Historical pre-update records may include all SIMs.",12f)
        button(body,"Today") { start=LocalDate.now(ZoneId.of("Asia/Kolkata"));end=start;load() }
        button(body,"Yesterday") { start=LocalDate.now(ZoneId.of("Asia/Kolkata")).minusDays(1);end=start;load() }
        button(body,"Last 7 days") { end=LocalDate.now(ZoneId.of("Asia/Kolkata"));start=end.minusDays(6);load() }
        startButton=button(body,"Start: $start") { pick(true) }
        endButton=button(body,"End: $end") { pick(false) }
        button(body,"Refresh report") { load() }
        status=text(body,"Loading…",12f)
        results=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        body.addView(results);load()
    }
    private fun pick(first: Boolean) {
        val d=if(first) start else end
        DatePickerDialog(this,{_,year,month,day ->
            val chosen=LocalDate.of(year,month+1,day)
            if(first) start=chosen else end=chosen
            load()
        },d.year,d.monthValue-1,d.dayOfMonth).show()
    }
    private fun duration(seconds: Long): String = "${seconds/3600}h ${(seconds%3600)/60}m ${seconds%60}s"
    private fun load() {
        startButton.text="Start: $start";endButton.text="End: $end"
        if(end<start || java.time.temporal.ChronoUnit.DAYS.between(start,end)>365) { status.text="Choose a valid inclusive range of up to 366 days.";results.removeAllViews();return }
        val s=Settings(this)
        if(!s.enrolled) { finish();return }
        val n=++requestNumber;val range="$start|$end";val path="/api/device/performance?start=$start&end=$end"
        results.removeAllViews();status.text="Loading server report…"
        lifecycleScope.launch {
            try {
                val report=withContext(Dispatchers.IO) { Api.get(s.url,path,s.token) }
                if(n!=requestNumber)return@launch
                s.prefs.edit().putString("performance",JSONObject().put("range",range).put("data",report).toString()).apply()
                showReport(report,false)
            } catch(e: Exception) {
                if(n!=requestNumber)return@launch
                val cached=runCatching { JSONObject(s.prefs.getString("performance", "")!!) }.getOrNull()
                if(cached?.optString("range")==range) showReport(cached.getJSONObject("data"),true)
                else { results.removeAllViews();status.text="Could not load report. Check connectivity and server access. No data shown. ${if(e is ApiError) e.message else ""}" }
            }
        }
    }
    private fun showReport(r: JSONObject, cached: Boolean) {
        status.text=(if(cached) "OFFLINE / STALE COPY — " else "Server snapshot — ")+r.getString("server_time")+"\nLast successful upload: "+r.optString("last_sync","Not yet")+"\nPending local uploads are excluded. Refresh after syncing."
        results.removeAllViews();text(results,r.getString("employee_name"),20f,true)
        val m=r.getJSONObject("summary")
        text(results,"Total calls: ${m.getInt("total_calls")}\nOutgoing: ${m.getInt("outgoing")} · Incoming: ${m.getInt("incoming")}\nMissed: ${m.getInt("missed")} · Connected: ${m.getInt("connected")}\nDistinct numbers in period: ${m.getInt("unique_numbers")}\nTalk time: ${duration(m.getLong("talk_seconds"))}\nAverage talk time: ${duration(kotlin.math.round(m.getDouble("average_talk_seconds")).toLong())}",16f)
        text(results,"Day-wise targets",21f,true)
        text(results,"Daily unique numbers include all shared call types. Zero targets mean no goal. Weekly-off/leave dates must be marked by your administrator. Daily uniques are not added into a period distinct count.",12f)
        val days=r.getJSONArray("daily")
        for(i in 0 until days.length()) {
            val day=days.getJSONObject(i);text(results,day.getString("date"),18f,true)
            when {
                day.getBoolean("day_off") -> text(results,"Day off / leave — not a missed target")
                !day.getBoolean("target_assigned") -> text(results,"No target assigned")
                else -> {
                    val progress=day.getJSONObject("progress")
                    for((key,label) in listOf("outgoing" to "Outgoing calls","unique_numbers" to "Unique numbers","talk_seconds" to "Talk time")) {
                        val v=progress.getJSONObject(key)
                        if(v.isNull("target")) { text(results,"$label: no goal set",13f);continue }
                        val actual=v.getLong("actual");val goal=v.getLong("target");val remaining=v.getLong("remaining")
                        fun show(n: Long)=if(key=="talk_seconds")duration(n) else n.toString()
                        text(results,"$label: ${show(actual)} / ${show(goal)}\nRemaining: ${show(remaining)}",14f)
                        results.addView(ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply { max=100;this.progress=v.getDouble("percent").toInt().coerceIn(0,100) })
                    }
                }
            }
            val actual=day.getJSONObject("actual")
            text(results,"Actual: ${actual.getInt("outgoing")} outgoing · ${actual.getInt("unique_numbers")} unique · ${duration(actual.getLong("talk_seconds"))}",12f)
        }
    }
}
