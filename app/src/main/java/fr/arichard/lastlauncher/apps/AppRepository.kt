package fr.arichard.lastlauncher.apps

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import fr.arichard.lastlauncher.settings.Prefs
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * In-memory catalog of every launchable app. Loaded once on startup, refreshed when
 * packages change; the UI thread only ever reads immutable snapshots, so the home
 * screen never blocks on the PackageManager.
 */
class AppRepository(private val context: Context) {

    @Volatile
    var apps: List<AppEntry> = emptyList()
        private set

    /** Prediction base scores (pkg -> score) used to rank equal search matches. */
    @Volatile
    var usageBoost: Map<String, Double> = emptyMap()

    private val iconCache = ConcurrentHashMap<String, Drawable>()
    private val iconLoads = ConcurrentHashMap.newKeySet<String>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "app-repo").apply { priority = Thread.NORM_PRIORITY - 1 }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    // Icon-pack state: written on the repo executor only.

    /** Package the cached icons were built with; "" = system icons, null = not read yet. */
    private var appliedPack: String? = null
    private var loadedPack: LoadedIconPack? = null

    /** Day of month the calendar icons were built for. */
    private var loadedDay: Int = 0

    /**
     * What the chosen pack did, for the settings summary: without it a pack that
     * cannot be read, or that names none of the installed apps, looks exactly like
     * a pack that was never applied.
     */
    data class IconPackStatus(
        val packageName: String,
        /** False when the pack is not installed or its filter could not be read. */
        val loaded: Boolean,
        /** Apps showing an icon of the pack itself (not a merely dressed system icon). */
        val themed: Int,
        val total: Int,
        /** The pack dresses the apps it does not name (back / mask / overlay). */
        val dressesOthers: Boolean,
    )

    /** Status of the applied pack; null with system icons or before the first load. */
    @Volatile
    var iconPackStatus: IconPackStatus? = null
        private set

    fun addListener(listener: () -> Unit) = listeners.add(listener)
    fun removeListener(listener: () -> Unit) = listeners.remove(listener)

    /**
     * Reloads the app list in the background and notifies listeners on the main thread.
     * [changedPackage] is the package a package broadcast was about: its icons are
     * rebuilt (an update may ship a new one), and when it is the chosen icon pack
     * the pack is re-read and every icon rebuilt.
     */
    fun load(changedPackage: String? = null) {
        executor.execute {
            try {
                reload(changedPackage)
            } catch (e: Exception) {
                Log.w(TAG, "App list load failed", e)
            }
        }
    }

    /**
     * Applies the chosen icon pack when the preference changed (settings picker,
     * backup import). No-op while the same choice is already applied — a pack that
     * is not installed included: its return arrives as a package change.
     */
    fun syncIconPack() {
        executor.execute {
            try {
                val wanted = Prefs(context).iconPackPackage
                if (appliedPack == null || wanted == appliedPack) return@execute
                applyPack(wanted)
                rebuildIcons(apps)
                updatePackStatus(apps)
                notifyListeners()
            } catch (e: Exception) {
                Log.w(TAG, "Icon pack sync failed", e)
            }
        }
    }

    /** Calendar icons follow the date: rebuilds those, and only when the day moved. */
    fun refreshCalendarIcons() {
        executor.execute {
            try {
                val pack = loadedPack ?: return@execute
                if (!pack.hasCalendars) return@execute
                val day = LocalDate.now().dayOfMonth
                if (day == loadedDay) return@execute
                loadedDay = day
                val dated = apps.filter { pack.isCalendar(it) }
                if (dated.isEmpty()) return@execute
                rebuildIcons(dated)
                notifyListeners()
            } catch (e: Exception) {
                Log.w(TAG, "Calendar icon refresh failed", e)
            }
        }
    }

    private fun reload(changedPackage: String?) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
        val list = resolved.mapNotNull { ri ->
            val ai = ri.activityInfo ?: return@mapNotNull null
            if (ai.packageName == context.packageName) return@mapNotNull null
            AppEntry(ai.packageName, ai.name, ri.loadLabel(pm).toString())
        }.distinctBy { it.componentKey }
            .sortedBy { it.normalizedLabel }
        apps = list
        iconCache.keys.retainAll(list.map { it.componentKey }.toSet())
        notifyListeners()
        val wanted = Prefs(context).iconPackPackage
        if (wanted != appliedPack || (wanted.isNotEmpty() && wanted == changedPackage)) {
            // First load, or the pack itself was installed / updated / removed.
            applyPack(wanted)
            rebuildIcons(list)
        } else {
            if (changedPackage != null) {
                rebuildIcons(list.filter { it.packageName == changedPackage })
            }
            // Warm the icon cache so scrolling the list never hits the PackageManager.
            for (entry in list) {
                if (!iconCache.containsKey(entry.componentKey)) loadIcon(entry)
            }
        }
        updatePackStatus(list)
        notifyListeners()
    }

    private fun notifyListeners() {
        mainHandler.post { listeners.forEach { it() } }
    }

    private fun applyPack(wanted: String) {
        appliedPack = wanted
        iconPackStatus = null
        loadedPack = IconPacks.load(context, wanted)
        loadedDay = LocalDate.now().dayOfMonth
    }

    /** Cheap after a rebuild: every drawable it asks for is in the pack's own cache. */
    private fun updatePackStatus(list: List<AppEntry>) {
        val wanted = appliedPack.orEmpty()
        val pack = loadedPack
        iconPackStatus = when {
            wanted.isEmpty() -> null
            pack == null -> IconPackStatus(wanted, loaded = false, themed = 0, total = list.size, dressesOthers = false)
            else -> IconPackStatus(
                wanted, loaded = true,
                themed = list.count { pack.mapped(it, loadedDay) != null },
                total = list.size,
                dressesOthers = pack.filter.hasComposition,
            )
        }
    }

    /**
     * Builds the icons of [entries] again and swaps each one in place, so the UI
     * keeps showing the previous icon until its replacement is ready (no blank
     * frame). The caller notifies once when the batch is done.
     */
    private fun rebuildIcons(entries: List<AppEntry>) {
        for (entry in entries) {
            val icon = buildIcon(entry)
            if (icon != null) iconCache[entry.componentKey] = icon
            else iconCache.remove(entry.componentKey)
        }
    }

    /**
     * A drawable the caller may bind to one view, or null if not warmed yet (an
     * async load is then kicked off). Each call returns its own instance: pack
     * drawables are arbitrary, and one without an intrinsic size takes the bounds
     * of whichever ImageView laid it out last.
     */
    fun icon(entry: AppEntry): Drawable? {
        iconCache[entry.componentKey]?.let { return copyIcon(it) }
        if (iconLoads.add(entry.componentKey)) {
            executor.execute {
                try {
                    loadIcon(entry)
                } finally {
                    iconLoads.remove(entry.componentKey)
                }
            }
        }
        return null
    }

    /** Loads (and caches) an icon unless it is cached already; repo executor only. */
    private fun loadIcon(entry: AppEntry) {
        if (iconCache.containsKey(entry.componentKey)) return
        buildIcon(entry)?.let { iconCache[entry.componentKey] = it }
    }

    /** The icon of [entry] under the applied pack; repo executor only. */
    private fun buildIcon(entry: AppEntry): Drawable? = try {
        val system = context.packageManager.getActivityIcon(
            android.content.ComponentName(entry.packageName, entry.activityName)
        )
        loadedPack?.resolve(entry, system, loadedDay) ?: system
    } catch (e: Exception) {
        null
    }

    private fun copyIcon(icon: Drawable): Drawable =
        icon.constantState?.newDrawable(context.resources) ?: icon

    fun visibleApps(hidden: Set<String>): List<AppEntry> =
        apps.filter { it.packageName !in hidden }

    fun byPackage(pkg: String): AppEntry? = apps.firstOrNull { it.packageName == pkg }

    fun byComponentKey(key: String): AppEntry? = apps.firstOrNull { it.componentKey == key }

    /**
     * Ranks apps against [query]: prefix > word prefix > initials > substring >
     * subsequence; ties broken by how often the user opens the app.
     */
    fun search(query: String, hidden: Set<String>): List<AppEntry> {
        val q = AppEntry.normalize(query)
        if (q.isEmpty()) return visibleApps(hidden)
        val boost = usageBoost
        return apps.asSequence()
            .filter { it.packageName !in hidden }
            .mapNotNull { entry ->
                val score = matchScore(entry, q)
                if (score <= 0) null else Triple(entry, score, boost[entry.packageName] ?: 0.0)
            }
            .sortedWith(
                compareByDescending<Triple<AppEntry, Int, Double>> { it.second }
                    .thenByDescending { it.third }
                    .thenBy { it.first.normalizedLabel }
            )
            .map { it.first }
            .toList()
    }

    private fun matchScore(entry: AppEntry, q: String): Int {
        val n = entry.normalizedLabel
        return when {
            n.startsWith(q) -> 100
            n.split(' ', '-', '.').any { it.startsWith(q) } -> 80
            entry.initials.startsWith(q) -> 65
            n.contains(q) -> 50
            entry.packageTokens.any { it.startsWith(q) } -> 45
            isSubsequence(q, n) -> 20
            else -> 0
        }
    }

    private fun isSubsequence(needle: String, haystack: String): Boolean {
        if (needle.length > haystack.length) return false
        var i = 0
        for (c in haystack) {
            if (i < needle.length && needle[i] == c) i++
        }
        return i == needle.length
    }

    private companion object {
        const val TAG = "AppRepository"
    }
}
