package com.v2ray.ang.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.v2ray.ang.ui.premium.parseSyncSnapshot
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncSnapshotTest {
    private fun snapshot() = JSONObject("""{"ok":true,"changed":true,"revision":7}""")

    @Test fun incompleteResponsesCannotClearAccess() {
        assertFalse(parseSyncSnapshot(snapshot()).ok)
        for (invalid in listOf(false, "", JSONObject(), JSONObject().put("id", 1).put("config", ""))) {
            assertFalse(parseSyncSnapshot(snapshot().put("server", invalid)).ok)
        }
        val missingRevision = snapshot().put("server", JSONObject.NULL).apply { remove("revision") }
        assertFalse(parseSyncSnapshot(missingRevision).ok)
        assertFalse(parseSyncSnapshot(snapshot().put("server", JSONObject.NULL).put("reason", "busy")).ok)
    }

    @Test fun deletionAndInactiveLeaseAreDistinct() {
        val deleted = snapshot().put("server", JSONObject.NULL)
        assertEquals("no_server", parseSyncSnapshot(deleted).reason)
        val idle = deleted.put("changed", false).put("revision", -1).put("reason", "session_inactive")
        assertEquals("session_inactive", parseSyncSnapshot(idle).reason)
    }

    @Test fun assignedServerIsRetained() {
        val server = JSONObject().put("id", 5).put("config", "vless://fixture")
        val result = parseSyncSnapshot(snapshot().put("server", server))
        assertTrue(result.ok)
        assertEquals(5L, result.serverId)
        assertEquals("vless://fixture", result.config)
    }
}
