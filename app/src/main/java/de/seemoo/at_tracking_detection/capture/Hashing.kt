package de.seemoo.at_tracking_detection.capture

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Salted hashing for addresses and payloads of devices around the user.
 *
 * Every capture session gets a fresh random salt. Within a session the same input always yields
 * the same hash (so we can link samples), but hashes from different sessions cannot be matched,
 * which limits what we keep about bystanders.
 */
object Hashing {

    private const val SALT_BYTES = 16
    private const val HASH_HEX_CHARS = 16

    /** A new random salt, hex encoded. */
    fun newSalt(): String = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }.toHex()

    /** SHA-256(salt ‖ value), truncated to [HASH_HEX_CHARS] hex characters. */
    fun hash(salt: String, value: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt.toByteArray(Charsets.UTF_8))
        digest.update(value)
        return digest.digest().toHex().take(HASH_HEX_CHARS)
    }

    fun hash(salt: String, value: String): String = hash(salt, value.toByteArray(Charsets.UTF_8))

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
