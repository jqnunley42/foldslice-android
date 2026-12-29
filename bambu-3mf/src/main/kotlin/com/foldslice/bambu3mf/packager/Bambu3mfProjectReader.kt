package com.foldslice.bambu3mf.packager

import com.foldslice.bambu3mf.Bambu3mfFormatConstants
import com.foldslice.bambu3mf.profile.OrcaProfileManager
import com.foldslice.bambu3mf.profile.ProfileImportException
import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerLimits
import com.foldslice.slicercore.model.Transform3D
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec3
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXNotRecognizedException
import org.xml.sax.SAXNotSupportedException
import org.xml.sax.XMLReader
import org.xml.sax.ext.DefaultHandler2
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Security-hardened multi-plate `.gcode.3mf` / `.3mf` project reader.
 *
 * Uses Android/JVM-native `SAXParserFactory` + `DefaultHandler2` with DTD/XXE disabled
 * (zero `javax.xml.stream.*`, `java.awt.*`, `javax.imageio.*`, or `android.graphics.*`),
 * enforces ZIP-bomb size and actual compressed-byte ratio caps, rejects ZipSlip paths,
 * and maps malformed UTF-8 / corrupt ZIP entries to [SlicerException.MalformedFormat].
 */
object Bambu3mfProjectReader {
    private const val ZIP_READ_BUFFER_BYTES: Int = 8_192
    private const val ZIP_RATIO_MIN_UNCOMPRESSED_BYTES: Long = 65_536L
    private const val ZIP_PREFETCH_FALLBACK_BYTES: Long = 512L
    private const val MAX_ZIP_ENTRIES: Int = 10_000
    private const val MAX_COMPONENT_DEPTH: Int = 64
    private const val MAX_EXPANSION_NODES: Int = 100_000
    private const val AFFINE_MATRIX_ELEMENT_COUNT: Int = 12
    private const val AFFINE_TX_INDEX: Int = 9
    private const val AFFINE_TY_INDEX: Int = 10
    private const val AFFINE_TZ_INDEX: Int = 11
    private const val AFF_M10: Int = 3
    private const val AFF_M11: Int = 4
    private const val AFF_M12: Int = 5
    private const val AFF_M20: Int = 6
    private const val AFF_M21: Int = 7
    private const val AFF_M22: Int = 8
    private const val SCALE_EPSILON: Double = 1e-12
    private const val GIMBAL_EPSILON: Double = 1e-6
    private const val RAD_TO_DEG: Double = 180.0 / PI
    private const val PERCENT_SCALE: Double = 100.0
    private const val MM_PER_CM: Double = 10.0
    private const val MM_PER_INCH: Double = 25.4
    private const val MM_PER_METER: Double = 1000.0
    private const val MM_PER_MICRON: Double = 0.001
    private const val MM_PER_FOOT: Double = 304.8
    private const val ASCII_CONTROL_LIMIT: Int = 32
    private const val ASCII_DEL_CODE: Int = 127

    private const val FEATURE_DISALLOW_DOCTYPE: String = "http://apache.org/xml/features/disallow-doctype-decl"
    private const val FEATURE_EXTERNAL_GENERAL_ENTITIES: String = "http://xml.org/sax/features/external-general-entities"
    private const val FEATURE_EXTERNAL_PARAMETER_ENTITIES: String = "http://xml.org/sax/features/external-parameter-entities"
    private const val FEATURE_LOAD_EXTERNAL_DTD: String = "http://apache.org/xml/features/nonvalidating/load-external-dtd"
    private const val FEATURE_RESOLVE_DTD_URIS: String = "http://xml.org/sax/features/resolve-dtd-uris"
    private const val PROPERTY_LEXICAL_HANDLER: String = "http://xml.org/sax/properties/lexical-handler"

    private const val UTF16_BE_BOM_0: Byte = 0xFE.toByte()
    private const val UTF16_BE_BOM_1: Byte = 0xFF.toByte()
    private const val UTF16_LE_BOM_0: Byte = 0xFF.toByte()
    private const val UTF16_LE_BOM_1: Byte = 0xFE.toByte()
    private const val ASCII_LT_BYTE: Byte = '<'.code.toByte()
    private const val ASCII_QMARK_BYTE: Byte = '?'.code.toByte()

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val XML_DECL_ENCODING_REGEX =
        Regex("""<\?xml\b[^>]*\bencoding\s*=\s*["']([A-Za-z0-9._-]+)["']""", RegexOption.IGNORE_CASE)
    private val FORBIDDEN_DTD_REGEX = Regex("""<!\s*(DOCTYPE|ENTITY)\b""", RegexOption.IGNORE_CASE)

    private val lenientJson: Json =
        Json {
            ignoreUnknownKeys = true
        }

    fun readProject(inputStream: InputStream): ImportedBambuProject {
        val warnings = mutableListOf<String>()
        val entries = readArchiveEntries(inputStream)
        val rootPath =
            entries.modelBytesByPath.keys.firstOrNull {
                it.equals(Bambu3mfFormatConstants.MODEL_ENTRY_PATH, ignoreCase = true)
            } ?: entries.modelBytesByPath.keys.firstOrNull {
                it.lowercase(Locale.ROOT).endsWith(".model")
            } ?: throw SlicerException.MalformedFormat("3MF project archive does not contain a 3D .model document.")

        val parseCounts = ParseElementCounts()
        val parsedModels = linkedMapOf<String, ModelDocument>()
        for ((path, bytes) in entries.modelBytesByPath) {
            parsedModels[path.lowercase(Locale.ROOT)] = parseModelDocument(path, bytes, parseCounts)
        }
        val rootKey = rootPath.lowercase(Locale.ROOT)
        val rootDoc = parsedModels[rootKey] ?: throw SlicerException.MalformedFormat("Missing root model '$rootPath'.")

        val modelSettings =
            entries.modelSettingsBytes?.let { bytes ->
                parseModelSettings(Bambu3mfFormatConstants.MODEL_SETTINGS_ENTRY_PATH, bytes)
            } ?: ModelSettingsDocument(emptyMap(), emptyList())

        val config =
            entries.projectSettingsBytes?.let { bytes ->
                parseProjectSettings(String(bytes, Charsets.UTF_8), warnings)
            } ?: SlicerConfig.fromPresets()

        val plates = restorePlates(rootKey, rootDoc, parsedModels, modelSettings, warnings)
        return ImportedBambuProject(plates = plates, config = config, warnings = warnings)
    }

