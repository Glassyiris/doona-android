package dev.doona.android.data.settings

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import android.provider.Settings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

object LanguageSettings {
    fun languageTags(context: Context): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
    } else {
        context.getSharedPreferences("locale", Context.MODE_PRIVATE).getString("tags", null).orEmpty()
    }

    internal fun localized(base: Context, tags: String = languageTags(base)): Context =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || tags.isEmpty()) base else base.createConfigurationContext(Configuration().apply { setLocales(LocaleList.forLanguageTags(tags)) })

    internal fun contexts(base: Context): Flow<Context> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return flowOf(base)
        val prefs = base.getSharedPreferences("locale", Context.MODE_PRIVATE)
        return callbackFlow {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "tags" || key == null) trySend(languageTags(base)) }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(languageTags(base))
            awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }.distinctUntilChanged().map { localized(base, it) }
    }

    fun setLanguageTags(context: Context, tags: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tags)
        } else {
            context.getSharedPreferences("locale", Context.MODE_PRIVATE).edit().putString("tags", tags.ifEmpty { null }).apply()
        }
    }

    fun openSettings(activity: Activity) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", activity.packageName, null))
        } else {
            Intent(Settings.ACTION_LOCALE_SETTINGS)
        }
        activity.startActivity(intent)
    }
}
