package proxmox

import java.sql.Connection
import java.sql.DriverManager

/** Announcements already handled (posted or skipped), by feed guid. */
class Store(path: String) {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite:$path").apply {
        createStatement().use {
            it.executeUpdate(
                """CREATE TABLE IF NOT EXISTS seen (
                    guid TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    posted INTEGER NOT NULL,
                    seen_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
                )""",
            )
        }
    }

    fun isEmpty(): Boolean = db.createStatement().use { st -> st.executeQuery("SELECT 1 FROM seen LIMIT 1").use { !it.next() } }

    fun has(guid: String): Boolean = db.prepareStatement("SELECT 1 FROM seen WHERE guid = ?").use { st ->
        st.setString(1, guid)
        st.executeQuery().use { it.next() }
    }

    fun add(item: Item, posted: Boolean) {
        db.prepareStatement("INSERT OR IGNORE INTO seen (guid, title, posted) VALUES (?, ?, ?)").use { st ->
            st.setString(1, item.guid)
            st.setString(2, item.title)
            st.setInt(3, if (posted) 1 else 0)
            st.executeUpdate()
        }
    }
}
