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

/** The Debian source package and version that built [pkg] [version]: the Source field, else the package itself. */
fun sourceOf(index: String, pkg: String, version: String): Pair<String, String> {
    val fields = index.split(Regex("\n\n+"))
        .map { stanza -> stanza.lines().associate { it.substringBefore(": ") to it.substringAfter(": ", "") } }
        .firstOrNull { it["Package"] == pkg && it["Version"] == version }
    val source = fields?.get("Source")?.trim() ?: return pkg to version
    val m = Regex("""^(\S+)\s*\(([^)]+)\)""").find(source)
    return if (m != null) m.groupValues[1] to m.groupValues[2] else source to version
}

/** The changelog apt itself uses (the Release file's Changelogs: field), e.g. .../p/pve-manager/pve-manager_9.3.1.changelog. */
fun changelogUrl(p: RepoPackage, codename: String, source: String, version: String): String {
    val dir = if (source.startsWith("lib") && source.length > 3) source.take(4) else source.take(1)
    val v = version.substringAfter(':') // the epoch is not part of the file name
    return "https://metadata.cdn.proxmox.com/download/changelogs/${p.repo}/dists/$codename/" +
        "${p.repo}-no-subscription/$dir/$source/${source}_$v.changelog"
}

/** The package's debian/changelog on git.proxmox.com, which a browser shows (the CDN file downloads instead). */
fun changelogPage(source: String) =
    "https://git.proxmox.com/?p=${source.removePrefix("rust-")}.git;a=blob;f=debian/changelog;hb=HEAD"

/** One debian/changelog entry: its version and bullet items. */
data class ChangelogEntry(val version: String, val items: List<String>)

/** The bullet items of every changelog entry newer than [since] (all of the top entry if [since] is null). */
fun changelogItems(changelog: String, since: String?): List<String> = changelogEntries(changelog, since).flatMap { it.items }

/** Every changelog entry newer than [since], newest first (only the top entry if [since] is null). */
fun changelogEntries(changelog: String, since: String?): List<ChangelogEntry> {
    val entries = mutableListOf<ChangelogEntry>()
    var items = mutableListOf<String>()
    var include = false
    var count = 0
    var current: StringBuilder? = null
    fun flush() { current?.let { items += it.toString() }; current = null }
    for (line in changelog.lines()) {
        val header = Regex("""^\S+ \(([^)]+)\)""").find(line)
        when {
            header != null -> {
                flush()
                val v = header.groupValues[1]
                count++
                include = if (since == null) count == 1 else compareVersions(v, since) > 0
                if (include) { items = mutableListOf(); entries += ChangelogEntry(v, items) }
            }
            !include -> {}
            line.startsWith(" -- ") -> flush()
            Regex("""^\s+[*-] """).containsMatchIn(line) -> { flush(); current = StringBuilder(line.trim().drop(2).trim()) }
            line.isBlank() -> flush()
            current != null -> current!!.append(' ').append(line.trim())
        }
    }
    flush()
    return entries.filter { it.items.isNotEmpty() }
}
