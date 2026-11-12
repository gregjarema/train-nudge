package com.greg.trainnudge

import android.Manifest
import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import org.json.JSONObject
import java.util.Locale

/** Add or edit one route: name, train/bus, stop, filter, start place, leave detection, travel, days/times. */
class RouteEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROUTE_ID = "route_id"
        private const val STATE_DRAFT = "draft"
        private const val STATE_NEW = "is_new"
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var draft: Route
    private var isNew = true
    private var binding = false

    // Live board options for the filter chips: (value, label)
    private var boardOptions: List<Pair<String, String>> = emptyList()
    private var boardGen = 0
    private var searchGen = 0
    private var travelGen = 0
    private var computing = false

    private lateinit var editName: EditText
    private lateinit var modeToggle: MaterialButtonToggleGroup
    private lateinit var stopSelected: TextView
    private lateinit var searchLayout: TextInputLayout
    private lateinit var search: EditText
    private lateinit var results: LinearLayout
    private lateinit var includeStatus: TextView
    private lateinit var includeChips: ChipGroup
    private lateinit var placeCurrent: TextView
    private lateinit var placeChips: ChipGroup
    private lateinit var placeAddress: EditText
    private lateinit var placeName: EditText
    private lateinit var leaveGroup: RadioGroup
    private lateinit var wifiBox: View
    private lateinit var wifiChips: ChipGroup
    private lateinit var wifiReuse: ChipGroup
    private lateinit var travelToggle: MaterialButtonToggleGroup
    private lateinit var travelAuto: TextView
    private lateinit var travelAdjust: TextView
    private lateinit var travelTotal: TextView
    private lateinit var daysChips: ChipGroup
    private lateinit var btnFrom: MaterialButton
    private lateinit var btnTo: MaterialButton
    private val dayChips = LinkedHashMap<Int, Chip>()

    private val searchRunnable = Runnable { runSearch(search.text?.toString().orEmpty()) }

    private val locPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        if (!Geo.hasFine(this)) toast("Precise location is needed for this")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_route_editor)

        val root = findViewById<View>(R.id.editor_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // Load the route being edited (or a new one), or the draft from before a rotation.
        val savedDraft = savedInstanceState?.getString(STATE_DRAFT)?.let {
            try { Route.fromJson(JSONObject(it)) } catch (e: Exception) { null }
        }
        if (savedDraft != null) {
            draft = savedDraft
            isNew = savedInstanceState.getBoolean(STATE_NEW, true)
        } else {
            val existing = RouteStore.load(this, intent?.getStringExtra(EXTRA_ROUTE_ID))
            isNew = existing == null
            draft = existing ?: Route.newRoute()
        }

        val toolbar = findViewById<MaterialToolbar>(R.id.editor_toolbar)
        toolbar.setTitle(if (isNew) R.string.new_route else R.string.edit_route)
        toolbar.setNavigationOnClickListener { finish() }

        editName = findViewById(R.id.edit_name)
        modeToggle = findViewById(R.id.mode_toggle)
        stopSelected = findViewById(R.id.stop_selected)
        searchLayout = findViewById(R.id.stop_search_layout)
        search = findViewById(R.id.stop_search)
        results = findViewById(R.id.stop_results)
        includeStatus = findViewById(R.id.include_status)
        includeChips = findViewById(R.id.include_chips)
        placeCurrent = findViewById(R.id.place_current)
        placeChips = findViewById(R.id.place_chips)
        placeAddress = findViewById(R.id.place_address)
        placeName = findViewById(R.id.place_name)
        leaveGroup = findViewById(R.id.leave_group)
        wifiBox = findViewById(R.id.wifi_box)
        wifiChips = findViewById(R.id.wifi_chips)
        wifiReuse = findViewById(R.id.wifi_reuse_chips)
        travelToggle = findViewById(R.id.travel_toggle)
        travelAuto = findViewById(R.id.travel_auto)
        travelAdjust = findViewById(R.id.travel_adjust)
        travelTotal = findViewById(R.id.travel_total)
        daysChips = findViewById(R.id.days_chips)
        btnFrom = findViewById(R.id.btn_from)
        btnTo = findViewById(R.id.btn_to)

        editName.setText(draft.name)
        placeName.setText(draft.placeLabel ?: "")

        // Load the stops list in the background so search is instant.
        val app = applicationContext
        Thread {
            Stops.ensure(app)
            runOnUiThread {
                if (!isFinishing && !isDestroyed && search.text?.isNotBlank() == true) runSearch(search.text.toString())
            }
        }.start()

        setUpListeners()
        bindAll()
        if (draft.hasStop) fetchBoard()
        recomputeTravel()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        try {
            outState.putString(STATE_DRAFT, withTextFields().toJson().toString())
            outState.putBoolean(STATE_NEW, isNew)
        } catch (e: Exception) { }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun alive() = !isFinishing && !isDestroyed

    /** Draft with the name / place name text fields applied. */
    private fun withTextFields(): Route {
        val name = editName.text?.toString()?.trim().orEmpty()
        val label = placeName.text?.toString()?.trim().orEmpty()
        return draft.copy(
            name = name,
            placeLabel = if (draft.hasPlace) label.ifBlank { draft.placeLabel } else draft.placeLabel
        )
    }

    // ---------------------------------------------------------------- listeners
    private fun setUpListeners() {
        modeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || binding) return@addOnButtonCheckedListener
            val mode = if (checkedId == R.id.btn_mode_bus) Route.MODE_BUS else Route.MODE_TRAIN
            if (mode == draft.mode) return@addOnButtonCheckedListener
            draft = draft.copy(
                mode = mode, stationName = "", stopCode = "", stopLabel = "",
                stopLat = null, stopLng = null, include = emptySet(), travelFor = ""
            )
            boardOptions = emptyList()
            boardGen++
            results.removeAllViews()
            bindStop()
            bindInclude()
            bindTravel()
            val q = search.text?.toString().orEmpty()
            if (q.isNotBlank()) runSearch(q)
        }

        search.doAfterTextChanged {
            handler.removeCallbacks(searchRunnable)
            handler.postDelayed(searchRunnable, 250L)
        }
        findViewById<MaterialButton>(R.id.btn_nearby).setOnClickListener { nearby() }

        findViewById<MaterialButton>(R.id.btn_use_location).setOnClickListener { useCurrentLocation() }
        findViewById<MaterialButton>(R.id.btn_set_address).setOnClickListener { setFromAddress() }

        leaveGroup.setOnCheckedChangeListener { _, id ->
            if (binding) return@setOnCheckedChangeListener
            val mode = when (id) {
                R.id.leave_wifi -> Route.LEAVE_WIFI
                R.id.leave_location -> Route.LEAVE_LOCATION
                else -> Route.LEAVE_BOTH
            }
            draft = draft.copy(leaveMode = mode)
            bindWifi()
        }
        findViewById<MaterialButton>(R.id.btn_wifi_current).setOnClickListener { addCurrentWifi() }

        travelToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || binding) return@addOnButtonCheckedListener
            val mode = if (checkedId == R.id.btn_travel_bike) Route.TRAVEL_BIKE else Route.TRAVEL_WALK
            if (mode == draft.travelMode) return@addOnButtonCheckedListener
            draft = draft.copy(travelMode = mode)
            recomputeTravel()
        }
        findViewById<MaterialButton>(R.id.btn_travel_minus).setOnClickListener {
            draft = draft.copy(travelAdjust = (draft.travelAdjust - 1).coerceIn(-60, 60))
            bindTravel()
        }
        findViewById<MaterialButton>(R.id.btn_travel_plus).setOnClickListener {
            draft = draft.copy(travelAdjust = (draft.travelAdjust + 1).coerceIn(-60, 60))
            bindTravel()
        }

        for ((day, letter) in RouteStore.WEEK) {
            val chip = layoutInflater.inflate(R.layout.item_day_chip, daysChips, false) as Chip
            chip.id = View.generateViewId()
            chip.text = letter
            chip.setOnCheckedChangeListener { _, _ ->
                if (!binding) draft = draft.copy(days = dayChips.filter { it.value.isChecked }.keys.toSet())
            }
            dayChips[day] = chip
            daysChips.addView(chip)
        }
        btnFrom.setOnClickListener {
            pickTime("Leave window starts", draft.startMin) { draft = draft.copy(startMin = it); bindTimes() }
        }
        btnTo.setOnClickListener {
            pickTime("Leave window ends", draft.endMin) { draft = draft.copy(endMin = it); bindTimes() }
        }

        findViewById<MaterialButton>(R.id.btn_move_up).setOnClickListener { move(-1) }
        findViewById<MaterialButton>(R.id.btn_move_down).setOnClickListener { move(1) }
        findViewById<MaterialButton>(R.id.btn_save).setOnClickListener { save() }
        findViewById<MaterialButton>(R.id.btn_delete).setOnClickListener { confirmDelete() }
    }

    // ---------------------------------------------------------------- binding
    private fun bindAll() {
        binding = true
        modeToggle.check(if (draft.isBus) R.id.btn_mode_bus else R.id.btn_mode_train)
        travelToggle.check(if (draft.isBike) R.id.btn_travel_bike else R.id.btn_travel_walk)
        leaveGroup.check(
            when (draft.leaveMode) {
                Route.LEAVE_WIFI -> R.id.leave_wifi
                Route.LEAVE_LOCATION -> R.id.leave_location
                else -> R.id.leave_both
            }
        )
        for ((day, chip) in dayChips) chip.isChecked = day in draft.days
        binding = false
        findViewById<View>(R.id.order_row).visibility = if (isNew) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btn_delete).visibility = if (isNew) View.INVISIBLE else View.VISIBLE
        bindStop()
        bindInclude()
        bindPlace()
        bindWifi()
        bindTravel()
        bindTimes()
    }

    private fun bindStop() {
        searchLayout.hint = getString(if (draft.isBus) R.string.search_stops_hint else R.string.search_stations_hint)
        stopSelected.text = when {
            !draft.hasStop -> if (draft.isBus) "No stop picked yet" else "No station picked yet"
            draft.isBus -> "Stop ${draft.stopCode} · ${draft.stopLabel}"
            else -> draft.stationName
        }
    }

    private fun bindInclude() {
        binding = true
        includeChips.removeAllViews()
        val options = ArrayList(boardOptions)
        for (v in draft.include.sortedWith(Route.NUMERIC)) {
            if (options.none { it.first.equals(v, ignoreCase = true) }) options.add(Pair(v, v))
        }
        for ((value, label) in options) {
            val chip = layoutInflater.inflate(R.layout.item_day_chip, includeChips, false) as Chip
            chip.id = View.generateViewId()
            chip.text = label
            chip.isChecked = draft.include.any { it.equals(value, ignoreCase = true) }
            chip.setOnCheckedChangeListener { _, checked ->
                if (binding) return@setOnCheckedChangeListener
                val set = draft.include.filter { !it.equals(value, ignoreCase = true) }.toMutableSet()
                if (checked) set.add(value)
                draft = draft.copy(include = set)
            }
            includeChips.addView(chip)
        }
        binding = false
        if (!draft.hasStop) includeStatus.text = "Pick a station or stop first"
    }

    private fun bindPlace() {
        placeCurrent.text = when {
            !draft.hasPlace -> "Not set yet"
            else -> {
                val coords = Geo.formatCoords(draft.placeLat!!, draft.placeLng!!)
                val label = draft.placeLabel
                if (label != null && label != coords) "$label ($coords)" else coords
            }
        }
        // Quick chips: places already used by other routes.
        placeChips.removeAllViews()
        val seen = HashSet<String>()
        for (r in RouteStore.loadAll(this)) {
            if (r.id == draft.id) continue
            val lat = r.placeLat ?: continue
            val lng = r.placeLng ?: continue
            if (draft.hasPlace && Geo.distanceM(lat, lng, draft.placeLat!!, draft.placeLng!!) < 20f) continue
            val label = r.placeLabel ?: Geo.formatCoords(lat, lng)
            val key = String.format(Locale.US, "%.4f,%.4f", lat, lng)
            if (!seen.add(key)) continue
            val chip = layoutInflater.inflate(R.layout.item_place_chip, placeChips, false) as Chip
            chip.id = View.generateViewId()
            chip.text = label
            chip.setOnClickListener {
                setPlace(lat, lng, label)
                // Same place: offer the same Wi-Fi too.
                if (draft.wifiSsids.isEmpty() && r.wifiSsids.isNotEmpty()) {
                    draft = draft.copy(wifiSsids = r.wifiSsids)
                    bindWifi()
                }
            }
            placeChips.addView(chip)
        }
        placeChips.visibility = if (placeChips.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun bindWifi() {
        wifiBox.visibility = if (draft.leaveMode == Route.LEAVE_LOCATION) View.GONE else View.VISIBLE
        wifiChips.removeAllViews()
        for (ssid in draft.wifiSsids) {
            val chip = Chip(this)
            chip.id = View.generateViewId()
            chip.text = ssid
            chip.isCloseIconVisible = true
            chip.setOnCloseIconClickListener {
                draft = draft.copy(wifiSsids = draft.wifiSsids - ssid)
                bindWifi()
            }
            wifiChips.addView(chip)
        }
        wifiChips.visibility = if (draft.wifiSsids.isEmpty()) View.GONE else View.VISIBLE
        // "Same Wi-Fi as Work": SSID sets used by other routes.
        wifiReuse.removeAllViews()
        val seen = HashSet<Set<String>>()
        for (r in RouteStore.loadAll(this)) {
            if (r.id == draft.id || r.wifiSsids.isEmpty() || r.wifiSsids == draft.wifiSsids) continue
            if (!seen.add(r.wifiSsids)) continue
            val chip = Chip(this)
            chip.id = View.generateViewId()
            chip.text = "Same Wi-Fi as ${r.placeLabel ?: r.name}"
            chip.setOnClickListener {
                draft = draft.copy(wifiSsids = r.wifiSsids)
                bindWifi()
            }
            wifiReuse.addView(chip)
        }
        wifiReuse.visibility = if (wifiReuse.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun bindTravel() {
        val how = if (draft.isBike) "Bike" else "Walk"
        travelAuto.text = when {
            !draft.hasPlace || !draft.hasStop -> "Set a start place and a stop to work out the time"
            computing -> "Working out the $how time…"
            !Places.inPerthArea(draft.placeLat!!, draft.placeLng!!) ->
                "Your start place isn't in Perth (${Geo.formatCoords(draft.placeLat!!, draft.placeLng!!)}). Set it again above."
            draft.travelDistM > 50_000 ->
                "That stop is ${Travel.formatDistance(draft.travelDistM)} from your start place. Check both are right."
            draft.travelDistM > 0 -> "$how ${draft.travelMinAuto} min · ${Travel.formatDistance(draft.travelDistM)}"
            else -> "$how ${draft.travelMinAuto} min"
        }
        val adj = draft.travelAdjust
        travelAdjust.text = when {
            adj > 0 -> "+$adj min"
            adj < 0 -> "−${-adj} min"
            else -> "±0 min"
        }
        travelTotal.text = "Total ${draft.travelMin} min"
    }

    private fun bindTimes() {
        btnFrom.text = "From ${Geo.formatTime(draft.startMin)}"
        btnTo.text = "To ${Geo.formatTime(draft.endMin)}"
    }

    // ---------------------------------------------------------------- stop picking
    private fun runSearch(query: String) {
        val q = query.trim()
        val gen = ++searchGen
        if (q.isEmpty()) {
            results.removeAllViews()
            return
        }
        val isBus = draft.isBus
        val refLat = draft.placeLat
        val refLng = draft.placeLng
        val app = applicationContext
        Thread {
            val found = try {
                Stops.search(app, isBus, q).map { s ->
                    Pair(s, if (refLat != null && refLng != null) Geo.distanceM(refLat, refLng, s.lat, s.lng) else null)
                }
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread { if (alive() && gen == searchGen) showResults(found) }
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun nearby() {
        val isBus = draft.isBus
        val app = applicationContext
        val lat = draft.placeLat
        val lng = draft.placeLng
        if (lat == null || lng == null) {
            if (!Geo.hasAnyLocation(this)) {
                toast("Set a start place, or allow location to find stops near you")
                locPerms.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                return
            }
            Toast.makeText(this, "Finding you…", Toast.LENGTH_SHORT).show()
        }
        val gen = ++searchGen
        Thread {
            var la = lat
            var ln = lng
            if (la == null || ln == null) {
                val loc = Geo.quickLocation(app)
                la = loc?.latitude
                ln = loc?.longitude
            }
            if (la == null || ln == null) {
                runOnUiThread { if (alive()) toast("Couldn't find your location") }
                return@Thread
            }
            val found = try {
                Stops.nearby(app, isBus, la, ln).map { Pair(it.first, it.second as Float?) }
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread { if (alive() && gen == searchGen) showResults(found) }
        }.start()
    }

    private fun showResults(list: List<Pair<Stops.Stop, Float?>>) {
        results.removeAllViews()
        if (list.isEmpty()) {
            val tv = TextView(this)
            tv.text = "No matches"
            tv.setPadding(8, 16, 8, 16)
            results.addView(tv)
            return
        }
        for ((s, dist) in list) {
            val row = layoutInflater.inflate(R.layout.item_stop, results, false)
            row.findViewById<ImageView>(R.id.stop_icon).setImageResource(if (s.isBus) R.drawable.ic_bus else R.drawable.ic_train)
            row.findViewById<TextView>(R.id.stop_name).text = s.name
            val parts = ArrayList<String>()
            if (s.code != null) parts.add("Stop ${s.code}")
            if (dist != null) parts.add(Travel.formatDistance(dist.toInt()))
            row.findViewById<TextView>(R.id.stop_sub).text = parts.joinToString(" · ")
            row.setOnClickListener { pickStop(s) }
            results.addView(row)
        }
    }

    private fun pickStop(s: Stops.Stop) {
        draft = if (s.isBus) {
            draft.copy(
                mode = Route.MODE_BUS, stopCode = s.code ?: "", stationName = "", stopLabel = s.name,
                stopLat = s.lat, stopLng = s.lng, include = emptySet()
            )
        } else {
            draft.copy(
                mode = Route.MODE_TRAIN, stationName = s.name, stopCode = "", stopLabel = s.name,
                stopLat = s.lat, stopLng = s.lng, include = emptySet()
            )
        }
        searchGen++
        handler.removeCallbacks(searchRunnable)
        results.removeAllViews()
        search.setText("")
        handler.removeCallbacks(searchRunnable)
        boardOptions = emptyList()
        bindStop()
        bindInclude()
        fetchBoard()
        recomputeTravel()
    }

    /** Live board for the picked stop -> filter chips (destinations or bus numbers). */
    private fun fetchBoard() {
        if (!draft.hasStop) return
        val gen = ++boardGen
        val isBus = draft.isBus
        val id = if (isBus) draft.stopCode else draft.stationName
        includeStatus.text = "Loading live services…"
        val app = applicationContext
        Thread {
            val board = Trains.fetchStop(app, isBus, id)
            val opts: List<Pair<String, String>> = if (isBus) {
                board.departures.filter { it.route != null }
                    .groupBy { it.route!! }
                    .map { (num, deps) ->
                        val sign = deps.firstNotNullOfOrNull { it.dest }
                        Pair(num, if (sign != null) "$num · $sign" else num)
                    }
                    .sortedWith(Comparator { a, b -> Route.NUMERIC.compare(a.first, b.first) })
            } else {
                board.departures.mapNotNull { it.dest }.distinct().sorted().map { Pair(it, it) }
            }
            runOnUiThread {
                if (!alive() || gen != boardGen) return@runOnUiThread
                boardOptions = opts
                includeStatus.text = when {
                    opts.isEmpty() && board.failed -> "${board.message}. None selected = all."
                    opts.isEmpty() -> "No live services listed right now. None selected = all."
                    isBus -> "Tap the buses to count. None selected = all."
                    else -> "Tap the destinations to count. None selected = all."
                }
                bindInclude()
                if (opts.isEmpty() && !draft.hasStop) includeStatus.text = "Pick a station or stop first"
            }
        }.start()
    }

    // ---------------------------------------------------------------- place
    private fun setPlace(lat: Double, lng: Double, label: String?) {
        val typed = placeName.text?.toString()?.trim().orEmpty()
        val finalLabel = label ?: typed.ifBlank { null }
        draft = draft.copy(placeLat = lat, placeLng = lng, placeLabel = finalLabel)
        placeName.setText(finalLabel ?: "")
        bindPlace()
        recomputeTravel()
    }

    @SuppressLint("MissingPermission")
    private fun useCurrentLocation() {
        if (!Geo.hasFine(this)) {
            toast("Allow precise location first")
            locPerms.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return
        }
        Toast.makeText(this, "Finding you…", Toast.LENGTH_SHORT).show()
        try {
            LocationServices.getFusedLocationProviderClient(this)
                .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
                .addOnSuccessListener { loc ->
                    if (!alive()) return@addOnSuccessListener
                    if (loc == null) {
                        toast("No location fix yet, try again")
                    } else {
                        val typed = placeName.text?.toString()?.trim().orEmpty()
                        setPlace(loc.latitude, loc.longitude, typed.ifBlank { "Current location" })
                        toast("Place set (accuracy ${loc.accuracy.toInt()} m)")
                    }
                }
                .addOnFailureListener { if (alive()) toast("Location failed: ${it.message}") }
        } catch (e: Exception) {
            toast("Location failed: ${e.message}")
        }
    }

    private fun setFromAddress() {
        val text = placeAddress.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            Toast.makeText(this, "Type an address or lat, lng first", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Looking up…", Toast.LENGTH_SHORT).show()
        Places.lookup(this, text) { found ->
            if (!alive()) return@lookup
            if (found == null) {
                toast("Couldn't find that (try lat, lng)")
            } else {
                val typed = placeName.text?.toString()?.trim().orEmpty()
                setPlace(found.lat, found.lng, typed.ifBlank { found.label })
                placeAddress.setText("")
            }
        }
    }

    private fun addCurrentWifi() {
        if (!Geo.hasFine(this)) {
            toast("Reading the Wi-Fi name needs precise location")
            locPerms.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            return
        }
        if (draft.wifiSsids.size >= Route.MAX_SSIDS) {
            toast("Up to ${Route.MAX_SSIDS} networks. Remove one first.")
            return
        }
        Wifi.currentSsid(this) { ssid ->
            if (!alive()) return@currentSsid
            when {
                ssid == null -> toast("Couldn't read the Wi-Fi name. Connect to Wi-Fi and allow precise location.")
                draft.hasSsid(ssid) -> toast("$ssid is already added")
                else -> {
                    draft = draft.copy(wifiSsids = draft.wifiSsids + ssid)
                    bindWifi()
                    toast("Added $ssid")
                }
            }
        }
    }

    // ---------------------------------------------------------------- travel
    private fun recomputeTravel() {
        val key = draft.travelKey()
        if (key.isEmpty() || key == draft.travelFor) {
            computing = false
            bindTravel()
            return
        }
        val gen = ++travelGen
        computing = true
        bindTravel()
        val fromLat = draft.placeLat!!
        val fromLng = draft.placeLng!!
        val toLat = draft.stopLat!!
        val toLng = draft.stopLng!!
        val bike = draft.isBike
        Thread {
            val res = Travel.compute(fromLat, fromLng, toLat, toLng, bike)
            runOnUiThread {
                if (!alive() || gen != travelGen) return@runOnUiThread
                computing = false
                if (draft.travelKey() == key) {
                    draft = draft.copy(travelMinAuto = res.minutes, travelDistM = res.distM, travelFor = key)
                }
                bindTravel()
            }
        }.start()
    }

    // ---------------------------------------------------------------- times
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

    // ---------------------------------------------------------------- order / save / delete
    private fun move(delta: Int) {
        if (RouteStore.move(this, draft.id, delta)) {
            Toast.makeText(this, if (delta < 0) "Moved up" else "Moved down", Toast.LENGTH_SHORT).show()
            Shortcuts.update(applicationContext)
            NextTrainWidget.updateAll(applicationContext)
        } else {
            Toast.makeText(this, if (delta < 0) "Already first" else "Already last", Toast.LENGTH_SHORT).show()
        }
    }

    private fun save() {
        var r = withTextFields()
        if (!r.hasStop) {
            toast(if (r.isBus) "Pick a bus stop first" else "Pick a station first")
            return
        }
        if (r.name.isBlank()) {
            r = r.copy(name = if (r.isBus) "Bus ${r.stopCode}" else r.stationShort)
        }
        if (r.hasPlace && r.placeLabel.isNullOrBlank()) r = r.copy(placeLabel = Geo.formatCoords(r.placeLat!!, r.placeLng!!))
        RouteStore.upsert(this, r)
        val app = applicationContext
        Routes.applyAll(app)
        Shortcuts.update(app)
        // Anything still missing (travel time not worked out yet): finish it in the background.
        Routes.maintainAsync(app) { Routes.applyAll(app) }
        finish()
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_title)
            .setMessage(R.string.delete_body)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                val app = applicationContext
                RouteStore.delete(app, draft.id)
                Routes.cleanUp(app, draft)
                Routes.applyAll(app)
                Shortcuts.update(app)
                finish()
            }
            .show()
    }
}
