package com.ehviewer.core.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.ehviewer.core.database.appSupportDir
import okio.Path.Companion.toPath

internal actual fun getDateStore(name: String?): DataStore<Preferences> {
    val actualName = name ?: "ehviewer_preferences"
    return PreferenceDataStoreFactory.createWithPath(
        // 和 Android 一样：坏文件降级成空设置，别让 App 每次启动都崩
        corruptionHandler = ReplaceFileCorruptionHandler { cause ->
            println("DataStoreCorruption: preferences corrupted, reset to defaults: $actualName ($cause)")
            emptyPreferences()
        },
        produceFile = { (appSupportDir() / "$actualName.preferences_pb").toString().toPath() },
    )
}
