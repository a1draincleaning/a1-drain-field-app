package com.a1drain.scratchpad

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.UUID

data class SyncResult(val uploaded: Int, val downloaded: Int)

class SupabaseJobSync {
    companion object {
        private const val BASE = "https://abgrvsnwjvigtuqwhssa.supabase.co"
        private const val KEY = "sb_publishable_RR_c6sYHy5o-lgSYDCMuzg_CcPUVdGB"
    }

    fun sync(store: JobStore, session: AuthSession): SyncResult {
        var uploaded = 0
        var downloaded = 0

        // Upload local changes first. A stable UUID is persisted before each POST,
        // so a retry after a lost response cannot create a second cloud job.
        store.pendingForSync().forEach { job ->
            val remoteId = job.remoteId ?: UUID.randomUUID().toString().also {
                store.setRemoteId(job.id, it)
            }
            val payload = JSONObject()
                .put("id", remoteId)
                .put("user_id", session.userId)
                .put("cust_name", job.customer)
                .put("cust_phone", job.phone)
                .put("service_addr", job.address)
                .put("invoice_num", job.invoice)
                .put("work_desc", "Requested:\n${job.requested}\n\nPerformed:\n${job.performed}")
                .put("exist_notes", job.conditions)
                .put("comp_notes", job.completion)
                .put("updated_at", Instant.ofEpochMilli(job.updatedAt).toString())

            request(
                "/rest/v1/jobs?on_conflict=id",
                "POST",
                session.accessToken,
                payload.toString(),
                "resolution=merge-duplicates,return=minimal"
            )
            store.markSynced(job.id, remoteId)
            uploaded++
        }

        val response = request(
            "/rest/v1/jobs?select=id,cust_name,cust_phone,service_addr,invoice_num,work_desc,exist_notes,comp_notes,updated_at&order=updated_at.desc",
            "GET",
            session.accessToken
        )
        val records = JSONArray(response)
        for (i in 0 until records.length()) {
            val item = records.getJSONObject(i)
            val remoteId = item.optString("id")
            if (remoteId.isBlank()) continue

            val work = item.optString("work_desc")
            val requested = work.substringAfter("Requested:\n", "").substringBefore("\n\nPerformed:")
            val performed = work.substringAfter("Performed:\n", "")
            val fields = arrayOf(
                item.optString("cust_name"),
                item.optString("cust_phone"),
                item.optString("service_addr"),
                item.optString("invoice_num"),
                requested,
                performed,
                item.optString("exist_notes"),
                item.optString("comp_notes")
            )
            val existing = store.findByRemoteId(remoteId)
            store.importRemote(fields, remoteId, item.optString("updated_at"))
            val refreshed = store.findByRemoteId(remoteId)
            if (existing == null || (refreshed != null && refreshed.updatedAt > existing.updatedAt)) downloaded++
        }
        return SyncResult(uploaded, downloaded)
    }

    private fun request(
        path: String,
        method: String,
        token: String,
        body: String? = null,
        prefer: String? = null
    ): String {
        val connection = (URL(BASE + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20000
            readTimeout = 30000
            setRequestProperty("apikey", KEY)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (prefer != null) setRequestProperty("Prefer", prefer)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) connection.outputStream.bufferedWriter().use { it.write(body) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = try {
                    JSONObject(response).optString("message").ifBlank {
                        JSONObject(response).optString("hint")
                    }
                } catch (_: Exception) { "" }
                throw IllegalStateException(
                    "Cloud sync failed (HTTP $status)${if (detail.isBlank()) "" else ": $detail"}"
                )
            }
            return response
        } finally {
            connection.disconnect()
        }
    }
}
