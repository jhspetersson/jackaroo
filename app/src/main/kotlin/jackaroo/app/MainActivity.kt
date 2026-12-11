package jackaroo.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.util.Linkify
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var devSwitch: Switch
    private lateinit var humans: RadioGroup
    private lateinit var portField: EditText
    private lateinit var startBtn: Button
    private lateinit var openBtn: Button
    private lateinit var info: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        fun label(text: String, size: Float = 16f) = TextView(this).apply { this.text = text; textSize = size; setPadding(0, pad / 2, 0, pad / 4) }

        col.addView(label("Jackaroo Server", 26f))
        col.addView(label("Host a 4-player game on this phone. One to four people join from a web browser on the same Wi-Fi; bots play the other seats.", 14f))

        col.addView(label("Human players"))
        humans = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        humans.addView(RadioButton(this).apply { id = 1; text = "1 player" })
        humans.addView(RadioButton(this).apply { id = 2; text = "2 players – same team, against two bots" })
        humans.addView(RadioButton(this).apply { id = 3; text = "2 players – opposing teams, each with a bot partner" })
        humans.addView(RadioButton(this).apply { id = 4; text = "3 players – one of them partners a bot" })
        humans.addView(RadioButton(this).apply { id = 5; text = "4 players – no bots" })
        humans.check(1)
        col.addView(humans)

        col.addView(label("Port"))
        portField = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("8080") }
        col.addView(portField)

        // Developer mode is off unless explicitly enabled before the server starts.
        devSwitch = Switch(this).apply {
            text = "Developer mode (log console with bot reasoning and all players' cards)"
            isChecked = false
            setPadding(0, pad, 0, pad)
        }
        col.addView(devSwitch)

        startBtn = Button(this).apply { setOnClickListener { toggle() } }
        col.addView(startBtn)
        openBtn = Button(this).apply { text = "Play on this device"; setOnClickListener { openLocal() } }
        col.addView(openBtn)

        info = TextView(this).apply { textSize = 15f; setTextIsSelectable(true); autoLinkMask = Linkify.WEB_URLS; setPadding(0, pad, 0, 0) }
        col.addView(info)

        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(col) })

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onResume() {
        super.onResume()
        ServerService.onChange = { runOnUiThread { refresh() } }
        refresh()
    }

    override fun onPause() {
        ServerService.onChange = null
        super.onPause()
    }

    private fun toggle() {
        if (ServerService.server != null) {
            stopService(Intent(this, ServerService::class.java))
            return
        }
        val port = portField.text.toString().toIntOrNull()?.takeIf { it in 1024..65535 }
        if (port == null) { info.text = "Port must be a number between 1024 and 65535."; return }
        ServerService.error = null
        startForegroundService(Intent(this, ServerService::class.java)
            .putExtra(ServerService.EXTRA_PORT, port)
            .putExtra(ServerService.EXTRA_DEV, devSwitch.isChecked)
            .putExtra(ServerService.EXTRA_HUMANS, when (humans.checkedRadioButtonId) { 1 -> 1; 4 -> 3; 5 -> 4; else -> 2 })
            .putExtra(ServerService.EXTRA_TOGETHER, humans.checkedRadioButtonId != 3))
        info.text = "Starting…"
    }

    private fun openLocal() {
        val s = ServerService.server ?: return
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://localhost:${s.port}/")))
    }

    private fun refresh() {
        val s = ServerService.server
        val running = s != null
        startBtn.text = if (running) "Stop server" else "Start server"
        openBtn.visibility = if (running) View.VISIBLE else View.GONE
        devSwitch.isEnabled = !running
        portField.isEnabled = !running
        for (i in 0 until humans.childCount) humans.getChildAt(i).isEnabled = !running
        if (s == null) {
            info.text = ServerService.error ?: "Server is stopped."
            return
        }
        devSwitch.isChecked = s.devMode
        humans.check(when { s.humans < 2 -> 1; s.humans == 3 -> 4; s.humans >= 4 -> 5; s.together -> 2; else -> 3 })
        val ips = ServerService.addresses
        val sb = StringBuilder("Server is running (${if (s.humans < 2) "1 human player" else if (s.humans > 2) "${s.humans} human players" else if (s.together) "2 human players, same team" else "2 human players, opposing teams"}).\n\n")
        if (ips.isEmpty()) sb.append("No Wi-Fi address found. Connect this phone to Wi-Fi or turn on its hotspot, then restart the server.\n")
        else {
            sb.append("Open in a browser on the same network:\n")
            for (ip in ips) sb.append("http://$ip:${s.port}/\n")
        }
        if (s.devMode) {
            sb.append("\nDeveloper console:\n")
            for (ip in ips.ifEmpty { listOf("localhost") }) sb.append("http://$ip:${s.port}/dev\n")
            sb.append("Logs are also written to logcat (tag ${ServerService.TAG}).\n")
        } else sb.append("\nDeveloper mode is off.\n")
        info.text = sb
    }
}
