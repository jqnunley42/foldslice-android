package com.foldslice.app.data

import android.content.Context
import android.util.Log
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerLimits
import com.foldslice.slicercore.model.Transform3D
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec3
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID

/**
 * Restored or persisted multi-plate workspace snapshot stored in app-private `filesDir/workspace/`.
 */
data class WorkspacePlateSnapshot(val id: String, val name: String, val objects: List<PlateObject>, val selectedObjectId: String? = null)

data class WorkspaceSnapshot(val activePlateIndex: Int, val plates: List<WorkspacePlateSnapshot>, val activeConfig: SlicerConfig)

/**
 * Abstraction for persisting multi-plate workspace state and sweeping stale slice cache files.
 */
interface WorkspaceStore {
    fun saveWorkspace(snapshot: WorkspaceSnapshot)

    fun loadWorkspace(): WorkspaceSnapshot?

    fun clearWorkspace()

    fun sweepStaleGcodeCache()
}

/**
 * No-op [WorkspaceStore] used by default in pure-JVM tests that do not exercise disk auto-save.
 */
object NoOpWorkspaceStore : WorkspaceStore {
    override fun saveWorkspace(snapshot: WorkspaceSnapshot) = Unit

    override fun loadWorkspace(): WorkspaceSnapshot? = null

    override fun clearWorkspace() = Unit

    override fun sweepStaleGcodeCache() = Unit
}

@Serializable
private data class PersistedObjectRecord(
    val id: String,
    val name: String,
    val meshFileName: String,
    val transform: Transform3D,
    val amsSlot1Based: Int,
    val hotendIndex: Int,
)

@Serializable
private data class PersistedPlateRecord(
    val id: String,
    val name: String,
    val selectedObjectId: String? = null,
    val objects: List<PersistedObjectRecord>,
)

@Serializable
private data class PersistedWorkspaceManifest(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val activePlateIndex: Int,
    val plates: List<PersistedPlateRecord>,
    val activeConfig: SlicerConfig,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
    }
}

/**
 * Compact little-endian binary STL codec used for lossless workspace mesh persistence.
 */
internal object WorkspaceBinaryStlCodec {
    private const val HEADER_SIZE_BYTES = 80
    private const val TRIANGLE_RECORD_BYTES = 50
    private const val FLOATS_PER_TRIANGLE_RECORD = 12
    private const val FLOAT_BYTES = 4
    private const val ATTRIBUTE_BYTES = 2
    private const val HEADER_TEXT = "FoldSlice Workspace Binary STL"

