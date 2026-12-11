package io.github.christiandonatti.fwip.data

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.christiandonatti.fwip.BuildConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A GitHub answer that was not OK; [status] 401 means the access was revoked. */
class GitHubException(val status: Int, message: String) : IOException(message)

/**
 * The few GitHub calls the sync needs: signing in without a password (device flow) and
 * reading and writing one secret gist. Only the "gist" scope is asked for.
 */
class GitHubApi(private val token: String?) {
    private fun request(path: String) = Request.Builder()
        .url(if (path.startsWith("http")) path else API + path)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", "Fwip/${BuildConfig.VERSION_NAME}")
        .apply { if (token != null) header("Authorization", "Bearer $token") }

    private fun call(b: Request.Builder): String {
        http.newCall(b.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(text).optString("message") }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP ${r.code}"
                throw GitHubException(r.code, msg)
            }
            return text
        }
    }

    private fun json(method: String, path: String, body: JSONObject? = null): JSONObject {
        val b = request(path)
        val rb = body?.toString()?.toRequestBody(JSON)
        when (method) {
            "GET" -> b.get()
            "POST" -> b.post(rb ?: "{}".toRequestBody(JSON))
            "PATCH" -> b.patch(rb ?: "{}".toRequestBody(JSON))
            "DELETE" -> b.delete()
        }
        val text = call(b)
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    // ---------- Device flow: the app shows a code, the person approves it on github.com ----------

    class DeviceCode(val deviceCode: String, val userCode: String, val verificationUri: String, val interval: Int, val expiresIn: Int)

    fun deviceStart(): DeviceCode {
        val o = JSONObject(call(Request.Builder().url("$WEB/login/device/code").header("Accept", "application/json")
            .post(JSONObject().put("client_id", CLIENT_ID).put("scope", "gist").toString().toRequestBody(JSON))))
        if (!o.has("device_code")) throw IOException(o.optString("error_description", o.optString("error", "device code")))
        return DeviceCode(o.getString("device_code"), o.getString("user_code"), o.optString("verification_uri", "$WEB/login/device"), o.optInt("interval", 5), o.optInt("expires_in", 900))
    }

    /** The token once approved; null while waiting; "slow_down" makes the caller wait longer. */
    sealed interface Poll {
        data class Token(val token: String) : Poll
        data object Waiting : Poll
        data object SlowDown : Poll
        data class Failed(val error: String) : Poll
    }

    fun devicePoll(deviceCode: String): Poll {
        val o = JSONObject(call(Request.Builder().url("$WEB/login/oauth/access_token").header("Accept", "application/json")
            .post(JSONObject().put("client_id", CLIENT_ID).put("device_code", deviceCode)
                .put("grant_type", "urn:ietf:params:oauth:grant-type:device_code").toString().toRequestBody(JSON))))
        o.optString("access_token").takeIf { it.isNotBlank() }?.let { return Poll.Token(it) }
        return when (val e = o.optString("error")) {
            "authorization_pending" -> Poll.Waiting
            "slow_down" -> Poll.SlowDown
            else -> Poll.Failed(e.ifBlank { "unknown" })
        }
    }

    // ---------- The gist ----------

    fun user(): String = json("GET", "/user").optString("login")

    /** The Fwip gist of this account, found by its marker file. */
    fun findGist(): String? {
        for (page in 1..10) {
            val arr = org.json.JSONArray(call(request("/gists?per_page=100&page=$page").get()))
            for (i in 0 until arr.length()) {
                val g = arr.getJSONObject(i)
                if (g.optJSONObject("files")?.has(MARKER) == true) return g.getString("id")
            }
            if (arr.length() < 100) break
        }
        return null
    }

    fun createGist(key: String): String {
        val marker = JSONObject().put("app", "fwip").put("v", 1).put("check", GistCrypto.encrypt(key, CHECK)).put("created", System.currentTimeMillis())
        val body = JSONObject()
            .put("description", "Fwip: reading sync (encrypted, do not edit)")
            .put("public", false)
            .put("files", JSONObject().put(MARKER, JSONObject().put("content", marker.toString(1))))
        return json("POST", "/gists", body).getString("id")
    }

    /** File name to text, every file of the gist. */
    fun files(gistId: String): Map<String, String> {
        val g = json("GET", "/gists/$gistId")
        val files = g.optJSONObject("files") ?: throw GitHubException(404, "gist")
        if (!files.has(MARKER)) throw GitHubException(404, "gist")
        return files.keys().asSequence().associateWith { name ->
            val f = files.getJSONObject(name)
            if (!f.optBoolean("truncated") && f.has("content")) f.getString("content")
            else call(request(f.getString("raw_url")).get())
        }
    }

    /** Writes the given files; a null text deletes that file. */
    fun write(gistId: String, files: Map<String, String?>) {
        val o = JSONObject()
        files.forEach { (name, text) -> o.put(name, if (text == null) JSONObject.NULL else JSONObject().put("content", text)) }
        json("PATCH", "/gists/$gistId", JSONObject().put("files", o))
    }

    /** Whether [key] opens this sync. */
    fun checkKey(gistId: String, key: String): Boolean {
        val marker = JSONObject(files(gistId)[MARKER] ?: return false)
        return runCatching { GistCrypto.decrypt(key, marker.getString("check")) == CHECK }.getOrDefault(false)
    }

    companion object {
        const val CLIENT_ID = "Ov23liWIcfJBrj4BJVXR"
        const val MARKER = "fwip-sync.json"
        private const val CHECK = "fwip-ok"
        private const val API = "https://api.github.com"
        private const val WEB = "https://github.com"
        private val JSON = "application/json".toMediaType()
        private val http by lazy {
            OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        }
    }
}