    private fun readArchiveEntries(input: InputStream): ArchiveEntries {
        val rawCounter = CountingStream(input)
        val state = ArchiveReadState(rawCounter, ByteArray(ZIP_READ_BUFFER_BYTES))
        try {
            ZipInputStream(rawCounter).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    processArchiveEntry(zip, entry, state)
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } catch (ex: ZipException) {
            throw SlicerException.MalformedFormat("Corrupt or invalid 3MF ZIP archive: ${ex.message}", ex)
        } catch (ex: IllegalArgumentException) {
            throw SlicerException.MalformedFormat("Malformed 3MF ZIP entry metadata or UTF-8 filename: ${ex.message}", ex)
        }
        return ArchiveEntries(state.modelBytesByPath, state.modelSettingsBytes, state.projectSettingsBytes)
    }

    private fun processArchiveEntry(zip: ZipInputStream, entry: ZipEntry, state: ArchiveReadState) {
        state.entryCount += 1
        if (state.entryCount > MAX_ZIP_ENTRIES) {
            throw SlicerException.MalformedFormat("3MF archive exceeds maximum entry count ($MAX_ZIP_ENTRIES).")
        }
        val safePath = validateZipEntryPath(entry.name)
        if (entry.isDirectory) {
            return
        }
        val lower = safePath.lowercase(Locale.ROOT)
        val isModel = lower.endsWith(".model")
        val isModelSettings = lower == Bambu3mfFormatConstants.MODEL_SETTINGS_ENTRY_PATH.lowercase(Locale.ROOT)
        val isProjectSettings = lower == Bambu3mfFormatConstants.PROJECT_SETTINGS_ENTRY_PATH.lowercase(Locale.ROOT)
        val readResult =
            readZipEntryBytes(
                zip = zip,
                rawCounter = state.rawCounter,
                entry = entry,
                safePath = safePath,
                capture = isModel || isModelSettings || isProjectSettings,
                totalUncompressedSoFar = state.totalUncompressed,
                buffer = state.buffer,
            )
        state.totalUncompressed = readResult.totalUncompressed
        val captured = readResult.bytes ?: return
        when {
            isModel -> state.modelBytesByPath[safePath] = captured
            isModelSettings -> state.modelSettingsBytes = captured
            isProjectSettings -> state.projectSettingsBytes = captured
        }
    }

    private fun readZipEntryBytes(
        zip: ZipInputStream,
        rawCounter: CountingStream,
        entry: ZipEntry,
        safePath: String,
        capture: Boolean,
        totalUncompressedSoFar: Long,
        buffer: ByteArray,
    ): EntryReadResult {
        val output = if (capture) ByteArrayOutputStream() else null
        val compressedStart = rawCounter.bytesRead
        var entryUncompressed = 0L
        var totalUncompressed = totalUncompressedSoFar

        var read = zip.read(buffer)
        while (read > 0) {
            entryUncompressed += read.toLong()
            totalUncompressed += read.toLong()
            if (totalUncompressed > SlicerLimits.MAX_3MF_UNCOMPRESSED_BYTES) {
                throw SlicerException.UncompressedSizeLimitExceeded(uncompressedBytes = totalUncompressed)
            }
            checkCompressionRatio(
                entry = entry,
                entryName = safePath,
                entryUncompressed = entryUncompressed,
                compressedReadDelta = rawCounter.bytesRead - compressedStart,
            )
            output?.write(buffer, 0, read)
            read = zip.read(buffer)
        }
        return EntryReadResult(totalUncompressed = totalUncompressed, bytes = output?.toByteArray())
    }

    private fun checkCompressionRatio(entry: ZipEntry, entryName: String, entryUncompressed: Long, compressedReadDelta: Long) {
        if (entryUncompressed <= ZIP_RATIO_MIN_UNCOMPRESSED_BYTES) {
            return
        }
        val actualCompressed = if (compressedReadDelta > 0L) compressedReadDelta else ZIP_PREFETCH_FALLBACK_BYTES
        val compressedBasis =
            if (entry.compressedSize > 0L) {
                minOf(actualCompressed, entry.compressedSize)
            } else {
                actualCompressed
            }
        val ratio = entryUncompressed / compressedBasis
        if (ratio > SlicerLimits.MAX_ZIP_COMPRESSION_RATIO) {
            throw SlicerException.ZipBombDetected(entryName = entryName, compressionRatio = ratio)
        }
    }

    private fun parseModelDocument(path: String, xmlBytes: ByteArray, parseCounts: ParseElementCounts): ModelDocument {
        val handler = ModelXmlHandler(path, parseCounts)
        parseXmlSecurely(path, xmlBytes, handler)
        return handler.build()
    }

    private fun parseModelSettings(path: String, xmlBytes: ByteArray): ModelSettingsDocument {
        val handler = ModelSettingsXmlHandler()
        parseXmlSecurely(path, xmlBytes, handler)
        return handler.build()
    }

    private fun parseXmlSecurely(path: String, xmlBytes: ByteArray, handler: DefaultHandler2) {
        try {
            val (reader, strictDtdGuardInstalled) = createSecureXmlReader(handler)
            if (!strictDtdGuardInstalled && containsForbiddenDtdToken(xmlBytes)) {
                throw SlicerException.MalformedFormat("XML DTD/ENTITY declarations are forbidden in 3MF entry '$path'.")
            }
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.entityResolver = handler
            reader.parse(InputSource(ByteArrayInputStream(xmlBytes)))
        } catch (ex: SAXException) {
            throw SlicerException.MalformedFormat("Invalid or unsafe XML in 3MF entry '$path': ${ex.message}", ex)
        } catch (ex: ParserConfigurationException) {
            throw SlicerException.MalformedFormat("Unable to configure secure XML parser for 3MF entry '$path': ${ex.message}", ex)
        } catch (ex: IOException) {
            throw SlicerException.MalformedFormat("Unable to read XML in 3MF entry '$path': ${ex.message}", ex)
        }
    }

