package io.github.christiandonatti.fwip.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encryption for the reading data kept in the GitHub gist. Same idea as the Cais app: the
 * gist only ever holds text encrypted with AES-256-GCM, and the key goes from one device to
 * another without passing through GitHub in the clear.
 *
 * Plain JVM code (no Android classes) so it can be unit tested.
 */
object GistCrypto {
    private val random = SecureRandom()
    private val b64 = Base64.getEncoder()
    private val unb64 = Base64.getDecoder()

    fun newKey(): String = ByteArray(32).also(random::nextBytes).let(b64::encodeToString)

    /** "f1.<iv>.<ciphertext+tag>", the text gzipped first (reading data compresses well). */
    fun encrypt(keyB64: String, text: String): String {
        val iv = ByteArray(12).also(random::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(unb64.decode(keyB64), "AES"), GCMParameterSpec(128, iv))
        return "f1." + b64.encodeToString(iv) + "." + b64.encodeToString(c.doFinal(gzip(text.toByteArray())))
    }

    fun decrypt(keyB64: String, s: String): String {
        val parts = s.trim().split('.')
        require(parts.size == 3 && parts[0] == "f1") { "format" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(unb64.decode(keyB64), "AES"), GCMParameterSpec(128, unb64.decode(parts[1])))
        return gunzip(c.doFinal(unb64.decode(parts[2]))).decodeToString()
    }

    private fun gzip(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()
    private fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }

    // ---------- Pairing code: everything another device needs, to paste there (ends with a dot) ----------

    data class Pair(val token: String, val gistId: String, val key: String, val user: String)

    private const val PREFIX = "FWIP1:"

    fun pairCode(p: Pair): String =
        PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(listOf(p.token, p.gistId, p.key, p.user).joinToString("\n").toByteArray()) + "."

    /** Finds a pairing code anywhere in [text] (spaces and line breaks from copying are ignored). */
    fun parsePairCode(text: String): Pair? {
        val m = Regex("FWIP1:([A-Za-z0-9_-]+)").find(text.replace(Regex("\\s+"), "")) ?: return null
        val parts = runCatching { Base64.getUrlDecoder().decode(m.groupValues[1]).decodeToString().split('\n') }.getOrNull() ?: return null
        if (parts.size < 3 || parts.take(3).any { it.isBlank() }) return null
        return Pair(parts[0], parts[1], parts[2], parts.getOrElse(3) { "" })
    }

    // ---------- Approving a new device: the key travels sealed for that device only ----------

    fun newDeviceKeys(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun publicKeyText(kp: KeyPair): String = b64.encodeToString(kp.public.encoded)

    fun privateKeyText(kp: KeyPair): String = b64.encodeToString(kp.private.encoded)

    fun keyPairFrom(publicText: String, privateText: String): KeyPair {
        val f = KeyFactory.getInstance("EC")
        return KeyPair(
            f.generatePublic(X509EncodedKeySpec(unb64.decode(publicText))),
            f.generatePrivate(java.security.spec.PKCS8EncodedKeySpec(unb64.decode(privateText))),
        )
    }

    private fun shared(mine: KeyPair, theirPublic: String): String {
        val their = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(unb64.decode(theirPublic)))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(mine.private)
        ka.doPhase(their, true)
        return b64.encodeToString(MessageDigest.getInstance("SHA-256").digest(ka.generateSecret()))
    }

    /** On the device that approves: seals [syncKey] for the device whose public key is [theirPublic]. */
    fun seal(syncKey: String, theirPublic: String): kotlin.Pair<String, String> {
        val eph = newDeviceKeys()
        return publicKeyText(eph) to encrypt(shared(eph, theirPublic), syncKey)
    }

    /** On the new device: opens what [seal] produced. */
    fun open(mine: KeyPair, senderPublic: String, sealed: String): String = decrypt(shared(mine, senderPublic), sealed)

    /** Short code shown on both devices, so the person can see the request is theirs. */
    fun fingerprint(publicText: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(unb64.decode(publicText))
        val n = ((d[0].toInt() and 0xff) shl 16) or ((d[1].toInt() and 0xff) shl 8) or (d[2].toInt() and 0xff)
        return "%03d %03d".format((n / 1000) % 1000, n % 1000)
    }
}
