package com.greg.trainnudge

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TRIP = "trip"
        const val EXTRA_REFRESH = "refresh"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var heroTrip: Trip = Trip.MORNING
    @Volatile private var fetching = false
    private var binding = false

    private lateinit var heroToggle: MaterialButtonToggleGroup
    private lateinit var heroRoute: TextView
    private lateinit var heroBig: TextView
    private lateinit var heroThen: TextView
    private lateinit var heroStatus: Chip
    private lateinit var heroMessage: TextView
    private lateinit var heroUpdated: TextView
    private lateinit var refreshBtn: MaterialButton
    private lateinit var setupCard: View
    private lateinit var setupRows: LinearLayout
    private val cards = LinkedHashMap<Trip, TripCard>()

    private val ticker = object : Runnable {
        override fun run() {
            renderHero()
            handler.postDelayed(this, 30_000L)
        }
    }

    // --- Permission launchers (two-step foreground -> background location flow) ---
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) openAppSettings()
        refreshSetup()
    }

    private val locPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        if (has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            Geo.registerAll(applicationContext)
            if (!has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
                Toast.makeText(this, "Choose 'Allow all the time' on the next screen", Toast.LENGTH_LONG).show()
                bgPerm.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        } else {
            openAppSettings()
        }
        refreshSetup()
    }

    private val bgPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) Geo.registerAll(applicationContext)
        refreshSetup()
    }

    // --- Lifecycle ---
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.main_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        heroToggle = findViewById(R.id.hero_toggle)
        heroRoute = findViewById(R.id.hero_route)
        heroBig = findViewById(R.id.hero_big)
        heroThen = findViewById(R.id.hero_then)
        heroStatus = findViewById(R.id.hero_status)
        heroMessage = findViewById(R.id.hero_message)
        heroUpdated = findViewById(R.id.hero_updated)
        refreshBtn = findViewById(R.id.btn_refresh)
        setupCard = findViewById(R.id.setup_card)
        setupRows = findViewById(R.id.setup_rows)

        cards[Trip.MORNING] = TripCard(Trip.MORNING, findViewById(R.id.card_morning))
        cards[Trip.EVENING] = TripCard(Trip.EVENING, findViewById(R.id.card_evening))

        heroTrip = Trip.fromKey(intent?.getStringExtra(EXTRA_TRIP)) ?: Trips.relevant(this)

        heroToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || binding) return@addOnButtonCheckedListener
            val t = if (checkedId == R.id.hero_btn_evening) Trip.EVENING else Trip.MORNING
            if (t != heroTrip) {
                heroTrip = t
                renderHero()
                fetchHero()
            }
        }

        refreshBtn.setOnClickListener { fetchHero() }
        findViewById<MaterialButton>(R.id.btn_test).setOnClickListener { sendTest() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        Trip.fromKey(intent.getStringExtra(EXTRA_TRIP))?.let { heroTrip = it }
        renderHero()
        fetchHero()
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
        cards.values.forEach { it.bind() }
        renderHero()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 30_000L)
        // Fetch fresh data for the hero trip whenever the app is opened.
        fetchHero()
        // Keep background machinery in step with settings/permissions.
        if (Geo.hasFine(this)) Geo.registerAll(applicationContext)
        Alarms.scheduleAll(applicationContext)
        Alarms.syncService(applicationContext)
        NextTrainWidget.updateAll(applicationContext)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // --- Hero card ---
    private fun fetchHero() {
        if (fetching) return
        fetching = true
        refreshBtn.isEnabled = false
        val trip = heroTrip
        val app = applicationContext
        Thread {
            try {
                Trains.fetch(app, trip)
                NextTrainWidget.updateAll(app)
            } catch (e: Exception) {
                // ignore
            } finally {
                fetching = false
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        refreshBtn.isEnabled = true
                        renderHero()
                    }
                }
            }
        }.start()
    }

    private fun renderHero() {
        binding = true
        heroToggle.check(if (heroTrip == Trip.EVENING) R.id.hero_btn_evening else R.id.hero_btn_morning)
        binding = false

        val trip = heroTrip
        val cfg = TripStore.load(this, trip)
        val now = System.currentTimeMillis()
        heroRoute.text = trip.routeLabel
        val board = Trains.cached(this, trip)

        heroStatus.visibility = View.GONE
        heroThen.visibility = View.VISIBLE
        heroMessage.visibility = View.GONE

        if (board == null) {
            heroBig.text = "–"
            heroThen.text = "No train times yet"
            heroUpdated.text = if (fetching) "Checking…" else ""
            return
        }
        heroUpdated.text = "Updated ${Trains.clock(board.fetchedAt)}"

        if (board.textMode) {
            heroBig.text = "–"
            heroThen.visibility = View.GONE
            heroMessage.text = board.message
            heroMessage.visibility = View.VISIBLE
            return
        }

        val catchable = Trains.catchable(board, cfg.walkMin, now)
        val first = catchable.firstOrNull()
        val extra = ArrayList<String>()
        if (first == null) {
            heroBig.text = "–"
            val next = board.departures.firstOrNull { !it.cancelled && it.dueMs > now }
            heroThen.text = if (next != null) "No more trains you can catch soon · next ${Trains.clock(next.dueMs)}"
            else "No more trains you can catch soon"
        } else {
            heroBig.text = "${Trains.minutesUntil(first.dueMs, now)} min"
            val second = catchable.getOrNull(1)
            heroThen.text = if (second != null) {
                "${Trains.clock(first.dueMs)} train · then ${Trains.minutesUntil(second.dueMs, now)} min"
            } else {
                "${Trains.clock(first.dueMs)} train"
            }
            val phrase = Trains.statusPhrase(first)
            heroStatus.text = phrase.replaceFirstChar { it.uppercase() }
            heroStatus.visibility = View.VISIBLE
        }
        board.departures.filter { it.cancelled && it.dueMs >= now - 60_000L && it.dueMs <= now + 45 * 60_000L }
            .forEach { extra.add("${Trains.clock(it.key)} cancelled") }
        board.alert?.let { extra.add(it) }
        if (extra.isNotEmpty()) {
            heroMessage.text = extra.joinToString("\n")
            heroMessage.visibility = View.VISIBLE
        }
    }

    private fun sendTest() {
        if (!Notifier.canNotify(this)) {
            toast("Allow notifications first")
            return
        }
        Toast.makeText(this, "Sending test notification…", Toast.LENGTH_SHORT).show()
        val app = applicationContext
        Thread {
            try { Trips.trigger(app, Trip.MORNING, force = true) } catch (e: Exception) { }
        }.start()
    }

    // --- Setup / permissions card ---
    private fun notificationsOk(): Boolean = Notifier.canNotify(this)

    private fun batteryOk(): Boolean = try {
        getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) ?: true
    } catch (e: Exception) {
        true
    }

    private fun exactAlarmsOk(): Boolean {
        // USE_EXACT_ALARM covers Android 13+; only 12 / 12L need the user to allow it.
        if (Build.VERSION.SDK_INT < 31 || Build.VERSION.SDK_INT >= 33) return true
        return try {
            getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() ?: true
        } catch (e: Exception) {
            true
        }
    }

    private fun refreshSetup() {
        setupRows.removeAllViews()
        if (!notificationsOk()) addSetupRow("Notifications") { fixNotifications() }
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) addSetupRow("Precise location") { fixPrecise() }
        if (!has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) addSetupRow("Location all the time") { fixBackground() }
        if (!exactAlarmsOk()) addSetupRow("Alarms & reminders") { fixExactAlarms() }
        if (!batteryOk()) addSetupRow("Battery: unrestricted") { fixBattery() }
        setupCard.visibility = if (setupRows.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun addSetupRow(label: String, onFix: () -> Unit) {
        val row = layoutInflater.inflate(R.layout.item_setup_row, setupRows, false)
        row.findViewById<TextView>(R.id.setup_label).text = label
        row.findViewById<MaterialButton>(R.id.setup_fix).setOnClickListener { onFix() }
        setupRows.addView(row)
    }

    private fun fixNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) {
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            safeStart(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        }
    }

    private fun fixPrecise() {
        locPerms.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private fun fixBackground() {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            toast("Allow precise location first")
            fixPrecise()
            return
        }
        Toast.makeText(this, "Choose 'Allow all the time'", Toast.LENGTH_LONG).show()
        bgPerm.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }

    private fun fixExactAlarms() {
        if (Build.VERSION.SDK_INT >= 31) {
            safeStart(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        }
    }

    @SuppressLint("BatteryLife")
    private fun fixBattery() {
        val ok = safeStart(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        )
        if (!ok) openAppSettings()
    }

    private fun openAppSettings() {
        safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun safeStart(i: Intent): Boolean = try {
        startActivity(i)
        true
    } catch (e: Exception) {
        false
    }

    // --- After any settings change ---
    private fun afterChange() {
        val app = applicationContext
        Alarms.scheduleAll(app)
        Alarms.syncService(app)
        NextTrainWidget.updateAll(app)
        renderHero()
    }

    private fun afterPlaceChange(trip: Trip, label: String) {
        cards[trip]?.bind()
        Geo.registerAll(applicationContext) { msg ->
            runOnUiThread { toast("$msg — ${trip.placeName.lowercase()} set to $label") }
        }
        afterChange()
    }

    // --- Place lookup (current location, address, or "lat, lng") ---
    @SuppressLint("MissingPermission")
    private fun useCurrentLocation(trip: Trip) {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            toast("Allow precise location first")
            fixPrecise()
            return
        }
        Toast.makeText(this, "Finding you…", Toast.LENGTH_SHORT).show()
        try {
            LocationServices.getFusedLocationProviderClient(this)
                .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
                .addOnSuccessListener { loc ->
                    if (loc == null) {
                        toast("No location fix yet, try again")
                    } else {
                        TripStore.setPlace(this, trip, loc.latitude, loc.longitude, null)
                        afterPlaceChange(trip, "here (accuracy ${loc.accuracy.toInt()} m)")
                    }
                }
                .addOnFailureListener { toast("Location failed: ${it.message}") }
        } catch (e: Exception) {
            toast("Location failed: ${e.message}")
        }
    }

    private val coordRegex =
        Regex("""^\s*([-+]?\d{1,3}(?:\.\d+)?)\s*,\s*([-+]?\d{1,3}(?:\.\d+)?)\s*$""")

    private fun setFromAddress(trip: Trip, input: EditText) {
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            Toast.makeText(this, "Type an address or lat, lng first", Toast.LENGTH_SHORT).show(); return
        }
        val m = coordRegex.matchEntire(text)
        if (m != null) {
            val lat = m.groupValues[1].toDoubleOrNull()
            val lng = m.groupValues[2].toDoubleOrNull()
            if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) {
                val label = Geo.formatCoords(lat, lng)
                TripStore.setPlace(this, trip, lat, lng, label)
                afterPlaceChange(trip, label)
            } else {
                toast("Coordinates out of range")
            }
            return
        }
        if (!Geocoder.isPresent()) {
            toast("No geocoder on this phone, type lat, lng instead"); return
        }
        val geocoder = Geocoder(this, Locale.getDefault())
        Toast.makeText(this, "Looking up address…", Toast.LENGTH_SHORT).show()
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                geocoder.getFromLocationName(text, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) {
                        val a = addresses.firstOrNull()
                        runOnUiThread { onGeocoded(trip, a) }
                    }

                    override fun onError(errorMessage: String?) {
                        runOnUiThread { onGeocoded(trip, null) }
                    }
                })
            } catch (e: Exception) {
                onGeocoded(trip, null)
            }
        } else {
            Thread {
                val a = try {
                    geocodeLegacy(geocoder, text)
                } catch (e: Exception) {
                    null
                }
                runOnUiThread { onGeocoded(trip, a) }
            }.start()
        }
    }

    @Suppress("DEPRECATION")
    private fun geocodeLegacy(geocoder: Geocoder, text: String): Address? =
        geocoder.getFromLocationName(text, 1)?.firstOrNull()

    private fun onGeocoded(trip: Trip, a: Address?) {
        if (isFinishing || isDestroyed) return
        if (a == null || !a.hasLatitude() || !a.hasLongitude()) {
            toast("Couldn't find that address"); return
        }
        val line = if (a.maxAddressLineIndex >= 0) a.getAddressLine(0) else null
        val label = line ?: Geo.formatCoords(a.latitude, a.longitude)
        TripStore.setPlace(this, trip, a.latitude, a.longitude, label)
        afterPlaceChange(trip, label)
    }

    // --- Trip card ---
    private inner class TripCard(val trip: Trip, root: View) {
        private val header: View = root.findViewById(R.id.trip_header)
        private val details: View = root.findViewById(R.id.trip_details)
        private val title: TextView = root.findViewById(R.id.trip_title)
        private val summary: TextView = root.findViewById(R.id.trip_summary)
        private val enabled: MaterialSwitch = root.findViewById(R.id.trip_enabled)
        private val place: TextView = root.findViewById(R.id.trip_place)
        private val useLocation: MaterialButton = root.findViewById(R.id.trip_use_location)
        private val address: EditText = root.findViewById(R.id.trip_address)
        private val setAddress: MaterialButton = root.findViewById(R.id.trip_set_address)
        private val days: ChipGroup = root.findViewById(R.id.trip_days)
        private val from: MaterialButton = root.findViewById(R.id.trip_from)
        private val to: MaterialButton = root.findViewById(R.id.trip_to)
        private val walkLabel: TextView = root.findViewById(R.id.trip_walk_label)
        private val walk: Slider = root.findViewById(R.id.trip_walk)
        private val chips = LinkedHashMap<Int, Chip>()
        private var cardBinding = false

        init {
            title.text = trip.cardTitle
            for ((day, letter) in TripStore.WEEK) {
                val chip = layoutInflater.inflate(R.layout.item_day_chip, days, false) as Chip
                chip.id = View.generateViewId()
                chip.text = letter
                chip.setOnCheckedChangeListener { _, _ ->
                    if (!cardBinding) {
                        val set = chips.filter { it.value.isChecked }.keys
                        TripStore.setDays(this@MainActivity, trip, set)
                        summary.text = summaryText(TripStore.load(this@MainActivity, trip))
                        afterChange()
                    }
                }
                chips[day] = chip
                days.addView(chip)
            }
            // Collapsed by default once the place is set; tap the header to expand.
            details.visibility = if (TripStore.load(this@MainActivity, trip).hasPlace) View.GONE else View.VISIBLE
            header.setOnClickListener {
                details.visibility = if (details.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
            enabled.setOnCheckedChangeListener { _, on ->
                if (!cardBinding) {
                    TripStore.setEnabled(this@MainActivity, trip, on)
                    summary.text = summaryText(TripStore.load(this@MainActivity, trip))
                    afterChange()
                }
            }
            useLocation.setOnClickListener { useCurrentLocation(trip) }
            setAddress.setOnClickListener { setFromAddress(trip, address) }
            from.setOnClickListener {
                val cfg = TripStore.load(this@MainActivity, trip)
                pickTime("Leave window starts", cfg.startMin) { min ->
                    TripStore.setStart(this@MainActivity, trip, min)
                    bind()
                    afterChange()
                }
            }
            to.setOnClickListener {
                val cfg = TripStore.load(this@MainActivity, trip)
                pickTime("Leave window ends", cfg.endMin) { min ->
                    TripStore.setEnd(this@MainActivity, trip, min)
                    bind()
                    afterChange()
                }
            }
            walk.addOnChangeListener { _, value, fromUser ->
                val v = value.toInt().coerceIn(1, 30)
                walkLabel.text = "Walk to station: $v min"
                if (fromUser && !cardBinding) {
                    TripStore.setWalk(this@MainActivity, trip, v)
                    NextTrainWidget.updateAll(applicationContext)
                    renderHero()
                }
            }
        }

        fun bind() {
            cardBinding = true
            val cfg = TripStore.load(this@MainActivity, trip)
            enabled.isChecked = cfg.enabled
            summary.text = summaryText(cfg)
            place.text = when {
                !cfg.hasPlace -> "Not set yet"
                cfg.placeLabel != null -> cfg.placeLabel
                else -> Geo.formatCoords(cfg.lat!!, cfg.lng!!)
            }
            for ((day, chip) in chips) chip.isChecked = day in cfg.days
            from.text = "From ${Geo.formatTime(cfg.startMin)}"
            to.text = "To ${Geo.formatTime(cfg.endMin)}"
            walk.value = cfg.walkMin.coerceIn(1, 30).toFloat()
            walkLabel.text = "Walk to station: ${cfg.walkMin} min"
            cardBinding = false
        }

        private fun summaryText(cfg: TripConfig): String {
            if (!cfg.enabled) return "Off"
            val where = if (cfg.hasPlace) "" else " · place not set"
            return Geo.describeWindow(cfg.days, cfg.startMin, cfg.endMin) + where
        }
    }

    private fun pickTime(title: String, current: Int, onPicked: (Int) -> Unit) {
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_24H)
            .setHour(current / 60)
            .setMinute(current % 60)
            .setTitleText(title)
            .build()
        picker.addOnPositiveButtonClickListener {
            onPicked(picker.hour * 60 + picker.minute)
        }
        picker.show(supportFragmentManager, "time")
    }
}
