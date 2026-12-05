package dev.doona.android.app

import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dev.doona.android.feature.config.ConfigDiffRoute
import dev.doona.android.feature.config.ConfigHistoryRoute
import dev.doona.android.feature.config.ConfigOverviewRoute
import dev.doona.android.feature.config.ConfigRevisionRoute
import dev.doona.android.feature.config.ConfigRoutes
import dev.doona.android.feature.config.ConfigSkippedRoute
import dev.doona.android.feature.config.ConfigSourceRoute
import dev.doona.android.feature.config.ConfigTemplateRoute
import dev.doona.android.feature.config.configSource

/** The configuration overview, skipped files, source editor with its diff, and revision history. */
internal fun EntryProviderScope<NavKey>.configEntries(backStack: MutableList<NavKey>) {
    val routes = ConfigRoutes(
        file = { backStack.push(ConfigSourceKey(it)) },
        skipped = { backStack.push(ConfigSkippedKey) },
        effective = { backStack.push(EffectiveConfigKey) },
        history = { backStack.push(ConfigHistoryKey) },
        revision = { backStack.push(ConfigRevisionKey(it)) },
        template = { backStack.push(ConfigTemplateKey) },
    )
    entry<ConfigKey> { key -> ConfigOverviewRoute(nativeApi(), onBack = { backStack.pop(key) }, routes) }
    entry<ConfigTemplateKey> { key -> ConfigTemplateRoute(nativeApi(), onBack = { backStack.pop(key) }) }
    entry<ConfigSkippedKey> { key -> ConfigSkippedRoute(nativeApi(), onBack = { backStack.pop(key) }) { path, line -> backStack.push(ConfigSourceKey(path, line)) } }
    entry<ConfigSourceKey> { key ->
        ConfigSourceRoute(nativeApi(), key.path, key.line, onBack = { backStack.pop(key) }, onDiff = { backStack.push(ConfigDiffKey(key.path, key.line)) }, onFile = { path ->
            if (path != key.path) {
                // The file's editor already in the stack, at whatever line it opened, so its draft is the one shown.
                val target = backStack.lastOrNull { it is ConfigSourceKey && it.path == path } ?: ConfigSourceKey(path)
                backStack.remove(target)
                backStack.add(target)
            }
        })
    }
    entry<ConfigDiffKey> { key ->
        val source = configSource(nativeApi(), key.path, key.line)
        // The review closes once the diff has left the stack, however it left; the editor under it then shows alone.
        DisposableEffect(key) { onDispose { if (key !in backStack) source.closeDiff() } }
        ConfigDiffRoute(source, onBack = { backStack.pop(key) }, onApplied = {
            backStack.pop(key)
            backStack.pop(key.parent)
        })
    }
    entry<ConfigHistoryKey> { key -> ConfigHistoryRoute(nativeApi(), onBack = { backStack.pop(key) }, routes) }
    entry<ConfigRevisionKey> { key ->
        val engine = (LocalContext.current.applicationContext as DoonaApplication).container.engine
        ConfigRevisionRoute(nativeApi(), key.rev, onBack = { backStack.pop(key) }, onRestored = {
            engine.revisionActivated()
            backStack.pop(key)
        })
    }
}
