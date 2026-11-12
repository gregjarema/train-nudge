package com.greg.trainnudge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.util.Calendar
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var addressInput: EditText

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
        addressInput = EditText(this).apply {
            hint = "Address or lat, lng"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
        }
        root.addView(addressInput)
        root.addView(button("Set home from address") { setFromAddress() })
        root.addView(button("3. Send test notification") { Thread { Geo.fetchAndNotify(applicationContext) }.start() })

        // Days/times window
        root.addView(TextView(this).apply {
            text = "Notify on these days/times (Perth time):"
            textSize = 16f
            setPadding(0, pad, 0, 0)
        })
        val dayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dayList = listOf(
            Calendar.MONDAY to "Mon", Calendar.TUESDAY to "Tue", Calendar.WEDNESDAY to "Wed",
            Calendar.THURSDAY to "Thu", Calendar.FRIDAY to "Fri", Calendar.SATURDAY to "Sat",
            Calendar.SUNDAY to "Sun"
        )
        val enabled = Geo.days(this)
        for ((day, label) in dayList) {
            dayRow.addView(CheckBox(this).apply {
                text = label
                textSize = 14f
                isChecked = day in enabled
                setOnCheckedChangeListener { _, checked ->
                    val now = Geo.days(this@MainActivity).toMutableSet()
                    if (checked) now.add(day) else now.remove(day)
                    Geo.saveDays(this@MainActivity, now)
                    refresh()
                }
            })
        }
        root.addView(HorizontalScrollView(this).apply { addView(dayRow) })

        val fromBtn = Button(this)
        val toBtn = Button(this)
        fromBtn.text = "From ${Geo.formatTime(Geo.startMin(this))}"
        toBtn.text = "To ${Geo.formatTime(Geo.endMin(this))}"
        fromBtn.setOnClickListener {
            val cur = Geo.startMin(this)
            TimePickerDialog(this, { _, h, m ->
                val min = h * 60 + m
                Geo.saveStartMin(this, min)
                fromBtn.text = "From ${Geo.formatTime(min)}"
                refresh()
            }, cur / 60, cur % 60, true).show()
        }
        toBtn.setOnClickListener {
            val cur = Geo.endMin(this)
            TimePickerDialog(this, { _, h, m ->
                val min = h * 60 + m
                Geo.saveEndMin(this, min)
                toBtn.text = "To ${Geo.formatTime(min)}"
                refresh()
            }, cur / 60, cur % 60, true).show()
        }
        val timeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        timeRow.addView(fromBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        timeRow.addView(toBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(timeRow)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        val ok = { b: Boolean -> if (b) "yes" else "NO" }
        status.text = "Notifications: ${ok(has(Manifest.permission.POST_NOTIFICATIONS))}\n" +
            "Precise location: ${ok(has(Manifest.permission.ACCESS_FINE_LOCATION))}\n" +
            "Location 'all the time': ${ok(has(Manifest.permission.ACCESS_BACKGROUND_LOCATION))}\n" +
            "Home: ${Geo.home(this)?.let { "set (${Geo.formatCoords(it.first, it.second)})" } ?: "not set"}\n" +
            "Window: ${Geo.describeWindow(this)}\n"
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

    private val coordRegex =
        Regex("""^\s*([-+]?\d{1,3}(?:\.\d+)?)\s*,\s*([-+]?\d{1,3}(?:\.\d+)?)\s*$""")

    private fun setFromAddress() {
        val text = addressInput.text.toString().trim()
        if (text.isEmpty()) {
            Toast.makeText(this, "Type an address or lat, lng first", Toast.LENGTH_SHORT).show(); return
        }
        val m = coordRegex.matchEntire(text)
        if (m != null) {
            val lat = m.groupValues[1].toDoubleOrNull()
            val lng = m.groupValues[2].toDoubleOrNull()
            if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) {
                saveAndRegister(lat, lng, Geo.formatCoords(lat, lng))
            } else {
                Toast.makeText(this, "Coordinates out of range", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (!Geocoder.isPresent()) {
            Toast.makeText(this, "No geocoder on this phone, type lat, lng instead", Toast.LENGTH_LONG).show(); return
        }
        val geocoder = Geocoder(this, Locale.getDefault())
        Toast.makeText(this, "Looking up address\u2026", Toast.LENGTH_SHORT).show()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            geocoder.getFromLocationName(text, 1, object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) {
                    val a = addresses.firstOrNull()
                    runOnUiThread { onGeocoded(a) }
                }

                override fun onError(errorMessage: String?) {
                    runOnUiThread { onGeocoded(null) }
                }
            })
        } else {
            Thread {
                val a = try {
                    geocodeLegacy(geocoder, text)
                } catch (e: Exception) {
                    null
                }
                runOnUiThread { onGeocoded(a) }
            }.start()
        }
    }

    @Suppress("DEPRECATION")
    private fun geocodeLegacy(geocoder: Geocoder, text: String): Address? =
        geocoder.getFromLocationName(text, 1)?.firstOrNull()

    private fun onGeocoded(a: Address?) {
        if (a == null || !a.hasLatitude() || !a.hasLongitude()) {
            Toast.makeText(this, "Couldn't find that address", Toast.LENGTH_LONG).show(); return
        }
        val line = if (a.maxAddressLineIndex >= 0) a.getAddressLine(0) else null
        saveAndRegister(a.latitude, a.longitude, line ?: Geo.formatCoords(a.latitude, a.longitude))
    }

    private fun saveAndRegister(lat: Double, lng: Double, label: String) {
        Geo.saveHome(this, lat, lng)
        Geo.register(applicationContext) { msg ->
            runOnUiThread { Toast.makeText(this, "$msg \u2014 home set to $label", Toast.LENGTH_LONG).show(); refresh() }
        }
    }
}
