package ai.chalkesahil.cliphub.core

import org.json.JSONArray
import java.io.File

/** Clip history kept only in the hub's private storage. Newest first. */
class ClipStore(private val file: File, private val maxClips: Int = 200) {
    private val clips = ArrayList<Clip>()
    private var nextId = 1L

    init {
        load()
    }

    /** Returns the stored clip, or null when it repeats the latest text (stops echo loops). */
    @Synchronized
    fun add(text: String, deviceId: String, deviceName: String, now: Long = System.currentTimeMillis()): Clip? {
        if (text.isEmpty()) return null
        if (clips.firstOrNull()?.text == text) return null
        val clip = Clip(nextId++, text, deviceId, deviceName, now)
        clips.add(0, clip)
        while (clips.size > maxClips) clips.removeAt(clips.size - 1)
        save()
        return clip
    }

    @Synchronized
    fun latest(): Clip? = clips.firstOrNull()

    @Synchronized
    fun list(limit: Int = 50): List<Clip> = clips.take(limit.coerceIn(1, maxClips))

    @Synchronized
    fun clear() {
        clips.clear()
        save()
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) clips.add(Clip.fromJson(arr.getJSONObject(i)))
            nextId = (clips.maxOfOrNull { it.id } ?: 0L) + 1
        }
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val arr = JSONArray()
        clips.forEach { arr.put(it.toJson()) }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
    }
}