    private fun parseProjectSettings(jsonText: String, warnings: MutableList<String>): SlicerConfig {
        val rootObj =
            try {
                lenientJson.parseToJsonElement(jsonText) as? JsonObject
            } catch (ex: SerializationException) {
                warnings += "Invalid JSON in project_settings.config (${ex.message}); using default config."
                return SlicerConfig.fromPresets()
            } catch (ex: IllegalArgumentException) {
                warnings += "Malformed project_settings.config (${ex.message}); using default config."
                return SlicerConfig.fromPresets()
            } ?: run {
                warnings += "project_settings.config root must be a JSON object; using default config."
                return SlicerConfig.fromPresets()
            }

        val embeddedConfig = decodeEmbeddedConfig(rootObj, warnings)
        if (embeddedConfig != null) {
            return clampConfigThermals(embeddedConfig, warnings)
        }

        val imported =
            try {
                OrcaProfileManager.importProfile(rootObj, baseConfig = SlicerConfig.fromPresets())
            } catch (ex: ProfileImportException) {
                warnings += "Could not import project_settings.config profile (${ex.message}); using default config."
                return SlicerConfig.fromPresets()
            }
        warnings += imported.warnings
        val withOverrides = applySlotPaOverrides(imported.config, rootObj, warnings)
        return clampConfigThermals(withOverrides, warnings)
    }

    private fun decodeEmbeddedConfig(rootObj: JsonObject, warnings: MutableList<String>): SlicerConfig? {
        val rawEmbedded = rootObj[Bambu3mfPackager.FOLDSLICE_CONFIG_JSON_KEY] ?: return null
        val jsonStr =
            when (rawEmbedded) {
                is JsonPrimitive -> rawEmbedded.content
                is JsonObject -> rawEmbedded.toString()
                else -> return null
            }
        return try {
            lenientJson.decodeFromString(SlicerConfig.serializer(), jsonStr)
        } catch (ex: SerializationException) {
            warnings += "Could not decode ${Bambu3mfPackager.FOLDSLICE_CONFIG_JSON_KEY}: ${ex.message}; falling back to Orca keys."
            null
        } catch (ex: IllegalArgumentException) {
            warnings += "Invalid ${Bambu3mfPackager.FOLDSLICE_CONFIG_JSON_KEY}: ${ex.message}; falling back to Orca keys."
            null
        }
    }

    private fun applySlotPaOverrides(config: SlicerConfig, rootObj: JsonObject, warnings: MutableList<String>): SlicerConfig {
        val paOverrides = rootObj[Bambu3mfPackager.FILAMENT_PA_OVERRIDE_KEY] as? JsonArray ?: return config
        if (config.amsSlots.isEmpty()) {
            return config
        }
        val sortedSlots = config.amsSlots.sortedBy { it.slot1Based }
        val updated =
            sortedSlots.mapIndexed { idx, slot ->
                val raw = (paOverrides.getOrNull(idx) as? JsonPrimitive)?.content?.trim().orEmpty()
                if (raw.isEmpty()) {
                    slot
                } else {
                    val parsed = raw.toDoubleOrNull()
                    if (parsed != null && parsed.isFinite() && parsed >= 0.0) {
                        slot.copy(pressureAdvanceOverrideK = parsed)
                    } else {
                        warnings += "Ignoring invalid ${Bambu3mfPackager.FILAMENT_PA_OVERRIDE_KEY}[$idx]='$raw'."
                        slot
                    }
                }
            }
        return config.copy(amsSlots = updated)
    }

    private fun clampConfigThermals(config: SlicerConfig, warnings: MutableList<String>): SlicerConfig {
        val printer = config.resolvedPrinter()
        val nFirst = config.nozzleTempFirstLayerC.coerceIn(0, printer.maxNozzleTempC)
        val nOther = config.nozzleTempOtherLayersC.coerceIn(0, printer.maxNozzleTempC)
        val bFirst = config.bedTempFirstLayerC.coerceIn(0, printer.maxBedTempC)
        val bOther = config.bedTempOtherLayersC.coerceIn(0, printer.maxBedTempC)
        val chamber = if (printer.hasActiveChamber) config.chamberTempC.coerceIn(0, printer.maxChamberTempC) else 0
        if (nFirst != config.nozzleTempFirstLayerC || nOther != config.nozzleTempOtherLayersC) {
            warnings += "Nozzle temperatures clamped to ${printer.maxNozzleTempC}C for ${printer.displayName}."
        }
        if (bFirst != config.bedTempFirstLayerC || bOther != config.bedTempOtherLayersC) {
            warnings += "Bed temperatures clamped to ${printer.maxBedTempC}C for ${printer.displayName}."
        }
        if (chamber != config.chamberTempC) {
            warnings += "Chamber temperature clamped to ${chamber}C for ${printer.displayName}."
        }
        return config.copy(
            nozzleTempFirstLayerC = nFirst,
            nozzleTempOtherLayersC = nOther,
            bedTempFirstLayerC = bFirst,
            bedTempOtherLayersC = bOther,
            chamberTempC = chamber,
        )
    }

    private fun restorePlates(
        rootKey: String,
        rootDoc: ModelDocument,
        parsedModels: Map<String, ModelDocument>,
        modelSettings: ModelSettingsDocument,
        warnings: MutableList<String>,
    ): List<ImportedPlate> {
        val meshCache = HashMap<String, Mesh3D>()
        val expansionBudget = ExpansionBudget(MAX_EXPANSION_NODES)

        fun resolveMesh(objectId: String, name: String): Mesh3D? = meshCache.getOrPut(objectId) {
            val triangles = mutableListOf<Triangle>()
            expandObject(
                modelKey = rootKey,
                objectId = objectId,
                parentTransform = Affine3D.IDENTITY,
                parsedModels = parsedModels,
                target = triangles,
                visiting = mutableSetOf(),
                depth = 0,
                budget = expansionBudget,
            )
            Mesh3D(name = name, triangles = triangles)
        }.takeIf { it.triangles.isNotEmpty() }

        if (modelSettings.plates.isEmpty()) {
            return listOf(restoreSingleFallbackPlate(rootDoc, modelSettings, ::resolveMesh, warnings))
        }

        val usedBuildItemIndices = HashSet<Int>()
        val importedPlates = mutableListOf<ImportedPlate>()
        for (plateMeta in modelSettings.plates.sortedBy { it.plateIndex1Based }) {
            val objects =
                plateMeta.instances.mapIndexedNotNull { instIdx, inst ->
                    restorePlateInstance(
                        plateMeta.plateIndex1Based,
                        instIdx,
                        inst,
                        rootDoc,
                        modelSettings,
                        usedBuildItemIndices,
                        ::resolveMesh,
                        warnings,
                    )
                }
            importedPlates +=
                ImportedPlate(
                    plateIndex1Based = plateMeta.plateIndex1Based,
                    plateName = sanitizeName(plateMeta.plateName, "Plate ${plateMeta.plateIndex1Based}"),
                    objects = objects,
                )
        }
        return importedPlates
    }

