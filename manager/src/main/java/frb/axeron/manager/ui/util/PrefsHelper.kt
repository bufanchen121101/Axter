package frb.axeron.manager.ui.util

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

class PrefsEnumHelper<Type : Enum<Type>>(
    private val keyPrefix: String,
    private val prefs: String = "settings"
) {
    private val cache = mutableMapOf<String, Boolean>() // cache sementara

    private fun getPrefs(context: Context): SharedPreferences =
        context.getSharedPreferences(prefs, Context.MODE_PRIVATE)

    fun saveState(context: Context, type: Type, value: Boolean) {
        val key = "$keyPrefix${type.name}"
        cache[key] = value
        getPrefs(context).edit {
            putBoolean(key, value)
        }
    }

    fun loadState(context: Context, type: Type, default: Boolean = false): Boolean {
        val key = "$keyPrefix${type.name}"

        // kalau sudah pernah dimuat, ambil dari cache
        if (cache.containsKey(key)) return cache[key] ?: default

        // kalau belum, ambil dari SharedPreferences lalu simpan ke cache
        val value = getPrefs(context).getBoolean(key, default)
        cache[key] = value
        return value
    }

    fun clearAll(context: Context) {
        cache.clear()
        // 【修复】原实现是 `edit { clear() }`，会把这个 SharedPreferences **文件**里
        // 的所有键全部删掉。而文件名默认就是 "settings"，被 block_ / output_ / save_
        // 等多个前缀共用（见 QuickShell 的用法）—— 清一个分组会连带抹掉别人的开关。
        // 这里改为只移除本分组（keyPrefix）名下的键。
        val prefs = getPrefs(context)
        val keys = prefs.all.keys.filter { it.startsWith(keyPrefix) }
        if (keys.isEmpty()) return
        prefs.edit {
            keys.forEach { remove(it) }
        }
    }

    fun getAll(context: Context): Map<String, *> {
        val all = getPrefs(context).all
        all.forEach { (k, v) ->
            if (v is Boolean) cache[k] = v
        }
        return all
    }
}
