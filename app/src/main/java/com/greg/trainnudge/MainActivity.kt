package com.greg.trainnudge

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROUTE = "route"
        const val EXTRA_REFRESH = "refresh"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var heroId: String? = null
    @Volatile private var fetching = false
    private var binding = false
    /** Route ids + names the hero buttons were built for. */
    private var heroSignature = ""
    private val heroButtonIds = LinkedHashMap<Int, String>()

    private lateinit var heroToggle: MaterialButtonToggleGroup
    private lateinit var heroToggleScroll: View
    private lateinit var heroRoute: TextView
    private lateinit var heroBig: TextView
    private lateinit var heroThen: TextView
    private lateinit var heroStatus: Chip
    private lateinit var heroMessage: TextView
    private lateinit var heroUpdated: TextView
    private lateinit var refreshBtn: MaterialButton
    private lateinit var setupCard: View
    private lateinit var setupRows: LinearLayout
    private lateinit var routesList: LinearLayout
    private lateinit var fab: ExtendedFloatingActionButton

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
        heroToggleScroll = findViewById(R.id.hero_toggle_scroll)
        heroRoute = findViewById(R.id.hero_route)
        heroBig = findViewById(R.id.hero_big)
        heroThen = findViewById(R.id.hero_then)
        heroStatus = findViewById(R.id.hero_status)
        heroMessage = findViewById(R.id.hero_message)
        heroUpdated = findViewById(R.id.hero_updated)
        refreshBtn = findViewById(R.id.btn_refresh)
        setupCard = findViewById(R.id.setup_card)
        setupRows = findViewById(R.id.setup_rows)
        routesList = findViewById(R.id.routes_list)
        fab = findViewById(R.id.fab_add)

        heroId = intent?.getStringExtra(EXTRA_ROUTE)

        heroToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || binding) return@addOnButtonCheckedListener
            val id = heroButtonIds[checkedId] ?: return@addOnButtonCheckedListener
            if (id != heroId) {
                heroId = id
                renderHero()
                fetchHero()
            }
        }

        refreshBtn.setOnClickListener { fetchHero() }
        findViewById<MaterialButton>(R.id.btn_test).setOnClickListener { sendTest() }
        fab.setOnClickListener { openEditor(null) }

        // Shrink the "+ Route" button while scrolling down, extend it again going up.
        findViewById<NestedScrollView>(R.id.main_scroll).setOnScrollChangeListener(
            NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                if (scrollY > oldScrollY + 8) {
                    fab.shrink()
                } else if (scrollY < oldScrollY - 8) {
                    fab.extend()
                }
            }
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_ROUTE)?.let { heroId = it }
        renderHero()
        fetchHero()
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
        buildRouteCards()
        renderHero()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 30_000L)
        // Fetch fresh data for the hero route whenever the app is opened.
        fetchHero()
        // Keep background machinery in step with settings/permissions.
        Routes.applyAll(applicationContext)
        Shortcuts.update(applicationContext)
        Routes.maintainAsync(applicationContext) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    buildRouteCards()
                    renderHero()
                }
            }
        }
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun openEditor(routeId: String?) {
        val i = Intent(this, RouteEditorActivity::class.java)
        if (routeId != null) i.putExtra(RouteEditorActivity.EXTRA_ROUTE_ID, routeId)
        startActivity(i)
    }

    /** The route shown in the hero card: the one picked, else the relevant one. */
    private fun heroRouteNow(): Route? {
        val picked = RouteStore.load(this, heroId)
        if (picked != null) return picked
        val r = Routes.relevant(this)
        heroId = r?.id
        return r
    }

    // --- Hero card ---
    private fun fetchHero() {
        if (fetching) return
        val route = heroRouteNow() ?: return
        fetching = true
        refreshBtn.isEnabled = false
        val app = applicationContext
        Thread {
            try {
                Trains.fetch(app, route)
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

    /** One toggle button per route, rebuilt only when routes are added/renamed/reordered. */
    private fun buildHeroButtons(routes: List<Route>) {
        val sig = routes.joinToString("|") { it.id + ":" + it.name }
        if (sig == heroSignature) return
        heroSignature = sig
        binding = true
        heroToggle.removeAllViews()
        heroButtonIds.clear()
        for (r in routes) {
            val b = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            b.id = View.generateViewId()
            b.text = r.name.ifBlank { "Route" }
            heroToggle.addView(
                b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            heroButtonIds[b.id] = r.id
        }
        binding = false
        heroToggleScroll.visibility = if (routes.size > 1) View.VISIBLE else View.GONE
    }

    private fun renderHero() {
        val routes = RouteStore.loadAll(this)
        buildHeroButtons(routes)
        val route = heroRouteNow()
        heroStatus.visibility = View.GONE
        heroThen.visibility = View.VISIBLE
        heroMessage.visibility = View.GONE
        if (route == null) {
            heroRoute.text = "No routes yet"
            heroBig.text = "–"
            heroThen.text = "Tap + Route to add one"
            heroUpdated.text = ""
            return
        }
        binding = true
        heroButtonIds.entries.firstOrNull { it.value == route.id }?.let { heroToggle.check(it.key) }
        binding = false

        val now = System.currentTimeMillis()
        heroRoute.text = route.lineLabel()
        val board = Trains.cached(this, route)
        val kind = if (route.isBus) "bus" else "train"

        if (board == null) {
            heroBig.text = "–"
            heroThen.text = if (route.hasStop) "No times yet" else "Tap the route below to pick a stop"
            heroUpdated.text = if (fetching) "Checking…" else ""
            return
        }
        heroUpdated.text = "Updated ${Trains.clock(board.fetchedAt)}"

        if (board.stale(now)) {
            heroBig.text = "–"
            heroThen.text = "Times are out of date"
            return
        }
        if (board.textMode) {
            heroBig.text = "–"
            heroThen.visibility = View.GONE
            heroMessage.text = board.message
            heroMessage.visibility = View.VISIBLE
            return
        }

        val catchable = Trains.catchable(board, route, now)
        val first = catchable.firstOrNull()
        val extra = ArrayList<String>()
        if (first == null) {
            heroBig.text = "–"
            val next = Trains.matching(board, route).firstOrNull { !it.cancelled && it.dueMs > now }
            val none = if (route.isBus) "No more buses you can catch soon" else "No more trains you can catch soon"
            heroThen.text = if (next != null) "$none · next ${Trains.clock(next.dueMs)}" else none
        } else {
            heroBig.text = "${Trains.minutesUntil(first.dueMs, now)} min"
            val what = if (route.isBus) Trains.headline(first, route) else "${Trains.clock(first.dueMs)} $kind"
            val second = catchable.getOrNull(1)
            heroThen.text = if (second != null) {
                "$what · then ${Trains.minutesUntil(second.dueMs, now)} min"
            } else {
                what
            }
            val phrase = Trains.statusPhrase(first, route.isBus)
            heroStatus.text = phrase.replaceFirstChar { it.uppercase() }
            heroStatus.visibility = View.VISIBLE
        }
        Trains.matching(board, route)
            .filter { it.cancelled && it.dueMs >= now - 60_000L && it.dueMs <= now + 45 * 60_000L }
            .forEach { extra.add("${Trains.clock(it.key)} cancelled") }
        board.alert?.let { extra.add(it) }
        if (board.failed) extra.add("Couldn't refresh, showing the last times")
        if (extra.isNotEmpty()) {
            heroMessage.text = extra.joinToString("\n")
            heroMessage.visibility = View.VISIBLE
        }
    }

    // --- Route cards ---
    private fun buildRouteCards() {
        routesList.removeAllViews()
        for (r in RouteStore.loadAll(this)) {
            val card = layoutInflater.inflate(R.layout.card_route, routesList, false)
            card.findViewById<TextView>(R.id.route_name).text = r.name.ifBlank { "Route" }
            card.findViewById<ImageView>(R.id.route_mode_icon)
                .setImageResource(if (r.isBus) R.drawable.ic_bus else R.drawable.ic_train)
            card.findViewById<TextView>(R.id.route_line).text = r.lineLabel()
            card.findViewById<ImageView>(R.id.route_travel_icon)
                .setImageResource(if (r.isBike) R.drawable.ic_bike else R.drawable.ic_walk)
            val place = when {
                !r.hasPlace -> "place not set"
                r.placeLabel != null -> r.placeLabel
                else -> Geo.formatCoords(r.placeLat!!, r.placeLng!!)
            }
            val wifi = if (r.wifiSsids.isNotEmpty() && r.usesWifi) " · Wi-Fi" else ""
            card.findViewById<TextView>(R.id.route_travel).text = "${r.travelMin} min · $place$wifi"
            val summary = card.findViewById<TextView>(R.id.route_summary)
            summary.text = summaryText(r)
            val sw = card.findViewById<MaterialSwitch>(R.id.route_enabled)
            sw.isChecked = r.enabled
            sw.setOnCheckedChangeListener { _, on ->
                RouteStore.setEnabled(this, r.id, on)
                RouteStore.load(this, r.id)?.let { summary.text = summaryText(it) }
                afterChange()
            }
            card.setOnClickListener { openEditor(r.id) }
            routesList.addView(card)
        }
    }

    private fun summaryText(r: Route): String {
        if (!r.enabled) return "Off"
        return Geo.describeWindow(r.days, r.startMin, r.endMin)
    }

    private fun sendTest() {
        if (!Notifier.canNotify(this)) {
            toast("Allow notifications first")
            return
        }
        val route = heroRouteNow()
        if (route == null || !route.hasStop) {
            toast("Add a route with a stop first")
            return
        }
        Toast.makeText(this, "Sending test notification…", Toast.LENGTH_SHORT).show()
        val app = applicationContext
        val id = route.id
        Thread {
            try { Routes.trigger(app, id, force = true) } catch (e: Exception) { }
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
        Routes.applyAll(applicationContext)
        Shortcuts.update(applicationContext)
        renderHero()
    }
}