    private fun restorePlateInstance(
        plateIndex1Based: Int,
        instIdx: Int,
        inst: ModelInstanceMeta,
        rootDoc: ModelDocument,
        modelSettings: ModelSettingsDocument,
        usedBuildItemIndices: MutableSet<Int>,
        resolveMesh: (String, String) -> Mesh3D?,
        warnings: MutableList<String>,
    ): PlateObject? {
        val objMeta = modelSettings.objectSettingsById[inst.objectId]
        val modelObj = rootDoc.objects[inst.objectId]
        if (modelObj == null) {
            warnings += "Plate $plateIndex1Based references missing object id '${inst.objectId}'."
            return null
        }
        val resolvedName = sanitizeName(objMeta?.name ?: modelObj.name, "Object ${instIdx + 1}")
        val mesh = resolveMesh(inst.objectId, resolvedName)
        if (mesh == null) {
            warnings += "Object '$resolvedName' (id=${inst.objectId}) contains no non-degenerate triangles."
            return null
        }
        val buildItemIndex = resolveBuildItemIndex(rootDoc.buildItems, inst, usedBuildItemIndices)
        val transform =
            if (buildItemIndex != null) {
                usedBuildItemIndices += buildItemIndex
                rootDoc.buildItems[buildItemIndex].transform.toTransform3D()
            } else {
                Transform3D.IDENTITY
            }
        val objectIdStr =
            inst.foldSliceId
                ?: objMeta?.foldSliceId
                ?: "obj-${buildItemIndex?.plus(1) ?: (instIdx + 1)}"
        val amsSlot = (inst.extruder ?: objMeta?.extruder ?: 1).coerceAtLeast(1)
        val hotendIdx = (inst.hotendIndex ?: objMeta?.hotendIndex ?: 0).coerceAtLeast(0)
        return PlateObject(
            id = objectIdStr,
            name = resolvedName,
            mesh = mesh,
            transform = transform,
            amsSlot1Based = amsSlot,
            hotendIndex = hotendIdx,
        )
    }

    private fun restoreSingleFallbackPlate(
        rootDoc: ModelDocument,
        modelSettings: ModelSettingsDocument,
        resolveMesh: (String, String) -> Mesh3D?,
        warnings: MutableList<String>,
    ): ImportedPlate {
        val objects =
            if (rootDoc.buildItems.isNotEmpty()) {
                rootDoc.buildItems.mapIndexedNotNull { idx, item ->
                    restoreBuildItemObject(idx, item, rootDoc, modelSettings, resolveMesh, warnings)
                }
            } else {
                rootDoc.objects.values.mapIndexedNotNull { idx, modelObj ->
                    val objMeta = modelSettings.objectSettingsById[modelObj.id]
                    val name = sanitizeName(objMeta?.name ?: modelObj.name, "Object ${idx + 1}")
                    resolveMesh(modelObj.id, name)?.let { mesh ->
                        PlateObject(
                            id = objMeta?.foldSliceId ?: "obj-${idx + 1}",
                            name = name,
                            mesh = mesh,
                            transform = Transform3D.IDENTITY,
                            amsSlot1Based = (objMeta?.extruder ?: 1).coerceAtLeast(1),
                            hotendIndex = (objMeta?.hotendIndex ?: 0).coerceAtLeast(0),
                        )
                    }
                }
            }
        return ImportedPlate(
            plateIndex1Based = 1,
            plateName = sanitizeName(rootDoc.title, "Plate 1"),
            objects = objects,
        )
    }

    private fun restoreBuildItemObject(
        idx: Int,
        item: BuildItem,
        rootDoc: ModelDocument,
        modelSettings: ModelSettingsDocument,
        resolveMesh: (String, String) -> Mesh3D?,
        warnings: MutableList<String>,
    ): PlateObject? {
        val modelObj = rootDoc.objects[item.objectId] ?: return null
        val objMeta = modelSettings.objectSettingsById[item.objectId]
        val name = sanitizeName(objMeta?.name ?: modelObj.name, "Object ${idx + 1}")
        val mesh = resolveMesh(item.objectId, name)
        if (mesh == null) {
            warnings += "Object '$name' (id=${item.objectId}) contains no non-degenerate triangles."
            return null
        }
        return PlateObject(
            id = objMeta?.foldSliceId ?: "obj-${idx + 1}",
            name = name,
            mesh = mesh,
            transform = item.transform.toTransform3D(),
            amsSlot1Based = (objMeta?.extruder ?: 1).coerceAtLeast(1),
            hotendIndex = (objMeta?.hotendIndex ?: 0).coerceAtLeast(0),
        )
    }

    private fun resolveBuildItemIndex(buildItems: List<BuildItem>, instance: ModelInstanceMeta, usedBuildItemIndices: Set<Int>): Int? {
        val explicitIdx = instance.buildItemIndex
        if (explicitIdx != null && explicitIdx in buildItems.indices && buildItems[explicitIdx].objectId == instance.objectId) {
            return explicitIdx
        }
        return buildItems.indices.firstOrNull { idx ->
            idx !in usedBuildItemIndices && buildItems[idx].objectId == instance.objectId
        }
    }

    private fun expandObject(
        modelKey: String,
        objectId: String,
        parentTransform: Affine3D,
        parsedModels: Map<String, ModelDocument>,
        target: MutableList<Triangle>,
        visiting: MutableSet<Pair<String, String>>,
        depth: Int,
        budget: ExpansionBudget,
    ) {
        budget.visits += 1
        if (budget.visits > budget.maxVisits) {
            throw SlicerException.InvalidGeometry(
                "3MF component expansion exceeds maximum node-visit budget (${budget.maxVisits}).",
            )
        }
        if (depth > MAX_COMPONENT_DEPTH) {
            throw SlicerException.MalformedFormat("3MF component nesting exceeds maximum depth ($MAX_COMPONENT_DEPTH).")
        }
        val visitKey = modelKey to objectId
        if (!visiting.add(visitKey)) {
            throw SlicerException.MalformedFormat("Cyclic 3MF component reference detected at '$modelKey#$objectId'.")
        }
        try {
            val doc = parsedModels[modelKey] ?: return
            val obj = doc.objects[objectId] ?: return
            if (obj.faces.isNotEmpty()) {
                val flipWinding = parentTransform.determinant3x3() < 0.0
                for (face in obj.faces) {
                    val i0 = face[0]
                    val i1 = face[1]
                    val i2 = face[2]
                    if (i0 !in obj.vertices.indices || i1 !in obj.vertices.indices || i2 !in obj.vertices.indices) {
                        throw SlicerException.MalformedFormat("3MF triangle vertex index out of bounds in object '$objectId'.")
                    }
                    val v0 = parentTransform.applyTo(obj.vertices[i0])
                    val v1 = parentTransform.applyTo(obj.vertices[i1])
                    val v2 = parentTransform.applyTo(obj.vertices[i2])
                    val tri = if (flipWinding) Triangle(v0, v2, v1) else Triangle(v0, v1, v2)
                    if (tri.unitNormal.lengthSquared > 0.0 && target.size < SlicerLimits.MAX_TRIANGLES) {
                        target += tri
                    }
                }
            }
            for (comp in obj.components) {
                val targetModelKey = comp.targetModelKey ?: modelKey
                val combined = comp.transform.composeWithParent(parentTransform)
                expandObject(targetModelKey, comp.objectId, combined, parsedModels, target, visiting, depth + 1, budget)
            }
        } finally {
            visiting.remove(visitKey)
        }
    }

