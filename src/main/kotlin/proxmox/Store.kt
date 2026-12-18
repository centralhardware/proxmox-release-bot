package proxmox

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.javatime.CurrentTimestamp
import org.jetbrains.exposed.v1.javatime.timestamp
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/** Announcements already handled (posted or skipped), by feed guid. */
object Seen : Table("seen") {
    val guid = text("guid")
    val title = text("title")
    val posted = bool("posted")
    val seenAt = timestamp("seen_at").defaultExpression(CurrentTimestamp)
    override val primaryKey = PrimaryKey(guid)
}

class Store(path: String) {
    private val db = Database.connect("jdbc:sqlite:$path", driver = "org.sqlite.JDBC")

    init {
        transaction(db) { SchemaUtils.create(Seen) }
    }

    fun isEmpty(): Boolean = transaction(db) { Seen.selectAll().limit(1).empty() }

    fun has(guid: String): Boolean = transaction(db) { !Seen.selectAll().where { Seen.guid eq guid }.empty() }

    fun add(item: Item, posted: Boolean) {
        transaction(db) {
            Seen.insertIgnore {
                it[guid] = item.guid
                it[title] = item.title
                it[Seen.posted] = posted
            }
        }
    }
}
