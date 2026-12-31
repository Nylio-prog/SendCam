package com.nylio.sendcam.ui

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource
import com.nylio.sendcam.R
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The languages of the app, each in its own name. Also in res/xml/locales.xml, for Android's own settings. */
val LANGUAGES = listOf(
    "en" to "English", "fr" to "Français", "ko" to "한국어", "ja" to "日本語", "es" to "Español", "de" to "Deutsch", "it" to "Italiano",
    "pt-BR" to "Português (Brasil)", "zh-CN" to "简体中文", "zh-TW" to "繁體中文", "ru" to "Русский", "pl" to "Polski", "nl" to "Nederlands",
    "tr" to "Türkçe", "id" to "Bahasa Indonesia",
)

private const val KEY = "language"
private fun settings(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

/** The language chosen for this app, or null if it follows the phone. */
fun chosenLanguage(context: Context): String? {
    val tag = if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
    else settings(context).getString(KEY, "")!!
    if (tag.isEmpty()) return null
    val wanted = Locale.forLanguageTag(tag.substringBefore(','))
    return LANGUAGES.find { it.first == tag }?.first ?: LANGUAGES.find { Locale.forLanguageTag(it.first).language == wanted.language }?.first
}

/** Android 13 and newer keep the choice themselves, and also show it in the phone's settings. */
fun chooseLanguage(activity: Activity, tag: String?) {
    if (Build.VERSION.SDK_INT >= 33) {
        activity.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag.orEmpty())
    } else {
        settings(activity).edit().putString(KEY, tag.orEmpty()).commit()
        activity.recreate()
    }
}

/** For the activity on Android 12 and older: the same texts in the chosen language. */
fun inChosenLanguage(context: Context): Context {
    if (Build.VERSION.SDK_INT >= 33) return context
    val tag = chosenLanguage(context) ?: return context
    return context.createConfigurationContext(android.content.res.Configuration(context.resources.configuration).apply { setLocales(LocaleList.forLanguageTags(tag)) })
}

/** The language of the texts, which is English on a phone whose language the app does not have. */
@Composable
@ReadOnlyComposable
fun textLocale(): Locale = Locale.forLanguageTag(stringResource(R.string.locale_tag))

/** A date written the way that language does. [parts] names what it shows, as in "EEEEdMMMM"; [english] is the exact pattern for English. */
fun dateFormat(locale: Locale, parts: String, english: String): DateTimeFormatter =
    DateTimeFormatter.ofPattern(if (locale.language == "en") english else DateFormat.getBestDateTimePattern(locale, parts), locale)

/** Many languages write days and months without a capital, but these start a line. */
fun title(locale: Locale, date: String) = date.replaceFirstChar { it.titlecase(locale) }
