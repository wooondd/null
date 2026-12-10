package it.smartparking.backend.db

import it.smartparking.core.api.*

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import kotlinx.datetime.toJavaInstant
import kotlinx.datetime.toKotlinInstant
import org.flywaydb.core.Flyway
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Timestamp
import java.sql.Types
import java.util.UUID
import javax.sql.DataSource

class Database(url: String, user: String, password: String, poolSize: Int = 10) : AutoCloseable {
    val dataSource: HikariDataSource = HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = url
            username = user
            this.password = password
            maximumPoolSize = poolSize
            isAutoCommit = false
            transactionIsolation = "TRANSACTION_READ_COMMITTED"
        },
    )

    fun migrate() {
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate()
    }

    /** Transazione JDBC su un thread di I/O: commit se il blocco termina, rollback se lancia. */
    suspend fun <T> tx(block: Connection.() -> T): T = withContext(Dispatchers.IO) { txBlocking(block) }

    fun <T> txBlocking(block: Connection.() -> T): T = dataSource.connection.use { c ->
        try {
            c.block().also { c.commit() }
        } catch (t: Throwable) {
            c.rollback()
            throw t
        }
    }

    override fun close() = dataSource.close()

    companion object {
        fun check(ds: DataSource) = ds.connection.use { it.isValid(2) }
    }
}

// --------------------------------------------------------------------------- helper JDBC

fun Connection.update(sql: String, vararg params: Any?): Int = prepareStatement(sql).use { it.bind(params); it.executeUpdate() }

fun <T> Connection.query(sql: String, vararg params: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { st ->
        st.bind(params)
        st.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } }
    }

fun <T> Connection.queryOne(sql: String, vararg params: Any?, map: (ResultSet) -> T): T? = query(sql, *params, map = map).firstOrNull()

private fun PreparedStatement.bind(params: Array<out Any?>) {
    params.forEachIndexed { i, p ->
        val idx = i + 1
        when (p) {
            null -> setNull(idx, Types.NULL)
            is Instant -> setTimestamp(idx, Timestamp.from(p.toJavaInstant()))
            is UUID -> setObject(idx, p)
            is Int -> setInt(idx, p)
            is Long -> setLong(idx, p)
            is Double -> setDouble(idx, p)
            is Boolean -> setBoolean(idx, p)
            else -> setString(idx, p.toString())
        }
    }
}

fun ResultSet.instant(col: String): Instant? = getTimestamp(col)?.toInstant()?.toKotlinInstant()
fun ResultSet.uuid(col: String): UUID? = getObject(col) as UUID?
fun ResultSet.longOrNull(col: String): Long? = getLong(col).takeUnless { wasNull() }
