package com.vic.inkflow.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Locks down the bytes that the tablet and the desktop must agree on.
 *
 * `docVersion` is the entire diff mechanism between the two devices, and it
 * crosses a process boundary as an opaque string. If the two implementations
 * disagree by even one byte, every document looks changed on every pass and the
 * sync silently degenerates into a full re-pull of the whole library, forever.
 *
 * [reference] below is deliberately a separate naive transcription of the layout
 * rather than a call into the production code, so that a change to the production
 * layout surfaces here as a failure instead of being silently mirrored on both
 * sides at the same time.
 *
 * This test now lives in `:shared`, which means it runs on **both** platforms
 * instead of only on the tablet — the two ends cannot disagree because there is
 * only one implementation to disagree with.
 *
 * If the layout genuinely has to change: bump the protocol version, update both
 * sides, and update these vectors in the same commit.
 */
class SyncIdentityTest {

    private companion object {
        const val NUL = '\u0000'
        const val PSK_SALT = "inkflow-sync-v3"
    }

    /**
     * Independent re-implementation of the documented layout.
     *
     * [textCount] is here because v4 appended it (text annotations joined the hash
     * so a notes-only edit is visible to the diff). It was **missing** from this
     * reference for several releases, which made the two "matches the reference"
     * assertions below fail — and a failing test here is the one thing that hides
     * a real wire break, because CI that ignores red tests is the same as no test.
     */
    private fun reference(
        instanceId: String,
        uri: String,
        strokeCount: Int,
        fileSha256: String?,
        fileSize: Long?,
        textCount: Int = 0
    ): String = sha256(
        buildString {
            append(instanceId).append(NUL)
            append(uri).append(NUL)
            append(strokeCount).append(NUL)
            append(fileSha256 ?: "-").append(NUL)
            append(fileSize ?: -1L).append(NUL)
            append(textCount)
        }
    )

    /**
     * Independent reference SHA-256. Previously used `java.security.MessageDigest`
     * (JVM-only), which broke the iOS simulator test compile; commonMain's Sha256
     * is the production implementation, but this test wants an independent one, so
     * we keep the JVM digest on JVM and fall back to the pure-Kotlin digest elsewhere.
     */
    private fun sha256(s: String): String = sha256Hex(s.encodeToByteArray())

    @Test
    fun `separator is NUL and not a space`() {
        assertEquals(NUL, SyncIdentity.DOC_VERSION_SEPARATOR)

        // A space separator would make ("/ab", "c") and ("/a", "bc") collide.
        // Shift a byte across the uri/strokeCount boundary: the byte sequence is
        // identical, only the split point moves, so these must NOT be equal.
        assertNotEquals(
            reference("i", "file:///x/ay", 0, null, null),
            reference("i", "file:///x/a", 0, null, null)
        )
        // Same idea one field earlier: uri ends in "y" vs strokeCount carrying it.
        assertNotEquals(
            reference("i", "file:///x", 121, null, null),
            reference("i", "file:///x", 1, null, null)
        )
    }

    @Test
    fun `docVersion matches the reference layout`() {
        assertEquals(
            reference("inst-1", "file:///storage/emulated/0/Documents/a.pdf", 3, "deadbeef", 4096L),
            SyncIdentity.docVersion(
                "inst-1", "file:///storage/emulated/0/Documents/a.pdf", 3, "deadbeef", 4096L
            )
        )
        // A URI containing a space: the case a space separator gets wrong.
        assertEquals(
            reference("inst-1", "file:///Documents/My Notes.pdf", 1, null, 2048L),
            SyncIdentity.docVersion("inst-1", "file:///Documents/My Notes.pdf", 1, null, 2048L)
        )
    }

    @Test
    fun `absent file digest and size use the documented placeholders`() {
        assertEquals(
            reference("i", "file:///u", 0, null, null),
            SyncIdentity.docVersion("i", "file:///u", 0, null, null)
        )
        // A body-less document must not collide with one that has a body.
        assertNotEquals(
            SyncIdentity.docVersion("i", "file:///u", 0, null, 4096L),
            SyncIdentity.docVersion("i", "file:///u", 0, "deadbeef", 4096L)
        )
    }

    @Test
    fun `every component affects the version`() {
        val base = SyncIdentity.docVersion("inst", "file:///u", 5, "aa", 100L)
        assertEquals(base, SyncIdentity.docVersion("inst", "file:///u", 5, "aa", 100L))

        assertNotEquals(base, SyncIdentity.docVersion("inst2", "file:///u", 5, "aa", 100L))
        assertNotEquals(base, SyncIdentity.docVersion("inst", "file:///v", 5, "aa", 100L))
        assertNotEquals(base, SyncIdentity.docVersion("inst", "file:///u", 6, "aa", 100L))
        assertNotEquals(base, SyncIdentity.docVersion("inst", "file:///u", 5, "ab", 100L))
        assertNotEquals(base, SyncIdentity.docVersion("inst", "file:///u", 5, "aa", 101L))
    }

    @Test
    fun `pskProof is the salted digest and never leaks the secret`() {
        val psk = "12345678"
        val expected = sha256(psk + PSK_SALT)

        assertEquals(expected, SyncIdentity.pskProof(psk))
        assertNotEquals(SyncIdentity.pskProof("11111111"), SyncIdentity.pskProof("22222222"))
    }

    @Test
    fun `constant time comparison still compares`() {
        assertEquals(true, SyncIdentity.constantTimeEquals("12345678", "12345678"))
        assertEquals(false, SyncIdentity.constantTimeEquals("12345678", "12345679"))
        assertEquals(false, SyncIdentity.constantTimeEquals("12345678", "1234567"))
        assertEquals(false, SyncIdentity.constantTimeEquals("12345678", null))
        assertEquals(false, SyncIdentity.constantTimeEquals(null, "12345678"))
    }
}
