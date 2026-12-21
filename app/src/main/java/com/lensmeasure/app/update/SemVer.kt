package com.lensmeasure.app.update

/**
 * Semantic version parser & comparator supporting tags like "v1.2.0", "1.2.0", "v1.2.0-beta.1", "v1.2".
 */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)

        // A stable release (preRelease == null) is strictly newer than a pre-release of the same version
        val aPre = preRelease
        val bPre = other.preRelease
        return when {
            aPre == null && bPre == null -> 0
            aPre == null -> 1
            bPre == null -> -1
            else -> comparePreRelease(aPre, bPre)
        }
    }

    fun isNewerThan(other: SemVer): Boolean = this > other

    override fun toString(): String =
        if (preRelease.isNullOrBlank()) "$major.$minor.$patch" else "$major.$minor.$patch-$preRelease"

    companion object {
        private val SEMVER_REGEX = Regex("""^v?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+.*)?$""")

        fun parse(raw: String?): SemVer? {
            if (raw.isNullOrBlank()) return null
            val match = SEMVER_REGEX.matchEntire(raw.trim()) ?: return null
            val maj = match.groupValues[1].toIntOrNull() ?: return null
            val min = match.groupValues[2].toIntOrNull() ?: 0
            val pat = match.groupValues[3].toIntOrNull() ?: 0
            val pre = match.groupValues[4].takeIf { it.isNotBlank() }
            return SemVer(maj, min, pat, pre)
        }

        fun isRemoteNewer(currentVersion: String, remoteVersion: String): Boolean {
            val curr = parse(currentVersion) ?: return false
            val rem = parse(remoteVersion) ?: return false
            return rem.isNewerThan(curr)
        }

        /** Computes a monotonic Android versionCode from SemVer (e.g. 1.2.3 -> 10203). */
        fun toVersionCode(version: SemVer): Int {
            return version.major * 10000 + version.minor * 100 + version.patch
        }

        private fun comparePreRelease(a: String, b: String): Int {
            val partsA = a.split('.')
            val partsB = b.split('.')
            val len = maxOf(partsA.size, partsB.size)
            for (i in 0 until len) {
                val pa = partsA.getOrNull(i) ?: return -1
                val pb = partsB.getOrNull(i) ?: return 1
                val na = pa.toIntOrNull()
                val nb = pb.toIntOrNull()
                val cmp = when {
                    na != null && nb != null -> na.compareTo(nb)
                    na != null -> -1
                    nb != null -> 1
                    else -> pa.compareTo(pb)
                }
                if (cmp != 0) return cmp
            }
            return 0
        }
    }
}
