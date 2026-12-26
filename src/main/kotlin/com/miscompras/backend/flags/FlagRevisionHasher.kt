package com.miscompras.backend.flags

import com.miscompras.core.models.CoreJson
import com.miscompras.core.models.FlagEntry
import com.miscompras.core.models.FlagEntrySerializer
import java.security.MessageDigest

/**
 * Port computing deterministic revision hashes for [com.miscompras.core.models.FlagSnapshot]
 * payloads so clients and write-behind caches can detect effective flag mutations cheaply.
 */
interface FlagRevisionHasher {
    fun computeDeterministicRevision(
        entries: Map<String, FlagEntry>,
        prefix: String = "env",
    ): String
}

/**
 * Default SHA-256 [FlagRevisionHasher] sorting keys deterministically before hashing.
 */
class DefaultFlagRevisionHasher : FlagRevisionHasher {
    override fun computeDeterministicRevision(
        entries: Map<String, FlagEntry>,
        prefix: String,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        entries.toSortedMap().forEach { (key, entry) ->
            digest.update(key.toByteArray(Charsets.UTF_8))
            digest.update('='.code.toByte())
            digest.update(CoreJson.encodeToString(FlagEntrySerializer, entry).toByteArray(Charsets.UTF_8))
            digest.update('\n'.code.toByte())
        }
        val hex = digest.digest().joinToString(separator = "") { "%02x".format(it) }
        return "$prefix-${hex.take(16)}"
    }
}
