package com.nylio.sendcam

import android.app.Application
import com.nylio.sendcam.ui.LANGUAGES
import com.nylio.sendcam.ui.chooseLanguage
import com.nylio.sendcam.ui.chosenLanguage
import com.nylio.sendcam.ui.dateFormat
import com.nylio.sendcam.ui.inChosenLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import java.time.LocalDate
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** Every language has every text, with the same numbers and names in it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LanguagesTest {
    private val app = RuntimeEnvironment.getApplication()

    /** Name of the text to its versions: one for a plain text, one for each amount for a plural. */
    private fun texts(file: File): Map<String, Map<String, String>> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        val nodes = root.childNodes
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }.filter { it.getAttribute("translatable") != "false" }.associate { e ->
            val items = e.getElementsByTagName("item")
            e.getAttribute("name") to if (e.tagName == "plurals") (0 until items.length).associate { i ->
                (items.item(i) as Element).run { getAttribute("quantity") to textContent }
            } else mapOf("" to e.textContent)
        }
    }

    private fun placeholders(text: String) = Regex("%(\\d+\\$)?[ds]").findAll(text).map { it.value }.sorted().toList()

    @Test fun everyTextIsInEveryLanguage() {
        val files = File("src/main/res").listFiles()!!.filter { it.name.startsWith("values-") }.map { File(it, "strings.xml") }
        assertEquals(LANGUAGES.size - 1, files.size)
        val english = texts(File("src/main/res/values/strings.xml"))
        for (file in files) {
            val language = file.parentFile!!.name
            val other = texts(file)
            assertEquals(language, english.keys, other.keys)
            for ((name, versions) in other) {
                assertEquals("$language $name", english.getValue(name).containsKey("other"), versions.containsKey("other"))
                val wanted = placeholders(english.getValue(name).values.last())
                versions.forEach { (_, text) ->
                    assertTrue("$language $name", text.isNotBlank())
                    assertEquals("$language $name", wanted, placeholders(text))
                }
            }
        }
    }

    @Test fun theListsOfLanguagesAreTheSame() {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/locales.xml")).getElementsByTagName("locale")
        assertEquals(LANGUAGES.map { it.first }, (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("android:name") })
    }

    @Test fun eachLanguageFindsItsTextsAndDates() {
        for ((tag, name) in LANGUAGES) {
            RuntimeEnvironment.setQualifiers("+b+" + tag.replace("-", "+"))
            assertEquals(name, tag, app.getString(R.string.locale_tag))
            val locale = Locale.forLanguageTag(tag)
            for (parts in listOf("EEEEdMMMM" to "EEEE d MMMM", "yMMMM" to "MMMM yyyy")) {
                val date = LocalDate.of(2026, 12, 31).format(dateFormat(locale, parts.first, parts.second))
                assertTrue("$tag $date", date.isNotBlank())
                println("DATE $tag $date")
            }
        }
        RuntimeEnvironment.setQualifiers("+b+sv")
        assertEquals("a language the app does not have", "en", app.getString(R.string.locale_tag))
        RuntimeEnvironment.setQualifiers("+b+zh+HK")
        assertEquals("traditional characters in Hong Kong too", "zh-TW", app.getString(R.string.locale_tag))
    }

    private fun choices() {
        assertEquals(null, chosenLanguage(app))
        for ((tag, _) in LANGUAGES) {
            val activity = Robolectric.buildActivity(android.app.Activity::class.java).create().get()
            chooseLanguage(activity, tag)
            assertEquals(tag, chosenLanguage(app))
        }
        chooseLanguage(Robolectric.buildActivity(android.app.Activity::class.java).create().get(), null)
        assertEquals(null, chosenLanguage(app))
    }

    @Test fun choiceIsKept() = choices()

    @Test @Config(sdk = [30]) fun choiceIsKeptOnOlderPhones() {
        choices()
        chooseLanguage(Robolectric.buildActivity(android.app.Activity::class.java).create().get(), "ko")
        assertEquals("ko", inChosenLanguage(app).getString(R.string.locale_tag))
    }
}
