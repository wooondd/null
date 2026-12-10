package it.smartparking.core.persistence

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import it.smartparking.core.persistence.db.SmartParkingDb
import java.util.Properties

/**
 * Driver SQLite per JVM (test, strumenti di replay, backend di sviluppo). NON cifrato:
 * sui dispositivi si usano driver SQLCipher (vedi docs/02-architettura.md).
 */
object JvmDatabase {
    fun open(path: String? = null): SqlDriver {
        val url = if (path == null) JdbcSqliteDriver.IN_MEMORY else "jdbc:sqlite:$path"
        val props = Properties().apply { put("foreign_keys", "true") }
        return JdbcSqliteDriver(url, props, SmartParkingDb.Schema)
    }
}
