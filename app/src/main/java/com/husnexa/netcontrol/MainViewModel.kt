package com.husnexa.netcontrol

import android.app.Application
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.husnexa.netcontrol.data.DeviceConfig
import com.husnexa.netcontrol.data.SavedPassword
import com.husnexa.netcontrol.data.Store
import com.husnexa.netcontrol.net.AppUsage
import com.husnexa.netcontrol.net.AppUsageRow
import com.husnexa.netcontrol.net.NotSentException
import com.husnexa.netcontrol.net.Ping
import com.husnexa.netcontrol.net.ScanDevice
import com.husnexa.netcontrol.net.Scanner
import com.husnexa.netcontrol.net.UsageRange
import com.husnexa.netcontrol.net.WifiInfoUtil
import com.husnexa.netcontrol.net.WifiState
import com.husnexa.netcontrol.router.ActionResult
import com.husnexa.netcontrol.router.DeviceMacs
import com.husnexa.netcontrol.router.FiberHomeClient
import com.husnexa.netcontrol.router.Parental
import com.husnexa.netcontrol.router.RouterDevice
import com.husnexa.netcontrol.router.SessionLostException
import com.husnexa.netcontrol.router.WifiNetwork
import com.husnexa.netcontrol.service.KeepAliveService
import com.husnexa.netcontrol.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

enum class Kind { Info, Ok, Warn, Error }

data class Status(val text: String, val kind: Kind)

/** The device was seen with other MACs too; the user decides whether [run] gets them as well. */
class ExtraMacs(val dev: RouterDevice, val action: String, val macs: List<String>, val run: (List<String>) -> Unit)