    fun write(mesh: Mesh3D, destination: File) {
        val triangles = mesh.triangles
        require(triangles.size <= SlicerLimits.MAX_TRIANGLES) {
            "Mesh '${mesh.name}' exceeds MAX_TRIANGLES (${triangles.size})."
        }
        val parent = destination.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmpFile = File(destination.parentFile, "${destination.name}.${UUID.randomUUID()}.tmp")
        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmpFile))).use { out ->
                val header = ByteArray(HEADER_SIZE_BYTES)
                val label = HEADER_TEXT.toByteArray(Charsets.US_ASCII)
                System.arraycopy(label, 0, header, 0, minOf(label.size, header.size))
                out.write(header)

                val countBuffer = ByteBuffer.allocate(FLOAT_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                countBuffer.putInt(triangles.size)
                out.write(countBuffer.array())

                val triBuffer = ByteBuffer.allocate(TRIANGLE_RECORD_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                for (tri in triangles) {
                    triBuffer.clear()
                    // Normal (0, 0, 0); computed from vertices on demand.
                    triBuffer.putFloat(0f).putFloat(0f).putFloat(0f)
                    putVec3(triBuffer, tri.v0)
                    putVec3(triBuffer, tri.v1)
                    putVec3(triBuffer, tri.v2)
                    triBuffer.putShort(0)
                    out.write(triBuffer.array())
                }
                out.flush()
            }
            moveAtomicallyOrReplace(tmpFile, destination)
        } finally {
            if (tmpFile.exists()) {
                tmpFile.delete()
            }
        }
    }

    fun read(source: File, meshName: String): Mesh3D {
        if (!source.isFile) {
            throw IOException("Missing workspace mesh file: ${source.name}")
        }
        val fileLength = source.length()
        val minSize = (HEADER_SIZE_BYTES + FLOAT_BYTES).toLong()
        if (fileLength < minSize) {
            throw IOException("Corrupt workspace STL header in ${source.name}")
        }
        DataInputStream(BufferedInputStream(FileInputStream(source))).use { input ->
            val header = ByteArray(HEADER_SIZE_BYTES)
            input.readFully(header)

            val countBytes = ByteArray(FLOAT_BYTES)
            input.readFully(countBytes)
            val triCount = ByteBuffer.wrap(countBytes).order(ByteOrder.LITTLE_ENDIAN).int
            if (triCount < 0 || triCount > SlicerLimits.MAX_TRIANGLES) {
                throw IOException("Invalid triangle count $triCount in ${source.name}")
            }
            val expectedLength = minSize + triCount.toLong() * TRIANGLE_RECORD_BYTES.toLong()
            if (fileLength != expectedLength) {
                throw IOException("Truncated or corrupt workspace STL in ${source.name}")
            }

            val triBytes = ByteArray(TRIANGLE_RECORD_BYTES)
            val triBuffer = ByteBuffer.wrap(triBytes).order(ByteOrder.LITTLE_ENDIAN)
            val triangles = ArrayList<Triangle>(triCount)
            repeat(triCount) {
                input.readFully(triBytes)
                triBuffer.position(3 * FLOAT_BYTES)
                val v0 = readVec3(triBuffer)
                val v1 = readVec3(triBuffer)
                val v2 = readVec3(triBuffer)
                triangles.add(Triangle(v0, v1, v2))
            }
            // Ensure record constant stays documented and checked against buffer layout.
            check(FLOATS_PER_TRIANGLE_RECORD * FLOAT_BYTES + ATTRIBUTE_BYTES == TRIANGLE_RECORD_BYTES)
            return Mesh3D(name = meshName, triangles = triangles)
        }
    }

    private fun putVec3(buffer: ByteBuffer, v: Vec3) {
        buffer.putFloat(v.x.toFloat())
        buffer.putFloat(v.y.toFloat())
        buffer.putFloat(v.z.toFloat())
    }

    private fun readVec3(buffer: ByteBuffer): Vec3 {
        val x = buffer.float.toDouble()
        val y = buffer.float.toDouble()
        val z = buffer.float.toDouble()
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) {
            throw IOException("Non-finite vertex coordinate in workspace STL.")
        }
        return Vec3(x, y, z)
    }
}

/**
 * App-private file-backed [WorkspaceStore] saving multi-plate state and compact binary STL caches
 * under `workspaceDir` and sweeping stale `foldslice_plate_*.gcode` / `foldslice_export_*.3mf`
 * cache files from `cacheDir`.
 */
