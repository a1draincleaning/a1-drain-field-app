package com.a1drain.scratchpad

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class FieldJob(
    val id: Long,
    val customer: String,
    val phone: String,
    val address: String,
    val invoice: String,
    val requested: String,
    val performed: String,
    val conditions: String,
    val completion: String,
    val syncState: String,
    val remoteId: String?,
    val updatedAt: Long
)

data class CustomerRecord(
    val id: Long,
    val name: String,
    val phone: String,
    val address: String,
    val jobCount: Int,
    val lastUpdated: Long
)

class JobStore(context: Context) :
    SQLiteOpenHelper(context, "a1_field_jobs.db", null, 3) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE customers (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                phone TEXT NOT NULL DEFAULT '',
                address TEXT NOT NULL DEFAULT '',
                match_key TEXT NOT NULL UNIQUE,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE jobs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                customer_id INTEGER REFERENCES customers(id),
                customer TEXT NOT NULL,
                phone TEXT NOT NULL DEFAULT '',
                address TEXT NOT NULL,
                invoice TEXT NOT NULL DEFAULT '',
                requested TEXT NOT NULL DEFAULT '',
                performed TEXT NOT NULL DEFAULT '',
                conditions TEXT NOT NULL DEFAULT '',
                completion TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL,
                sync_state TEXT NOT NULL DEFAULT 'pending',
                remote_id TEXT
            )
            """.trimIndent()
        )

        db.execSQL("CREATE INDEX jobs_customer_id_idx ON jobs(customer_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.beginTransaction()
            try {
                db.execSQL(
                    """
                    CREATE TABLE customers (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        name TEXT NOT NULL,
                        phone TEXT NOT NULL DEFAULT '',
                        address TEXT NOT NULL DEFAULT '',
                        match_key TEXT NOT NULL UNIQUE,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    "ALTER TABLE jobs ADD COLUMN customer_id INTEGER REFERENCES customers(id)"
                )

                val jobs = mutableListOf<Array<String>>()
                db.rawQuery(
                    "SELECT id, customer, phone, address, updated_at FROM jobs",
                    null
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        jobs.add(
                            arrayOf(
                                cursor.getLong(0).toString(),
                                cursor.getString(1) ?: "",
                                cursor.getString(2) ?: "",
                                cursor.getString(3) ?: "",
                                cursor.getLong(4).toString()
                            )
                        )
                    }
                }

                for (job in jobs) {
                    val customerId = findOrCreateCustomer(
                        db,
                        job[1],
                        job[2],
                        job[3],
                        job[4].toLong()
                    )
                    db.execSQL(
                        "UPDATE jobs SET customer_id = ? WHERE id = ?",
                        arrayOf(customerId, job[0].toLong())
                    )
                }

                db.execSQL("CREATE INDEX jobs_customer_id_idx ON jobs(customer_id)")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE jobs ADD COLUMN remote_id TEXT")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS jobs_remote_id_idx ON jobs(remote_id)")
        }
    }

    private fun normalized(value: String): String =
        value.trim().lowercase().replace(Regex("\\s+"), " ")

    private fun matchKey(name: String, phone: String, address: String): String {
        val digits = phone.filter { it.isDigit() }
        return if (digits.isNotEmpty()) {
            "P:$digits"
        } else {
            "N:${normalized(name)}|A:${normalized(address)}"
        }
    }

    private fun findOrCreateCustomer(
        db: SQLiteDatabase,
        name: String,
        phone: String,
        address: String,
        timestamp: Long
    ): Long {
        val key = matchKey(name, phone, address)

        db.rawQuery(
            "SELECT id FROM customers WHERE match_key = ?",
            arrayOf(key)
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(0)
                val values = ContentValues().apply {
                    put("name", name)
                    put("phone", phone)
                    put("address", address)
                    put("updated_at", timestamp)
                }
                db.update("customers", values, "id = ?", arrayOf(id.toString()))
                return id
            }
        }

        val values = ContentValues().apply {
            put("name", name)
            put("phone", phone)
            put("address", address)
            put("match_key", key)
            put("created_at", timestamp)
            put("updated_at", timestamp)
        }
        return db.insertOrThrow("customers", null, values)
    }

    fun save(id: Long?, v: Array<String>): Long {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val now = System.currentTimeMillis()
            val customerId = findOrCreateCustomer(db, v[0], v[1], v[2], now)

            val values = ContentValues().apply {
                put("customer_id", customerId)
                put("customer", v[0])
                put("phone", v[1])
                put("address", v[2])
                put("invoice", v[3])
                put("requested", v[4])
                put("performed", v[5])
                put("conditions", v[6])
                put("completion", v[7])
                put("updated_at", now)
                put("sync_state", "pending")
            }

            val result = if (id == null) {
                db.insertOrThrow("jobs", null, values)
            } else {
                db.update("jobs", values, "id = ?", arrayOf(id.toString()))
                id
            }

            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    private fun readJob(cursor: android.database.Cursor) = FieldJob(
        cursor.getLong(0),
        cursor.getString(1) ?: "",
        cursor.getString(2) ?: "",
        cursor.getString(3) ?: "",
        cursor.getString(4) ?: "",
        cursor.getString(5) ?: "",
        cursor.getString(6) ?: "",
        cursor.getString(7) ?: "",
        cursor.getString(8) ?: "",
        cursor.getString(9) ?: "",
        if (cursor.isNull(10)) null else cursor.getString(10),
        cursor.getLong(11)
    )

    fun all(): List<FieldJob> {
        val out = mutableListOf<FieldJob>()
        readableDatabase.rawQuery(
            """
            SELECT id, customer, phone, address, invoice, requested,
                   performed, conditions, completion, sync_state, remote_id, updated_at
            FROM jobs ORDER BY updated_at DESC
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) out += readJob(cursor)
        }
        return out
    }

    fun pendingForSync(): List<FieldJob> = all().filter { it.syncState != "synced" }

    fun setRemoteId(localId: Long, remoteId: String) {
        val values = ContentValues().apply { put("remote_id", remoteId) }
        writableDatabase.update("jobs", values, "id = ?", arrayOf(localId.toString()))
    }

    fun importRemote(fields: Array<String>, remoteId: String, updatedAt: String) {
        val timestamp = try {
            java.time.Instant.parse(updatedAt).toEpochMilli()
        } catch (_: Exception) {
            System.currentTimeMillis()
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val existing = db.rawQuery(
                "SELECT id, updated_at, sync_state FROM jobs WHERE remote_id = ?",
                arrayOf(remoteId)
            ).use { cursor ->
                if (cursor.moveToFirst()) Triple(cursor.getLong(0), cursor.getLong(1), cursor.getString(2))
                else null
            }

            // Never overwrite edits that have not reached the server yet.
            if (existing != null && existing.third != "synced") {
                db.setTransactionSuccessful()
                return
            }

            // Ignore stale copies; apply newer cloud records to the matching local job.
            if (existing != null && timestamp <= existing.second) {
                db.setTransactionSuccessful()
                return
            }

            val customerId = findOrCreateCustomer(db, fields[0], fields[1], fields[2], timestamp)
            val values = ContentValues().apply {
                put("customer_id", customerId)
                put("customer", fields[0])
                put("phone", fields[1])
                put("address", fields[2])
                put("invoice", fields[3])
                put("requested", fields[4])
                put("performed", fields[5])
                put("conditions", fields[6])
                put("completion", fields[7])
                put("updated_at", timestamp)
                put("sync_state", "synced")
                put("remote_id", remoteId)
            }
            if (existing == null) {
                db.insertOrThrow("jobs", null, values)
            } else {
                db.update("jobs", values, "id = ?", arrayOf(existing.first.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun markSynced(localId: Long, remoteId: String) {
        val values = ContentValues().apply {
            put("remote_id", remoteId)
            put("sync_state", "synced")
        }
        writableDatabase.update("jobs", values, "id = ?", arrayOf(localId.toString()))
    }

    fun findByRemoteId(remoteId: String): FieldJob? =
        all().firstOrNull { it.remoteId == remoteId }

    fun find(id: Long): FieldJob? =
        all().firstOrNull { it.id == id }

    fun allCustomers(): List<CustomerRecord> {
        val out = mutableListOf<CustomerRecord>()
        readableDatabase.rawQuery(
            """
            SELECT c.id, c.name, c.phone, c.address,
                   COUNT(j.id) AS job_count, c.updated_at
            FROM customers c
            LEFT JOIN jobs j ON j.customer_id = c.id
            GROUP BY c.id
            ORDER BY c.updated_at DESC, c.name COLLATE NOCASE
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += CustomerRecord(
                    cursor.getLong(0),
                    cursor.getString(1) ?: "",
                    cursor.getString(2) ?: "",
                    cursor.getString(3) ?: "",
                    cursor.getInt(4),
                    cursor.getLong(5)
                )
            }
        }
        return out
    }

    fun jobsForCustomer(customerId: Long): List<FieldJob> {
        val out = mutableListOf<FieldJob>()
        readableDatabase.rawQuery(
            """
            SELECT id, customer, phone, address, invoice, requested,
                   performed, conditions, completion, sync_state, remote_id, updated_at
            FROM jobs
            WHERE customer_id = ?
            ORDER BY updated_at DESC
            """.trimIndent(),
            arrayOf(customerId.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) out += readJob(cursor)
        }
        return out
    }
}
