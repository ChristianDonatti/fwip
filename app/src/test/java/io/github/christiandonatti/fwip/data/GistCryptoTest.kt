package io.github.christiandonatti.fwip.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GistCryptoTest {
    @Test fun encryptsAndDecrypts() {
        val key = GistCrypto.newKey()
        val text = "{\"progress\":{\"a|1\":{\"page\":3}}}".repeat(50)
        val sealed = GistCrypto.encrypt(key, text)
        assertTrue(sealed.startsWith("f1."))
        assertTrue("gzipped", sealed.length < text.length)
        assertEquals(text, GistCrypto.decrypt(key, sealed))
        assertNotEquals(sealed, GistCrypto.encrypt(key, text))
    }

    @Test(expected = Exception::class) fun wrongKeyFails() {
        GistCrypto.decrypt(GistCrypto.newKey(), GistCrypto.encrypt(GistCrypto.newKey(), "x"))
    }

    @Test fun pairCodeRoundTrip() {
        val p = GistCrypto.Pair("gho_abc", "123abc", GistCrypto.newKey(), "ChristianDonatti")
        val code = GistCrypto.pairCode(p)
        assertEquals(p, GistCrypto.parsePairCode(code))
        // Copied with line breaks and text around it.
        assertEquals(p, GistCrypto.parsePairCode("Meu código:\n" + code.chunked(20).joinToString("\n ") + "\nfim"))
        assertNull(GistCrypto.parsePairCode("FWIP1:"))
        assertNull(GistCrypto.parsePairCode("nada aqui"))
    }

    @Test fun approvingSealsTheKeyForTheNewDevice() {
        val syncKey = GistCrypto.newKey()
        val newDevice = GistCrypto.newDeviceKeys()
        val pub = GistCrypto.publicKeyText(newDevice)
        val (senderPub, sealed) = GistCrypto.seal(syncKey, pub)
        // Keys kept as text survive closing the app.
        val restored = GistCrypto.keyPairFrom(pub, GistCrypto.privateKeyText(newDevice))
        assertEquals(syncKey, GistCrypto.open(restored, senderPub, sealed))
        assertEquals(7, GistCrypto.fingerprint(pub).length)
    }
}
