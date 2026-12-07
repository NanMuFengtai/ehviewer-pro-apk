package com.ehviewer.core.preferences

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import splitties.init.appCtx

internal actual fun getDateStore(name: String?): DataStore<Preferences> {
    val context = appCtx
    val actualName = name ?: "${context.packageName}_preferences"
    return PreferenceDataStoreFactory.create(
        // 坏一次就每次启动都崩（CorruptionException 没人接）是最糟的降级：
        // 换成空设置，App 还能起来，只是用户设置回默认。
        corruptionHandler = ReplaceFileCorruptionHandler { cause -> DataStoreCorruption.fallback(actualName, cause) },
        migrations = listOf(SharedPreferencesMigration(context = context, sharedPreferencesName = actualName)),
    ) {
        context.preferencesDataStoreFile(actualName)
    }
}

private const val TAG = "DataStoreCorruption"

/**
 * preferences 文件损坏时的降级。
 *
 * 抽出来一是为了单测能直接验「返回空设置、记一行日志」，二是把日志口子留出来
 * （主机测试里 `android.util.Log` 是桩，不能靠它断言）。
 */
internal object DataStoreCorruption {
    /** 记日志；测试里替换成捕获。 */
    internal var logger: (name: String, cause: Throwable) -> Unit = { name, cause ->
        Log.w(TAG, "preferences corrupted, reset to defaults: $name", cause)
    }

    /** 返回空设置：App 还能起来，只是用户设置回默认。 */
    internal fun fallback(name: String, cause: Throwable): Preferences {
        logger(name, cause)
        return emptyPreferences()
    }
}
