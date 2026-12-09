package fr.photobooth.diagnostic.event

import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Streams already saved files; no JPEG recompression or whole-archive allocation. */
internal object EventArchive {
    val io = java.util.concurrent.Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "Photobooth-export") }
    data class Entry(val path:String, val file:File)
    fun write(output:OutputStream, entries:List<Entry>) {
        require(entries.map { it.path }.distinct().size==entries.size)
        require(entries.all { e -> e.path.split('/').all { it.isNotBlank() && it!="." && it!=".." && !it.contains('\\') } && e.file.isFile })
        ZipOutputStream(output).use { zip ->
            // JPEGs are already compressed; fastest level avoids expensive work on the tablet.
            zip.setLevel(1)
            entries.forEach { e ->
                zip.putNextEntry(ZipEntry(e.path)); e.file.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            }
        }
    }
}
