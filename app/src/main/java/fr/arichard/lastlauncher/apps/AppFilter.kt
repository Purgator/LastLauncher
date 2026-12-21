package fr.arichard.lastlauncher.apps

/**
 * Parsed ADW/Nova `appfilter.xml`. Pure: no Android types, so unit tests can
 * feed it the same strings a pack ships in assets or `res/xml`.
 *
 * Lookup order for one launchable activity ([Parsed.drawableNames]):
 * 1. calendar prefix for today's day of month
 * 2. exact `package/activity`
 * 3. package-only mapping (activity omitted in the filter)
 */
object AppFilter {

    data class Parsed(
        val byComponent: Map<String, String>,
        val byPackage: Map<String, String>,
        val calendarPrefixByComponent: Map<String, String>,
        val calendarPrefixByPackage: Map<String, String>,
        val iconBacks: List<String>,
        val iconMask: String?,
        val iconUpon: String?,
        val scale: Float,
    ) {
        val hasComposition: Boolean
            get() = iconBacks.isNotEmpty() || iconMask != null || iconUpon != null

        /** Nothing usable was read: no mapping, no calendar, no composition layer. */
        val isEmpty: Boolean
            get() = byComponent.isEmpty() && byPackage.isEmpty() &&
                calendarPrefixByComponent.isEmpty() && calendarPrefixByPackage.isEmpty() &&
                !hasComposition

        fun isCalendar(packageName: String, activityName: String): Boolean =
            calendarPrefix(packageName, activityName) != null

        /**
         * Drawable names to try for one activity, best first: today's calendar
         * drawable (unpadded, then zero-padded), the exact component mapping, the
         * package-only mapping. The caller takes the first one the pack really
         * ships — a calendar prefix whose day drawable is absent falls through
         * to the static mapping.
         */
        fun drawableNames(packageName: String, activityName: String, dayOfMonth: Int): List<String> {
            val names = ArrayList<String>(4)
            calendarPrefix(packageName, activityName)?.let {
                names.addAll(calendarDrawableNames(it, dayOfMonth))
            }
            byComponent["$packageName/$activityName"]?.let { names.add(it) }
            byPackage[packageName]?.let { names.add(it) }
            return names
        }

        private fun calendarPrefix(packageName: String, activityName: String): String? =
            calendarPrefixByComponent["$packageName/$activityName"]
                ?: calendarPrefixByPackage[packageName]
    }

    /**
     * One forward scan, deliberately not a regex over the whole text: on Android
     * `Regex.findAll` builds a new matcher per match and each one copies the input,
     * which is quadratic — a real pack's filter (20 000 items, 3 MB) took minutes
     * and the pack looked like it had never been applied. Tolerant on purpose:
     * packs ship filters a strict XML parser refuses.
     */
    fun parse(xml: String): Parsed {
        val builder = Builder()
        val length = xml.length
        var i = 0
        while (true) {
            val open = xml.indexOf('<', i)
            if (open < 0) break
            if (xml.startsWith("<!--", open)) {
                val end = xml.indexOf("-->", open + 4)
                if (end < 0) break
                i = end + 3
                continue
            }
            var nameEnd = open + 1
            while (nameEnd < length && xml[nameEnd].isLetter()) nameEnd++
            val tag = xml.substring(open + 1, nameEnd).lowercase()
            if (tag !in TAGS) {
                i = open + 1
                continue
            }
            val close = xml.indexOf('>', nameEnd)
            if (close < 0) break
            builder.accept(tag, attrsOf(xml.substring(nameEnd, close)))
            i = close + 1
        }
        return builder.build()
    }

    fun acceptXmlTag(builder: Builder, tag: String, attrs: Map<String, String>) {
        builder.accept(tag.lowercase(), attrs)
    }

    class Builder {
        private val byComponent = LinkedHashMap<String, String>()
        private val byPackage = LinkedHashMap<String, String>()
        private val calendarByComponent = LinkedHashMap<String, String>()
        private val calendarByPackage = LinkedHashMap<String, String>()
        private val iconBacks = ArrayList<String>()
        private var iconMask: String? = null
        private var iconUpon: String? = null
        private var scale = 1f