    private fun sanitizeName(raw: String?, fallback: String): String {
        val cleaned = raw?.let { XmlSanitizer.stripControlCharacters(it).trim() }.orEmpty()
        return cleaned.ifEmpty { fallback }
    }

    private class ModelXmlHandler(private val path: String, private val parseCounts: ParseElementCounts) : RejectingDtdHandler(path) {
        private val objects = linkedMapOf<String, ModelObject>()
        private val buildItems = mutableListOf<BuildItem>()
        private var unitScale = 1.0
        private var title: String? = null
        private var inMetadataTitle = false
        private val titleBuf = StringBuilder()
        private var currentObjectId: String? = null
        private var currentObjectName: String? = null
        private var currentVertices = mutableListOf<Vec3>()
        private var currentFaces = mutableListOf<IntArray>()
        private var currentComponents = mutableListOf<ComponentRef>()
        private var inBuild = false
        private var inVertices = false
        private var inTriangles = false
        private var inComponents = false

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val resolved = localElementName(localName, qName)
            when (resolved) {
                "model" -> unitScale = unitToMillimeters(attrValue(attributes, "unit"))
                "metadata" -> {
                    if (attrValue(attributes, "name").equals("Title", ignoreCase = true)) {
                        inMetadataTitle = true
                        titleBuf.setLength(0)
                    }
                }
                "object" -> startObject(attributes)
                "vertices" -> inVertices = true
                "triangles" -> inTriangles = true
                "components" -> inComponents = true
                "build" -> inBuild = true
                "vertex" -> readVertexIfActive(attributes)
                "triangle" -> readTriangleIfActive(attributes)
                "component" -> readComponentIfActive(attributes)
                "item" -> readBuildItemIfActive(attributes)
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (inMetadataTitle) {
                titleBuf.append(ch, start, length)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val resolved = localElementName(localName, qName)
            when (resolved) {
                "metadata" -> {
                    if (inMetadataTitle) {
                        title = titleBuf.toString().trim().takeIf { it.isNotEmpty() }
                        inMetadataTitle = false
                    }
                }
                "vertices" -> inVertices = false
                "triangles" -> inTriangles = false
                "components" -> inComponents = false
                "build" -> inBuild = false
                "object" -> finishObject()
            }
        }

        fun build(): ModelDocument = ModelDocument(title = title, objects = objects, buildItems = buildItems)

        private fun startObject(attributes: Attributes) {
            currentObjectId = attrValue(attributes, "id")
            currentObjectName = attrValue(attributes, "name")
            currentVertices = mutableListOf()
            currentFaces = mutableListOf()
            currentComponents = mutableListOf()
        }

        private fun readVertexIfActive(attributes: Attributes) {
            if (!inVertices || currentObjectId == null) {
                return
            }
            parseCounts.vertices += 1
            if (parseCounts.vertices > SlicerLimits.MAX_VERTICES) {
                throw SlicerException.InvalidGeometry("3MF vertex count exceeds limit (${SlicerLimits.MAX_VERTICES}).")
            }
            val x = parseRequiredDouble(attributes, "x", path) * unitScale
            val y = parseRequiredDouble(attributes, "y", path) * unitScale
            val z = parseRequiredDouble(attributes, "z", path) * unitScale
            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) {
                throw SlicerException.InvalidGeometry("Non-finite vertex coordinate in 3MF '$path'.")
            }
            currentVertices += Vec3(x, y, z)
        }

        private fun readTriangleIfActive(attributes: Attributes) {
            if (!inTriangles || currentObjectId == null) {
                return
            }
            parseCounts.faceRecords += 1
            if (parseCounts.faceRecords > SlicerLimits.MAX_FACE_RECORDS) {
                throw SlicerException.TriangleLimitExceeded(
                    triangleCount = parseCounts.faceRecords,
                    maxTriangles = SlicerLimits.MAX_FACE_RECORDS,
                )
            }
            val v1 = parseRequiredInt(attributes, "v1", path)
            val v2 = parseRequiredInt(attributes, "v2", path)
            val v3 = parseRequiredInt(attributes, "v3", path)
            currentFaces += intArrayOf(v1, v2, v3)
        }

        private fun readComponentIfActive(attributes: Attributes) {
            if (!inComponents || currentObjectId == null) {
                return
            }
            val objectId =
                attrValue(attributes, "objectid")
                    ?: throw SlicerException.MalformedFormat("3MF <component> missing objectid in '$path'.")
            val rawPath = getNamespacedAttribute(attributes, "path")
            val resolvedPath = rawPath?.let { resolveArchiveReference(it) }
            val transform = parseAffineTransform(attrValue(attributes, "transform"), unitScale)
            currentComponents += ComponentRef(objectId, resolvedPath?.lowercase(Locale.ROOT), transform)
        }

        private fun readBuildItemIfActive(attributes: Attributes) {
            if (!inBuild) {
                return
            }
            val objectId = attrValue(attributes, "objectid")
            if (!objectId.isNullOrBlank()) {
                val transform = parseAffineTransform(attrValue(attributes, "transform"), unitScale)
                buildItems += BuildItem(objectId, transform)
            }
        }

        private fun finishObject() {
            val id = currentObjectId
            if (!id.isNullOrBlank()) {
                objects[id] = ModelObject(id, currentObjectName, currentVertices, currentFaces, currentComponents)
            }
            currentObjectId = null
            currentObjectName = null
        }
    }

