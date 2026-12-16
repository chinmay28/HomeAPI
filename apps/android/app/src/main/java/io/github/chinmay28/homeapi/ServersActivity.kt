package io.github.chinmay28.homeapi

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.chinmay28.homeapi.core.AppMode
import io.github.chinmay28.homeapi.core.ServerList
import kotlin.concurrent.thread

/**
 * "Connect to a server": the servers the app can open, in the order failover
 * tries them. Add, edit, remove, move up or down, and pick the one to use now.
 * Every rule (addresses, duplicates, the last server, which stays in use) is
 * core's [ServerList]; this screen shows it and saves what it returns. The
 * main screen takes the change up when it comes back.
 */
class ServersActivity : AppCompatActivity() {
    private lateinit var store: ConfigStore
    private lateinit var rows: LinearLayout
    private lateinit var empty: View

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_servers)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val appBar = findViewById<View>(R.id.app_bar)
        val scroll = findViewById<View>(R.id.scroll)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            appBar.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        store = ConfigStore(this)
        rows = findViewById(R.id.servers)
        empty = findViewById(R.id.servers_empty)
        findViewById<View>(R.id.add).setOnClickListener { editDialog(null) }
        findViewById<View>(R.id.find).setOnClickListener { discover(it as MaterialButton) }
        findViewById<View>(R.id.history).setOnClickListener {
            startActivity(Intent(this, FailoverHistoryActivity::class.java))
        }
        show()
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_ADD, false) && store.load().servers.isEmpty()) {
            editDialog(null)
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun servers(): ServerList = store.load().servers
    private fun inServerMode(): Boolean = store.load().mode == AppMode.REMOTE

    private fun save(next: ServerList) {
        val before = servers()
        store.saveServers(next)
        if (before.active?.origin != next.active?.origin) EntryWidgetProvider.refreshAll(this)
        // A second server is when failover becomes possible: the moment to ask.
        if (before.size < 2 && next.size >= 2) FailoverNotice.askIfNeeded(this, askNotifications)
        show()
    }

    private fun show() {
        val list = servers()
        rows.removeAllViews()
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        list.entries.forEachIndexed { i, e ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                isClickable = true
                isFocusable = true
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener { actions(i) }
            }
            val inUse = i == list.activeIndex
            row.addView(TextView(this).apply {
                val title = getString(R.string.servers_entry, i + 1, e.label)
                text = if (inUse) "$title · ${getString(R.string.servers_in_use)}" else title
                setTextColor(getColor(if (inUse) R.color.homeapi_accent else R.color.homeapi_text))
                textSize = 16f
                typeface = android.graphics.Typeface.MONOSPACE
                if (inUse) setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            row.addView(TextView(this).apply {
                text = e.origin.toString()
                setTextColor(getColor(R.color.homeapi_muted))
                textSize = 13f
            })
            rows.addView(row)
        }
    }

    /** What can be done with one entry. */
    private fun actions(i: Int) {
        val list = servers()
        val e = list.entries.getOrNull(i) ?: return
        val choices = buildList {
            if (i != list.activeIndex) add(R.string.servers_use)
            add(R.string.servers_edit)
            if (i > 0) add(R.string.servers_move_up)
            if (i < list.size - 1) add(R.string.servers_move_down)
            add(R.string.servers_remove)
        }
        AlertDialog.Builder(this)
            .setTitle(e.described)
            .setItems(choices.map { getString(it) }.toTypedArray()) { _, which ->
                when (choices[which]) {
                    R.string.servers_use -> use(i)
                    R.string.servers_edit -> editDialog(i)
                    R.string.servers_move_up -> save(servers().move(i, -1))
                    R.string.servers_move_down -> save(servers().move(i, +1))
                    R.string.servers_remove -> servers().remove(i, inServerMode()).fold(
                        onSuccess = { save(it) },
                        onFailure = { message(if (it is ServerList.LastServer) getString(R.string.servers_last) else it.message.orEmpty()) },
                    )
                }
            }
            .show()
    }

    /** A pick by the person: not a failover, and not journalled. Straight back to the page. */
    private fun use(i: Int) {
        save(servers().use(i))
        if (inServerMode()) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
        }
    }

    /** Add ([index] null) or edit an entry: its address and an optional name. */
    private fun editDialog(index: Int?) {
        val existing = index?.let { servers().entries.getOrNull(it) }
        val pad = dp(20)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
        }
        val addressLayout = TextInputLayout(this).apply { hint = getString(R.string.setup_address_hint) }
        val address = TextInputEditText(addressLayout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(existing?.origin?.toString().orEmpty())
        }
        addressLayout.addView(address)
        val nameLayout = TextInputLayout(this).apply { hint = getString(R.string.servers_name_hint) }
        val name = TextInputEditText(nameLayout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setText(existing?.name.orEmpty())
        }
        nameLayout.addView(name)
        box.addView(addressLayout)
        box.addView(nameLayout)

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (index == null) R.string.servers_add else R.string.servers_edit)
            .setView(box)
            .setPositiveButton(R.string.servers_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val list = servers()
                val typed = address.text.toString()
                val label = name.text.toString()
                val next = if (index == null) list.add(typed, label) else list.edit(index, typed, label)
                next.fold(
                    onSuccess = {
                        dialog.dismiss()
                        save(it)
                    },
                    onFailure = { addressLayout.error = it.message },
                )
            }
        }
        dialog.show()
    }

    private fun discover(button: MaterialButton) {
        button.isEnabled = false
        button.setText(R.string.setup_finding)
        thread(name = "homeapi-discovery") {
            val found = LanDiscovery.find(this)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                button.isEnabled = true
                button.setText(R.string.setup_find)
                if (found.isEmpty()) {
                    message(getString(R.string.setup_found_none))
                    return@runOnUiThread
                }
                AlertDialog.Builder(this)
                    .setTitle(R.string.servers_found_title)
                    .setItems(found.map { "${it.name}\n${it.origin}" }.toTypedArray()) { _, i ->
                        servers().add(found[i].origin.toString(), found[i].name).fold(
                            onSuccess = { save(it) },
                            onFailure = { message(it.message.orEmpty()) },
                        )
                    }
                    .show()
            }
        }
    }

    private fun message(text: String) {
        AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        /** Opened because the app needs a server: start with the add dialog. */
        const val EXTRA_ADD = "add"
    }
}
