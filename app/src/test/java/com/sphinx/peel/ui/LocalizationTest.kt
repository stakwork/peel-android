package com.sphinx.peel.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sphinx.peel.R
import com.sphinx.peel.ui.lock.LockoutText
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/// Spanish follows the device locale (docs/phases/52-localization-es.md): every translatable key of `values/` is in
/// `values-es/` with the same placeholders (and nothing extra), plurals have one + other, and a few strings render.
@RunWith(RobolectricTestRunner::class)
class LocalizationTest {
    private class Res(val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>, val untranslatable: Set<String>)

    private fun load(dir: String): Res {
        val dirFile = listOf("src/main/res/$dir", "app/src/main/res/$dir").map(::File).first { it.isDirectory }
        val files = dirFile.listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }!!.sortedBy { it.name }
        val docs = files.map { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
        val strings = linkedMapOf<String, String>()
        val skip = mutableSetOf<String>()
        val plurals = linkedMapOf<String, Map<String, String>>()
        for (doc in docs) {
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as Element
                strings[e.getAttribute("name")] = e.textContent
                if (e.getAttribute("translatable") == "false") skip += e.getAttribute("name")
            }
            val pn = doc.getElementsByTagName("plurals")
            for (i in 0 until pn.length) {
                val e = pn.item(i) as Element
                val items = e.getElementsByTagName("item")
                plurals[e.getAttribute("name")] = (0 until items.length).associate {
                    val item = items.item(it) as Element
                    item.getAttribute("quantity") to item.textContent
                }
            }
        }
        return Res(strings, plurals, skip)
    }

    private val placeholder = Regex("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z%]")
    private fun placeholders(text: String) = placeholder.findAll(text).map { it.value }.sorted().toList()

    @Test fun `all localized values dirs have every translatable key of values, with the same placeholders`() {
        val en = load("values")
        val wanted = en.strings.keys - en.untranslatable
        val locales = listOf(
            "values-es" to listOf("one", "other"),
            "values-de" to listOf("one", "other"),
            "values-b+zh+Hans" to listOf("other"),
            "values-b+zh+Hant" to listOf("other"),
        )
        for ((dir, quantities) in locales) {
            val loc = load(dir)
            assertEquals("missing in $dir", emptySet<String>(), wanted - loc.strings.keys)
            assertEquals("extra in $dir", emptySet<String>(), loc.strings.keys - wanted)
            for (key in wanted) {
                assertEquals("placeholders of $dir/$key", placeholders(en.strings.getValue(key)), placeholders(loc.strings.getValue(key)))
                assertTrue("$dir/$key is empty", loc.strings.getValue(key).isNotBlank())
            }
            assertEquals("plurals in $dir", en.plurals.keys, loc.plurals.keys)
            for ((name, items) in en.plurals) {
                val localized = loc.plurals.getValue(name)
                assertTrue("$dir/$name needs $quantities", localized.keys.containsAll(quantities) && items.keys.containsAll(listOf("one", "other")))
                for (q in quantities) {
                    assertEquals("placeholders of $dir/$name/$q", placeholders(items.getValue(q)), placeholders(localized.getValue(q)))
                }
            }
        }
    }

    @Test fun `english is the default`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Welcome to Peel", context.getString(R.string.onboarding_welcome))
        assertEquals("Step 2 of 3", context.getString(R.string.onboarding_step_of, 2, 3))
        assertEquals("1 minute", LockoutText.describe(context, 60_000))
        assertEquals("30 seconds", LockoutText.describe(context, 30_000))
        assertEquals("2 hours", LockoutText.describe(context, 2 * 3_600_000L))
    }

    @Test @Config(qualifiers = "es") fun `spanish follows the device locale`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Te damos la bienvenida a Peel", context.getString(R.string.onboarding_welcome))
        assertEquals("Paso 2 de 3", context.getString(R.string.onboarding_step_of, 2, 3))
        assertEquals("1 minuto", LockoutText.describe(context, 60_000))
        assertEquals("5 minutos", LockoutText.describe(context, 300_000))
        assertEquals("Peel", context.getString(R.string.app_name))
    }

    @Test @Config(qualifiers = "de") fun `german follows the device locale`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Willkommen bei Peel", context.getString(R.string.onboarding_welcome))
        assertEquals("Schritt 2 von 3", context.getString(R.string.onboarding_step_of, 2, 3))
        assertEquals("1 Minute", LockoutText.describe(context, 60_000))
        assertEquals("5 Minuten", LockoutText.describe(context, 300_000))
        assertEquals("Peel", context.getString(R.string.app_name))
    }

    @Test @Config(qualifiers = "b+zh+Hans") fun `simplified chinese follows the device locale`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("欢迎使用 Peel", context.getString(R.string.onboarding_welcome))
        assertEquals("第 2 步，共 3 步", context.getString(R.string.onboarding_step_of, 2, 3))
        assertEquals("1 分钟", LockoutText.describe(context, 60_000))
        assertEquals("5 分钟", LockoutText.describe(context, 300_000))
        assertEquals("Peel", context.getString(R.string.app_name))
    }

    @Test @Config(qualifiers = "b+zh+Hant") fun `traditional chinese follows the device locale`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("歡迎使用 Peel", context.getString(R.string.onboarding_welcome))
        assertEquals("第 2 步，共 3 步", context.getString(R.string.onboarding_step_of, 2, 3))
        assertEquals("1 分鐘", LockoutText.describe(context, 60_000))
        assertEquals("5 分鐘", LockoutText.describe(context, 300_000))
        assertEquals("Peel", context.getString(R.string.app_name))
    }

    @Test @Config(qualifiers = "es") fun `a known engine message follows the language, an unknown one is shown as it came`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Escribe un nombre.", ErrorText.text(context, "Enter a name.", R.string.err_could_not_save))
        assertEquals("the broker said no", ErrorText.text(context, "the broker said no", R.string.err_could_not_save))
        assertEquals("No se pudo guardar la cuenta.", ErrorText.text(context, null as String?, R.string.err_could_not_save))
    }

    @Test fun `every message ErrorText knows is the engine's own text`() {
        assertEquals(R.string.err_not_an_invite, ErrorText.resourceFor(com.sphinx.peel.engine.InviteProblem.NOT_AN_INVITE.message))
        assertEquals(R.string.err_not_confirmed, ErrorText.resourceFor(com.sphinx.peel.engine.SignupRules.NOT_CONFIRMED))
        assertEquals(R.string.pay_problem_insufficient_balance, ErrorText.resourceFor(com.sphinx.peel.engine.InvoiceProblem.INSUFFICIENT_BALANCE.message))
    }
}