    private class ModelSettingsXmlHandler : RejectingDtdHandler(Bambu3mfFormatConstants.MODEL_SETTINGS_ENTRY_PATH) {
        private val objectSettings = linkedMapOf<String, ObjectSettingsMeta>()
        private val plates = mutableListOf<PlateSettingsMeta>()

        private var currentObjectId: String? = null
        private var currentObjectName: String? = null
        private val currentObjectMeta = linkedMapOf<String, String>()

        private var inPlate = false
        private val currentPlateMeta = linkedMapOf<String, String>()
        private val currentPlateInstances = mutableListOf<ModelInstanceMeta>()

        private var inInstance = false
        private val currentInstanceMeta = linkedMapOf<String, String>()

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            when (localElementName(localName, qName)) {
                "object" -> {
                    currentObjectId = attrValue(attributes, "id")
                    currentObjectName = attrValue(attributes, "name")
                    currentObjectMeta.clear()
                }
                "plate" -> {
                    inPlate = true
                    currentPlateMeta.clear()
                    currentPlateInstances.clear()
                }
                "model_instance" -> {
                    inInstance = true
                    currentInstanceMeta.clear()
                }
                "metadata" -> {
                    val key = attrValue(attributes, "key")
                    val value = attrValue(attributes, "value")
                    if (key != null && value != null) {
                        when {
                            inInstance -> currentInstanceMeta[key] = value
                            inPlate -> currentPlateMeta[key] = value
                            currentObjectId != null -> currentObjectMeta[key] = value
                        }
                    }
                }
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            when (localElementName(localName, qName)) {
                "object" -> {
                    currentObjectId?.takeIf { it.isNotBlank() }?.let { id ->
                        objectSettings[id] =
                            ObjectSettingsMeta(
                                name = currentObjectMeta["name"] ?: currentObjectName,
                                extruder = currentObjectMeta["extruder"]?.toIntOrNull(),
                                hotendIndex = currentObjectMeta["hotend_index"]?.toIntOrNull(),
                                foldSliceId = currentObjectMeta["foldslice_id"],
                            )
                    }
                    currentObjectId = null
                    currentObjectName = null
                }
                "model_instance" -> {
                    if (inInstance) {
                        val objectId = currentInstanceMeta["object_id"]
                        if (!objectId.isNullOrBlank()) {
                            currentPlateInstances +=
                                ModelInstanceMeta(
                                    objectId = objectId,
                                    buildItemIndex = currentInstanceMeta["build_item_index"]?.toIntOrNull(),
                                    extruder = currentInstanceMeta["extruder"]?.toIntOrNull(),
                                    hotendIndex = currentInstanceMeta["hotend_index"]?.toIntOrNull(),
                                    foldSliceId = currentInstanceMeta["foldslice_id"],
                                )
                        }
                        inInstance = false
                    }
                }
                "plate" -> {
                    if (inPlate) {
                        val plateIndex = (currentPlateMeta["plater_id"]?.toIntOrNull() ?: (plates.size + 1)).coerceAtLeast(1)
                        plates +=
                            PlateSettingsMeta(
                                plateIndex1Based = plateIndex,
                                plateName = currentPlateMeta["plater_name"],
                                instances = currentPlateInstances.toList(),
                            )
                        inPlate = false
                    }
                }
            }
        }

        fun build(): ModelSettingsDocument = ModelSettingsDocument(objectSettings, plates)
    }

    private open class RejectingDtdHandler(private val path: String) : DefaultHandler2() {
        override fun startDTD(name: String?, publicId: String?, systemId: String?): Unit =
            throw SAXException("XML DTD declarations are forbidden in 3MF entry '$path'.")

        override fun skippedEntity(name: String?): Unit =
            throw SAXException("XML entity reference '$name' is forbidden in 3MF entry '$path'.")

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw SAXException("XML external entities are forbidden in 3MF entry '$path'.")

        override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource =
            throw SAXException("XML external entities are forbidden in 3MF entry '$path'.")
    }

    private fun parseAffineTransform(raw: String?, unitScale: Double): Affine3D {
        if (raw.isNullOrBlank()) {
            return Affine3D.IDENTITY
        }
        val tokens = raw.trim().split(WHITESPACE_REGEX)
        if (tokens.size != AFFINE_MATRIX_ELEMENT_COUNT) {
            throw SlicerException.MalformedFormat("3MF transform must contain 12 elements, got ${tokens.size}.")
        }
        val values = DoubleArray(AFFINE_MATRIX_ELEMENT_COUNT)
        for (i in 0 until AFFINE_MATRIX_ELEMENT_COUNT) {
            val v =
                tokens[i].toDoubleOrNull()
                    ?: throw SlicerException.MalformedFormat("Invalid 3MF transform number: '${tokens[i]}'.")
            if (!v.isFinite()) {
                throw SlicerException.InvalidGeometry("Non-finite 3MF transform number: '${tokens[i]}'.")
            }
            values[i] = if (i >= AFFINE_TX_INDEX) v * unitScale else v
        }
        return Affine3D(values)
    }

    private fun unitToMillimeters(rawUnit: String?): Double = when (rawUnit?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
        "", "millimeter", "millimeters", "mm" -> 1.0
        "centimeter", "centimeters", "cm" -> MM_PER_CM
        "inch", "inches", "in" -> MM_PER_INCH
        "meter", "meters", "m" -> MM_PER_METER
        "micron", "microns" -> MM_PER_MICRON
        "foot", "feet", "ft" -> MM_PER_FOOT
        else -> throw SlicerException.MalformedFormat("Unsupported 3MF unit: '$rawUnit'.")
    }

    private fun localElementName(localName: String?, qName: String?): String = localName.orEmpty().ifEmpty {
        qName.orEmpty().substringAfter(':')
    }

    private fun attrValue(attributes: Attributes, name: String): String? = attributes.getValue("", name) ?: attributes.getValue(name)

    private fun parseRequiredDouble(attributes: Attributes, attr: String, path: String): Double {
        val raw =
            attrValue(attributes, attr)
                ?: throw SlicerException.MalformedFormat("Missing attribute '$attr' in 3MF '$path'.")
        return raw.toDoubleOrNull()
            ?: throw SlicerException.MalformedFormat("Invalid numeric attribute '$attr=$raw' in 3MF '$path'.")
    }