/** What this device keeps to reach the gist: the token, the gist and the key (sealed by the Android keystore). */
object GitHubAccount {
    data class Creds(val token: String, val gistId: String?, val key: String?, val user: String)

    private const val ALIAS = "fwip_github"
    private fun prefs(context: Context) = context.getSharedPreferences("fwip_github", Context.MODE_PRIVATE)

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return g.generateKey()
    }

    private fun seal(text: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secret())
        val b = java.util.Base64.getEncoder()
        return b.encodeToString(c.iv) + "." + b.encodeToString(c.doFinal(text.toByteArray()))
    }

    private fun unseal(s: String): String? = runCatching {
        val (iv, ct) = s.split('.', limit = 2)
        val d = java.util.Base64.getDecoder()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, d.decode(iv)))
        c.doFinal(d.decode(ct)).decodeToString()
    }.getOrNull()

    fun get(context: Context): Creds? {
        val raw = prefs(context).getString("creds", null) ?: return null
        val o = runCatching { JSONObject(unseal(raw) ?: return null) }.getOrNull() ?: return null
        return Creds(o.getString("t"), o.optString("g").ifBlank { null }, o.optString("k").ifBlank { null }, o.optString("u"))
    }

    fun set(context: Context, creds: Creds?) {
        val e = prefs(context).edit()
        if (creds == null) e.remove("creds") else {
            val o = JSONObject().put("t", creds.token).put("g", creds.gistId.orEmpty()).put("k", creds.key.orEmpty()).put("u", creds.user)
            e.putString("creds", seal(o.toString()))
        }
        e.apply()
    }

    /** Key pair of a join request waiting for approval (kept so the wait survives closing the app). */
    fun joinKeys(context: Context): java.security.KeyPair? {
        val p = prefs(context)
        val pub = p.getString("joinPub", null) ?: return null
        val priv = p.getString("joinPriv", null)?.let(::unseal) ?: return null
        return runCatching { GistCrypto.keyPairFrom(pub, priv) }.getOrNull()
    }

    fun setJoinKeys(context: Context, kp: java.security.KeyPair?) {
        val e = prefs(context).edit()
        if (kp == null) e.remove("joinPub").remove("joinPriv")
        else e.putString("joinPub", GistCrypto.publicKeyText(kp)).putString("joinPriv", seal(GistCrypto.privateKeyText(kp)))
        e.apply()
    }
}

/**
 * Sync place in a secret gist. Each device writes "dev-<id>.fwip" (its state, encrypted) and
 * reads the others'. New devices ask to join with "join-<id>.json" and get the key back in
 * "grant-<id>.json", sealed for them.
 */
data class GistPlace(override val uri: Uri) : SyncPlace {
    val gistId: String get() = uri.authority.orEmpty()

    private fun creds(context: Context): GitHubAccount.Creds =
        GitHubAccount.get(context)?.takeIf { it.key != null && it.gistId == gistId } ?: throw GitHubException(401, "not signed in")

    override fun readAll(context: Context): Map<String, JSONObject> {
        val c = creds(context)
        val files = GitHubApi(c.token).files(gistId)
        lastFiles = files
        return files.filterKeys { it.startsWith("dev-") && it.endsWith(".fwip") }.mapNotNull { (name, text) ->
            runCatching { name.removePrefix("dev-").removeSuffix(".fwip") + ".json" to JSONObject(GistCrypto.decrypt(c.key!!, text)) }.getOrNull()
        }.toMap()
    }

    override fun write(context: Context, name: String, text: String) {
        val c = creds(context)
        GitHubApi(c.token).write(gistId, mapOf("dev-" + name.removeSuffix(".json") + ".fwip" to GistCrypto.encrypt(c.key!!, text)))
    }

    /** Devices asking to join, as seen in the last [readAll]. */
    fun requests(): List<JoinRequest> = lastFiles.filterKeys { it.startsWith("join-") }.mapNotNull { (name, text) ->
        runCatching {
            val o = JSONObject(text)
            val id = name.removePrefix("join-").removeSuffix(".json")
            if (lastFiles.containsKey("grant-$id.json")) null
            else JoinRequest(id, o.optString("name"), o.getString("pub"), o.optLong("t"))
        }.getOrNull()
    }

    @Volatile private var lastFiles: Map<String, String> = emptyMap()

