package com.bollshii.droidlink

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import rikka.shizuku.Shizuku

/**
 * Connection to Shizuku: starts [InputUserService] in a process with shell rights, which injects real input
 * events (keyboard, controller). Shizuku itself is set up by DroidSetup (step 6) or the Shizuku app.
 */
object ShizukuInput {
    private const val TAG = "DroidLink"
    private const val REQUEST = 7

    @Volatile
    var service: IInputService? = null
        private set

    /** For the UI: connected to the input service. */
    var connected by mutableStateOf(false)
        private set

    var uhidGamepad by mutableStateOf(false)
        private set

    val running: Boolean get() = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

    val permitted: Boolean get() = running && try {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, InputUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("input")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null || !binder.pingBinder()) return
            val s = IInputService.Stub.asInterface(binder)
            service = s
            connected = true
            uhidGamepad = try { s.hasUhidGamepad() } catch (_: Exception) { false }
            Log.i(TAG, "Shizuku-Eingabe verbunden (UHID-Controller: $uhidGamepad)")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            connected = false
            uhidGamepad = false
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == REQUEST && result == PackageManager.PERMISSION_GRANTED) bind()
    }

    private var listening = false

    /** Connects when Shizuku runs and allows DroidLink; otherwise nothing happens. */
    fun bind() {
        if (!listening) {
            listening = true
            try {
                Shizuku.addRequestPermissionResultListener(permissionListener)
                Shizuku.addBinderReceivedListenerSticky { if (permitted) bind() }
            } catch (_: Throwable) {
            }
        }
        if (service != null || !permitted) return
        try {
            Shizuku.bindUserService(args, connection)
        } catch (e: Throwable) {
            Log.w(TAG, "Shizuku-Dienst nicht gestartet", e)
        }
    }

    /** Asks the user (Shizuku dialog on the phone) to allow DroidLink. */
    fun requestPermission() {
        if (!running) return
        try {
            Shizuku.requestPermission(REQUEST)
        } catch (e: Throwable) {
            Log.w(TAG, "Shizuku-Anfrage", e)
        }
    }

    fun unbind() {
        if (service == null) return
        try {
            Shizuku.unbindUserService(args, connection, true)
        } catch (_: Throwable) {
        }
        service = null
        connected = false
    }
}
