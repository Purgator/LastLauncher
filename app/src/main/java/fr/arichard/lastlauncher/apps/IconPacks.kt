package fr.arichard.lastlauncher.apps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import org.xmlpull.v1.XmlPullParser

/**
 * Installed icon packs and the drawables they supply. Discovery and resource
 * reads stay off the UI thread; [LoadedIconPack.resolve] is called from the
 * app-repo executor while warming [AppRepository]'s icon cache.
 */
object IconPacks {

    val THEME_ACTIONS = listOf(
        "org.adw.launcher.THEMES",
        "com.gau.go.launcherex.theme",
        "com.novalauncher.THEME",
        "com.anddoes.launcher.THEME",
        "com.teslacoilsw.launcher.THEME",
    )

    data class PackInfo(
        val packageName: String,
        val label: String,
        val icon: Drawable?,
    )

    fun installed(context: Context): List<PackInfo> {
        val pm = context.packageManager
        val seen = LinkedHashSet<String>()
        val packs = ArrayList<PackInfo>()
        for (action in THEME_ACTIONS) {
            val intent = Intent(action)
            val matches = try {
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            } catch (e: Exception) {
                emptyList()
            }
            for (ri in matches) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == context.packageName || !seen.add(pkg)) continue
                if (!hasAppFilter(pm, pkg)) continue
                val label = try {
                    ri.loadLabel(pm).toString()
                } catch (e: Exception) {
                    pkg
                }
                val icon = try {
                    ri.loadIcon(pm)
                } catch (e: Exception) {
                    null
                }
                packs.add(PackInfo(pkg, label, icon))
            }
        }
        return packs.sortedBy { it.label.lowercase() }
    }

    fun load(context: Context, packageName: String): LoadedIconPack? {
        if (packageName.isEmpty()) return null
        return try {
            val pm = context.packageManager
            val res = pm.getResourcesForApplication(packageName)
            val parsed = readFilter(res, packageName) ?: return null
            LoadedIconPack(packageName, parsed, res, context.resources)
        } catch (e: PackageManager.NameNotFoundException) {
            null // not installed (any more): expected, system icons until it returns
        } catch (e: Throwable) {
            // Throwable: a pack is someone else's file — a regex stack overflow or an
            // out-of-memory on a huge filter must not kill the repo executor.
            Log.w(TAG, "Could not load icon pack $packageName", e)
            null
        }
    }

    fun labelOf(context: Context, packageName: String): String? {
        if (packageName.isEmpty()) return null
        return try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        } catch (e: Exception) {
            null
        }
    }

    /** Existence only: parsing a big pack's filter just to list it made the picker lag. */
    private fun hasAppFilter(pm: PackageManager, packageName: String): Boolean = try {
        val res = pm.getResourcesForApplication(packageName)
        res.getIdentifier("appfilter", "xml", packageName) != 0 || assetExists(res)
    } catch (e: Exception) {
        false
    }

    private fun assetExists(res: Resources): Boolean = try {
        res.assets.open("appfilter.xml").close()
        true
    } catch (e: Exception) {
        false
    }

    /**
     * assets/appfilter.xml first, res/xml/appfilter.xml when the asset is absent
     * OR yields nothing (a stub, an encoding the text reader cannot follow).
     */
    private fun readFilter(res: Resources, packageName: String): AppFilter.Parsed? {
        val fromAssets = readAssets(res)
        if (fromAssets != null && !fromAssets.isEmpty) return fromAssets
        return readXmlResource(res, packageName)?.takeUnless { it.isEmpty } ?: fromAssets
    }

    private fun readAssets(res: Resources): AppFilter.Parsed? = try {
        res.assets.open("appfilter.xml").bufferedReader().use { AppFilter.parse(it.readText()) }
    } catch (e: java.io.IOException) {
        null // no such asset
    } catch (e: Throwable) {
        Log.w(TAG, "Unreadable assets/appfilter.xml", e)
        null
    }

    private fun readXmlResource(res: Resources, packageName: String): AppFilter.Parsed? {
        val id = res.getIdentifier("appfilter", "xml", packageName)
        if (id == 0) return null
        val parser = res.getXml(id)
        return try {
            parseXml(parser)
        } catch (e: Throwable) {
            Log.w(TAG, "Bad appfilter.xml in $packageName", e)
            null
        } finally {
            parser.close()
        }
    }

    private fun parseXml(parser: XmlResourceParser): AppFilter.Parsed {
        val builder = AppFilter.Builder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                val attrs = LinkedHashMap<String, String>()
                for (i in 0 until parser.attributeCount) {
                    attrs[parser.getAttributeName(i)] = parser.getAttributeValue(i)
                }
                AppFilter.acceptXmlTag(builder, parser.name, attrs)
            }
            event = parser.next()
        }
        return builder.build()
    }

    private const val TAG = "IconPacks"
}

