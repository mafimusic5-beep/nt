package com.v2ray.ang.ui.premium.vpn

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SkryonVpnConnectionIntent
import com.v2ray.ang.handler.V2RayServiceManager
import com.v2ray.ang.util.MessageUtil
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class TvTunnelStabilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

    private fun tunnel() = shell("dumpsys connectivity").lineSequence().firstOrNull { it.contains("NetworkAgentInfo{") && it.contains("InterfaceName: tun0") }?.let { Regex("network\\{(\\d+)\\}").find(it)?.groupValues?.get(1)?.toIntOrNull() }

    private fun waitFor(description: String, seconds: Int = 15, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + seconds * 1000L
        while (!predicate() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(120)
        assertTrue(description, predicate())
    }

    private fun physicalNetwork(): Boolean {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        return manager.allNetworks.any {
            val caps = manager.getNetworkCapabilities(it)
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
    }

    @Test
    fun streamSurvivesFailedHealthChecksAndUnderlayLossUntilManualStop() {
        // This scenario changes the test device's radio settings. Use a disposable TV AVD.
        assumeTrue(InstrumentationRegistry.getArguments().getString("tvStreamFixture") == "1")
        assertTrue("Run only on a disposable Android emulator", Build.HARDWARE == "ranchu")
        assertTrue("The fixture requires a fresh profile store", MmkvManager.getSelectServer().isNullOrEmpty())
        assertNull("Grant VPN consent on the isolated fixture before running it", VpnService.prepare(app))
        val arguments = InstrumentationRegistry.getArguments()
        val networkFixture = arguments.getString("networkFixture")
        val addressFixture = arguments.getString("addressFixture")
        val ipv6AuditHost = arguments.getString("ipv6AuditHost")
        require(addressFixture == null || (networkFixture != null &&
            addressFixture in setOf("phone", "tv") && ipv6AuditHost?.matches(Regex("[0-9a-f:]+")) == true))
        require(networkFixture == null || networkFixture in setOf("capture", "handoff"))
        val stopControl = arguments.getString("stopControl")
        require(stopControl == null || stopControl in setOf("notification", "manager", "runtime"))
        val soakSeconds = arguments.getString("soakSeconds")?.toInt()
        require(soakSeconds == null || soakSeconds in 60..86_400)
        val mode = arguments.getString("outageMode", "endpoint")
        require(mode in setOf("endpoint", "physical"))
        val durations = arguments.getString("outageSeconds", "10,60,300").split(',').map(String::toInt)
        require(durations.isNotEmpty() && durations.all { it in listOf(10, 60, 300) })
        val wifiWasOn = shell("settings get global wifi_on") == "1"
        val dataWasOn = shell("settings get global mobile_data") != "0"
        val airplaneWasOn = shell("settings get global airplane_mode_on") == "1"
        val endpointAvailable = AtomicBoolean(true)
        fun restorePhysicalNetwork() {
            shell("cmd connectivity airplane-mode " + if (airplaneWasOn) "enable" else "disable")
            shell("svc wifi " + if (wifiWasOn) "enable" else "disable")
            shell("svc data " + if (dataWasOn) "enable" else "disable")
        }
        val store = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        val hostPort = arguments.getString("hostFixturePort")?.toIntOrNull()
        val auditPort = arguments.getString("auditPort")?.toIntOrNull()
        val apiPort = arguments.getString("fixtureApiPort")?.toIntOrNull()
        require(networkFixture == null || listOf(hostPort, auditPort, apiPort).all { it != null && it in 1024..65535 })
        val previousBypassLan = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_BYPASS_LAN)
        val previousVpnDns = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_DNS)
        val previousIpv6 = MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6)
        val payload = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
        val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val source = thread(isDaemon = true, name = "tv-stream-fixture") {
            while (!listener.isClosed) {
                val client = runCatching { listener.accept() }.getOrNull() ?: break
                client.use {
                    if (endpointAvailable.get()) runCatching { it.getOutputStream().write(payload) }
                }
            }
        }
        // Only the fixture address is routed to the loopback server. Health requests
        // get no response. A shell-UID socket can reach the payload only through TUN.
        val profile = ProfileItem.create(EConfigType.CUSTOM).apply { remarks = "TV stream fixture" }
        val guid = MmkvManager.encodeServerConfig("", profile)
        MmkvManager.encodeServerRaw(guid, """
            {"inbounds":[{"listen":"127.0.0.1","port":${SettingsManager.getSocksPort()},"protocol":"socks","settings":{"udp":true}}],
             "outbounds":[{"tag":"blocked","protocol":"blackhole"},{"tag":"fixture","protocol":"freedom","settings":{"redirect":"${if (hostPort != null) "10.0.2.2:$hostPort" else "127.0.0.1:${listener.localPort}"}"}}],
             "routing":{"rules":[{"type":"field","ip":["198.18.0.42/32"],"outboundTag":"fixture"}]}}
        """.trimIndent())
        fun readStream(): ByteArray {
            val fd = instrumentation.uiAutomation.executeShellCommand("nc -w 8 198.18.0.42 18081")
            return ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
        }
        fun receiveStream() {
            val bytes = readStream()
            assertEquals("stream length through the Android VPN", payload.size, bytes.size)
            assertArrayEquals(payload, bytes)
        }

        fun activePhysicalTransport(transport: Int): Boolean {
            val manager = app.getSystemService(ConnectivityManager::class.java)
            val network = manager.activeNetwork ?: return false
            val capabilities = manager.getNetworkCapabilities(network) ?: return false
            return capabilities.hasTransport(transport) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }

        fun setFixtureStream(port: Int, available: Boolean) {
            val connection = URL("http://10.0.2.2:$port/__qa/stream")
                .openConnection(Proxy.NO_PROXY) as HttpURLConnection
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            connection.setRequestProperty("Content-Type", "application/json")
            try {
                connection.outputStream.use {
                    it.write(JSONObject().put("available", available).toString().toByteArray())
                }
                assertEquals(200, connection.responseCode)
                val result = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                assertEquals(available, result.getBoolean("available"))
            } finally {
                connection.disconnect()
            }
        }

        // Use an explicit shell script so UiAutomation gives the probe to nc on stdin.
        fun probeCapturedTraffic(protocol: String, marker: String, port: Int): String =
            shell("sh /data/local/tmp/skryon-probe-capture.sh $protocol $marker $port")

        fun addressProbe(protocol: String, phase: String): String {
            val marker = "$phase-$protocol-$addressFixture"
            val port = if (protocol == "dns") requireNotNull(auditPort) else 18104
            return shell("sh /data/local/tmp/skryon-probe-capture.sh $protocol $marker $port $ipv6AuditHost")
        }

        fun auditCapturedTraffic(port: Int) {
            // The app UID is deliberately excluded by the service. Prove that
            // both listeners are reachable before testing a tunneled shell UID.
            val address = InetAddress.getByName("10.0.2.2")
            val tcp = "excluded-tcp".toByteArray()
            Socket().use { socket ->
                socket.connect(InetSocketAddress(address, port), 3_000)
                socket.soTimeout = 3_000
                socket.getOutputStream().write(tcp)
                assertArrayEquals("ACK:excluded-tcp".toByteArray(), socket.getInputStream().readBytes())
            }
            val udp = "excluded-udp".toByteArray()
            DatagramSocket().use { socket ->
                socket.soTimeout = 3_000
                socket.send(DatagramPacket(udp, udp.size, address, port))
                val reply = DatagramPacket(ByteArray(64), 64)
                socket.receive(reply)
                assertArrayEquals("ACK:excluded-udp".toByteArray(), reply.data.copyOf(reply.length))
            }
            assertFalse(probeCapturedTraffic("tcp", "routed-tcp", port).contains("ACK:routed-tcp"))
            assertFalse(probeCapturedTraffic("udp", "routed-udp", port).contains("ACK:routed-udp"))
        }
        lateinit var vm: VpnMainViewModel
        val oldBoot = MmkvManager.decodeStartOnBoot()
        try {
            if (networkFixture != null) MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "2")
            if (networkFixture == "handoff") {
                shell("cmd connectivity airplane-mode disable")
                shell("svc data enable")
                shell("cmd wifi set-wifi-enabled enabled")
                waitFor("Wi-Fi is initially the default physical route", 30) {
                    activePhysicalTransport(NetworkCapabilities.TRANSPORT_WIFI)
                }
            }
            if (addressFixture != null) {
                // The guest's virtual resolver forwards to the isolated DNS audit on the runner.
                MmkvManager.encodeSettings(AppConfig.PREF_VPN_DNS, "10.0.2.3")
                MmkvManager.encodeSettings(AppConfig.PREF_PREFER_IPV6, true)
                Log.i("SkryonTvTest", "DNS_UNDERLAY $addressFixture ${addressProbe("dns", "before").lineSequence().firstOrNull()}")
                Log.i("SkryonTvTest", "IPV6_UNDERLAY $addressFixture ${addressProbe("ipv6", "before")}")
            }
            MmkvManager.encodeStartOnBoot(true)
            SkryonVpnConnectionIntent.markUserConnected()
            instrumentation.runOnMainSync {
                vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[VpnMainViewModel::class.java]
            }
            assertTrue(V2RayServiceManager.startVService(app, guid))
            waitFor("VPN daemon ready") { tunnel() != null && SkryonVpnConnectionIntent.isVpnServiceAlive() }
            val initialTunnel = tunnel()
            assertTrue("physical link initially available", physicalNetwork())
            waitFor("UI observes daemon") { vm.uiState.value.connectionState == VpnConnectionState.Connecting }
            receiveStream()
            if (networkFixture != null) {
                val port = requireNotNull(auditPort)
                val fixturePort = requireNotNull(apiPort)
                setFixtureStream(fixturePort, false)
                try {
                    assertEquals("Test endpoint is unavailable inside TUN", 0, readStream().size)
                    auditCapturedTraffic(port)
                    if (addressFixture != null) {
                        assertFalse("System DNS escaped the VPN", addressProbe("dns", "blocked").contains("ACK:blocked-dns-$addressFixture"))
                        assertFalse("IPv6 escaped the VPN", addressProbe("ipv6", "blocked").contains("ACK:blocked-ipv6-$addressFixture"))
                    }
                    assertEquals("Capture was lost during endpoint failure", initialTunnel, tunnel())
                } finally {
                    setFixtureStream(fixturePort, true)
                }
                receiveStream()
                if (networkFixture == "handoff") {
                    fun verifyHandoff(transport: Int, name: String) {
                        val started = SystemClock.elapsedRealtime()
                        waitFor("$name becomes the default physical route", 30) {
                            assertEquals("handoff replaced the active tunnel", initialTunnel, tunnel())
                            activePhysicalTransport(transport)
                        }
                        val deadline = SystemClock.elapsedRealtime() + 25_000
                        var bytes = readStream()
                        while (!bytes.contentEquals(payload) && SystemClock.elapsedRealtime() < deadline) {
                            assertEquals("handoff replaced the active tunnel", initialTunnel, tunnel())
                            SystemClock.sleep(300)
                            bytes = readStream()
                        }
                        assertArrayEquals("new TCP transfer on $name", payload, bytes)
                        assertEquals("handoff replaced the active tunnel", initialTunnel, tunnel())
                        Log.i("SkryonTvTest", "HANDOFF $name handle=$initialTunnel bytes=${bytes.size} elapsedMs=${SystemClock.elapsedRealtime() - started}")
                        auditCapturedTraffic(port)
                    }
                    shell("cmd wifi set-wifi-enabled disabled")
                    verifyHandoff(NetworkCapabilities.TRANSPORT_CELLULAR, "cellular")
                    shell("cmd wifi set-wifi-enabled enabled")
                    verifyHandoff(NetworkCapabilities.TRANSPORT_WIFI, "wifi")
                }
                V2RayServiceManager.stopVService(app)
                waitFor("manual OFF closes the audited tunnel") { tunnel() == null }
                // Confirm the shell's same TCP and UDP commands reach the
                // listeners once capture has been removed.
                val directTcp = "direct-tcp-$networkFixture"
                val directUdp = "direct-udp-$networkFixture"
                assertEquals("Direct TCP control after manual OFF", "ACK:$directTcp", probeCapturedTraffic("tcp", directTcp, port))
                assertEquals("Direct UDP control after manual OFF", "ACK:$directUdp", probeCapturedTraffic("udp", directUdp, port))
                if (addressFixture != null) {
                    val dns = addressProbe("dns", "after")
                    val ipv6 = addressProbe("ipv6", "after")
                    Log.i("SkryonTvTest", "DNS_AFTER_OFF $addressFixture ${dns.lineSequence().firstOrNull()}")
                    Log.i("SkryonTvTest", "IPV6_AFTER_OFF $addressFixture $ipv6")
                    assertEquals("IPv6 must work after OFF", "ACK:after-ipv6-$addressFixture", ipv6)
                    assertEquals("The system resolver must work after OFF", "ACK:after-dns-$addressFixture", dns)
                }
                Log.i("SkryonTvTest", "CAPTURE_AUDIT $networkFixture completed")
                return
            }
            if (stopControl != null) {
                val explicitOff = stopControl != "runtime"
                when (stopControl) {
                    "notification" -> MessageUtil.sendMsg2Service(app, AppConfig.MSG_STATE_USER_DISCONNECT, "")
                    "manager" -> V2RayServiceManager.stopVService(app)
                    "runtime" -> V2RayServiceManager.stopVServiceRuntime(app)
                }
                waitFor("$stopControl closes the VPN interface") { tunnel() == null }
                assertEquals("$stopControl must preserve the correct user intent", !explicitOff, SkryonVpnConnectionIntent.isArmed())
                assertEquals(
                    "$stopControl must preserve the correct recovery decision",
                    !explicitOff,
                    SkryonVpnConnectionIntent.shouldRetry(networkAvailable = true, vpnAlreadyRunning = false),
                )
                assertTrue("The user's auto-connect setting remains enabled", MmkvManager.decodeStartOnBoot())
                Log.i("SkryonTvTest", "STOP_CONTROL $stopControl explicitOff=$explicitOff tunClosed=true")
                return
            }
            Log.i("SkryonTvTest", "Initial 2 MiB verified through TUN $initialTunnel")
            if (soakSeconds != null) {
                // Leave only the foreground VPN service running. Each sample
                // comes from the routed shell UID and checks the actual bytes.
                instrumentation.runOnMainSync { store.viewModelStore.clear() }
                val start = SystemClock.elapsedRealtime()
                val duration = soakSeconds * 1_000L
                var sampleAt = 0L
                while (true) {
                    val elapsed = SystemClock.elapsedRealtime() - start
                    assertTrue("Background TUN sample missed at ${sampleAt / 1_000}s", elapsed - sampleAt <= 15_000L)
                    assertEquals("TUN changed before the background sample", initialTunnel, tunnel())
                    receiveStream()
                    assertEquals("TUN changed during the background sample", initialTunnel, tunnel())
                    Log.i("SkryonTvTest", "SOAK_SAMPLE seconds=${elapsed / 1_000} handle=$initialTunnel bytes=${payload.size}")
                    if (sampleAt == duration) break
                    sampleAt = minOf(sampleAt + 60_000L, duration)
                    SystemClock.sleep((start + sampleAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                }
                SkryonVpnConnectionIntent.markUserDisconnected()
                V2RayServiceManager.stopVService(app)
                waitFor("manual OFF closes tunnel after background soak") { tunnel() == null }
                return
            }
            assertTrue("duplicate start accepted", V2RayServiceManager.startVService(app, guid))
            SystemClock.sleep(1200)
            assertEquals("duplicate start must retain tunnel", initialTunnel, tunnel())
            receiveStream()
            Log.i("SkryonTvTest", "Duplicate START kept VPN network $initialTunnel")
            instrumentation.runOnMainSync {
                store.viewModelStore.clear()
                vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[VpnMainViewModel::class.java]
            }
            waitFor("recreated UI observes existing daemon") { vm.uiState.value.connectionState == VpnConnectionState.Connecting }
            assertEquals("UI recreation must retain tunnel", initialTunnel, tunnel())
            receiveStream()
            Log.i("SkryonTvTest", "UI recreation kept VPN network $initialTunnel; host fixture=$hostPort")
            val deadline = SystemClock.elapsedRealtime() + 45_000
            var transfers = 0
            while (SystemClock.elapsedRealtime() < deadline) {
                assertEquals("health-check timeout replaced or closed TUN", initialTunnel, tunnel())
                receiveStream()
                transfers++
                SystemClock.sleep(400)
            }
            Log.i("SkryonTvTest", "Verified ${2 * transfers} MiB across health-check timeout on TUN $initialTunnel")
            assertEquals(VpnConnectionState.Connecting, vm.uiState.value.connectionState)
            assertFalse(vm.uiState.value.timerVisible)
            assertTrue("manual OFF available during verification", vm.uiState.value.connectButtonEnabled)

            for (seconds in durations) {
                Log.i("SkryonTvTest", "Outage started: mode=$mode seconds=$seconds")
                try {
                    if (mode == "physical") {
                        shell("cmd connectivity airplane-mode enable")
                        shell("svc wifi disable")
                        shell("svc data disable")
                        waitFor("all physical networks lost") { !physicalNetwork() }
                    } else {
                        endpointAvailable.set(false)
                        assertTrue("underlay available during the endpoint outage", physicalNetwork())
                    }
                    val restoreAt = SystemClock.elapsedRealtime() + seconds * 1000L
                    while (SystemClock.elapsedRealtime() < restoreAt) {
                        assertEquals("TUN recreated during a $mode outage of $seconds s", initialTunnel, tunnel())
                        val remaining = restoreAt - SystemClock.elapsedRealtime()
                        if (remaining > 0) SystemClock.sleep(minOf(1000L, remaining))
                    }
                } finally {
                    endpointAvailable.set(true)
                    if (mode == "physical") restorePhysicalNetwork()
                }
                waitFor("physical link available after outage", 30) { physicalNetwork() }
                receiveStream()
                assertEquals("traffic recovered on a different TUN", initialTunnel, tunnel())
                Log.i("SkryonTvTest", "TUN_RECOVERED mode=$mode seconds=$seconds handle=$initialTunnel bytes=${payload.size}")
            }
            instrumentation.runOnMainSync { vm.onDisconnectClick { V2RayServiceManager.stopVService(app) } }
            waitFor("manual OFF closes tunnel") { tunnel() == null }
            shell("svc wifi disable")
            shell("svc wifi enable")
            SystemClock.sleep(12_000)
            assertFalse(SkryonVpnConnectionIntent.isArmed())
            assertNull("network recovery must respect manual OFF", tunnel())
        } finally {
            if (mode == "physical" || networkFixture == "handoff") restorePhysicalNetwork()
            if (networkFixture != null) {
                MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, previousBypassLan ?: "1")
            }
            if (addressFixture != null) {
                MmkvManager.encodeSettings(AppConfig.PREF_VPN_DNS, previousVpnDns ?: AppConfig.DNS_VPN)
                MmkvManager.encodeSettings(AppConfig.PREF_PREFER_IPV6, previousIpv6)
            }
            SkryonVpnConnectionIntent.markUserDisconnected()
            V2RayServiceManager.stopVService(app)
            MmkvManager.encodeStartOnBoot(oldBoot)
            instrumentation.runOnMainSync { store.viewModelStore.clear() }
            listener.close()
            source.join(1500)
            MmkvManager.removeServer(guid)
        }
    }
}