    private fun parseRequiredInt(attributes: Attributes, attr: String, path: String): Int {
        val raw =
            attrValue(attributes, attr)
                ?: throw SlicerException.MalformedFormat("Missing attribute '$attr' in 3MF '$path'.")
        return raw.toIntOrNull()
            ?: throw SlicerException.MalformedFormat("Invalid integer attribute '$attr=$raw' in 3MF '$path'.")
    }

    private fun getNamespacedAttribute(attributes: Attributes, localName: String): String? {
        for (i in 0 until attributes.length) {
            if (attributes.getLocalName(i) == localName || attributes.getQName(i).substringAfter(':') == localName) {
                return attributes.getValue(i)
            }
        }
        return null
    }

    private fun createSecureXmlReader(lexicalHandler: DefaultHandler2): Pair<XMLReader, Boolean> {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isValidating = false
        try {
            factory.isXIncludeAware = false
        } catch (_: UnsupportedOperationException) {
            // Some Android SAXParserFactory implementations do not expose XInclude.
        }
        trySetFeature(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true)
        val disallowDoctype = trySetFeature(factory, FEATURE_DISALLOW_DOCTYPE, true)
        trySetFeature(factory, FEATURE_EXTERNAL_GENERAL_ENTITIES, false)
        trySetFeature(factory, FEATURE_EXTERNAL_PARAMETER_ENTITIES, false)
        trySetFeature(factory, FEATURE_LOAD_EXTERNAL_DTD, false)
        trySetFeature(factory, FEATURE_RESOLVE_DTD_URIS, false)
        val reader = factory.newSAXParser().xmlReader
        trySetProperty(reader, PROPERTY_LEXICAL_HANDLER, lexicalHandler)
        return reader to disallowDoctype
    }

    private fun trySetFeature(factory: SAXParserFactory, name: String, value: Boolean): Boolean = try {
        factory.setFeature(name, value)
        true
    } catch (_: SAXNotRecognizedException) {
        false
    } catch (_: SAXNotSupportedException) {
        false
    } catch (_: ParserConfigurationException) {
        false
    }

    private fun trySetProperty(reader: XMLReader, name: String, value: Any): Boolean = try {
        reader.setProperty(name, value)
        true
    } catch (_: SAXNotRecognizedException) {
        false
    } catch (_: SAXNotSupportedException) {
        false
    }

    private fun containsForbiddenDtdToken(xmlBytes: ByteArray): Boolean {
        val initialCharset = detectInitialXmlCharset(xmlBytes)
        val initialText = xmlBytes.toString(initialCharset)
        val declaredEncoding = XML_DECL_ENCODING_REGEX.find(initialText)?.groupValues?.get(1)
        val decodedText =
            if (declaredEncoding != null && Charset.isSupported(declaredEncoding)) {
                val declaredCharset = Charset.forName(declaredEncoding)
                if (declaredCharset != initialCharset) xmlBytes.toString(declaredCharset) else initialText
            } else {
                initialText
            }
        return FORBIDDEN_DTD_REGEX.containsMatchIn(decodedText)
    }

    private fun detectInitialXmlCharset(xmlBytes: ByteArray): Charset = when {
        xmlBytes.size >= 4 &&
            xmlBytes[0] == 0.toByte() &&
            xmlBytes[1] == 0.toByte() &&
            xmlBytes[2] == UTF16_BE_BOM_0 &&
            xmlBytes[3] == UTF16_BE_BOM_1 -> Charset.forName("UTF-32BE")
        xmlBytes.size >= 4 &&
            xmlBytes[0] == UTF16_LE_BOM_0 &&
            xmlBytes[1] == UTF16_LE_BOM_1 &&
            xmlBytes[2] == 0.toByte() &&
            xmlBytes[3] == 0.toByte() -> Charset.forName("UTF-32LE")
        xmlBytes.size >= 2 && xmlBytes[0] == UTF16_BE_BOM_0 && xmlBytes[1] == UTF16_BE_BOM_1 -> Charsets.UTF_16BE
        xmlBytes.size >= 2 && xmlBytes[0] == UTF16_LE_BOM_0 && xmlBytes[1] == UTF16_LE_BOM_1 -> Charsets.UTF_16LE
        xmlBytes.size >= 4 &&
            xmlBytes[0] == 0.toByte() &&
            xmlBytes[1] == ASCII_LT_BYTE &&
            xmlBytes[2] == 0.toByte() &&
            xmlBytes[3] == ASCII_QMARK_BYTE -> Charsets.UTF_16BE
        xmlBytes.size >= 4 &&
            xmlBytes[0] == ASCII_LT_BYTE &&
            xmlBytes[1] == 0.toByte() &&
            xmlBytes[2] == ASCII_QMARK_BYTE &&
            xmlBytes[3] == 0.toByte() -> Charsets.UTF_16LE
        else -> Charsets.UTF_8
    }

    internal fun validateZipEntryPath(entryName: String): String {
        val hasForbiddenChars =
            entryName.isBlank() ||
                entryName.startsWith('/') ||
                entryName.startsWith('\\') ||
                entryName.contains('\\') ||
                entryName.any { it.code < ASCII_CONTROL_LIMIT || it.code == ASCII_DEL_CODE }
        val hasDriveLetter = entryName.length >= 2 && entryName[1] == ':' && entryName[0].isLetter()
        if (hasForbiddenChars || hasDriveLetter) {
            throw SlicerException.ZipPathTraversal(entryName = entryName)
        }
        val normalized = mutableListOf<String>()
        for (segment in entryName.split('/')) {
            if (segment == "..") {
                throw SlicerException.ZipPathTraversal(entryName = entryName)
            }
            if (segment.isNotEmpty() && segment != ".") {
                normalized += segment
            }
        }
        val result = normalized.joinToString("/")
        if (normalized.isEmpty() || result.startsWith("..") || result.startsWith('/')) {
            throw SlicerException.ZipPathTraversal(entryName = entryName)
        }
        return result
    }

    private fun resolveArchiveReference(rawPath: String): String {
        val trimmed = rawPath.trim()
        val relative = if (trimmed.startsWith('/')) trimmed.removePrefix("/") else trimmed
        return validateZipEntryPath(relative)
    }

    private fun normalizeZero(value: Double): Double = if (abs(value) <= SCALE_EPSILON) 0.0 else value

