package io.github.hexalyse.wisprcheap.core.history

import java.io.File

/** Confines failed-recording reads and deletions to files strictly owned by the local recordings store. */
object OwnedAudioPaths {
    /** Returns the canonical file if [path] is an existing regular file inside [rootDir], else null. */
    fun resolve(rootDir: File, path: String?): File? {
        val trimmed = path?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val root = rootDir.canonicalFile.toPath()
            val candidate = File(trimmed).canonicalFile
            val candidatePath = candidate.toPath()
            if (candidatePath != root && candidatePath.startsWith(root) && candidate.isFile) candidate else null
        }.getOrNull()
    }
}