/** One pack, read once. Not thread-safe: [AppRepository]'s executor is its only caller. */
class LoadedIconPack(
    val packageName: String,
    val filter: AppFilter.Parsed,
    private val packResources: Resources,
    private val hostResources: Resources,
) {
    private val drawableCache = HashMap<String, Drawable>()
    private var maskBitmap: Bitmap? = null
    private var maskRead = false
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    }

    val hasCalendars: Boolean
        get() = filter.calendarPrefixByComponent.isNotEmpty() ||
            filter.calendarPrefixByPackage.isNotEmpty()

    fun isCalendar(entry: AppEntry): Boolean =
        filter.isCalendar(entry.packageName, entry.activityName)

    fun resolve(entry: AppEntry, systemIcon: Drawable, dayOfMonth: Int): Drawable {
        mapped(entry, dayOfMonth)?.let { return it }
        if (!filter.hasComposition) return systemIcon
        return compose(entry.packageName, systemIcon)
    }

    /** The pack's own drawable for [entry], or null when the pack does not name it. */
    fun mapped(entry: AppEntry, dayOfMonth: Int): Drawable? {
        for (name in filter.drawableNames(entry.packageName, entry.activityName, dayOfMonth)) {
            drawable(name)?.let { return it }
        }
        return null
    }

    private fun drawable(name: String): Drawable? {
        drawableCache[name]?.let { return it }
        val drawableId = packResources.getIdentifier(name, "drawable", packageName)
        val id = if (drawableId != 0) drawableId
        else packResources.getIdentifier(name, "mipmap", packageName)
        if (id == 0) return null
        val loaded = try {
            packResources.getDrawable(id, null)
        } catch (e: Throwable) { // incl. out-of-memory on one absurd image: skip that icon
            null
        } ?: return null
        return bounded(loaded).also { drawableCache[name] = it }
    }

    /** A pack may ship artwork of any size; an oversized one is kept at icon size. */
    private fun bounded(drawable: Drawable): Drawable {
        if (drawable.intrinsicWidth <= MAX_PX && drawable.intrinsicHeight <= MAX_PX) return drawable
        val bitmap = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        drawFull(drawable, Canvas(bitmap), ICON_PX)
        return BitmapDrawable(hostResources, bitmap)
    }

    /**
     * An app the pack does not name: back, then the system icon scaled and cut by
     * the mask, then the overlay. The mask cuts the icon ONLY (its own layer) —
     * punched through the whole canvas it would also eat a back larger than its hole.
     */
    private fun compose(packageName: String, systemIcon: Drawable): Drawable {
        val size = ICON_PX
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (filter.iconBacks.isNotEmpty()) {
            val index = (packageName.hashCode() and Int.MAX_VALUE) % filter.iconBacks.size
            drawable(filter.iconBacks[index])?.let { drawFull(it, canvas, size) }
        }
        val mask = mask()
        val layer = if (mask != null) {
            canvas.saveLayer(0f, 0f, size.toFloat(), size.toFloat(), null)
        } else -1
        val scaled = (size * filter.scale).toInt().coerceIn(1, size)
        val inset = (size - scaled) / 2
        systemIcon.setBounds(inset, inset, inset + scaled, inset + scaled)
        systemIcon.draw(canvas)
        if (mask != null) {
            canvas.drawBitmap(mask, 0f, 0f, maskPaint)
            canvas.restoreToCount(layer)
        }
        filter.iconUpon?.let { name -> drawable(name)?.let { drawFull(it, canvas, size) } }
        return BitmapDrawable(hostResources, bitmap)
    }

    private fun mask(): Bitmap? {
        if (!maskRead) {
            maskRead = true
            maskBitmap = filter.iconMask?.let { drawable(it) }?.let { mask ->
                Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
                    .also { drawFull(mask, Canvas(it), ICON_PX) }
            }
        }
        return maskBitmap
    }

    private fun drawFull(drawable: Drawable, canvas: Canvas, size: Int) {
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
    }

    companion object {
        /** Largest icon on the home is 54 dp: 192 px covers it up to 3.5x density. */
        private const val ICON_PX = 192
        private const val MAX_PX = 512
    }
}
