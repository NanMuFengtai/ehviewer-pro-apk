package com.ehviewer.core.preferences

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey

/**
 * 设置的「原样导出 / 导入」。
 *
 * 为什么放在这里：`Snapshot` 只能按 [PrefDelegate] 取，**没法枚举**，所以导出配置要么
 * 维护一份几十项的手写清单、要么直接读底层 preferences。这里走后者——键名和类型原样
 * 往返，加了新设置项也不需要回来改代码。
 *
 * 边界：只处理 DataStore 支持的 8 种类型；遇到不认识的类型直接跳过（不猜、不写坏值）。
 */
fun Preferences.asTransferMap(): Map<String, Any> = buildMap {
    asMap().forEach { (key, value) -> if (value != null) put(key.name, value) }
}

/**
 * 把导出的键值写回去。
 *
 * 类型必须与当前设备上该键原本的类型一致——DataStore 按类型存，类型对不上会在读的时候
 * 抛 ClassCastException。所以调用方（导入前）应保证文件是本 App 自己导出的。
 */
fun MutablePreferences.putTransferValues(values: Map<String, Any>) {
    values.forEach { (name, value) ->
        when (value) {
            is Boolean -> this[booleanPreferencesKey(name)] = value
            is Int -> this[intPreferencesKey(name)] = value
            is Long -> this[longPreferencesKey(name)] = value
            is Float -> this[floatPreferencesKey(name)] = value
            is Double -> this[doublePreferencesKey(name)] = value
            is String -> this[stringPreferencesKey(name)] = value
            is Set<*> -> this[stringSetPreferencesKey(name)] = value.filterIsInstance<String>().toSet()
            is ByteArray -> this[byteArrayPreferencesKey(name)] = value
            else -> Unit
        }
    }
}
