package com.a1drain.scratchpad

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import java.util.concurrent.Executors
import android.provider.Settings
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    private lateinit var db: JobStore
    private lateinit var auth: AuthManager
    private lateinit var cloudSync: SupabaseJobSync
    private var session: AuthSession? = null
    private val network = Executors.newSingleThreadExecutor()
    private var waitingForOverlaySettings = false
    private val overlayStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ScratchpadService.ACTION_STARTED ->
                    Toast.makeText(this@MainActivity, "Floating scratchpad is running.", Toast.LENGTH_SHORT).show()
                ScratchpadService.ACTION_FAILED ->
                    Toast.makeText(this@MainActivity,
                        intent.getStringExtra(ScratchpadService.EXTRA_ERROR) ?: "Scratchpad failed to start.",
                        Toast.LENGTH_LONG).show()
            }
        }
    }
    private var overlayReceiverRegistered = false
    private var activeId: Long? = null
    private lateinit var page: LinearLayout
    private val inputs = mutableListOf<EditText>()
    private val labels = listOf(
        "Customer name", "Customer phone", "Service address",
        "Invoice / job number", "Work requested", "Work performed",
        "Existing conditions", "Completion notes"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = JobStore(this)
        auth = AuthManager(this)
        cloudSync = SupabaseJobSync()
        askNotificationPermission()
        val filter = IntentFilter().apply {
            addAction(ScratchpadService.ACTION_STARTED)
            addAction(ScratchpadService.ACTION_FAILED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(overlayStatusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(overlayStatusReceiver, filter)
        }
        overlayReceiverRegistered = true
        showLoading()
        network.execute {
            val restored = auth.restoreSession()
            runOnUiThread {
                session = restored
                if (restored == null) loginPage() else dashboard()
            }
        }
    }

    private fun showLoading() {
        base("Checking sign-in")
        page.addView(text("Connecting securely to A-1 account…"))
    }

    private fun loginPage(message: String = "") {
        base("Employee Sign In")
        if (message.isNotBlank()) page.addView(text(message))
        val email = EditText(this).apply { hint = "Email address"; inputType = 33 }
        val password = EditText(this).apply { hint = "Password"; inputType = 129 }
        page.addView(email)
        page.addView(password)
        fun submit(create: Boolean) {
            val address = email.text.toString().trim()
            val secret = password.text.toString()
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches() || secret.length < 8) {
                Toast.makeText(this, "Enter a valid email and password (at least 8 characters).", Toast.LENGTH_LONG).show()
                return
            }
            page.isEnabled = false
            Toast.makeText(this, if (create) "Creating account…" else "Signing in…", Toast.LENGTH_SHORT).show()
            network.execute {
                try {
                    val result = if (create) auth.signUp(address, secret) else auth.signIn(address, secret)
                    runOnUiThread {
                        page.isEnabled = true
                        if (result == null) loginPage("Account created. Check your email for the confirmation link, then sign in.")
                        else { session = result; dashboard() }
                    }
                } catch (e: Exception) {
                    runOnUiThread { page.isEnabled = true; loginPage(e.message ?: "Sign-in failed. Check your connection and credentials.") }
                }
            }
        }
        page.addView(button("Sign In") { submit(false) })
        page.addView(button("Create Account") { submit(true) })
        page.addView(text("Your account protects cloud job records. Jobs remain stored locally on this phone when offline."))
    }

    private fun syncJobs() {
        val signedIn = session
        if (signedIn == null) {
            Toast.makeText(this, "Sign in before syncing jobs.", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Syncing jobs...", Toast.LENGTH_SHORT).show()
        network.execute {
            try {
                val result = cloudSync.sync(db, signedIn)
                runOnUiThread {
                    Toast.makeText(this, "Sync complete: " + result.uploaded + " uploaded, " + result.downloaded + " downloaded.", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, e.message ?: "Sync failed. Jobs remain saved on this phone.", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun signOut() {
        auth.clearSession()
        session = null
        loginPage("Signed out.")
    }

    override fun onResume() {
        super.onResume()
        if (waitingForOverlaySettings) {
            waitingForOverlaySettings = false
            if (Settings.canDrawOverlays(this)) launchScratchpadService()
            else Toast.makeText(this,
                "Overlay access is still disabled. Allow A-1 Drain Cleaning Field App to display over other apps, then try again.",
                Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        if (overlayReceiverRegistered) unregisterReceiver(overlayStatusReceiver)
        network.shutdown()
        super.onDestroy()
    }

    private fun button(label: String, run: () -> Unit) =
        Button(this).apply {
            text = label
            setOnClickListener { run() }
        }

    private fun text(value: String, size: Float = 16f) =
        TextView(this).apply {
            text = value
            textSize = size
            setPadding(4, 8, 4, 8)
        }

    private fun base(title: String) {
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
        }
        page.addView(text("A-1 DRAIN CLEANING", 23f))
        page.addView(text(title, 20f))
        setContentView(ScrollView(this).apply { addView(page) })
    }

    private fun dashboard() {
        base("Field App · Offline-ready")
        page.addView(button("New Job") { jobForm(null) })
        page.addView(button("Existing Jobs / Customer Search") { jobsPage() })
        page.addView(button("Customer History") { customersPage() })
        page.addView(button("Start Floating Scratchpad") { startPad() })
        page.addView(button("Sync Jobs Now") { syncJobs() })
        page.addView(text("Signed in: " + session?.email.orEmpty()))
        page.addView(button("Sign Out") { signOut() })
        page.addView(text(
            "A-1 Drain Cleaning · 206 29th St SW, Mason City, Iowa 50401 · 641-530-2728",
            12f
        ))
    }

    private fun jobForm(job: FieldJob?) {
        activeId = job?.id
        base(if (job == null) "New Job" else "Edit Job #${job.id}")
        inputs.clear()

        val old = job?.let {
            listOf(
                it.customer, it.phone, it.address, it.invoice,
                it.requested, it.performed, it.conditions, it.completion
            )
        } ?: List(8) { "" }

        labels.forEachIndexed { index, label ->
            page.addView(text(label))
            val input = EditText(this).apply {
                hint = label
                setText(old[index])
                if (index >= 4) {
                    minLines = 3
                    gravity = Gravity.TOP
                }
            }
            inputs.add(input)
            page.addView(input)
        }

        page.addView(button("Save Job on This Phone") {
            val values = inputs.map { it.text.toString().trim() }.toTypedArray()
            if (values[0].isBlank() || values[2].isBlank()) {
                Toast.makeText(
                    this,
                    "Customer name and service address are required.",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                try {
                    db.save(activeId, values)
                    Toast.makeText(
                        this,
                        "Saved locally. No internet required.",
                        Toast.LENGTH_SHORT
                    ).show()
                    dashboard()
                } catch (e: Exception) {
                    Toast.makeText(
                        this,
                        "Save failed: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        })
        page.addView(button("Cancel") { dashboard() })
    }

    private fun jobsPage() {
        base("Existing Jobs")
        val search = EditText(this).apply {
            hint = "Search customer, phone, address or job number"
        }
        page.addView(search)

        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        page.addView(rows)

        fun render(query: String) {
            rows.removeAllViews()
            db.all().filter {
                listOf(it.customer, it.phone, it.address, it.invoice)
                    .any { value -> value.contains(query, true) }
            }.forEach { job ->
                rows.addView(button(
                    "${job.customer} · ${job.address}\n" +
                    "Job #${job.invoice.ifBlank { job.id.toString() }} · ${job.syncState}"
                ) {
                    jobForm(db.find(job.id))
                })
            }
        }

        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                render(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })

        render("")
        page.addView(button("Dashboard") { dashboard() })
    }

    private fun customersPage() {
        base("Customer History")

        val search = EditText(this).apply {
            hint = "Search customer name, phone or address"
        }
        page.addView(search)

        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        page.addView(rows)

        fun render(query: String) {
            rows.removeAllViews()

            db.allCustomers().filter { customer ->
                listOf(customer.name, customer.phone, customer.address)
                    .any { it.contains(query, true) }
            }.forEach { customer ->
                rows.addView(button(
                    "${customer.name}\n" +
                    "${customer.phone.ifBlank { "No phone recorded" }}\n" +
                    "${customer.address}\n" +
                    "Previous jobs: ${customer.jobCount}"
                ) {
                    customerDetail(customer.id)
                })
            }

            if (rows.childCount == 0) {
                rows.addView(text("No matching customer records."))
            }
        }

        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                render(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })

        render("")
        page.addView(button("Dashboard") { dashboard() })
    }

    private fun customerDetail(customerId: Long) {
        val customer = db.allCustomers().firstOrNull { it.id == customerId }
        if (customer == null) {
            customersPage()
            return
        }

        base("Customer Record")
        page.addView(text(customer.name, 21f))
        page.addView(text("Phone: ${customer.phone.ifBlank { "Not recorded" }}"))
        page.addView(text("Address: ${customer.address.ifBlank { "Not recorded" }}"))
        page.addView(text("Total jobs: ${customer.jobCount}"))
        page.addView(text("Job History", 18f))

        val jobs = db.jobsForCustomer(customerId)
        if (jobs.isEmpty()) {
            page.addView(text("No jobs recorded for this customer yet."))
        } else {
            jobs.forEach { job ->
                page.addView(button(
                    "Job #${job.invoice.ifBlank { job.id.toString() }}\n" +
                    "${job.address}\n" +
                    "Requested: ${job.requested.ifBlank { "Not recorded" }}\n" +
                    "Completed: ${job.completion.ifBlank { "Not recorded" }}\n" +
                    "Status: ${job.syncState}"
                ) {
                    jobForm(db.find(job.id))
                })
            }
        }

        page.addView(button("Back to Customers") { customersPage() })
        page.addView(button("Dashboard") { dashboard() })
    }

    private fun startPad() {
        if (!Settings.canDrawOverlays(this)) {
            waitingForOverlaySettings = true
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
                catch (e: Exception) {
                    waitingForOverlaySettings = false
                    Toast.makeText(this, "Could not open overlay settings: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        launchScratchpadService()
    }

    private fun launchScratchpadService() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Overlay access is required to start the scratchpad.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            ContextCompat.startForegroundService(this,
                Intent(this, ScratchpadService::class.java).setAction(ScratchpadService.ACTION_START))
        } catch (e: Exception) {
            Toast.makeText(this,
                "Android could not start the scratchpad service: ${e.message ?: e.javaClass.simpleName}",
                Toast.LENGTH_LONG).show()
        }
    }

    private fun askNotificationPermission() {
        if (
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                1001
            )
        }
    }
}
