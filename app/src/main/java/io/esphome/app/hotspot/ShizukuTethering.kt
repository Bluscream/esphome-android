package io.esphome.app.hotspot

import io.esphome.app.data.AppLog
import android.annotation.SuppressLint
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.Method
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * A real Wi-Fi hotspot (with internet sharing) through Android's own tethering service, called via Shizuku so it
 * runs as `shell` (or root), which holds NETWORK_SETTINGS and TETHER_PRIVILEGED. Works on non-rooted devices,
 * unlike `cmd wifi start-softap`, which user builds reserve for root.
 *
 * The AIDL interfaces are hidden and their signatures moved between releases (TetheringRequestParcel up to
 * Android 15, TetheringRequest from 16), so methods are resolved by name and parameter shape at runtime.
 */
// Calling the hidden tethering/Wi-Fi AIDL is this object's only purpose; there is no public API for it.
@SuppressLint("PrivateApi")
object ShizukuTethering {
    private const val TAG = "ESPHomeTethering"
    private const val TETHERING_WIFI = 0
    private const val TETHER_ERROR_NO_ERROR = 0
    private const val BAND_2GHZ = 1
    private const val SECURITY_WPA2_PSK = 1
    private const val RESULT_TIMEOUT_S = 10L
    private const val CALLER_SHELL = "com.android.shell"
    private const val CONNECTIVITY_SCOPE_GLOBAL = 1

    init {
        // Hidden AIDL stubs and @SystemApi builders are needed in this process; Shizuku carries out the calls.
        HiddenApiBypass.addHiddenApiExemptions("L")
    }

    /** Applies SSID/password/2.4 GHz to the hotspot config and starts Wi-Fi tethering. Returns null or an error. */
    fun start(ssid: String, password: String): String? {
        val config = softApConfig(ssid, password)
        val wifi = service("wifi", "android.net.wifi.IWifiManager")
        val set = method(wifi, "setSoftApConfiguration", 2)
        val applied = set.invoke(wifi, config, CALLER_SHELL) as? Boolean ?: true
        if (!applied) return "hotspot configuration was rejected"
        val tethering = service("tethering", "android.net.ITetheringConnector")
        val startMethod = method(tethering, "startTethering", 4)
        val request = tetheringRequest(startMethod.parameterTypes[0], config)
        return awaitResult { listener -> startMethod.invoke(tethering, request, CALLER_SHELL, null, listener) }
    }

    fun stop(): String? {
        val tethering = service("tethering", "android.net.ITetheringConnector")
        val stopMethod = method(tethering, "stopTethering", 4)
        return awaitResult { listener -> stopMethod.invoke(tethering, TETHERING_WIFI, CALLER_SHELL, null, listener) }
    }

    private fun service(name: String, aidl: String): Any {
        val binder = SystemServiceHelper.getSystemService(name) ?: error("system service '$name' not found")
        val stub = Class.forName("$aidl\$Stub")
        return stub.getMethod("asInterface", IBinder::class.java).invoke(null, ShizukuBinderWrapper(binder))
            ?: error("no $aidl interface")
    }

    private fun method(target: Any, name: String, params: Int): Method =
        target.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.size == params }
            ?: error("$name/$params not found; have ${target.javaClass.methods.filter { it.name == name }.map { it.parameterTypes.toList() }}")

    private fun softApConfig(ssid: String, password: String): Any {
        val builder = Class.forName("android.net.wifi.SoftApConfiguration\$Builder").getConstructor().newInstance()
        val cls = builder.javaClass
        cls.getMethod("setSsid", String::class.java).invoke(builder, ssid)
        cls.getMethod("setPassphrase", String::class.java, Int::class.javaPrimitiveType).invoke(builder, password, SECURITY_WPA2_PSK)
        // ESP8266/ESP32 only speak 2.4 GHz.
        cls.getMethod("setBand", Int::class.javaPrimitiveType).invoke(builder, BAND_2GHZ)
        // Android switches an idle hotspot off after 10 min; the suitcase may stay away longer than that.
        cls.methods.firstOrNull { it.name == "setAutoShutdownEnabled" }?.invoke(builder, false)
        return cls.getMethod("build").invoke(builder) ?: error("SoftApConfiguration.build returned null")
    }

    /** Builds whichever request type this Android release's startTethering takes. */
    private fun tetheringRequest(type: Class<*>, config: Any): Any = when (type.name) {
        "android.net.TetheringRequestParcel" -> type.getConstructor().newInstance().also { p ->
            type.getField("tetheringType").setInt(p, TETHERING_WIFI)
            type.getField("exemptFromEntitlementCheck").setBoolean(p, true)
            type.getField("showProvisioningUi").setBoolean(p, false)
            // Newer releases keep this parcel but add a scope; without GLOBAL the AP is never served (no IP/DHCP).
            type.fields.firstOrNull { it.name == "connectivityScope" }?.setInt(p, CONNECTIVITY_SCOPE_GLOBAL)
        }
        "android.net.TetheringManager\$TetheringRequest" -> {
            val builder = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
                .getConstructor(Int::class.javaPrimitiveType).newInstance(TETHERING_WIFI)
            val b = builder.javaClass
            b.getMethod("setExemptFromEntitlementCheck", Boolean::class.javaPrimitiveType).invoke(builder, true)
            b.getMethod("setShouldShowEntitlementUi", Boolean::class.javaPrimitiveType).invoke(builder, false)
            // Without GLOBAL scope Android 16+ brings the AP up but never serves it (no IP, no DHCP).
            b.methods.firstOrNull { it.name == "setConnectivityScope" }?.invoke(builder, CONNECTIVITY_SCOPE_GLOBAL)
            // Android 16+ can carry the config in the request itself; older releases use setSoftApConfiguration only.
            b.methods.firstOrNull { it.name == "setSoftApConfiguration" }?.invoke(builder, config)
            b.getMethod("build").invoke(builder) ?: error("TetheringRequest.build returned null")
        }
        else -> error("unsupported tethering request type ${type.name}")
    }

    /**
     * Calls into the service with an IIntResultListener and waits for its single result. The listener is a plain
     * Binder that decodes the one-way `onResult(int)` transaction itself, so no hidden stub class is subclassed.
     */
    private fun awaitResult(call: (Any) -> Unit): String? {
        val result = CompletableFuture<Int>()
        val binder = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == FIRST_CALL_TRANSACTION) {
                    data.enforceInterface(LISTENER)
                    result.complete(data.readInt())
                    return true
                }
                return super.onTransact(code, data, reply, flags)
            }
        }
        binder.attachInterface(null, LISTENER)
        val listener = Class.forName("$LISTENER\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            ?: error("no IIntResultListener proxy")
        call(listener)
        val code = try {
            result.get(RESULT_TIMEOUT_S, TimeUnit.SECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            return "no answer from the tethering service"
        }
        AppLog.i(TAG, "tethering result $code")
        return if (code == TETHER_ERROR_NO_ERROR) null else "tethering error $code"
    }

    private const val LISTENER = "android.net.IIntResultListener"
}
