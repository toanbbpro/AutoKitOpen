package com.toanbb.autokitopen.update

object Version {
    fun parse(raw: String): IntArray? {
        var s = raw.trim()
        if (s.startsWith("v", ignoreCase = true)) {
            s = s.substring(1)
        }
        val cutDash = s.indexOf('-')
        if (cutDash >= 0) s = s.substring(0, cutDash)
        val cutPlus = s.indexOf('+')
        if (cutPlus >= 0) s = s.substring(0, cutPlus)
        if (s.isEmpty()) return null

        val parts = s.split('.')
        if (parts.isEmpty() || parts.size > 3) return null
        val out = IntArray(3)
        for (i in parts.indices) {
            val p = parts[i].trim()
            if (p.isEmpty()) return null
            val n = p.toIntOrNull() ?: return null
            if (n < 0) return null
            out[i] = n
        }
        return out
    }

    fun isNewer(remote: String, local: String): Boolean {
        val r = parse(remote) ?: return false
        val l = parse(local) ?: return false
        for (i in 0 until 3) {
            if (r[i] != l[i]) return r[i] > l[i]
        }
        return false
    }
}
