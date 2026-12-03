package com.festivosespana.app

import android.app.PendingIntent
import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.view.View
import android.webkit.WebResourceRequest
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.media.RingtoneManager
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    companion object {
        const val ACTION_OPEN_REMINDER = "com.festivosespana.app.OPEN_REMINDER"
    }

    // A notification tap that arrived before the page finished loading waits here
    private var pageReady = false
    private var pendingOpen: String? = null

    private lateinit var webView: WebView
    private val CONTACTS_REQ = 2001
    private val NOTIF_REQ = 1001
    private val STEPS_REQ = 2002

    private val voiceLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val text = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull() ?: ""
        // JSON quoting keeps quotes, backslashes and line breaks of any language safe inside JavaScript
        webView.evaluateJavascript("window.onVoiceResult(${org.json.JSONObject.quote(text)})", null)
    }

    // Phone sounds (ringtone picker): result is the chosen sound's Uri
    private val ringtoneLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            @Suppress("DEPRECATION")
            val uri: Uri? = result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            if (uri != null) {
                val name = try { RingtoneManager.getRingtone(this, uri)?.getTitle(this) } catch (e: Exception) { null }
                ReminderSound.setSound(this, "system", uri.toString(), name ?: "♪")
            }
        }
        notifySoundChanged()
    }

    // Any audio file (music, recordings, downloads); read permission is kept across restarts
    private val soundFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {}
            val name = displayName(uri)
            // own copy: a file from Google Drive or an SD card keeps playing when the original is not reachable
            val copy = SoundFiles.importAudio(this, uri, name)
            ReminderSound.setSound(this, "file", copy ?: uri.toString(), name)
        }
        notifySoundChanged()
    }

    // Melody of one reminder / plan / section: the page waits for window.onItemSoundPicked(token, {kind, uri, name})
    private var itemSoundToken = ""
    private fun sendItemSound(kind: String, uri: String?, name: String) {
        if (!::webView.isInitialized) return
        val tok = itemSoundToken
        itemSoundToken = ""
        val obj = if (uri == null) "null" else org.json.JSONObject().put("kind", kind).put("uri", uri).put("name", name).toString()
        webView.evaluateJavascript("if(window.onItemSoundPicked) window.onItemSoundPicked(${org.json.JSONObject.quote(tok)}, $obj)", null)
    }

    private val itemFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) { sendItemSound("file", null, ""); return@registerForActivityResult }
        val name = displayName(uri)
        val copy = SoundFiles.importAudio(this, uri, name)
        if (copy == null) {
            Toast.makeText(this, "♪ ✕ (max 25 MB)", Toast.LENGTH_LONG).show()
            sendItemSound("file", null, "")
        } else sendItemSound("file", copy, name)
    }

    private val itemRingtoneLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        @Suppress("DEPRECATION")
        val uri: Uri? = if (result.resultCode == RESULT_OK) result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI) else null
        if (uri == null) { sendItemSound("system", null, ""); return@registerForActivityResult }
        val name = try { RingtoneManager.getRingtone(this, uri)?.getTitle(this) } catch (e: Exception) { null }
        sendItemSound("system", uri.toString(), name ?: "♪")
    }

    // Backup: a copy of the data in the public Downloads folder (it survives uninstalling the app)
    fun saveBackup(name: String, content: String): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        return try {
            val coll = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
            var uri: Uri? = null
            contentResolver.query(coll, arrayOf(android.provider.MediaStore.Downloads._ID),
                "${android.provider.MediaStore.Downloads.DISPLAY_NAME}=? AND ${android.provider.MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                arrayOf(name, "Download%"), null)?.use { c ->
                if (c.moveToFirst()) uri = android.content.ContentUris.withAppendedId(coll, c.getLong(0))
            }
            if (uri == null) {
                val v = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/json")
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download")
                }
                uri = contentResolver.insert(coll, v)
            }
            val u = uri ?: return false
            try {
                contentResolver.openOutputStream(u, "wt")?.use { it.write(content.toByteArray(Charsets.UTF_8)) } ?: return false
            } catch (e: Exception) {
                // a file of an earlier installation cannot be rewritten: the new copy gets its own name
                return false
            }
            true
        } catch (e: Throwable) { false }
    }

    // Diagnostics of the reminders: what the phone may block
    fun diagnosticsJson(): String {
        val notif = androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled()
        val am = getSystemService(ALARM_SERVICE) as android.app.AlarmManager
        val exact = if (Build.VERSION.SDK_INT >= 31) am.canScheduleExactAlarms() else true
        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        val battery = pm.isIgnoringBatteryOptimizations(packageName)
        return org.json.JSONObject().put("notif", notif).put("exact", exact).put("battery", battery)
            .put("maker", Build.MANUFACTURER ?: "").toString()
    }
    fun openSettingsScreen(kind: String) {
        try {
            val i = when (kind) {
                "notif" -> Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                "exact" -> if (Build.VERSION.SDK_INT >= 31) Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")) else null
                "battery" -> Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                else -> Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            }
            if (i != null) startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            try { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (e2: Exception) {}
        }
    }

    // In-app update: downloads the latest APK (from the GitHub release) into the cache and opens the system installer.
    // Android always asks the user to confirm an installation; a silent update is not possible for a normal app.
    private fun updState(code: String) {
        if (::webView.isInitialized) webView.post { webView.evaluateJavascript("if(window.onUpdateState) window.onUpdateState(${org.json.JSONObject.quote(code)})", null) }
    }
    fun downloadAndInstall(url: String) {
        if (!url.startsWith("https://github.com/")) { updState("fail"); return }
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) } catch (e: Exception) {}
            updState("perm"); return
        }
        Thread {
            try {
                val dir = java.io.File(cacheDir, "updates"); dir.mkdirs()
                val f = java.io.File(dir, "update.apk"); if (f.exists()) f.delete()
                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                c.instanceFollowRedirects = true; c.connectTimeout = 15000; c.readTimeout = 60000
                if (c.responseCode !in 200..299) throw java.io.IOException("http " + c.responseCode)
                c.inputStream.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                if (f.length() < 100_000) throw java.io.IOException("too small")
                runOnUiThread { try { installApk(f) } catch (e: Throwable) { updState("fail") } }
            } catch (e: Throwable) { updState("fail") }
        }.start()
    }

    // Installs the downloaded APK through PackageInstaller; on Android 12+ a later update of an app installed by this app needs no confirmation
    private fun installApk(f: java.io.File) {
        val pi = packageManager.packageInstaller
        val params = android.content.pm.PackageInstaller.SessionParams(android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(android.content.pm.PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = pi.createSession(params)
        pi.openSession(id).use { ses ->
            f.inputStream().use { i -> ses.openWrite("update.apk", 0, f.length()).use { o -> i.copyTo(o); ses.fsync(o) } }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pend = PendingIntent.getBroadcast(this, id, Intent(this, InstallResultReceiver::class.java).setPackage(packageName), flags)
            ses.commit(pend.intentSender)
        }
        updState("installing")
    }

    // Custom background picture: chosen natively (WebView cannot open <input type=file>), shrunk to 1600 px JPEG, sent to the page
    private val imageLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        var data = ""
        if (uri != null) {
            try {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
                if (bmp != null) {
                    val k = minOf(1f, 1600f / maxOf(bmp.width, bmp.height))
                    val out = if (k < 1f) android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true) else bmp
                    val bos = java.io.ByteArrayOutputStream()
                    out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, bos)
                    data = "data:image/jpeg;base64," + android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP)
                }
            } catch (e: Throwable) {}
        }
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if(window.onPickedImage) window.onPickedImage(${org.json.JSONObject.quote(data)})", null)
        }
    }

    // Sync file from the other device (email / messenger / Drive attachment): its text goes to the page
    private val syncFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        var text = ""
        if (uri != null) {
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val bytes = stream.readBytes()
                    if (bytes.size <= 3_000_000) text = String(bytes, Charsets.UTF_8)
                }
            } catch (e: Exception) {}
        }
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if(window.onSyncFile) window.onSyncFile(${org.json.JSONObject.quote(text)})", null)
        }
    }

    /** Writes the sync file to the app cache and opens the system share sheet (mail, messengers, Drive...). */
    private fun shareSyncFile(name: String, content: String) {
        try {
            val dir = java.io.File(cacheDir, "sync").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "calendario-sync.json" }
            val file = java.io.File(dir, safe)
            file.writeText(content, Charsets.UTF_8)
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, safe)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, safe))
        } catch (e: Exception) {
            Toast.makeText(this, "✕", Toast.LENGTH_SHORT).show()
        }
    }

    /** Writes a shared file (readable page with the import code) to the app cache and opens the system share sheet with the text as well. */
    private fun shareContent(name: String, mime: String, content: String, text: String) {
        try {
            val dir = java.io.File(cacheDir, "sync").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "calendario.html" }
            val file = java.io.File(dir, safe)
            file.writeText(content, Charsets.UTF_8)
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, text)
                putExtra(Intent.EXTRA_SUBJECT, safe)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, safe))
        } catch (e: Exception) {
            Toast.makeText(this, "✕", Toast.LENGTH_SHORT).show()
        }
    }

    /** Opens the contacts app with a new contact (name + birthday) already filled in; the user taps Save. No WRITE_CONTACTS permission needed. */
    private fun insertContactBirthday(name: String, month: Int, day: Int) {
        try {
            val ev = android.content.ContentValues().apply {
                put(android.provider.ContactsContract.Data.MIMETYPE, android.provider.ContactsContract.CommonDataKinds.Event.CONTENT_ITEM_TYPE)
                put(android.provider.ContactsContract.CommonDataKinds.Event.TYPE, android.provider.ContactsContract.CommonDataKinds.Event.TYPE_BIRTHDAY)
                put(android.provider.ContactsContract.CommonDataKinds.Event.START_DATE, String.format("--%02d-%02d", month, day))
            }
            val i = Intent(android.provider.ContactsContract.Intents.Insert.ACTION).apply {
                type = android.provider.ContactsContract.RawContacts.CONTENT_TYPE
                putExtra(android.provider.ContactsContract.Intents.Insert.NAME, name)
                putParcelableArrayListExtra(android.provider.ContactsContract.Intents.Insert.DATA, arrayListOf(ev))
            }
            startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(this, "✕", Toast.LENGTH_SHORT).show()
        }
    }

    /** Fingerprint / face / device screen-lock prompt (system BiometricPrompt, Android 10+). The page gets window.onBiometricResult(true|false). */
    private fun biometricAvailable(): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        return try {
            val bm = getSystemService(android.hardware.biometrics.BiometricManager::class.java)
            bm != null && bm.canAuthenticate() == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
        } catch (e: Exception) { false }
    }

    private fun biometricAuth(title: String, cancelText: String) {
        fun reply(ok: Boolean) { webView.post { webView.evaluateJavascript("if(window.onBiometricResult) window.onBiometricResult($ok)", null) } }
        if (Build.VERSION.SDK_INT < 28) { reply(false); return }
        try {
            val prompt = android.hardware.biometrics.BiometricPrompt.Builder(this)
                .setTitle(title)
                .setNegativeButton(cancelText, mainExecutor) { _, _ -> reply(false) }
                .build()
            prompt.authenticate(android.os.CancellationSignal(), mainExecutor, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) { reply(true) }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) { reply(false) }
            })
        } catch (e: Exception) { reply(false) }
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "♪"
            }
        } catch (e: Exception) {}
        return uri.lastPathSegment ?: "♪"
    }

    private fun ringtoneIntent(title: String) = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
        putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL)
        putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
        putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
        if (title.isNotBlank()) putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, title)
    }

    private fun launchItemSoundPicker(token: String, kind: String, title: String) {
        itemSoundToken = token
        try {
            if (kind == "system") itemRingtoneLauncher.launch(ringtoneIntent(title))
            else itemFileLauncher.launch(arrayOf("audio/*"))
        } catch (e: Exception) {
            Toast.makeText(this, "♪ ✕", Toast.LENGTH_SHORT).show()
            sendItemSound(kind, null, "")
        }
    }

    private fun launchRingtonePicker(title: String) {
        val intent = ringtoneIntent(title)
        try { ringtoneLauncher.launch(intent) } catch (e: Exception) {
            Toast.makeText(this, "♪ ✕", Toast.LENGTH_SHORT).show()
        }
    }

    /** Tells the page which sound is now selected (it updates the settings block). */
    private fun notifySoundChanged() {
        if (!::webView.isInitialized) return
        webView.evaluateJavascript("if(window.onSoundChanged) window.onSoundChanged(${ReminderSound.settingsJson(this)})", null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // reminders are re-armed every night with the phone's current clock (see NotificationScheduler)
        NotificationScheduler.scheduleDailyResync(this)

        // Android 15+ (targetSdk 35/36) always draws edge-to-edge: the page gets the space between the
        // status bar (red strip, like the page header) and the navigation bar / keyboard.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val statusStrip = View(this).apply { setBackgroundColor(Color.parseColor("#c60b1e")) }
        webView = WebView(this)
        root.addView(statusStrip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0))
        root.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            statusStrip.layoutParams = statusStrip.layoutParams.apply { height = bars.top }
            v.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true // localStorage sigue funcionando igual que en la web
        // Security: the page only needs its own asset file; no file system, no content providers, no location
        webView.settings.allowFileAccess = false          // file:///android_asset keeps working
        webView.settings.allowContentAccess = false
        webView.settings.setGeolocationEnabled(false)
        // Pinch with two fingers zooms the page in and out like a picture; no +/- buttons on the screen
        webView.settings.setSupportZoom(true)
        webView.settings.builtInZoomControls = true
        webView.settings.displayZoomControls = false
        WebView.setWebContentsDebuggingEnabled((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                pageReady = true
                deliverOpen()
            }

            // Only the app's own page may load inside the WebView (it has access to AndroidBridge);
            // web links open in the phone's browser, anything else is blocked.
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url ?: return true
                if (url.scheme == "file" && (url.path ?: "").startsWith("/android_asset/")) return false
                if (url.scheme == "https" || url.scheme == "http" || url.scheme == "mailto") {
                    try { startActivity(Intent(Intent.ACTION_VIEW, url)) } catch (e: Exception) {}
                }
                return true
            }
        }

        // Back key / back gesture (Android 16 predictive back): the page closes an open sheet or returns
        // to the calendar first; only when it has nothing to close does the app go to the background.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("(window.onAndroidBack && window.onAndroidBack()) ? 1 : 0") { r ->
                    if (r != "1") {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
        webView.addJavascriptInterface(AndroidBridge(this), "AndroidBridge")

        // Carga el HTML empaquetado dentro del propio APK: sin dominio, sin internet.
        webView.loadUrl("file:///android_asset/index.html")

        requestStartupPermissions()
        handleOpenIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenIntent(intent)
    }

    /** Notification tap: remember what to show and pass it to the page once it is loaded. */
    private fun handleOpenIntent(i: Intent?) {
        if (i?.action != ACTION_OPEN_REMINDER) return
        pendingOpen = org.json.JSONObject()
            .put("id", i.getStringExtra("openId") ?: "")
            .put("date", i.getStringExtra("openDate") ?: "")
            .put("title", i.getStringExtra("openTitle") ?: "")
            .toString()
        i.action = null   // do not reopen the same reminder after a screen rotation
        deliverOpen()
    }

    private fun deliverOpen() {
        val json = pendingOpen ?: return
        if (!pageReady || !::webView.isInitialized) return
        pendingOpen = null
        webView.evaluateJavascript("if(window.openFromNotification) window.openFromNotification($json)", null)
    }

    /**
     * Asks for notifications and (once, automatically) for contacts in a single dialog sequence,
     * so birthdays from the phone / synced Google account load without pressing any button.
     */
    private fun requestStartupPermissions() {
        val flags = getSharedPreferences("app_flags", MODE_PRIVATE)
        val wanted = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED && !flags.getBoolean("contacts_asked", false)) {
            wanted.add(Manifest.permission.READ_CONTACTS)
            flags.edit().putBoolean("contacts_asked", true).apply()
        }
        // the pedometer needs "Physical activity": it is offered together with the other permissions at the first start
        if (Build.VERSION.SDK_INT >= 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION)
            != PackageManager.PERMISSION_GRANTED && !flags.getBoolean("steps_asked", false)) {
            wanted.add(Manifest.permission.ACTIVITY_RECOGNITION)
            flags.edit().putBoolean("steps_asked", true).apply()
        }
        if (wanted.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, wanted.toTypedArray(), NOTIF_REQ)
        }
    }

    override fun onPause() {
        super.onPause()
        StepCounter.sample(this)
        StepCounter.stopLive(this)
    }

    override fun onResume() {
        super.onResume()
        // "remind again until the app is opened": opening the app ends the repeats and a melody that is still playing
        ReminderRepeat.cancelAll(this)
        StepCounter.sample(this)
        StepCounter.startLive(this)
        StepCounter.scheduleMidnight(this)
        StepCounter.scheduleTick(this)
        // Reload birthdays every time the app comes back (new or edited contacts appear by themselves)
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if(window.onAppResume) window.onAppResume()", null)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Contacts may be asked alone (button) or together with notifications (app start)
        if (Build.VERSION.SDK_INT >= 29) {
            val si = permissions.indexOf(Manifest.permission.ACTIVITY_RECOGNITION)
            if (si >= 0) {
                val ok = grantResults.getOrNull(si) == PackageManager.PERMISSION_GRANTED
                if (ok) { StepCounter.sample(this); StepCounter.startLive(this) }
                webView.post {
                    webView.evaluateJavascript("if(window.onStepsPermission) window.onStepsPermission($ok)", null)
                }
            }
        }
        val idx = permissions.indexOf(Manifest.permission.READ_CONTACTS)
        if (idx >= 0) {
            val granted = grantResults.getOrNull(idx) == PackageManager.PERMISSION_GRANTED
            webView.post {
                webView.evaluateJavascript(
                    "if(window.onContactsPermissionResult) window.onContactsPermissionResult($granted)", null
                )
            }
        }
    }

    /**
     * Opens the system speech dialog in the language chosen inside the app (BCP-47 tag such as "ru-RU"),
     * not the phone's language. EXTRA_LANGUAGE must be a String tag: a Locale object is ignored by recognizers.
     */
    private fun launchVoiceRecognition(
        languageTag: String = "es-ES",
        prompt: String = "Di la fecha, hora y el recordatorio…",
        noService: String = "No hay ningún servicio de reconocimiento de voz instalado"
    ) {
        val tag = languageTag.ifBlank { "es-ES" }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
            if (prompt.isNotBlank()) putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        }
        if (intent.resolveActivity(packageManager) != null) {
            voiceLauncher.launch(intent)
        } else {
            Toast.makeText(this, noService.ifBlank { "No speech recognition service" }, Toast.LENGTH_LONG).show()
        }
    }

    /** Puente expuesto a JavaScript: window.AndroidBridge.xxx(...) desde el HTML. */
    inner class AndroidBridge(private val activity: MainActivity) {

        @JavascriptInterface
        fun scheduleReminder(holidayId: String, name: String, dateISO: String, daysBefore: Int) {
            NotificationScheduler.schedule(activity, holidayId, name, dateISO, daysBefore)
        }

        @JavascriptInterface
        fun cancelReminder(holidayId: String, daysBefore: Int) {
            NotificationScheduler.cancel(activity, holidayId, daysBefore)
        }

        @JavascriptInterface
        fun hasNativeBridge(): Boolean = true

        @JavascriptInterface
        fun hasContactsPermission(): Boolean =
            ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_CONTACTS) ==
                PackageManager.PERMISSION_GRANTED

        @JavascriptInterface
        fun requestContactsPermission() {
            activity.runOnUiThread {
                ActivityCompat.requestPermissions(
                    activity, arrayOf(Manifest.permission.READ_CONTACTS), CONTACTS_REQ
                )
            }
        }

        /** Devuelve un JSON con los cumpleaños de los contactos: [{"name":"...","month":M,"day":D}, ...] */
        /** Opens the system settings page of this app (where "Physical activity" can be allowed). */
        @JavascriptInterface
        fun openAppSettings() {
            activity.runOnUiThread {
                try {
                    val i = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + activity.packageName))
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    activity.startActivity(i)
                } catch (e: Exception) { }
            }
        }

        /** Switches the offline pedometer on (asks for "Physical activity" once). */
        @JavascriptInterface
        fun stepsStart() {
            activity.runOnUiThread {
                StepCounter.enable(activity)
                if (StepCounter.hasPermission(activity)) {
                    StepCounter.sample(activity)
                    StepCounter.startLive(activity)
                } else if (Build.VERSION.SDK_INT >= 29) {
                    ActivityCompat.requestPermissions(
                        activity, arrayOf(Manifest.permission.ACTIVITY_RECOGNITION), STEPS_REQ
                    )
                }
            }
        }

        /** Switches the pedometer off (a last reading is stored first). */
        @JavascriptInterface
        fun stepsStop() {
            activity.runOnUiThread { StepCounter.disable(activity) }
        }

        /** JSON with the steps per day collected by the sensor (see StepCounter). */
        @JavascriptInterface
        fun stepsState(): String {
            activity.runOnUiThread { StepCounter.sample(activity) }
            return StepCounter.stateJson(activity)
        }

        @JavascriptInterface
        fun getFriendsBirthdays(): String = ContactsBirthdays.fetch(activity)

        @JavascriptInterface
        fun startVoiceInput() {
            activity.runOnUiThread { activity.launchVoiceRecognition() }
        }

        /** Voice input in the app's interface language: tag like "fr-FR", prompt and error text already translated. */
        @JavascriptInterface
        fun startVoiceInputLang(languageTag: String, prompt: String, noService: String) {
            activity.runOnUiThread { activity.launchVoiceRecognition(languageTag, prompt, noService) }
        }

        // ---- reminder sound (settings) ----
        @JavascriptInterface
        fun getSoundSettings(): String = ReminderSound.settingsJson(activity)

        @JavascriptInterface
        fun setSoundVolume(volume: Int) { ReminderSound.setVolume(activity, volume) }

        @JavascriptInterface
        fun useDefaultSound() {
            ReminderSound.setSound(activity, "default", "", "")
            activity.runOnUiThread { activity.notifySoundChanged() }
        }

        /** One of the melodies shipped inside the app (name = res/raw file, e.g. "spanish_vibe") as the settings melody. */
        @JavascriptInterface
        fun useBuiltinSound(name: String, label: String) {
            ReminderSound.setSound(activity, "builtin", name, label)
            activity.runOnUiThread { activity.notifySoundChanged() }
        }

        /** Alarm pop-up at once on the screen: needs "display over other apps" (before Android 10 it is not needed). */
        @JavascriptInterface
        fun canDrawOverApps(): Boolean = Build.VERSION.SDK_INT < 29 || android.provider.Settings.canDrawOverlays(activity)

        /** Android 14+: "full-screen notifications" can be switched off per app; then an alarm cannot open over the lock screen. */
        @JavascriptInterface
        fun canFullScreenIntent(): Boolean =
            Build.VERSION.SDK_INT < 34 ||
                (activity.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).canUseFullScreenIntent()

        @JavascriptInterface
        fun openFullScreenSettings() {
            activity.runOnUiThread {
                try {
                    if (Build.VERSION.SDK_INT >= 34) activity.startActivity(
                        Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, android.net.Uri.parse("package:" + activity.packageName))
                    )
                } catch (e: Exception) { /* the settings screen is not available */ }
            }
        }

        @JavascriptInterface
        fun openOverlaySettings() {
            activity.runOnUiThread {
                try {
                    activity.startActivity(
                        Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + activity.packageName))
                    )
                } catch (e: Exception) { /* the settings screen is not available */ }
            }
        }

        /** Seconds (0..100) over which the volume rises to the chosen level, for the melody from the settings. */
        @JavascriptInterface
        fun setSoundFade(sec: Int) { ReminderSound.setFade(activity, sec) }

        @JavascriptInterface
        fun pickSystemSound(title: String) { activity.runOnUiThread { activity.launchRingtonePicker(title) } }

        @JavascriptInterface
        fun pickSoundFile() { activity.runOnUiThread { activity.soundFileLauncher.launch(arrayOf("audio/*")) } }

        @JavascriptInterface
        fun appVersion(): String = try { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }

        @JavascriptInterface
        fun installUpdate(url: String) { activity.downloadAndInstall(url) }

        @JavascriptInterface
        fun saveBackup(name: String, content: String): Boolean = activity.saveBackup(name, content)

        @JavascriptInterface
        fun diagnostics(): String = activity.diagnosticsJson()

        @JavascriptInterface
        fun openSettingsScreen(kind: String) { activity.runOnUiThread { activity.openSettingsScreen(kind) } }

        @JavascriptInterface
        fun setWidgetData(json: String) { HolidayWidget.save(activity, json) }

        // false in the Google Play build (Play updates the app itself; the permission to install packages is only in the test APK)
        @JavascriptInterface
        fun canSelfUpdate(): Boolean = try {
            (activity.packageManager.getPackageInfo(activity.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions ?: emptyArray())
                .contains(Manifest.permission.REQUEST_INSTALL_PACKAGES)
        } catch (e: Exception) { false }

        @JavascriptInterface
        fun pickImage() { activity.runOnUiThread { activity.imageLauncher.launch(arrayOf("image/*")) } }

        @JavascriptInterface
        fun pickSyncFile() { activity.runOnUiThread { activity.syncFileLauncher.launch(arrayOf("*/*")) } }

        @JavascriptInterface
        fun shareSyncFile(name: String, content: String) { activity.runOnUiThread { activity.shareSyncFile(name, content) } }

        @JavascriptInterface
        fun insertContactBirthday(name: String, month: Int, day: Int) { activity.runOnUiThread { activity.insertContactBirthday(name, month, day) } }

        @JavascriptInterface
        fun biometricAvailable(): Boolean = activity.biometricAvailable()

        @JavascriptInterface
        fun biometricAuth(title: String, cancelText: String) { activity.runOnUiThread { activity.biometricAuth(title, cancelText) } }

        @JavascriptInterface
        fun shareContent(name: String, mime: String, content: String, text: String) { activity.runOnUiThread { activity.shareContent(name, mime, content, text) } }

        /** GET for the weather forecast: done natively so the request carries an identifying User-Agent (MET Norway asks for it). */
        @JavascriptInterface
        fun httpGet(url: String, token: String) {
            if (!url.startsWith("https://api.met.no/") && !url.startsWith("https://nominatim.openstreetmap.org/") && !url.startsWith("https://www.ncei.noaa.gov/") && !url.startsWith("https://coastwatch.pfeg.noaa.gov/") && !url.startsWith("https://thredds.aos.wisc.edu/") && !url.startsWith("https://thredds.ucar.edu/")) return
            Thread {
                var status = 0
                var b64 = ""
                try {
                    val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 15000; c.readTimeout = 25000
                    c.setRequestProperty("User-Agent", "CalendarioEspanol/1.0 (panaceaun@gmail.com)")
                    status = c.responseCode
                    val bytes = (if (status in 200..299) c.inputStream else c.errorStream)?.readBytes() ?: ByteArray(0)
                    if (bytes.size < 3_000_000) b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                } catch (e: Exception) { status = 0 }
                val js = "if(window.onNativeHttp) window.onNativeHttp(${org.json.JSONObject.quote(token)}, $status, ${org.json.JSONObject.quote(b64)})"
                activity.runOnUiThread { activity.webView.evaluateJavascript(js, null) }
            }.start()
        }

        @JavascriptInterface
        fun previewSound() { activity.runOnUiThread { ReminderSound.preview(activity) } }

        /** Seconds to play (0 = once), repeats and minutes between them, for the melody from the settings. */
        @JavascriptInterface
        fun setSoundTiming(durSec: Int, repeats: Int, gapMin: Int) { ReminderSound.setTiming(activity, durSec, repeats, gapMin) }

        /** Own melody of a reminder / plan / section: alarms whose id starts with [prefix] use it; json "" removes it. */
        @JavascriptInterface
        fun setItemSound(prefix: String, json: String) { ReminderSound.setItem(activity, prefix, json) }

        /** kind "file" (any audio file, also from Google Drive) or "system" (phone ringtones); answer: window.onItemSoundPicked(token, ...) */
        @JavascriptInterface
        fun pickItemSound(token: String, kind: String, title: String) {
            activity.runOnUiThread { activity.launchItemSoundPicker(token, kind, title) }
        }

        @JavascriptInterface
        fun previewItemSound(json: String) {
            activity.runOnUiThread {
                ReminderSound.parseCfg(json, ReminderSound.globalCfg(activity))?.let { ReminderSound.preview(activity, it) }
            }
        }

        @JavascriptInterface
        fun scheduleCustomReminder(id: String, title: String, note: String, dateISO: String, time: String, recurrence: String, advanceDays: Int) {
            NotificationScheduler.scheduleCustom(activity, id, title, note, dateISO, time, recurrence, advanceDays)
        }

        /** Exact timer alarm: epochMs is passed as a string (a JS number would be converted lossy on some WebViews). */
        @JavascriptInterface
        fun scheduleTimerAt(id: String, title: String, note: String, epochMs: String) {
            val at = epochMs.toLongOrNull() ?: return
            NotificationScheduler.scheduleAt(activity, id, title, note, at)
        }

        @JavascriptInterface
        fun cancelCustomReminder(id: String) {
            NotificationScheduler.cancelCustom(activity, id)
        }
    }
}

