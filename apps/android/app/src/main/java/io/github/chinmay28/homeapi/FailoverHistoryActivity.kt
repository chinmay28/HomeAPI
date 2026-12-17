package io.github.chinmay28.homeapi

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import io.github.chinmay28.homeapi.core.FailoverEvent
import io.github.chinmay28.homeapi.core.FailoverJournal
import java.text.DateFormat
import java.util.Date

/**
 * The failover journal: the last [FailoverJournal.CAPACITY] automatic
 * switches, newest first, with when, from where, to where and why. Times are
 * shown in the phone's own locale and zone. Clear empties it.
 */
class FailoverHistoryActivity : AppCompatActivity() {
    private lateinit var store: ConfigStore
    private lateinit var events: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_failover_history)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val appBar = findViewById<View>(R.id.app_bar)
        val scroll = findViewById<View>(R.id.scroll)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            appBar.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        store = ConfigStore(this)
        events = findViewById(R.id.events)
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.failover_history, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.clear) {
            store.saveJournal(FailoverJournal())
            show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun show() {
        events.removeAllViews()
        val journal = store.journal()
        if (journal.events.isEmpty()) {
            events.addView(text(getString(R.string.failover_history_empty), R.color.homeapi_muted, 14f))
            return
        }
        val format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        for (e in journal.events) {
            val what = when (e.kind) {
                FailoverEvent.Kind.FAILOVER -> getString(R.string.failover_history_switched, e.from, e.to.orEmpty())
                FailoverEvent.Kind.NONE_REACHABLE -> getString(R.string.failover_history_none, e.from)
            }
            events.addView(text(format.format(Date(e.atMs)), R.color.homeapi_muted, 12f).apply { setPadding(0, dp(12), 0, 0) })
            events.addView(text(what, R.color.homeapi_text, 15f))
            events.addView(text(getString(R.string.failover_history_reason, e.reason), R.color.homeapi_muted, 13f))
        }
    }

    private fun text(s: String, color: Int, size: Float) = TextView(this).apply {
        text = s
        setTextColor(getColor(color))
        textSize = size
        setTextIsSelectable(true)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