        fun accept(tag: String, attrs: Map<String, String>) {
            when (tag) {
                "item" -> {
                    val drawable = attrs["drawable"] ?: return
                    if (drawable.isEmpty()) return
                    val component = parseComponent(attrs["component"] ?: return) ?: return
                    if (component.second != null) {
                        byComponent["${component.first}/${component.second}"] = drawable
                    } else {
                        byPackage[component.first] = drawable
                    }
                }
                "calendar" -> {
                    val prefix = attrs["prefix"] ?: return
                    if (prefix.isEmpty()) return
                    val component = parseComponent(attrs["component"] ?: return) ?: return
                    if (component.second != null) {
                        calendarByComponent["${component.first}/${component.second}"] = prefix
                    } else {
                        calendarByPackage[component.first] = prefix
                    }
                }
                "iconback" -> {
                    attrs.entries
                        .filter { it.key.startsWith("img") }
                        .sortedBy { it.key.removePrefix("img").toIntOrNull() ?: Int.MAX_VALUE }
                        .map { it.value }
                        .filter { it.isNotEmpty() }
                        .forEach { iconBacks.add(it) }
                }
                "iconmask" -> iconMask = firstImg(attrs) ?: iconMask
                "iconupon" -> iconUpon = firstImg(attrs) ?: iconUpon
                "scale" -> attrs["factor"]?.toFloatOrNull()?.let { factor ->
                    if (factor > 0f) scale = factor.coerceIn(0.1f, 1.5f)
                }
            }
        }

        fun build(): Parsed = Parsed(
            byComponent = byComponent,
            byPackage = byPackage,
            calendarPrefixByComponent = calendarByComponent,
            calendarPrefixByPackage = calendarByPackage,
            iconBacks = iconBacks.distinct(),
            iconMask = iconMask,
            iconUpon = iconUpon,
            scale = scale,
        )
    }

    /** Unpadded day first (`cal_3`), then zero-padded (`cal_03`). */
    fun calendarDrawableNames(prefix: String, dayOfMonth: Int): List<String> {
        val day = dayOfMonth.coerceIn(1, 31)
        val plain = prefix + day
        val padded = prefix + day.toString().padStart(2, '0')
        return if (plain == padded) listOf(plain) else listOf(plain, padded)
    }

    /**
     * `ComponentInfo{pkg/cls}`, `{pkg/cls}`, or `pkg/cls`. A leading `.` on the
     * activity is expanded with the package. Activity may be omitted.
     */
    fun parseComponent(raw: String): Pair<String, String?>? {
        var s = raw.trim()
        if (s.startsWith("ComponentInfo{") && s.endsWith("}")) {
            s = s.substring("ComponentInfo{".length, s.length - 1)
        } else if (s.startsWith("{") && s.endsWith("}")) {
            s = s.substring(1, s.length - 1)
        }
        if (s.isEmpty()) return null
        val slash = s.indexOf('/')
        if (slash < 0) return s to null
        val pkg = s.substring(0, slash)
        if (pkg.isEmpty()) return null
        var activity = s.substring(slash + 1)
        if (activity.startsWith(".")) activity = pkg + activity
        return pkg to activity.ifEmpty { null }
    }

    private fun firstImg(attrs: Map<String, String>): String? =
        attrs["img1"]?.takeIf { it.isNotEmpty() }
            ?: attrs.entries.firstOrNull { it.key.startsWith("img") && it.value.isNotEmpty() }?.value

    private fun attrsOf(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val matcher = ATTR.matcher(raw)
        while (matcher.find()) {
            // Group 2 = a "double-quoted" value, group 3 = a 'single-quoted' one.
            out[matcher.group(1) ?: continue] = matcher.group(2) ?: matcher.group(3) ?: ""
        }
        return out
    }

    private val TAGS = setOf("item", "calendar", "iconback", "iconmask", "iconupon", "scale")
    private val ATTR = java.util.regex.Pattern.compile(
        """([A-Za-z_:][\w:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')"""
    )
}