/** One line of the Connected Devices tab, with the nickname / trust the user chose. */
data class DeviceRow(
    val key: String, // MAC, or the IP when Android hides the MAC
    val ip: String,
    val mac: String,
    val name: String,
    val hostname: String,
    val vendor: String,
    val role: String,
    val trust: String,
    val randomized: Boolean,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data object Failed : UpdateState
    data class Available(val info: Updater.Info) : UpdateState
    data class Downloading(val percent: Int) : UpdateState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val store = Store(app)

    // ---------------- theme ----------------
    var theme by mutableStateOf(store.theme)
        private set

    fun chooseTheme(name: String) {
        theme = name
        store.theme = name
    }

    // ---------------- one-line messages (the phone's "toast") ----------------
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    // ---------------- router control ----------------
    var routerUrl by mutableStateOf(store.routerUrl)
    var routerUser by mutableStateOf(store.routerUser)
    private val savedPassword = SavedPassword(app)
    var rememberPassword by mutableStateOf(savedPassword.exists)
        private set
    var routerPass by mutableStateOf(savedPassword.load() ?: "") // saved only while "Remember password" is ticked

    /** Ticked: saved after the next login that works. Unticked: forgotten at once. */
    fun chooseRememberPassword(on: Boolean) {
        rememberPassword = on
        if (!on) savedPassword.forget()
    }

    private fun keepPassword(password: String) {
        if (rememberPassword && !savedPassword.save(password)) {
            rememberPassword = false
            savedPassword.forget()
            _messages.tryEmit("This phone could not save the password, so it is not remembered.")
        }
    }

    var routerStatus by mutableStateOf(
        Status("Enter the modem (192.168.100.1) admin username & password to block / limit devices.", Kind.Info),
    )
        private set
    var loginBusy by mutableStateOf(false)
        private set
    var actionBusy by mutableStateOf(false) // true while Block / Speed Limit / Reset runs on the modem
        private set
    var loggedIn by mutableStateOf(false)
        private set
    var routerDevices by mutableStateOf<List<RouterDevice>>(emptyList())
        private set
    var limitTarget by mutableStateOf<RouterDevice?>(null)
    var blockOwnConfirm by mutableStateOf<RouterDevice?>(null)

    var extraMacs by mutableStateOf<ExtraMacs?>(null)

    private var client: FiberHomeClient? = null

    /** The modem handles one request at a time, so everything sent to it (logout too) waits its turn here. */
    private val modemLane = Dispatchers.IO.limitedParallelism(1)

    /** Runs [work] on the modem and gives the result to [done] on the main thread, unless that login has ended meanwhile. */
    private fun <T> onModem(c: FiberHomeClient, work: suspend () -> T, done: (Result<T>) -> Unit): Job =
        viewModelScope.launch(modemLane) {
            val r = runCatching { work() }
            withContext(Dispatchers.Main) {
                if (client !== c) return@withContext
                if (r.exceptionOrNull() is SessionLostException) sessionEnded() else done(r)
            }
        }

    /** For commands: any failure other than a lost session becomes a message. */
    private fun ActionResult?.orFailure(e: Throwable?): ActionResult =
        this ?: ActionResult(false, "Failed: ${e?.message ?: e?.javaClass?.simpleName}")

    /** Forgets the login and everything that belongs to it. */
    private fun clearSession() {
        client = null
        speedJob?.cancel()
        loggedIn = false
        if (rememberPassword) routerPass = savedPassword.load() ?: "" // the login form comes back filled in
        routerDevices = emptyList()
        limitTarget = null
        blockOwnConfirm = null
        extraMacs = null
        actionBusy = false
        wifiList = emptyList()
        wifiBusy = false
        wifiNote = null
        parental = null
        parentalBusy = false
        parentalNote = null
        passwordBusy = false
        passwordNote = null
        restartBusy = false
        speedTest = SpeedTestState.Idle
    }

    private val knownMacs = store.knownMacs()
    private val routerNames = store.routerNames()

    private fun setRouterStatus(text: String, kind: Kind) {
        routerStatus = Status(text, kind)
    }

    private fun normalizeUrl(raw: String): String {
        val t = raw.trim().ifEmpty { Store.DEFAULT_ROUTER_URL }
        return if (t.startsWith("http://") || t.startsWith("https://")) t else "http://$t"
    }

    fun connect() {
        if (loginBusy) return
        val pw = routerPass
        if (pw.isEmpty()) {
            setRouterStatus("Please enter your router password first.", Kind.Warn)
            return
        }
        val url = normalizeUrl(routerUrl)
        val user = routerUser.trim().ifEmpty { "admin" }
        if (runCatching { java.net.URI(url).host }.getOrNull() == "192.168.1.1") {
            setRouterStatus(
                "192.168.1.1 is the main router: it only shows a device list. Use the modem at http://192.168.100.1 to Block or limit devices.",
                Kind.Warn,
            )
            return
        }
        store.routerUrl = url
        store.routerUser = user
        loginBusy = true
        setRouterStatus("Connecting to $url ...", Kind.Info)
        viewModelScope.launch(modemLane) {
            val wifi = WifiInfoUtil.current(getApplication())
            if (!wifi.connected) {
                withContext(Dispatchers.Main) {
                    loginBusy = false
                    setRouterStatus("This phone is not on Wi-Fi. Connect to the modem's Wi-Fi first.", Kind.Error)
                }
                return@launch
            }
            val c = FiberHomeClient(url, store.limitsBeforeBlock()) {
                WifiInfoUtil.current(getApplication()).network ?: throw NotSentException("the Wi-Fi connection changed or is off")
            }
            val r = try {
                c.login(user, pw)
            } catch (e: Exception) {
                ActionResult(false, "Login error: ${e.message ?: e.javaClass.simpleName}")
            }
            var devs: List<RouterDevice> = emptyList()
            var msg = r.message
            if (r.ok) {
                try {
                    devs = c.getDevices()
                } catch (e: Exception) {
                    msg = "Logged in, but failed to load devices: ${e.message ?: e.javaClass.simpleName}"
                }
            }
            withContext(Dispatchers.Main) {
                loginBusy = false
                if (r.ok) {
                    client = c
                    loggedIn = true
                    keepPassword(pw)
                    routerPass = "" // do not keep the password in memory longer than needed
                    showDevices(devs)
                    setRouterStatus(
                        if (msg.startsWith("Logged in, but")) msg else "Connected as ${c.username} — ${devs.size} device(s) loaded from router.",
                        if (msg.startsWith("Logged in, but")) Kind.Warn else Kind.Ok,
                    )
                } else {
                    setRouterStatus(msg, Kind.Error)
                }
            }
        }
    }

    fun refresh() {
        val c = client ?: return
        if (actionBusy || !loggedIn) return
        setRouterStatus("Refreshing device list from router...", Kind.Info)
        onModem(c, { c.getDevices() }) { result ->
            result.onSuccess {
                showDevices(it)
                setRouterStatus("Loaded ${it.size} device(s) from router.", Kind.Ok)
            }.onFailure { setRouterStatus("Refresh failed: ${it.message ?: it.javaClass.simpleName}", Kind.Error) }
        }
    }

    /** The modem dropped our login (it keeps one session and times it out): say so and show the login form instead of a dead list. */
    private fun sessionEnded() {
        val c = client
        clearSession()
        // in case the modem still counts us as logged in: it allows one login only
        if (c != null) viewModelScope.launch(modemLane) { c.logout() }
        setRouterStatus("The modem ended your session (it logs out idle sessions). Log in again to continue.", Kind.Warn)
    }

    /** An action that is still running on the modem is finished first: the logout waits behind it. */
    fun logout() {
        val c = client ?: return
        clearSession()
        setRouterStatus("Logging out from router...", Kind.Warn)
        viewModelScope.launch(modemLane) {
            val ok = c.logout()
            withContext(Dispatchers.Main) {
                if (client != null || loginBusy) return@withContext // already logging in again
                if (ok) setRouterStatus("Logged out from router. The router session is now free.", Kind.Ok)
                else setRouterStatus("Logged out here, but the modem could not be reached. It frees the login by itself after a few minutes.", Kind.Warn)
            }
        }
    }

    // ---------------- Wi-Fi name / password ----------------
    var wifiList by mutableStateOf<List<WifiNetwork>>(emptyList())
        private set
    var wifiBusy by mutableStateOf(false)
        private set
    var wifiNote by mutableStateOf<Status?>(null)
        private set

    fun loadWifi() {
        val c = client ?: return
        if (wifiBusy) return
        wifiBusy = true
        wifiNote = Status("Reading the Wi-Fi settings from the modem...", Kind.Info)
        onModem(c, { c.getWifi() }) { r ->
            wifiBusy = false
            r.onSuccess {
                wifiList = it
                wifiNote = if (it.isEmpty()) Status("The modem did not return any Wi-Fi settings.", Kind.Warn) else null
            }.onFailure { wifiNote = Status("Could not read the Wi-Fi: ${it.message ?: it.javaClass.simpleName}", Kind.Error) }
        }
    }

    fun changeWifiName(net: WifiNetwork, name: String) =
        wifiChange(net, "name", { it.ssid == name.trim() }) { c -> c.setWifiName(net.index, name.trim()) }

    fun changeWifiPassword(net: WifiNetwork, password: String) =
        wifiChange(net, "password", { it.password == password }) { c -> c.setWifiPassword(net.index, password) }

    /** What came back from the modem after a Wi-Fi change. [now] is null when it could not be read back. */
    private class WifiOutcome(val sent: ActionResult, val dropped: String?, val now: WifiNetwork?)

    /** Sends a change and reads it back until it shows. No answer after sending is normal (the Wi-Fi restarts); not sent is a failure. */
    private suspend fun sendAndReadBack(c: FiberHomeClient, index: String, applied: (WifiNetwork) -> Boolean, tries: Int, send: () -> ActionResult): WifiOutcome {
        var dropped: String? = null
        val r = try {
            send()
        } catch (e: SessionLostException) {
            throw e
        } catch (e: NotSentException) {
            ActionResult(false, "Nothing was changed, the modem could not be reached: ${e.message}")
        } catch (e: IOException) {
            dropped = e.message ?: e.javaClass.simpleName
            ActionResult(true, "")
        }
        if (!r.ok) return WifiOutcome(r, null, null)
        var now: WifiNetwork? = null
        for (i in 1..tries) {
            delay(3000) // the Wi-Fi needs a few seconds to restart
            now = c.wifiNow(index) ?: now
            if (now != null && applied(now)) break
        }
        return WifiOutcome(r, dropped, now)
    }

    private fun wifiChange(net: WifiNetwork, what: String, applied: (WifiNetwork) -> Boolean, send: (FiberHomeClient) -> ActionResult) {
        val c = client ?: return
        if (wifiBusy) return
        wifiBusy = true
        wifiNote = Status("Changing the Wi-Fi $what on the modem...", Kind.Warn)
        onModem(c, { sendAndReadBack(c, net.index, applied, 6) { send(c) } }) { result ->
            wifiBusy = false
            val o = result.getOrNull()
            val now = o?.now
            if (now != null) wifiList = wifiList.map { if (it.index == now.index) now else it }
            wifiNote = when {
                o == null || !o.sent.ok -> Status(o?.sent.orFailure(result.exceptionOrNull()).message, Kind.Error)
                now != null && applied(now) -> Status(
                    "Wi-Fi $what changed. Every device on that Wi-Fi was disconnected for a moment: reconnect them" +
                        if (what == "password") " with the new password (on this phone too)." else ".",
                    Kind.Ok,
                )
                now != null -> Status("The modem answered, but the Wi-Fi $what did not change.", Kind.Error)
                else -> Status(
                    "The change was sent${o.dropped?.let { " (the connection dropped: $it)" } ?: ""}, but the modem could not be reached to confirm it. " +
                        "Reconnect to the Wi-Fi and open this page again to check.",
                    Kind.Warn,
                )
            }
        }
    }

    fun setWifiRadio(net: WifiNetwork, on: Boolean) {
        val c = client ?: return
        if (wifiBusy) return
        wifiBusy = true
        val word = if (on) "on" else "off"
        wifiNote = Status("Switching the Wi-Fi $word...", Kind.Warn)
        onModem(c, { sendAndReadBack(c, net.index, { it.radioOn == on }, 3) { c.setWifiRadio(net.index, on) } }) { result ->
            wifiBusy = false
            val o = result.getOrNull()
            val now = o?.now
            if (now != null) wifiList = wifiList.map { if (it.index == now.index) now else it }
            wifiNote = when {
                o == null || !o.sent.ok -> Status(o?.sent.orFailure(result.exceptionOrNull()).message, Kind.Error)
                now != null && now.radioOn == on -> Status("${net.band} Wi-Fi switched $word.", Kind.Ok)
                now != null -> Status("The modem answered, but the ${net.band} Wi-Fi is not $word yet. Press Reload to look again.", Kind.Error)
                else -> Status(
                    "The command was sent, but the modem could not be reached to confirm it" +
                        (if (on) "." else ". That is normal if this phone was on that Wi-Fi.") + " Reconnect and press Reload to check.",
                    Kind.Warn,
                )
            }
        }
    }

    // ---------------- restart the modem ----------------
    var restartBusy by mutableStateOf(false)
        private set

    fun restartModem() {
        val c = client ?: return
        if (restartBusy) return
        restartBusy = true
        onModem(c, { c.reboot() }) { result ->
            restartBusy = false
            val r = result.getOrNull().orFailure(result.exceptionOrNull())
            if (r.ok) {
                clearSession()
                setRouterStatus("The modem is restarting. Wait about 2 minutes until the Wi-Fi is back, then log in again.", Kind.Warn)
            } else {
                passwordNote = Status(r.message, Kind.Error)
            }
        }
    }

    // ---------------- parental control ----------------
    var parental by mutableStateOf<Parental?>(null)
        private set
    var parentalBusy by mutableStateOf(false)
        private set
    var parentalNote by mutableStateOf<Status?>(null)
        private set

    fun loadParental() {
        val c = client ?: return
        if (parentalBusy) return
        parentalBusy = true
        parentalNote = Status("Reading the parental control settings...", Kind.Info)
        onModem(c, { c.getParental() }) { r ->
            parentalBusy = false
            r.onSuccess { parental = it; parentalNote = null }
                .onFailure { parentalNote = Status(it.message ?: it.javaClass.simpleName, Kind.Error) }
        }
    }

    /** Runs one change, then reads the settings back so the screen shows what the modem really holds. */
    fun parentalChange(work: (FiberHomeClient) -> ActionResult) {
        val c = client ?: return
        if (parentalBusy) return
        parentalBusy = true
        parentalNote = Status("Saving on the modem...", Kind.Warn)
        onModem(c, {
            val r = work(c)
            r to if (r.ok) runCatching { c.getParental() }.getOrNull() else null
        }) { result ->
            parentalBusy = false
            val r = result.getOrNull()?.first.orFailure(result.exceptionOrNull())
            result.getOrNull()?.second?.let { parental = it }
            val note = Status(r.message, if (r.ok) Kind.Ok else Kind.Error)
            parentalNote = note
            // A success message only confirms the tap; it should not stay on screen. Errors stay.
            if (r.ok) viewModelScope.launch {
                delay(4000)
                if (parentalNote === note) parentalNote = null
            }
        }
    }

    // ---------------- modem login password ----------------
    var passwordBusy by mutableStateOf(false)
        private set
    var passwordNote by mutableStateOf<Status?>(null)
        private set

    fun changeModemPassword(old: String, new: String) {
        val c = client ?: return
        if (passwordBusy) return
        passwordBusy = true
        passwordNote = Status("Changing the modem password...", Kind.Warn)
        onModem(c, { c.changeLoginPassword(old, new) }) { result ->
            passwordBusy = false
            val r = result.getOrNull().orFailure(result.exceptionOrNull())
            if (r.ok) {
                keepPassword(new)
                clearSession() // the modem ends the session after a password change, like its own web page
                setRouterStatus(r.message, Kind.Ok)
            } else {
                passwordNote = Status(r.message, Kind.Error)
            }
        }
    }

    // ---------------- internet speed test (run by the modem) ----------------
    sealed interface SpeedTestState {
        data object Idle : SpeedTestState
        data class Running(val phase: String, val nowMbps: Double, val downMbps: Double?) : SpeedTestState
        data class Done(val downMbps: Double, val upMbps: Double?) : SpeedTestState
        data class Failed(val message: String) : SpeedTestState
    }

    var speedTest by mutableStateOf<SpeedTestState>(SpeedTestState.Idle)
        private set
    private var speedJob: Job? = null

    fun startSpeedTest() {
        val c = client ?: return
        if (speedTest is SpeedTestState.Running) return
        speedTest = SpeedTestState.Running("Starting", 0.0, null)
        speedJob = onModem(c, {
            val started = c.startSpeedTest()
            if (!started.ok) SpeedTestState.Failed(started.message) else runSpeedTest(c)
        }) { r ->
            speedTest = r.getOrElse { SpeedTestState.Failed("The speed test stopped: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    private suspend fun runSpeedTest(c: FiberHomeClient): SpeedTestState {
        var down: Double? = null
        for (upload in listOf(false, true)) {
            val phase = if (upload) "Upload" else "Download"
            var finished = false
            var average: Double? = null
            var last = 0.0
            val deadline = System.currentTimeMillis() + 45_000
            while (!finished && System.currentTimeMillis() < deadline) {
                delay(1000)
                val s = c.speedTestStep(upload)
                if (!s.ok) continue
                s.now?.let { last = it }
                average = s.average ?: average
                finished = s.done
                val shown = last
                val d = down
                withContext(Dispatchers.Main) { speedTest = SpeedTestState.Running(phase, shown, d) }
            }
            if (!finished) {
                return if (upload && down != null) SpeedTestState.Done(down, null)
                else SpeedTestState.Failed("The modem did not finish the $phase test in time. Check that its internet is working.")
            }
            val value = average ?: last
            if (upload) return SpeedTestState.Done(down ?: 0.0, value) else down = value
        }
        return SpeedTestState.Failed("The speed test did not finish.")
    }

    // ---- remember every MAC a named device was seen with (a phone has one private MAC per Wi-Fi name) ----

    /** An offline blocked device comes without a name: show the one it had when it was last seen. */
    private fun showDevices(list: List<RouterDevice>) {
        routerDevices = list.map { d -> if (d.connType == "Offline") d.copy(name = routerNames[d.mac] ?: d.name) else d }
        rememberDevices()
    }

    private fun rememberDevices() {
        var namesChanged = false
        for (dev in routerDevices) {
            val mac = dev.mac.uppercase()
            if (dev.connType == "Offline" || DeviceMacs.key(dev.name).isEmpty()) continue
            if (routerNames[mac] != dev.name) { routerNames[mac] = dev.name; namesChanged = true }
        }
        if (DeviceMacs.remember(knownMacs, routerDevices)) store.saveKnownMacs(knownMacs)
        if (namesChanged) {
            store.saveRouterNames(routerNames)
            if (scanRaw.isNotEmpty()) rebuildRows() // show the real names in Connected Devices
        }
    }

    /** Runs the action on the device; asks first when it may have other MACs, because a name alone does not prove it. */
    private fun withMacs(dev: RouterDevice, action: String, run: (List<String>) -> Unit) {
        val own = dev.mac.uppercase()
        val extras = DeviceMacs.extras(dev, routerDevices, knownMacs, WifiInfoUtil.current(getApplication()).localIp)
        if (extras.isEmpty()) run(listOf(own)) else extraMacs = ExtraMacs(dev, action, extras, run)
    }

    fun isThisPhone(dev: RouterDevice): Boolean = dev.ip == WifiInfoUtil.current(getApplication()).localIp

    private fun applyToMacs(fn: (String) -> ActionResult, macs: List<String>, name: String): ActionResult {
        val first = fn(macs[0])
        if (macs.size == 1) return first
        var extraOk = 0
        for (m in macs.drop(1)) {
            val ok = try { fn(m).let { it.ok && !it.partial } } catch (e: SessionLostException) { throw e } catch (_: Exception) { false }
            if (ok) extraOk++
        }
        return ActionResult(
            first.ok, first.message + "  (+$extraOk/${macs.size - 1} other MAC(s) of $name)",
            partial = first.partial || extraOk < macs.size - 1,
        )
    }

    // ---- Block / Unblock / Speed Limit / Reset ----

    private fun startAction(): Boolean {
        if (actionBusy) {
            setRouterStatus("Please wait, the previous action is still running on the modem.", Kind.Warn)
            return false
        }
        actionBusy = true
        return true
    }

    fun toggleBlock(dev: RouterDevice) {
        if (client == null || actionBusy) { if (actionBusy) startAction(); return }
        if (!dev.isBlocked && isThisPhone(dev)) {
            blockOwnConfirm = dev // would cut this phone's own internet
            return
        }
        runBlock(dev)
    }

    fun runBlock(dev: RouterDevice) = withMacs(dev, if (dev.isBlocked) "Unblock" else "Block") { macs ->
        val c = client
        if (c != null && startAction()) {
            val action = if (dev.isBlocked) "Unblocking" else "Blocking"
            setRouterStatus("$action ${dev.name} (${dev.mac})...", Kind.Warn)
            runAction(c, action) { applyToMacs({ if (dev.isBlocked) c.unblockMac(it) else c.blockMac(it) }, macs, dev.name) }
        }
    }

    /** mbps = 0 means unlimited. Returns an error text when the number is not valid. */
    fun applyLimit(dev: RouterDevice, text: String): String? {
        val mbps = text.trim().replace(',', '.').toDoubleOrNull()
        if (mbps == null || !mbps.isFinite() || mbps < 0) return "Enter a positive number such as 2 or 5, or 0 for unlimited."
        val kbps = if (mbps > 0) maxOf(1, (mbps * 1024).toInt()) else 0
        if (client == null) return "Not logged in."
        withMacs(dev, "Set the speed limit") { macs ->
            val c = client
            if (c != null && startAction()) {
                setRouterStatus(
                    if (kbps == 0) "Removing the speed limit of ${dev.name}..." else "Applying ${com.husnexa.netcontrol.ui.fmtNumber(mbps)} Mbps (download and upload) to ${dev.name}...",
                    Kind.Warn,
                )
                runAction(c, "Speed limit") { applyToMacs({ c.setSpeedLimitMac(it, kbps, kbps) }, macs, dev.name) }
            }
        }
        return null
    }

    fun resetSpeed(dev: RouterDevice) = withMacs(dev, "Reset the speed") { macs ->
        val c = client
        if (c != null && startAction()) {
            setRouterStatus("Resetting speed limit of ${dev.name}...", Kind.Warn)
            runAction(c, "Reset") { applyToMacs({ c.setSpeedLimitMac(it, 0, 0) }, macs, dev.name) }
        }
    }

    private fun runAction(c: FiberHomeClient, label: String, work: () -> ActionResult) {
        onModem(c, {
            try {
                work()
            } finally {
                store.saveLimitsBeforeBlock(c.limitsBeforeBlock)
            }
        }) { done ->
            val result = done.getOrElse { ActionResult(false, "$label failed: ${it.javaClass.simpleName}: ${it.message}") }
            if (!result.ok) {
                actionBusy = false
                setRouterStatus(result.message, Kind.Error)
                return@onModem
            }
            val kind = if (result.partial) Kind.Warn else Kind.Ok
            setRouterStatus("${result.message}  Updating the list...", kind)
            onModem(c, { c.getDevices() }) { list ->
                actionBusy = false
                list.onSuccess {
                    showDevices(it)
                    setRouterStatus(result.message, kind)
                }.onFailure {
                    // the action worked, but the cards still show the old state: say so instead of looking finished
                    setRouterStatus(
                        "${result.message}  The list could not be refreshed (${it.javaClass.simpleName}: ${it.message}). Press Refresh.",
                        Kind.Warn,
                    )
                }
            }
        }
    }

    // ---------------- connected devices ----------------
    private var scanRaw: List<ScanDevice> = emptyList()
    var deviceRows by mutableStateOf<List<DeviceRow>>(emptyList())
        private set
    var scanning by mutableStateOf(false)
        private set
    var scanProgress by mutableStateOf(0f)
        private set
    var scanStatus by mutableStateOf("Tap Scan to find the devices on your Wi-Fi.")
        private set
    var autoScan by mutableStateOf(store.autoScan)
        private set
    var renameTarget by mutableStateOf<DeviceRow?>(null)
    private var autoJob: Job? = null

    fun chooseAutoScan(on: Boolean) {
        autoScan = on
        store.autoScan = on
        runAutoScan(on)
    }

    private var lastScan = 0L // elapsed time, so turning the phone does not start another scan

    /** Scans every 30 s, only while the app is on screen. */
    private fun runAutoScan(on: Boolean) {
        autoJob?.cancel()
        if (on) {
            autoJob = viewModelScope.launch {
                while (isActive) {
                    val wait = lastScan + 30_000 - android.os.SystemClock.elapsedRealtime()
                    if (lastScan != 0L && wait > 0) delay(wait)
                    if (!scanning) scan()
                    delay(30_000)
                }
            }
        }
    }

    fun onAppStarted() {
        runAutoScan(autoScan)
        // the first check is made in init; look again when the app comes back after a long time in the background
        if (lastUpdateCheck != 0L && (lastCheckFailed || android.os.SystemClock.elapsedRealtime() - lastUpdateCheck > UPDATE_CHECK_EVERY_MS) &&
            updateState is UpdateState.Idle
        ) checkUpdate(silent = true)
    }

    fun onAppStopped() {
        autoJob?.cancel()
    }

    fun scan() {
        if (scanning) return
        val wifi: WifiState = WifiInfoUtil.current(getApplication())
        if (!wifi.connected) {
            scanStatus = "This phone is not on Wi-Fi. Connect to your Wi-Fi and scan again."
            return
        }
        scanning = true
        lastScan = android.os.SystemClock.elapsedRealtime()
        scanProgress = 0f
        scanStatus = "Scanning ${wifi.localIp.substringBeforeLast('.')}.1-254 ..."
        val routerMacs = routerDevices.filter { it.ip != "-" && it.ip.isNotEmpty() }.associate { it.ip to it.mac.uppercase() }
        viewModelScope.launch {
            val result = runCatching {
                Scanner.scan(wifi, routerMacs, store) { done, total -> scanProgress = done.toFloat() / total }
            }
            scanning = false
            result.onSuccess {
                scanRaw = it
                rebuildRows()
                val unknown = deviceRows.count { r -> r.trust == "Unknown" && r.role == "Device" }
                scanStatus = "Found ${deviceRows.size} device(s) online  •  Unknown/Unverified: $unknown" +
                    if (it.any { d -> d.mac.isEmpty() }) "\nAndroid hides other devices' MAC addresses. Log in to the modem (Router tab) to see them." else ""
            }.onFailure { scanStatus = "Scan failed: ${it.message ?: it.javaClass.simpleName}" }
        }
    }

    private fun rebuildRows() {
        val config = store.deviceConfig()
        deviceRows = scanRaw.map { d ->
            val key = d.mac.ifEmpty { d.ip }
            val saved = config[key]
            val routerName = routerNames[d.mac.uppercase()].orEmpty()
            val macTail = d.mac.takeLast(5).replace(":", "")
            val default = when {
                d.role == "Router" -> "Router"
                d.role == "This phone" -> Build.MODEL
                routerName.isNotEmpty() -> routerName
                d.hostname.isNotEmpty() -> d.hostname
                macTail.isNotEmpty() -> "${d.vendor} ($macTail)"
                else -> "Device ${d.ip.substringAfterLast('.')}"
            }
            val nickname = saved?.nickname.orEmpty().ifEmpty { default }
            val trust = saved?.trust.orEmpty().ifEmpty { if (d.role == "Device") "Unknown" else "Trusted" }
            DeviceRow(key, d.ip, d.mac, nickname, d.hostname.ifEmpty { "-" }, d.vendor, d.role, trust, d.randomized)
        }
    }

    fun cycleTrust(row: DeviceRow) {
        val order = listOf("Trusted", "Unknown", "Blocked-Note")
        val next = order[(order.indexOf(row.trust).let { if (it < 0) -1 else it } + 1) % order.size]
        val config = store.deviceConfig()
        config[row.key] = DeviceConfig(config[row.key]?.nickname ?: "", next)
        store.saveDeviceConfig(config)
        rebuildRows()
    }

    fun rename(row: DeviceRow, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val config = store.deviceConfig()
        config[row.key] = DeviceConfig(clean, config[row.key]?.trust ?: "")
        store.saveDeviceConfig(config)
        rebuildRows()
    }

    // ---------------- live speed ----------------
    var inetPingMs by mutableStateOf<Double?>(null)
        private set
    var gatewayPingMs by mutableStateOf<Double?>(null)
        private set
    var pingKnown by mutableStateOf(false)
        private set
    var wifi by mutableStateOf(WifiInfoUtil.current(app))
        private set

    suspend fun pingOnce() {
        val w = WifiInfoUtil.current(getApplication())
        val (inet, gw) = withContext(Dispatchers.IO) {
            Ping.ms("8.8.8.8") to (if (w.gatewayIp.isNotEmpty()) Ping.ms(w.gatewayIp, network = w.network) else null)
        }
        wifi = w
        inetPingMs = inet
        gatewayPingMs = gw
        pingKnown = true
    }

    // ---------------- apps (data usage per app) ----------------
    var usageRange by mutableStateOf(UsageRange.TODAY)
        private set
    var usageRows by mutableStateOf<List<AppUsageRow>>(emptyList())
        private set
    var usageAccess by mutableStateOf(AppUsage.hasAccess(app))
        private set
    var usageLoading by mutableStateOf(false)
        private set

    fun loadUsage(range: UsageRange = usageRange) {
        usageRange = range
        usageAccess = AppUsage.hasAccess(getApplication())
        if (!usageAccess) {
            usageRows = emptyList()
            return
        }
        usageLoading = true
        viewModelScope.launch {
            val rows = withContext(Dispatchers.IO) { runCatching { AppUsage.query(getApplication(), range) }.getOrDefault(emptyList()) }
            usageRows = rows
            usageLoading = false
        }
    }

    // ---------------- notification + boot ----------------
    var showNotification by mutableStateOf(store.showNotification)
        private set
    var startOnBoot by mutableStateOf(store.startOnBoot)
        private set

    fun chooseNotification(on: Boolean) {
        showNotification = on
        store.showNotification = on
        if (on) KeepAliveService.start(getApplication()) else KeepAliveService.stop(getApplication())
    }

    /** The service can stop itself from its "Stop" button; keep the switch honest when the user comes back. */
    fun syncNotificationFlag() {
        showNotification = store.showNotification
    }

    /** Called when the user comes back to the app (e.g. from the Usage access settings). */
    fun onAppResumed() {
        syncNotificationFlag()
        usageAccess = AppUsage.hasAccess(getApplication())
        resumed = true
        pendingInstall?.let { startInstaller(it) }
    }

    fun onAppPaused() {
        resumed = false
    }

    fun chooseStartOnBoot(on: Boolean) {
        startOnBoot = on
        store.startOnBoot = on
    }

    // ---------------- updates ----------------
    var updateState by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set
    var confirmUpdate by mutableStateOf<Updater.Info?>(null)

    private var lastUpdateCheck = 0L
    private var lastCheckFailed = false // no internet then: look again the next time the app is opened

    fun checkUpdate(silent: Boolean) {
        if (updateState is UpdateState.Checking || updateState is UpdateState.Downloading) return
        lastUpdateCheck = android.os.SystemClock.elapsedRealtime()
        if (!silent) updateState = UpdateState.Checking
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { Updater.check(BuildConfig.VERSION_NAME) }
            withContext(Dispatchers.Main) {
                val info = result.getOrNull()
                lastCheckFailed = result.isFailure
                updateState = when {
                    info != null -> UpdateState.Available(info)
                    silent -> UpdateState.Idle
                    result.isFailure -> UpdateState.Failed
                    else -> UpdateState.UpToDate
                }
                if (!silent && info == null) {
                    delay(4000)
                    if (updateState is UpdateState.UpToDate || updateState is UpdateState.Failed) updateState = UpdateState.Idle
                }
            }
        }
    }

    private var resumed = false
    private var pendingInstall: File? = null // downloaded and verified, waiting for the app to be on screen

    fun installUpdate(info: Updater.Info) {
        confirmUpdate = null
        if (updateState is UpdateState.Downloading) return
        // asked before the download, so nothing is downloaded for nothing
        if (!Updater.ensureInstallAllowed(getApplication())) {
            _messages.tryEmit("Allow \"Install unknown apps\" for Husnexa Net Control, then press Update again.")
            return
        }
        updateState = UpdateState.Downloading(0)
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                Updater.download(getApplication(), info) { p -> updateState = UpdateState.Downloading(p) }
                    .also { Updater.verifyIsThisApp(getApplication(), it) }
            }
            withContext(Dispatchers.Main) {
                updateState = UpdateState.Available(info)
                result.onSuccess { file ->
                    if (resumed) startInstaller(file) else pendingInstall = file // Android blocks windows from the background
                }.onFailure {
                    _messages.tryEmit("Update failed: ${(it.message ?: it.javaClass.simpleName).trimEnd('.')}. The current version is unchanged.")
                }
            }
        }
    }

    private fun startInstaller(file: File) {
        pendingInstall = null
        val c = client
        clearSession()
        viewModelScope.launch {
            if (c != null) {
                setRouterStatus("Logged out from router for the update.", Kind.Info)
                withContext(modemLane) { c.logout() } // free the modem's single login before the app is replaced
            }
            runCatching { Updater.install(getApplication(), file) }
                .onFailure { _messages.tryEmit("Android could not open the installer: ${it.message}") }
        }
    }

    init {
        if (store.showNotification) runCatching { KeepAliveService.start(app) }
        viewModelScope.launch {
            delay(4000) // quiet check shortly after start, like the desktop app
            checkUpdate(silent = true)
        }
    }

    override fun onCleared() {
        // free the modem's single login session when the app is closed (same as the desktop app does)
        val c = client
        if (c != null && c.loggedIn) CoroutineScope(modemLane).launch { c.logout() } // behind an action that is still running
        super.onCleared()
    }
}

private const val UPDATE_CHECK_EVERY_MS = 6 * 60 * 60 * 1000L