    private class CountingStream(delegate: InputStream) : FilterInputStream(delegate) {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val next = super.read()
            if (next != -1) {
                bytesRead += 1L
            }
            return next
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                bytesRead += count.toLong()
            }
            return count
        }

        override fun skip(n: Long): Long {
            val skipped = super.skip(n)
            if (skipped > 0L) {
                bytesRead += skipped
            }
            return skipped
        }
    }

    private class ParseElementCounts(var vertices: Int = 0, var faceRecords: Int = 0)

    private class ExpansionBudget(val maxVisits: Int, var visits: Int = 0)

    private class ArchiveReadState(val rawCounter: CountingStream, val buffer: ByteArray) {
        val modelBytesByPath: LinkedHashMap<String, ByteArray> = linkedMapOf()
        var modelSettingsBytes: ByteArray? = null
        var projectSettingsBytes: ByteArray? = null
        var totalUncompressed: Long = 0L
        var entryCount: Int = 0
    }

    private data class ArchiveEntries(
        val modelBytesByPath: Map<String, ByteArray>,
        val modelSettingsBytes: ByteArray?,
        val projectSettingsBytes: ByteArray?,
    )

    private data class EntryReadResult(val totalUncompressed: Long, val bytes: ByteArray?)

    private data class ModelDocument(val title: String?, val objects: Map<String, ModelObject>, val buildItems: List<BuildItem>)

    private data class ModelObject(
        val id: String,
        val name: String?,
        val vertices: List<Vec3>,
        val faces: List<IntArray>,
        val components: List<ComponentRef>,
    )

    private data class ComponentRef(val objectId: String, val targetModelKey: String?, val transform: Affine3D)

    private data class BuildItem(val objectId: String, val transform: Affine3D)

    private data class ObjectSettingsMeta(val name: String?, val extruder: Int?, val hotendIndex: Int?, val foldSliceId: String?)

    private data class ModelInstanceMeta(
        val objectId: String,
        val buildItemIndex: Int?,
        val extruder: Int?,
        val hotendIndex: Int?,
        val foldSliceId: String?,
    )

    private data class PlateSettingsMeta(val plateIndex1Based: Int, val plateName: String?, val instances: List<ModelInstanceMeta>)

    private data class ModelSettingsDocument(val objectSettingsById: Map<String, ObjectSettingsMeta>, val plates: List<PlateSettingsMeta>)

    private class Affine3D(private val m: DoubleArray) {
        fun applyTo(p: Vec3): Vec3 = Vec3(
            x = p.x * m[0] + p.y * m[AFF_M10] + p.z * m[AFF_M20] + m[AFFINE_TX_INDEX],
            y = p.x * m[1] + p.y * m[AFF_M11] + p.z * m[AFF_M21] + m[AFFINE_TY_INDEX],
            z = p.x * m[2] + p.y * m[AFF_M12] + p.z * m[AFF_M22] + m[AFFINE_TZ_INDEX],
        )

        fun composeWithParent(parent: Affine3D): Affine3D {
            val a = m
            val b = parent.m
            val out = DoubleArray(AFFINE_MATRIX_ELEMENT_COUNT)
            for (row in 0 until 3) {
                val r = row * 3
                for (col in 0 until 3) {
                    out[r + col] = a[r] * b[col] + a[r + 1] * b[AFF_M10 + col] + a[r + 2] * b[AFF_M20 + col]
                }
            }
            for (col in 0 until 3) {
                out[AFFINE_TX_INDEX + col] =
                    a[AFFINE_TX_INDEX] * b[col] +
                    a[AFFINE_TY_INDEX] * b[AFF_M10 + col] +
                    a[AFFINE_TZ_INDEX] * b[AFF_M20 + col] +
                    b[AFFINE_TX_INDEX + col]
            }
            return Affine3D(out)
        }

        fun determinant3x3(): Double {
            val c0 = m[AFF_M11] * m[AFF_M22] - m[AFF_M12] * m[AFF_M21]
            val c1 = m[AFF_M10] * m[AFF_M22] - m[AFF_M12] * m[AFF_M20]
            val c2 = m[AFF_M10] * m[AFF_M21] - m[AFF_M11] * m[AFF_M20]
            return m[0] * c0 - m[1] * c1 + m[2] * c2
        }

        fun toTransform3D(): Transform3D {
            var sx = sqrt(m[0] * m[0] + m[1] * m[1] + m[2] * m[2])
            val sy = sqrt(m[AFF_M10] * m[AFF_M10] + m[AFF_M11] * m[AFF_M11] + m[AFF_M12] * m[AFF_M12])
            val sz = sqrt(m[AFF_M20] * m[AFF_M20] + m[AFF_M21] * m[AFF_M21] + m[AFF_M22] * m[AFF_M22])
            if (determinant3x3() < 0.0) {
                sx = -sx
            }
            val r00 = if (abs(sx) > SCALE_EPSILON) m[0] / sx else 1.0
            val r10 = if (abs(sx) > SCALE_EPSILON) m[1] / sx else 0.0
            val r20 = if (abs(sx) > SCALE_EPSILON) m[2] / sx else 0.0
            val r01 = if (abs(sy) > SCALE_EPSILON) m[AFF_M10] / sy else 0.0
            val r11 = if (abs(sy) > SCALE_EPSILON) m[AFF_M11] / sy else 1.0
            val r21 = if (abs(sy) > SCALE_EPSILON) m[AFF_M12] / sy else 0.0
            val r22 = if (abs(sz) > SCALE_EPSILON) m[AFF_M22] / sz else 1.0

            val ryRad = asin((-r20).coerceIn(-1.0, 1.0))
            val rxRad: Double
            val rzRad: Double
            if (abs(cos(ryRad)) > GIMBAL_EPSILON) {
                rxRad = atan2(r21, r22)
                rzRad = atan2(r10, r00)
            } else {
                rxRad = 0.0
                rzRad = atan2(-r01, r11)
            }
            return Transform3D(
                translationX = normalizeZero(m[AFFINE_TX_INDEX]),
                translationY = normalizeZero(m[AFFINE_TY_INDEX]),
                translationZ = normalizeZero(m[AFFINE_TZ_INDEX]),
                rotationXDeg = normalizeZero(rxRad * RAD_TO_DEG),
                rotationYDeg = normalizeZero(ryRad * RAD_TO_DEG),
                rotationZDeg = normalizeZero(rzRad * RAD_TO_DEG),
                scaleXPercent = normalizeZero(sx * PERCENT_SCALE),
                scaleYPercent = normalizeZero(sy * PERCENT_SCALE),
                scaleZPercent = normalizeZero(sz * PERCENT_SCALE),
            )
        }

        companion object {
            val IDENTITY: Affine3D =
                Affine3D(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0))
        }
    }
}
