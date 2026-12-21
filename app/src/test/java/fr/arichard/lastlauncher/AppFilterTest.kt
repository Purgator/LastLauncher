package fr.arichard.lastlauncher

import fr.arichard.lastlauncher.apps.AppFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppFilterTest {

    @Test
    fun mapsComponentInfoEntriesAndFallsBackToPackage() {
        val parsed = AppFilter.parse(
            """
            <resources>
              <item component="ComponentInfo{com.android.chrome/com.google.android.apps.chrome.Main}" drawable="chrome"/>
              <item component="ComponentInfo{com.example.app}" drawable="example"/>
            </resources>
            """.trimIndent()
        )
        assertEquals(
            listOf("chrome"),
            parsed.drawableNames("com.android.chrome", "com.google.android.apps.chrome.Main", 1),
        )
        assertEquals(
            listOf("example"),
            parsed.drawableNames("com.example.app", "com.example.app.Other", 1),
        )
        assertTrue(parsed.drawableNames("com.missing", "Main", 1).isEmpty())
    }

    @Test
    fun calendarPrefixWinsOverAStaticMapping() {
        val parsed = AppFilter.parse(
            """
            <resources>
              <calendar component="ComponentInfo{com.google.android.calendar/com.android.calendar.LaunchActivity}" prefix="calendar_"/>
              <item component="ComponentInfo{com.google.android.calendar/com.android.calendar.LaunchActivity}" drawable="calendar_static"/>
            </resources>
            """.trimIndent()
        )
        // The static mapping stays as the fallback for a day the pack does not ship.
        assertEquals(
            listOf("calendar_9", "calendar_09", "calendar_static"),
            parsed.drawableNames(
                "com.google.android.calendar",
                "com.android.calendar.LaunchActivity",
                9,
            ),
        )
        assertTrue(parsed.isCalendar("com.google.android.calendar", "com.android.calendar.LaunchActivity"))
        assertFalse(parsed.isCalendar("com.google.android.calendar", "com.android.calendar.Other"))
        assertEquals(listOf("calendar_9", "calendar_09"), AppFilter.calendarDrawableNames("calendar_", 9))
        assertEquals(listOf("calendar_19"), AppFilter.calendarDrawableNames("calendar_", 19))
    }

    @Test
    fun readsBacksMaskUponAndScale() {
        val parsed = AppFilter.parse(
            """
            <resources>
              <!-- theme extras -->
              <iconback img2="back_b" img1="back_a"/>
              <iconmask img1="mask"/>
              <iconupon img1="upon"/>
              <scale factor="0.7"/>
            </resources>
            """.trimIndent()
        )
        assertEquals(listOf("back_a", "back_b"), parsed.iconBacks)
        assertEquals("mask", parsed.iconMask)
        assertEquals("upon", parsed.iconUpon)
        assertEquals(0.7f, parsed.scale)
        assertTrue(parsed.hasComposition)
    }

    @Test
    fun expandsRelativeActivityNamesAndIgnoresBrokenScale() {
        val parsed = AppFilter.parse(
            """
            <resources>
              <item component="ComponentInfo{com.foo/.Main}" drawable="foo"/>
              <scale factor="nope"/>
            </resources>
            """.trimIndent()
        )
        assertEquals(listOf("foo"), parsed.drawableNames("com.foo", "com.foo.Main", 1))
        assertEquals(1f, parsed.scale)
        assertFalse(parsed.hasComposition)
    }

    @Test
    fun componentMappingComesBeforeThePackageOne() {
        val parsed = AppFilter.parse(
            """
            <resources>
              <item component="ComponentInfo{com.foo}" drawable="foo_any"/>
              <item component="ComponentInfo{com.foo/com.foo.Main}" drawable="foo_main"/>
              <calendar component="ComponentInfo{com.cal}" prefix="cal_"/>
            </resources>
            """.trimIndent()
        )
        assertEquals(listOf("foo_main", "foo_any"), parsed.drawableNames("com.foo", "com.foo.Main", 1))
        assertEquals(listOf("cal_31"), parsed.drawableNames("com.cal", "com.cal.Any", 31))
        assertTrue(parsed.isCalendar("com.cal", "com.cal.Any"))
    }

    @Test
    fun aFilterWithNothingUsableIsEmpty() {
        assertTrue(AppFilter.parse("<resources><!-- <item component='a/b' drawable='c'/> --></resources>").isEmpty)
        assertTrue(AppFilter.parse("not xml at all").isEmpty)
        assertFalse(AppFilter.parse("<resources><iconback img1='back'/></resources>").isEmpty)
        assertFalse(AppFilter.parse("<resources><calendar component='a.b' prefix='cal_'/></resources>").isEmpty)
    }

    @Test
    fun scansAPackSizedFilterWithCommentsAndOddMarkup() {
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n<items>ignored</items>\n")
            for (i in 0 until 20_000) {
                append("  <!-- App $i <item component=\"dead$i/x\" drawable=\"dead\"/> -->\n")
                append("  <ITEM\n    component=\"ComponentInfo{com.v$i/com.v$i.Main}\"\n    drawable=\"icon_$i\"></ITEM>\n")
            }
            append("<scale factor=\"0.8\"/>\n<!-- unterminated")
        }
        val parsed = AppFilter.parse(xml)
        assertEquals(20_000, parsed.byComponent.size)
        assertEquals("icon_19999", parsed.byComponent["com.v19999/com.v19999.Main"])
        assertTrue(parsed.byPackage.isEmpty())
        assertEquals(0.8f, parsed.scale, 0.0001f)
    }

    @Test
    fun readsSingleQuotedAttributes() {
        val parsed = AppFilter.parse(
            "<resources><item component='ComponentInfo{com.foo/com.foo.Main}' drawable='foo'/></resources>"
        )
        assertEquals(listOf("foo"), parsed.drawableNames("com.foo", "com.foo.Main", 1))
    }

    @Test
    fun parseComponentAcceptsBareAndBracedForms() {
        assertEquals("a.b" to "a.b.C", AppFilter.parseComponent("a.b/a.b.C"))
        assertEquals("a.b" to "a.b.C", AppFilter.parseComponent("{a.b/a.b.C}"))
        assertEquals("a.b" to null, AppFilter.parseComponent("ComponentInfo{a.b}"))
    }
}