class FileWorkspaceRepository(
    private val workspaceDir: File,
    private val cacheDir: File,
    private val logger: (String) -> Unit = { message -> Log.w(LOG_TAG, message) },
) : WorkspaceStore {
    private val lock = Any()
    private val meshesDir = File(workspaceDir, MESHES_DIR_NAME)
    private val manifestFile = File(workspaceDir, MANIFEST_FILE_NAME)
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    override fun saveWorkspace(snapshot: WorkspaceSnapshot) {
        synchronized(lock) {
            try {
                if (!meshesDir.exists()) {
                    meshesDir.mkdirs()
                }
                val referencedMeshFiles = LinkedHashSet<String>()
                val plateRecords =
                    snapshot.plates.mapIndexed { plateIdx, plate ->
                        val objectRecords =
                            plate.objects.mapIndexed { objIdx, obj ->
                                val meshFileName = buildMeshFileName(plate.id, obj.id, plateIdx, objIdx)
                                val meshFile = resolveSafeMeshFile(meshFileName)
                                WorkspaceBinaryStlCodec.write(obj.mesh, meshFile)
                                referencedMeshFiles.add(meshFileName)
                                PersistedObjectRecord(
                                    id = obj.id,
                                    name = obj.name,
                                    meshFileName = meshFileName,
                                    transform = obj.transform,
                                    amsSlot1Based = obj.amsSlot1Based,
                                    hotendIndex = obj.hotendIndex,
                                )
                            }
                        PersistedPlateRecord(
                            id = plate.id,
                            name = plate.name,
                            selectedObjectId = plate.selectedObjectId,
                            objects = objectRecords,
                        )
                    }
                val clampedIndex =
                    if (plateRecords.isEmpty()) 0 else snapshot.activePlateIndex.coerceIn(0, plateRecords.lastIndex)
                val manifest =
                    PersistedWorkspaceManifest(
                        activePlateIndex = clampedIndex,
                        plates = plateRecords,
                        activeConfig = snapshot.activeConfig,
                    )
                val encoded = json.encodeToString(manifest)
                val tmpManifest = File(workspaceDir, "$MANIFEST_FILE_NAME.${UUID.randomUUID()}.tmp")
                try {
                    tmpManifest.writeText(encoded, Charsets.UTF_8)
                    moveAtomicallyOrReplace(tmpManifest, manifestFile)
                } finally {
                    if (tmpManifest.exists()) {
                        tmpManifest.delete()
                    }
                }
                pruneOrphanedMeshesLocked(referencedMeshFiles)
            } catch (error: IOException) {
                logger("Failed to save workspace snapshot (${error.javaClass.simpleName}).")
            } catch (error: IllegalArgumentException) {
                logger("Failed to serialize workspace mesh (${error.javaClass.simpleName}).")
            }
        }
    }

    override fun loadWorkspace(): WorkspaceSnapshot? = synchronized(lock) {
        if (!manifestFile.isFile) {
            return@synchronized null
        }
        try {
            val manifest = json.decodeFromString<PersistedWorkspaceManifest>(manifestFile.readText(Charsets.UTF_8))
            if (manifest.plates.isEmpty()) {
                return@synchronized null
            }
            val restoredPlates =
                manifest.plates.map { plateRec ->
                    val objects =
                        plateRec.objects.mapNotNull { objRec ->
                            val meshFile = runCatching { resolveSafeMeshFile(objRec.meshFileName) }.getOrNull() ?: return@mapNotNull null
                            if (!meshFile.isFile) {
                                logger("Skipping missing workspace mesh '${objRec.meshFileName}'.")
                                return@mapNotNull null
                            }
                            val mesh = WorkspaceBinaryStlCodec.read(meshFile, objRec.name)
                            PlateObject(
                                id = objRec.id,
                                name = objRec.name,
                                mesh = mesh,
                                transform = objRec.transform,
                                amsSlot1Based = objRec.amsSlot1Based,
                                hotendIndex = objRec.hotendIndex,
                            )
                        }
                    val validSelected =
                        plateRec.selectedObjectId?.takeIf { sel -> objects.any { it.id == sel } } ?: objects.lastOrNull()?.id
                    WorkspacePlateSnapshot(
                        id = plateRec.id,
                        name = plateRec.name,
                        objects = objects,
                        selectedObjectId = validSelected,
                    )
                }
            WorkspaceSnapshot(
                activePlateIndex = manifest.activePlateIndex.coerceIn(0, restoredPlates.lastIndex),
                plates = restoredPlates,
                activeConfig = manifest.activeConfig,
            )
        } catch (error: SerializationException) {
            logger("Corrupt workspace manifest (${error.javaClass.simpleName}); ignoring saved workspace.")
            null
        } catch (error: IOException) {
            logger("Failed to load workspace snapshot (${error.javaClass.simpleName}); ignoring saved workspace.")
            null
        } catch (error: IllegalArgumentException) {
            logger("Invalid workspace snapshot entry (${error.javaClass.simpleName}); ignoring saved workspace.")
            null
        }
    }

    override fun clearWorkspace() {
        synchronized(lock) {
            if (workspaceDir.exists()) {
                workspaceDir.deleteRecursively()
            }
        }
    }

    override fun sweepStaleGcodeCache() {
        Companion.sweepStaleGcodeCache(cacheDir)
    }

    private fun resolveSafeMeshFile(fileName: String): File {
        require(fileName.isNotBlank() && File(fileName).name == fileName && !fileName.contains("..")) {
            "Unsafe workspace mesh filename."
        }
        val baseCanonical = meshesDir.canonicalFile
        val candidate = File(baseCanonical, fileName).canonicalFile
        require(candidate.parentFile == baseCanonical) {
            "Workspace mesh path escaped meshes directory."
        }
        return candidate
    }

    private fun pruneOrphanedMeshesLocked(referencedNames: Set<String>) {
        val entries = meshesDir.listFiles() ?: return
        for (file in entries) {
            if (file.isFile && file.name !in referencedNames) {
                file.delete()
            }
        }
    }

    private fun buildMeshFileName(plateId: String, objectId: String, plateIdx: Int, objIdx: Int): String {
        val safePlate = sanitizeToken(plateId).ifBlank { "p$plateIdx" }
        val safeObj = sanitizeToken(objectId).ifBlank { "o$objIdx" }
        return "mesh_${safePlate}_${safeObj}_$plateIdx.stl"
    }

    private fun sanitizeToken(raw: String): String = raw
        .lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9_]+"), "_")
        .trim('_')
        .take(MAX_TOKEN_LENGTH)

    companion object {
        const val WORKSPACE_DIR_NAME: String = "workspace"
        const val MESHES_DIR_NAME: String = "meshes"
        const val MANIFEST_FILE_NAME: String = "workspace_manifest.json"
        const val SLICE_CACHE_PREFIX: String = "foldslice_plate_"
        const val SLICE_CACHE_SUFFIX: String = ".gcode"
        const val EXPORT_3MF_PREFIX: String = "foldslice_export_"
        const val EXPORT_3MF_SUFFIX: String = ".3mf"
        const val CAD_STL_PREFIX: String = "foldslice_cad_"
        const val CAD_STL_SUFFIX: String = ".stl"

        private const val LOG_TAG: String = "WorkspaceRepository"
        private const val MAX_TOKEN_LENGTH: Int = 24

        fun create(context: Context): FileWorkspaceRepository {
            val appContext = context.applicationContext
            return FileWorkspaceRepository(
                workspaceDir = File(appContext.filesDir, WORKSPACE_DIR_NAME),
                cacheDir = appContext.cacheDir,
            )
        }

        /**
         * Deletes stale `foldslice_plate_*.gcode` and `foldslice_export_*.3mf` files from [cacheDir].
         */
        fun sweepStaleGcodeCache(cacheDir: File): Int {
            if (!cacheDir.isDirectory) {
                return 0
            }
            val files = cacheDir.listFiles() ?: return 0
            var deletedCount = 0
            for (file in files) {
                if (!file.isFile) {
                    continue
                }
                val name = file.name
                val isStaleGcode = name.startsWith(SLICE_CACHE_PREFIX) && name.endsWith(SLICE_CACHE_SUFFIX)
                val isStale3mf = name.startsWith(EXPORT_3MF_PREFIX) && name.endsWith(EXPORT_3MF_SUFFIX)
                if ((isStaleGcode || isStale3mf) && file.delete()) {
                    deletedCount += 1
                }
            }
            return deletedCount
        }

        fun createManagedSliceCacheFile(cacheDir: File): File {
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            return File(cacheDir, "$SLICE_CACHE_PREFIX${UUID.randomUUID()}$SLICE_CACHE_SUFFIX")
        }

        fun createManagedExport3mfFile(cacheDir: File): File {
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            return File(cacheDir, "$EXPORT_3MF_PREFIX${UUID.randomUUID()}$EXPORT_3MF_SUFFIX")
        }

        fun createManagedCadStlFile(cacheDir: File, label: String): File {
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            val safe =
                label
                    .lowercase(Locale.ROOT)
                    .replace(Regex("[^a-z0-9]+"), "_")
                    .trim('_')
                    .take(MAX_TOKEN_LENGTH)
                    .ifBlank { "model" }
            return File(cacheDir, "$CAD_STL_PREFIX${safe}_${UUID.randomUUID()}$CAD_STL_SUFFIX")
        }
    }
}

private fun moveAtomicallyOrReplace(source: File, destination: File) {
    try {
        Files.move(
            source.toPath(),
            destination.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
