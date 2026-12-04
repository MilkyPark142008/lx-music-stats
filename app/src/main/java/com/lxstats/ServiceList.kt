package com.lxstats

/** Android 的冒号分隔组件列表；只匹配精确组件，不误删同包其它服务。 */
object ServiceList {
    private fun canonical(item: String): String? {
        val value = item.trim()
        val slash = value.indexOf('/')
        if (slash <= 0 || slash == value.lastIndex) return null
        val pkg = value.substring(0, slash)
        val cls = value.substring(slash + 1)
        return "$pkg/" + if (cls.startsWith('.')) pkg + cls else cls
    }

    fun contains(raw: String, component: String): Boolean {
        val target = canonical(component) ?: return false
        return raw.split(':').any { canonical(it) == target }
    }

    fun add(raw: String, component: String): String {
        val entries = raw.split(':').map { it.trim() }.filter { it.isNotEmpty() && it != "null" }
        if (contains(raw, component)) return entries.joinToString(":")
        return (entries + component).joinToString(":")
    }
}