    companion object {
        const val SCHEME = "fwip-gist"
        fun uriFor(gistId: String): Uri = Uri.parse("$SCHEME://$gistId")
        fun isGist(uri: Uri) = uri.scheme == SCHEME
    }
}

data class JoinRequest(val deviceId: String, val name: String, val publicKey: String, val time: Long) {
    val code: String get() = GistCrypto.fingerprint(publicKey)
}

/** Signing in, joining and approving: the steps around [GistPlace]. */
object GitHubJoin {
    /** After signing in: uses the account's Fwip gist, or makes one. Returns true when this device has the key. */
    fun afterSignIn(context: Context, token: String): GitHubAccount.Creds {
        val api = GitHubApi(token)
        val user = api.user()
        val existing = GitHubAccount.get(context)
        val gist = api.findGist()
        val creds = when {
            gist == null -> { val key = GistCrypto.newKey(); GitHubAccount.Creds(token, api.createGist(key), key, user) }
            existing?.gistId == gist && existing.key != null && api.checkKey(gist, existing.key) -> existing.copy(token = token, user = user)
            else -> GitHubAccount.Creds(token, gist, null, user)
        }
        GitHubAccount.set(context, creds)
        return creds
    }

    /** Puts this device's request in the gist; returns the code to compare on both screens. */
    fun ask(context: Context, deviceId: String, deviceName: String): String {
        val c = GitHubAccount.get(context) ?: throw GitHubException(401, "not signed in")
        val kp = GitHubAccount.joinKeys(context) ?: GistCrypto.newDeviceKeys().also { GitHubAccount.setJoinKeys(context, it) }
        val pub = GistCrypto.publicKeyText(kp)
        GitHubApi(c.token).write(c.gistId!!, mapOf("join-$deviceId.json" to JSONObject().put("name", deviceName).put("pub", pub).put("t", System.currentTimeMillis()).toString()))
        return GistCrypto.fingerprint(pub)
    }

    /** Looks for the answer to this device's request. Returns true once the key is in. */
    fun check(context: Context, deviceId: String): Boolean {
        val c = GitHubAccount.get(context) ?: return false
        if (c.key != null) return true
        val kp = GitHubAccount.joinKeys(context) ?: return false
        val api = GitHubApi(c.token)
        val files = api.files(c.gistId!!)
        val grant = files["grant-$deviceId.json"]?.let(::JSONObject) ?: return false
        val key = GistCrypto.open(kp, grant.getString("pub"), grant.getString("key"))
        if (!api.checkKey(c.gistId, key)) return false
        GitHubAccount.set(context, c.copy(key = key))
        GitHubAccount.setJoinKeys(context, null)
        runCatching { api.write(c.gistId, mapOf("join-$deviceId.json" to null, "grant-$deviceId.json" to null)) }
        return true
    }

    /** On a device that has the key: lets [r] in, or turns it away. */
    fun answer(context: Context, r: JoinRequest, allow: Boolean) {
        val c = GitHubAccount.get(context) ?: throw GitHubException(401, "not signed in")
        val api = GitHubApi(c.token)
        if (allow) {
            val (pub, sealed) = GistCrypto.seal(c.key!!, r.publicKey)
            api.write(c.gistId!!, mapOf("grant-${r.deviceId}.json" to JSONObject().put("pub", pub).put("key", sealed).toString()))
        } else {
            api.write(c.gistId!!, mapOf("join-${r.deviceId}.json" to null))
        }
    }

    /** Devices asking to join right now (one read of the gist). */
    fun pending(context: Context): List<JoinRequest> {
        val c = GitHubAccount.get(context) ?: return emptyList()
        if (c.key == null || c.gistId == null) return emptyList()
        val files = GitHubApi(c.token).files(c.gistId)
        return files.filterKeys { it.startsWith("join-") }.mapNotNull { (name, text) ->
            val id = name.removePrefix("join-").removeSuffix(".json")
            if (files.containsKey("grant-$id.json")) return@mapNotNull null
            runCatching { JSONObject(text).let { o -> JoinRequest(id, o.optString("name"), o.getString("pub"), o.optLong("t")) } }.getOrNull()
        }
    }

    /** Uses a pairing code copied from another device. */
    fun usePairCode(context: Context, code: String): GitHubAccount.Creds {
        val p = GistCrypto.parsePairCode(code) ?: throw IllegalArgumentException("code")
        val api = GitHubApi(p.token)
        if (!api.checkKey(p.gistId, p.key)) throw IllegalArgumentException("code")
        val creds = GitHubAccount.Creds(p.token, p.gistId, p.key, p.user.ifBlank { runCatching { api.user() }.getOrDefault("") })
        GitHubAccount.set(context, creds)
        GitHubAccount.setJoinKeys(context, null)
        return creds
    }

    fun pairCode(context: Context): String? {
        val c = GitHubAccount.get(context) ?: return null
        return GistCrypto.pairCode(GistCrypto.Pair(c.token, c.gistId ?: return null, c.key ?: return null, c.user))
    }
}
