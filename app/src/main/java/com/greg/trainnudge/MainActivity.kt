package com.greg.trainnudge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource

class MainActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        status = TextView(this).apply { textSize = 16f }
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label; setOnClickListener { action() }
        }
        root.addView(status)
        root.addView(button("1. Allow permissions") { askPermissions() })
        root.addView(button("2. Set home here (stand at home)") { setHere() })
        root.addView(button("3. Send test notification") { Thread { Geo.fetchAndNotify(applicationContext) }.start() })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        val ok = { b: Boolean -> if (b) "yes" else "NO" }
        status.text = "Notifications: ${ok(has(Manifest.permission.POST_NOTIFICATIONS))}\n" +
            "Precise location: ${ok(has(Manifest.permission.ACCESS_FINE_LOCATION))}\n" +
            "Location 'all the time': ${ok(has(Manifest.permission.ACCESS_BACKGROUND_LOCATION))}\n" +
            "Home: ${if (Geo.homeSet(this)) "set" else "not set"}\n"
    }

    private fun askPermissions() {
        requestPermissions(arrayOf(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ), 1)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        // Background location must be requested separately, after foreground location.
        if (code == 1 && has(Manifest.permission.ACCESS_FINE_LOCATION) && !has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
            Toast.makeText(this, "Choose 'Allow all the time' on the next screen", Toast.LENGTH_LONG).show()
            requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
        }
        refresh()
    }

    @SuppressLint("MissingPermission")
    private fun setHere() {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            Toast.makeText(this, "Allow permissions first", Toast.LENGTH_SHORT).show(); return
        }
        LocationServices.getFusedLocationProviderClient(this)
            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
            .addOnSuccessListener { loc ->
                if (loc == null) {
                    Toast.makeText(this, "No location fix yet, try again", Toast.LENGTH_LONG).show()
                } else {
                    Geo.saveHome(this, loc.latitude, loc.longitude)
                    Geo.register(applicationContext) { msg ->
                        runOnUiThread { Toast.makeText(this, "$msg (accuracy ${loc.accuracy.toInt()} m)", Toast.LENGTH_LONG).show(); refresh() }
                    }
                }
            }
            .addOnFailureListener { Toast.makeText(this, "Location failed: ${it.message}", Toast.LENGTH_LONG).show() }
    }
}
