package ai.chalkesahil.cliphub.core

import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Paired devices plus the 6-digit pairing code shown on the phone.
 * Only a SHA-256 of each token is stored.
 */
class DeviceRegistry(
    private val file: File,
    private val codeLifetimeMs: Long = 5 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    class PairResult(val device: Device, val token: String)

    private val random = SecureRandom()
    private val devices = LinkedHashMap<String, Device>()
    private var code = ""
    private var codeIssuedAt = 0L
    private var failedAttempts = 0
    private var lockedUntil = 0L

    var onChange: (() -> Unit)? = null

    init {
        load()
        rotateCode()
    }

    @Synchronized
    fun currentCode(): String {
        if (clock() - codeIssuedAt > codeLifetimeMs) rotateCode()
        return code
    }

    @Synchronized
    fun codeExpiresAt(): Long = codeIssuedAt + codeLifetimeMs

    @Synchronized
    fun isLocked(): Boolean = clock() < lockedUntil

    /** Null when the code is wrong, expired or pairing is locked after too many misses. */
    @Synchronized
    fun pair(submittedCode: String, name: String): PairResult? {
        if (isLocked()) return null
        if (submittedCode.trim() != currentCode()) {
            failedAttempts++
            if (failedAttempts >= MAX_FAILED) {
                lockedUntil = clock() + LOCK_MS
                failedAttempts = 0
                rotateCode()
            }
            return null
        }
        failedAttempts = 0
        val token = randomHex(32)
        val now = clock()
        val device = Device(
            id = randomHex(6),
            name = name.trim().take(40).ifEmpty { "Device" },
            tokenHash = sha256(token),
            mode = Mode.SYNC,
            createdAt = now,
            lastSeen = now,
        )
        devices[device.id] = device
        rotateCode()
        save()
        return PairResult(device, token)
    }

    @Synchronized
    fun authenticate(token: String?): Device? {
        if (token.isNullOrBlank()) return null
        val hash = sha256(token)
        val device = devices.values.firstOrNull { MessageDigest.isEqual(it.tokenHash.toByteArray(), hash.toByteArray()) }
            ?: return null
        val now = clock()
        if (now - device.lastSeen > 60_000L) {
            devices[device.id] = device.copy(lastSeen = now)
            save()
        }
        return devices[device.id]
    }

    @Synchronized
    fun get(id: String): Device? = devices[id]

    @Synchronized
    fun list(): List<Device> = devices.values.toList()

    @Synchronized
    fun setMode(id: String, mode: Mode) {
        val d = devices[id] ?: return
        devices[id] = d.copy(mode = mode)
        save()
    }

    @Synchronized
    fun remove(id: String) {
        if (devices.remove(id) != null) save()
    }

    private fun rotateCode() {
        code = (random.nextInt(900_000) + 100_000).toString()
        codeIssuedAt = clock()
    }

    private fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val d = Device.fromJson(arr.getJSONObject(i))
                devices[d.id] = d
            }
        }
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val arr = JSONArray()
        devices.values.forEach { arr.put(it.toJson()) }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
        onChange?.invoke()
    }

    companion object {
        const val MAX_FAILED = 5
        const val LOCK_MS = 30_000L

        fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
