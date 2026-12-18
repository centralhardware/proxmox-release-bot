package proxmox

/** Where a product's package lives in the Proxmox no-subscription apt repo, e.g. pve-manager in debian/pve. */
data class RepoPackage(val repo: String, val pkg: String)

val Product.repoPackage: RepoPackage
    get() = when (this) {
        Product.VE -> RepoPackage("pve", "pve-manager")
        Product.BACKUP -> RepoPackage("pbs", "proxmox-backup-server")
        Product.MAIL -> RepoPackage("pmg", "pmg-api")
        Product.DATACENTER -> RepoPackage("pdm", "proxmox-datacenter-manager")
        Product.OFFLINE_MIRROR -> RepoPackage("pbs", "proxmox-offline-mirror")
    }

fun packagesUrl(p: RepoPackage, codename: String) =
    "http://download.proxmox.com/debian/${p.repo}/dists/$codename/${p.repo}-no-subscription/binary-amd64/Packages"

/** The highest version of [pkg] in a Debian Packages index, or null if it is not there. */
fun latestVersion(index: String, pkg: String): String? =
    index.split(Regex("\n\n+"))
        .mapNotNull { stanza ->
            val fields = stanza.lines().associate { it.substringBefore(": ") to it.substringAfter(": ", "") }
            fields["Version"]?.takeIf { fields["Package"] == pkg }
        }
        .maxWithOrNull(::compareVersions)

/** Debian-ish comparison, good enough for Proxmox versions such as 9.3.1, 4.1.2-1, 0.7.4. */
fun compareVersions(a: String, b: String): Int {
    val pa = Regex("""\d+|[^\d]+""").findAll(a).map { it.value }.toList()
    val pb = Regex("""\d+|[^\d]+""").findAll(b).map { it.value }.toList()
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val x = pa.getOrNull(i) ?: return -1
        val y = pb.getOrNull(i) ?: return 1
        val c = if (x[0].isDigit() && y[0].isDigit()) x.toBigInteger().compareTo(y.toBigInteger()) else x.compareTo(y)
        if (c != 0) return c
    }
    return 0
}

/** 9.4.0-1 → 9.4, so a package version can be matched with the forum's "Proxmox VE 9.4". */
fun normalizeVersion(version: String): String {
    var v = version.substringBefore('-')
    while (v.count { it == '.' } > 1 && v.endsWith(".0")) v = v.removeSuffix(".0")
    return v
}

/** X.Y or X.Y.0: a minor release, which the forum announces itself. */
fun isMinorRelease(version: String) = normalizeVersion(version).count { it == '.' } <= 1
