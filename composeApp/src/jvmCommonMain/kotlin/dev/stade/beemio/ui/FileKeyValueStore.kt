package dev.stade.beemio.ui

import java.io.File
import java.util.Properties

class FileKeyValueStore(private val file: File) : KeyValueStore {

    private val props = Properties().also { p ->
        runCatching { if (file.exists()) file.inputStream().use { p.load(it) } }
    }

    override fun read(key: String): String? = synchronized(props) { props.getProperty(key) }

    override fun write(key: String, value: String) {
        synchronized(props) {
            props.setProperty(key, value)
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.outputStream().use { props.store(it, null) }
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            }
        }
    }
}
