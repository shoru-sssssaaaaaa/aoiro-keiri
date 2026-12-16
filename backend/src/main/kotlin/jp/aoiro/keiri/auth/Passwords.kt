package jp.aoiro.keiri.auth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** パスワードのハッシュ（PBKDF2-HMAC-SHA256）。形式: pbkdf2_sha256$回数$salt$hash */
object Passwords {
    const val MIN_LENGTH = 10
    private const val ITERATIONS = 310_000
    private const val KEY_BITS = 256
    private val random = SecureRandom()
    private val b64 = Base64.getEncoder().withoutPadding()
    private val b64d = Base64.getDecoder()

    // 存在しないユーザーでも同じだけ時間をかけ、ログインIDの有無を応答時間から推測されないようにする
    val DUMMY_HASH: String by lazy { hash("dummy-password-for-timing") }

    fun hash(password: String): String {
        val salt = ByteArray(16).also(random::nextBytes)
        return "pbkdf2_sha256\$$ITERATIONS\$${b64.encodeToString(salt)}\$${b64.encodeToString(derive(password, salt, ITERATIONS))}"
    }

    fun verify(password: String, stored: String): Boolean {
        val parts = stored.split('$')
        if (parts.size != 4 || parts[0] != "pbkdf2_sha256") return false
        val iterations = parts[1].toIntOrNull() ?: return false
        val expected = b64d.decode(parts[3])
        return MessageDigest.isEqual(derive(password, b64d.decode(parts[2]), iterations), expected)
    }

    fun requireStrong(password: String) {
        require(password.length >= MIN_LENGTH) { "パスワードは${MIN_LENGTH}文字以上にしてください" }
        require(password.length <= 200) { "パスワードが長すぎます" }
    }

    private fun derive(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun newToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

    fun sha256(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** 同じログインIDへの連続失敗を一時的に止める（総当たり対策。サーバー再起動で消える） */
class LoginThrottle(private val maxFailures: Int = 10, private val windowMillis: Long = 15 * 60 * 1000, private val clock: () -> Long = System::currentTimeMillis) {
    private val failures = java.util.concurrent.ConcurrentHashMap<String, MutableList<Long>>()

    fun isLocked(key: String): Boolean = recent(key).size >= maxFailures

    fun fail(key: String) {
        val list = failures.computeIfAbsent(key) { mutableListOf() }
        synchronized(list) { list.add(clock()) }
        if (failures.size > 10_000) failures.keys.toList().forEach { if (recent(it).isEmpty()) failures.remove(it) }
    }

    fun succeed(key: String) {
        failures.remove(key)
    }

    private fun recent(key: String): List<Long> {
        val now = clock()
        return failures[key]?.let { list -> synchronized(list) { list.removeAll { now - it > windowMillis }; list.toList() } } ?: emptyList()
    }
}
