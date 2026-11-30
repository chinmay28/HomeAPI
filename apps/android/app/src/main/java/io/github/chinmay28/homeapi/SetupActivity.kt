package io.github.chinmay28.homeapi

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.chinmay28.homeapi.core.AppMode
import io.github.chinmay28.homeapi.core.DiscoveryProtocol
import io.github.chinmay28.homeapi.core.ModeSwitch
import kotlin.concurrent.thread

/**
 * The first screen: is HomeAPI on another machine, or on this phone?
 *
 * Only the choice is made here: a server's own web GUI comes next, or the
 * app's native HomeAPI. The developer badge sits at the bottom, as it does in
 * the GUI's header, and throws itself up full screen when tapped.
 *
 * Opened with [askForServer] it is the address screen of a switch from the
 * phone to a server that has no address yet: only an address it accepts
 * switches the app, and Back leaves the phone mode exactly as it was.
 */
class SetupActivity : AppCompatActivity() {
    companion object {
        private const val EXTRA_ASK_SERVER = "ask_server"

        /** The address screen for a switch to a server that has none set yet. */
        fun askForServer(context: Context): Intent =
            Intent(context, SetupActivity::class.java).putExtra(EXTRA_ASK_SERVER, true)
    }

    private var mode: AppMode? = null

    private lateinit var remote: MaterialCardView
    private lateinit var phone: MaterialCardView
    private lateinit var remoteFields: View
    private lateinit var addressLayout: TextInputLayout
    private lateinit var address: TextInputEditText
    private lateinit var found: LinearLayout
    private lateinit var find: MaterialButton
    private lateinit var go: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        remote = findViewById(R.id.card_remote)
        phone = findViewById(R.id.card_phone)
        remoteFields = findViewById(R.id.remote_fields)
        addressLayout = findViewById(R.id.address_layout)
        address = findViewById(R.id.address)
        found = findViewById(R.id.found)
        find = findViewById(R.id.find)
        go = findViewById(R.id.go)
        findViewById<android.widget.TextView>(R.id.version).text =
            getString(R.string.setup_version, BuildConfig.VERSION_NAME)
        DevBadge.circle(findViewById(R.id.dev_badge))
        findViewById<View>(R.id.dev).setOnClickListener { DevBadge.flash(this) }

        val store = ConfigStore(this)
        val existing = store.load()
        address.setText(existing.serverAddress)

        val askingForServer = intent.getBooleanExtra(EXTRA_ASK_SERVER, false)
        if (askingForServer) {
            // The phone is already the other mode; this is only "which server".
            phone.visibility = View.GONE
            findViewById<android.widget.TextView>(R.id.intro).setText(R.string.setup_intro_server)
        }

        remote.setOnClickListener { choose(AppMode.REMOTE) }
        phone.setOnClickListener { choose(AppMode.ON_PHONE) }
        address.doAfterTextChanged { addressLayout.error = null; refresh() }
        find.setOnClickListener { discover() }
        go.setOnClickListener {
            val m = mode ?: return@setOnClickListener
            val c = if (m == AppMode.REMOTE) {
                ModeSwitch.withAddress(store.load(), address.text.toString()).getOrElse {
                    addressLayout.error = it.message
                    return@setOnClickListener
                }
            } else {
                store.load().copy(mode = AppMode.ON_PHONE)
            }
            ModeShortcuts.apply(this, c)
        }
        choose(if (askingForServer) AppMode.REMOTE else existing.mode)
    }

    private fun choose(m: AppMode?) {
        mode = m
        remote.isChecked = m == AppMode.REMOTE
        phone.isChecked = m == AppMode.ON_PHONE
        remoteFields.visibility = if (m == AppMode.REMOTE) View.VISIBLE else View.GONE
        refresh()
    }

    private fun refresh() {
        go.isEnabled = when (mode) {
            AppMode.REMOTE -> !address.text.isNullOrBlank()
            AppMode.ON_PHONE -> true
            null -> false
        }
    }

    private fun discover() {
        find.isEnabled = false
        find.setText(R.string.setup_finding)
        found.removeAllViews()
        thread(name = "homeapi-discovery") {
            val servers = LanDiscovery.find(this)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                find.isEnabled = true
                find.setText(R.string.setup_find)
                showFound(servers)
            }
        }
    }

    private fun showFound(servers: List<DiscoveryProtocol.Found>) {
        found.removeAllViews()
        if (servers.isEmpty()) {
            found.addView(android.widget.TextView(this).apply {
                setText(R.string.setup_found_none)
                setTextColor(getColor(R.color.homeapi_muted))
            })
            return
        }
        for (s in servers) {
            found.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.setup_found_item, s.name, s.origin.toString())
                isAllCaps = false
                setOnClickListener { address.setText(s.origin.toString()) }
            })
        }
    }
}
