package com.kaiser.rivet.browser.companion.ipc

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import com.kaiser.rivet.browser.companion.control.BrowserControl
import com.kaiser.rivet.browser.ipc.BRIDGE
import com.kaiser.rivet.browser.ipc.BROWSER
import com.kaiser.rivet.browser.ipc.BrowserPeerIdentity
import com.kaiser.rivet.browser.ipc.BrowserStatusClient
import com.kaiser.rivet.browser.ipc.BrowserWire
import com.kaiser.rivet.browser.ipc.IBrowserClientEvents
import com.kaiser.rivet.browser.ipc.IRivetBrowser
import com.kaiser.rivet.browser.ipc.RIVET
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import org.robolectric.shadows.ShadowBinder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class BrowserBinderTest {
    // Force generated Proxy -> Parcel -> Stub even in one JVM.
    private class Pipe(private val target: IBinder) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int) =
            target.transact(code, data, reply, flags)
    }

    private class Events : IBrowserClientEvents.Stub() {
        val connects = LinkedBlockingQueue<Pair<UUID, UUID>>()
        val states = LinkedBlockingQueue<Pair<Long, Int>>()

        override fun connected(
            version: Int, features: Int, clientHi: Long, clientLo: Long, channelHi: Long, channelLo: Long
        ) {
            connects.offer(UUID(clientHi, clientLo) to UUID(channelHi, channelLo))
        }

        override fun state(channelHi: Long, channelLo: Long, sequence: Long, code: Int) {
            states.offer(sequence to code)
        }

        override fun reply(channelHi: Long, channelLo: Long, sequence: Long, ok: Boolean, code: String, body: String) {}
    }

    @Test fun packageLookupUsesOneCurrentSignerAndAnExclusiveUid() {
        val pm = RuntimeEnvironment.getApplication().packageManager
        val packages = shadowOf(pm)
        val current = Signature(byteArrayOf(1, 2, 3))
        val past = Signature(byteArrayOf(5, 6, 7))
        val uid = 12234
        fun install(vararg signatures: Signature) {
            val signing = SigningInfo()
            val shadow = Shadow.extract<ShadowSigningInfo>(signing)
            shadow.setSignatures(arrayOf(*signatures))
            shadow.setPastSigningCertificates(arrayOf(past, current))
            packages.installPackage(PackageInfo().apply {
                packageName = RIVET
                applicationInfo = ApplicationInfo().also {
                    it.packageName = RIVET
                    it.uid = uid
                    it.enabled = true
                }
                signingInfo = signing
            })
            packages.setPackagesForUid(uid, RIVET)
        }
        install(current)
        val app = checkNotNull(BrowserPeerIdentity.resolve(pm, RIVET))
        val digest = MessageDigest.getInstance("SHA-256").digest(current.toByteArray())
        assertEquals(digest.joinToString("") { "%02x".format(it) }, app.current.sha256)
        assertEquals(uid, app.uid)
        packages.setPackagesForUid(uid, RIVET, "other")
        assertNull(BrowserPeerIdentity.resolve(pm, RIVET))
        install(current, past)
        assertNull(BrowserPeerIdentity.resolve(pm, RIVET))
    }

    @Test fun actualServiceHasNoTrustRootOrIntentActivation() {
        val service = Robolectric.buildService(BrowserBridgeService::class.java).create()
        val intent = Intent().setClassName(BROWSER, BRIDGE).putExtra("enabled", true)
        assertNull(service.get().onBind(intent))
        assertNull(service.get().onBind(Intent()))
        service.destroy()
    }

    @Test fun generatedTransactionsRejectMismatchedVersionReplayAndOldBindings() {
        val control = BrowserControl()
        val uids = LinkedBlockingQueue<Int>()
        BrowserEndpoint(control) { uid -> uids.offer(uid); true }.use { endpoint ->
            val service = IRivetBrowser.Stub.asInterface(Pipe(endpoint))
            val callback = Events()
            val sink = IBrowserClientEvents.Stub.asInterface(Pipe(callback))
            ShadowBinder.setCallingUid(12001)
            try {
                service.connect(2, 1, 0, 1, sink)
                service.connect(1, 3, 0, 2, sink)
                service.connect(1, 1, 3, 4, sink)
            } finally {
                ShadowBinder.setCallingUid(Process.myUid())
            }
            val hello = checkNotNull(callback.connects.poll(5, SECONDS))
            assertEquals(UUID(3, 4), hello.first)
            repeat(3) { assertEquals(12001, uids.poll(5, SECONDS)) }
            val hi = hello.second.mostSignificantBits
            val lo = hello.second.leastSignificantBits
            assertEquals(BrowserWire.State.DETACHED, control.state())
            service.status(hi, lo + 1, 1)
            service.status(hi, lo, 1)
            assertEquals(1L to BrowserWire.State.PRIVATE.code, callback.states.poll(5, SECONDS))
            service.status(hi, lo, 1)
            service.status(hi, lo, 3)
            service.status(hi, lo, 2)
            assertEquals(2L to BrowserWire.State.PRIVATE.code, callback.states.poll(5, SECONDS))
            endpoint.close()
            assertEquals(BrowserWire.State.DETACHED, control.state())
            service.status(hi, lo, 3)
            assertTrue(callback.states.isEmpty())
        }
    }

    @Test fun wrongCallerCannotReachCallbackOrClaimTheGlobalSlot() {
        val control = BrowserControl()
        val callback = Events()
        val checked = LinkedBlockingQueue<Int>()
        BrowserEndpoint(control) { uid -> checked.offer(uid); false }.use { endpoint ->
            val service = IRivetBrowser.Stub.asInterface(Pipe(endpoint))
            service.connect(1, 1, 1, 2, callback)
            assertNotNull(checked.poll(5, SECONDS))
            endpoint.close()
            assertTrue(callback.connects.isEmpty())
            assertEquals(BrowserWire.State.DETACHED, control.state())
        }
    }

    @Test fun bothEndsCheckTheCurrentPeerAndOnlyOneStatusReturnsPerRequest() {
        val control = BrowserControl()
        val states = LinkedBlockingQueue<BrowserWire.State>()
        val checks = LinkedBlockingQueue<Int>()
        BrowserEndpoint(control) { true }.use { endpoint ->
            val service = IRivetBrowser.Stub.asInterface(Pipe(endpoint))
            BrowserStatusClient(service, { uid -> checks.offer(uid); true }, states::offer).use { client ->
                client.connect()
                assertEquals(BrowserWire.State.PRIVATE, states.poll(5, SECONDS))
                client.requestStatus()
                assertEquals(BrowserWire.State.PRIVATE, states.poll(5, SECONDS))
                assertEquals(3, checks.size)
                assertTrue(states.isEmpty())
            }
        }
    }

    @Test fun aRevokedCallbackPeerCannotDriveASubsequentStatusRequest() {
        val control = BrowserControl()
        val states = LinkedBlockingQueue<BrowserWire.State>()
        val checks = LinkedBlockingQueue<Int>()
        BrowserEndpoint(control) { true }.use { endpoint ->
            val service = IRivetBrowser.Stub.asInterface(Pipe(endpoint))
            BrowserStatusClient(service, { uid -> checks.offer(uid); false }, states::offer).use { client ->
                client.connect()
                assertNotNull(checks.poll(5, SECONDS))
                client.close()
                assertEquals(BrowserWire.State.DETACHED, control.state())
                assertTrue(states.isEmpty())
            }
        }
    }

    @Test fun oversizedParcelRejectedBeforeAnyRequestIsDecoded() {
        val data = Parcel.obtain()
        try {
            data.writeByteArray(ByteArray(BrowserWire.MAX_BYTES + 8))
            data.setDataPosition(0)
            BrowserEndpoint(BrowserControl()) { fail("peer lookup"); false }.use { endpoint ->
                assertFalse(endpoint.onTransact(IBinder.FIRST_CALL_TRANSACTION, data, null, IBinder.FLAG_ONEWAY))
            }
        } finally {
            data.recycle()
        }
    }
}
