package com.foldslice.slicercore.parser

import com.foldslice.slicercore.model.Mesh3D
import com.foldslice.slicercore.model.SlicerException
import com.foldslice.slicercore.model.SlicerLimits
import com.foldslice.slicercore.model.Triangle
import com.foldslice.slicercore.model.Vec3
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

private const val ZIP_READ_BUFFER_BYTES: Int = 8192
private const val ZIP_RATIO_MIN_UNCOMPRESSED_BYTES: Long = 65_536L
private const val ZIP_PREFETCH_FALLBACK_BYTES: Long = 512L
private const val MAX_ZIP_ENTRIES: Int = 10_000
private const val MAX_COMPONENT_DEPTH: Int = 64
private const val MAX_EXPANSION_NODES: Int = 100_000
private const val AFFINE_MATRIX_ELEMENT_COUNT: Int = 12
private const val ROOT_MODEL_PATH: String = "3D/3dmodel.model"
private const val ASCII_CONTROL_LIMIT: Int = 32
private const val ASCII_DEL_CODE: Int = 127

internal class ThreeMfMeshParser(
    private val maxVertices: Int = SlicerLimits.MAX_VERTICES,
    private val maxFaceRecords: Int = SlicerLimits.MAX_FACE_RECORDS,
    private val maxExpansionNodes: Int = MAX_EXPANSION_NODES,
) : FormatMeshParser {
    override fun parse(fileName: String, input: InputStream, declaredSizeBytes: Long?): List<Mesh3D> {
        val modelBytesByPath = readArchiveModels(input)
        val rootPath =
            modelBytesByPath.keys.firstOrNull { it.equals(ROOT_MODEL_PATH, ignoreCase = true) }
                ?: modelBytesByPath.keys.firstOrNull { it.lowercase(Locale.ROOT).endsWith(".model") }
                ?: throw SlicerException.MalformedFormat("3MF archive does not contain a 3D .model document.")

        val parsedModels = mutableMapOf<String, ModelDocument>()
        val parseCounts = ParseElementCounts()
        for ((path, bytes) in modelBytesByPath) {
            parsedModels[path.lowercase(Locale.ROOT)] = parseModelDocument(path, bytes, parseCounts)
        }

        val rootKey = rootPath.lowercase(Locale.ROOT)
        val rootDoc = parsedModels[rootKey] ?: throw SlicerException.MalformedFormat("Missing root model '$rootPath'.")
        val collector = TriangleCollector()
        val expansionBudget = ExpansionBudget(maxExpansionNodes)
        val meshes = mutableListOf<Mesh3D>()

        if (rootDoc.buildItems.isNotEmpty()) {
            for (item in rootDoc.buildItems) {
                val obj = rootDoc.objects[item.objectId] ?: continue
                val triangles = mutableListOf<Triangle>()
                expandObject(
                    modelKey = rootKey,
                    objectId = obj.id,
                    parentTransform = item.transform,
                    parsedModels = parsedModels,
                    collector = collector,
                    target = triangles,
                    visiting = mutableSetOf(),
                    depth = 0,
                    budget = expansionBudget,
                )
                if (triangles.isNotEmpty()) {
                    meshes += Mesh3D(name = sanitizeImportedName(obj.name, fileName), triangles = triangles)
                }
            }
        } else {
            for (obj in rootDoc.objects.values) {
                val triangles = mutableListOf<Triangle>()
                expandObject(
                    modelKey = rootKey,
                    objectId = obj.id,
                    parentTransform = Affine3D.IDENTITY,
                    parsedModels = parsedModels,
                    collector = collector,
                    target = triangles,
                    visiting = mutableSetOf(),
                    depth = 0,
                    budget = expansionBudget,
                )
                if (triangles.isNotEmpty()) {
                    meshes += Mesh3D(name = sanitizeImportedName(obj.name, fileName), triangles = triangles)
                }
            }
        }

        if (meshes.isEmpty()) {
            throw SlicerException.MalformedFormat("3MF archive contains no non-degenerate triangles.")
        }
        return meshes
    }

    private fun readArchiveModels(input: InputStream): Map<String, ByteArray> {
        val rawCounter = CountingStream(input)
        val models = linkedMapOf<String, ByteArray>()
        var totalUncompressed = 0L
        var entryCount = 0
        val buffer = ByteArray(ZIP_READ_BUFFER_BYTES)

        try {
            ZipInputStream(rawCounter).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    entryCount += 1
                    if (entryCount > MAX_ZIP_ENTRIES) {
                        throw SlicerException.MalformedFormat("3MF archive exceeds maximum entry count ($MAX_ZIP_ENTRIES).")
                    }
                    val safePath = validateZipEntryPath(entry.name)
                    if (!entry.isDirectory) {
                        val readResult =
                            readZipEntryBytes(
                                zip = zip,
                                rawCounter = rawCounter,
                                entry = entry,
                                safePath = safePath,
                                totalUncompressedSoFar = totalUncompressed,
                                buffer = buffer,
                            )
                        totalUncompressed = readResult.totalUncompressed
                        readResult.modelBytes?.let { models[safePath] = it }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } catch (ex: ZipException) {
            throw SlicerException.MalformedFormat("Corrupt or invalid 3MF ZIP archive: ${ex.message}", ex)
        } catch (ex: IllegalArgumentException) {
            throw SlicerException.MalformedFormat("Malformed 3MF ZIP entry metadata or UTF-8 filename: ${ex.message}", ex)
        }
        return models
    }

    private fun readZipEntryBytes(
        zip: ZipInputStream,
        rawCounter: CountingStream,
        entry: ZipEntry,
        safePath: String,
        totalUncompressedSoFar: Long,
        buffer: ByteArray,
    ): EntryReadResult {
        val isModel = safePath.lowercase(Locale.ROOT).endsWith(".model")
        val entryOutput = if (isModel) ByteArrayOutputStream() else null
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
            entryOutput?.write(buffer, 0, read)
            read = zip.read(buffer)
        }
        return EntryReadResult(
            totalUncompressed = totalUncompressed,
            modelBytes = entryOutput?.toByteArray(),
        )
    }

    private fun checkCompressionRatio(entry: ZipEntry, entryName: String, entryUncompressed: Long, compressedReadDelta: Long) {
        if (entryUncompressed <= ZIP_RATIO_MIN_UNCOMPRESSED_BYTES) {
            return
        }
        // Favor actual compressed bytes consumed from the stream so spoofed ZIP header sizes cannot bypass the cap.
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
        val builder = ModelXmlBuilder(path = path, parseCounts = parseCounts)
        try {
            val (reader, strictDtdGuardInstalled) = createSecureXmlReader(builder)
            if (!strictDtdGuardInstalled && containsForbiddenDtdToken(xmlBytes)) {
                throw SlicerException.MalformedFormat("XML DTD/ENTITY declarations are forbidden in 3MF entry '$path'.")
            }
            reader.contentHandler = builder
            reader.errorHandler = builder
            reader.entityResolver = builder
            reader.parse(InputSource(ByteArrayInputStream(xmlBytes)))
        } catch (ex: SAXException) {
            throw SlicerException.MalformedFormat("Invalid or unsafe XML in 3MF entry '$path': ${ex.message}", ex)
        } catch (ex: ParserConfigurationException) {
            throw SlicerException.MalformedFormat("Unable to configure secure XML parser for 3MF entry '$path': ${ex.message}", ex)
        } catch (ex: IOException) {
            throw SlicerException.MalformedFormat("Unable to read XML in 3MF entry '$path': ${ex.message}", ex)
        }
        return builder.build()
    }

    private inner class ModelXmlBuilder(private val path: String, private val parseCounts: ParseElementCounts) : DefaultHandler2() {
        private val objects = linkedMapOf<String, ModelObject>()
        private val buildItems = mutableListOf<BuildItem>()
        private var unitScale = 1.0
        private var currentObjectId: String? = null
        private var currentObjectName: String? = null
        private var currentVertices = mutableListOf<Vec3>()
        private var currentFaces = mutableListOf<IntArray>()
        private var currentComponents = mutableListOf<ComponentRef>()
        private var inBuild = false
        private var inVertices = false
        private var inTriangles = false
        private var inComponents = false

        override fun startDTD(name: String?, publicId: String?, systemId: String?): Unit =
            throw SAXException("XML DTD declarations are forbidden in 3MF entry '$path'.")

        override fun skippedEntity(name: String?): Unit =
            throw SAXException("XML entity reference '$name' is forbidden in 3MF entry '$path'.")

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw SAXException("XML external entities are forbidden in 3MF entry '$path' (publicId=$publicId, systemId=$systemId).")

        override fun resolveEntity(name: String?, publicId: String?, baseURI: String?, systemId: String?): InputSource =
            throw SAXException("XML external entities are forbidden in 3MF entry '$path'.")

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val resolvedName = localName.orEmpty().ifEmpty { qName.orEmpty().substringAfter(':') }
            when (resolvedName) {
                "model" -> unitScale = unitToMillimeters(attrValue(attributes, "unit"))
                "object" -> startObject(attributes)
                "vertices" -> inVertices = true
                "triangles" -> inTriangles = true
                "components" -> inComponents = true
                "build" -> inBuild = true
                "vertex" ->
                    if (inVertices && currentObjectId != null) {
                        parseCounts.vertices += 1
                        if (parseCounts.vertices > maxVertices) {
                            throw SlicerException.InvalidGeometry(
                                "3MF vertex count exceeds maximum supported limit ($maxVertices).",
                            )
                        }
                        currentVertices += readVertex(attributes, unitScale, path)
                    }
                "triangle" ->
                    if (inTriangles && currentObjectId != null) {
                        parseCounts.faceRecords += 1
                        if (parseCounts.faceRecords > maxFaceRecords) {
                            throw SlicerException.TriangleLimitExceeded(
                                triangleCount = parseCounts.faceRecords,
                                maxTriangles = maxFaceRecords,
                            )
                        }
                        currentFaces += readTriangleIndices(attributes, path)
                    }
                "component" ->
                    if (inComponents && currentObjectId != null) {
                        currentComponents += readComponentRef(attributes, path, unitScale)
                    }
                "item" -> if (inBuild) readBuildItem(attributes)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val resolvedName = localName.orEmpty().ifEmpty { qName.orEmpty().substringAfter(':') }
            when (resolvedName) {
                "vertices" -> inVertices = false
                "triangles" -> inTriangles = false
                "components" -> inComponents = false
                "build" -> inBuild = false
                "object" -> finishObject()
            }
        }

        fun build(): ModelDocument = ModelDocument(objects = objects, buildItems = buildItems)

        private fun startObject(attributes: Attributes) {
            currentObjectId = attrValue(attributes, "id")
            currentObjectName = attrValue(attributes, "name")
            currentVertices = mutableListOf()
            currentFaces = mutableListOf()
            currentComponents = mutableListOf()
        }

        private fun readBuildItem(attributes: Attributes) {
            val objectId = attrValue(attributes, "objectid")
            if (!objectId.isNullOrBlank()) {
                val transform = parseAffineTransform(attrValue(attributes, "transform"), unitScale)
                buildItems += BuildItem(objectId = objectId, transform = transform)
            }
        }

        private fun finishObject() {
            val id = currentObjectId
            if (!id.isNullOrBlank()) {
                objects[id] =
                    ModelObject(
                        id = id,
                        name = currentObjectName,
                        vertices = currentVertices,
                        faces = currentFaces,
                        components = currentComponents,
                    )
            }
            currentObjectId = null
            currentObjectName = null
        }
    }

    private fun readVertex(attributes: Attributes, unitScale: Double, path: String): Vec3 {
        val x = parseRequiredDouble(attributes, "x", path) * unitScale
        val y = parseRequiredDouble(attributes, "y", path) * unitScale
        val z = parseRequiredDouble(attributes, "z", path) * unitScale
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) {
            throw SlicerException.InvalidGeometry("Non-finite vertex coordinate in 3MF '$path'.")
        }
        return Vec3(x, y, z)
    }

    private fun readTriangleIndices(attributes: Attributes, path: String): IntArray {
        val v1 = parseRequiredInt(attributes, "v1", path)
        val v2 = parseRequiredInt(attributes, "v2", path)
        val v3 = parseRequiredInt(attributes, "v3", path)
        return intArrayOf(v1, v2, v3)
    }

    private fun readComponentRef(attributes: Attributes, currentModelPath: String, unitScale: Double): ComponentRef {
        val objectId =
            attrValue(attributes, "objectid")
                ?: throw SlicerException.MalformedFormat("3MF <component> missing objectid in '$currentModelPath'.")
        val rawPath = getNamespacedAttribute(attributes, "path")
        val resolvedPath = rawPath?.let { resolveArchiveReference(it) }
        val transform = parseAffineTransform(attrValue(attributes, "transform"), unitScale)
        return ComponentRef(
            objectId = objectId,
            targetModelKey = resolvedPath?.lowercase(Locale.ROOT),
            transform = transform,
        )
    }

    private fun expandObject(
        modelKey: String,
        objectId: String,
        parentTransform: Affine3D,
        parsedModels: Map<String, ModelDocument>,
        collector: TriangleCollector,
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
                    if (flipWinding) {
                        collector.addTriangle(target, v0, v2, v1)
                    } else {
                        collector.addTriangle(target, v0, v1, v2)
                    }
                }
            }

            for (comp in obj.components) {
                val targetModelKey = comp.targetModelKey ?: modelKey
                val combined = comp.transform.composeWithParent(parentTransform)
                expandObject(
                    modelKey = targetModelKey,
                    objectId = comp.objectId,
                    parentTransform = combined,
                    parsedModels = parsedModels,
                    collector = collector,
                    target = target,
                    visiting = visiting,
                    depth = depth + 1,
                    budget = budget,
                )
            }
        } finally {
            visiting.remove(visitKey)
        }
    }

    private fun parseAffineTransform(raw: String?, unitScale: Double = 1.0): Affine3D {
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
            val attrLocal = attributes.getLocalName(i)
            val attrQName = attributes.getQName(i)
            if (attrLocal == localName || attrQName.substringAfter(':') == localName) {
                return attributes.getValue(i)
            }
        }
        return null
    }

    private fun createSecureXmlReader(lexicalHandler: DefaultHandler2): Pair<XMLReader, Boolean> {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isValidating = false
        tryDisableXInclude(factory)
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

    private fun tryDisableXInclude(factory: SAXParserFactory): Boolean = try {
        factory.isXIncludeAware = false
        true
    } catch (_: UnsupportedOperationException) {
        false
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

    private data class EntryReadResult(val totalUncompressed: Long, val modelBytes: ByteArray?)

    private data class ModelDocument(val objects: Map<String, ModelObject>, val buildItems: List<BuildItem>)

    private data class ModelObject(
        val id: String,
        val name: String?,
        val vertices: List<Vec3>,
        val faces: List<IntArray>,
        val components: List<ComponentRef>,
    )

    private data class ComponentRef(val objectId: String, val targetModelKey: String?, val transform: Affine3D)

    private data class BuildItem(val objectId: String, val transform: Affine3D)

    /**
     * 3MF row-vector 3x4 affine matrix (`[x y z 1] * M`).
     */
    private class Affine3D(private val m: DoubleArray) {
        fun applyTo(p: Vec3): Vec3 = Vec3(
            x = p.x * m[0] + p.y * m[3] + p.z * m[6] + m[AFFINE_TX_INDEX],
            y = p.x * m[1] + p.y * m[4] + p.z * m[7] + m[AFFINE_TY_INDEX],
            z = p.x * m[2] + p.y * m[5] + p.z * m[8] + m[AFFINE_TZ_INDEX],
        )

        fun composeWithParent(parent: Affine3D): Affine3D {
            val a = m
            val b = parent.m
            val out = DoubleArray(AFFINE_MATRIX_ELEMENT_COUNT)
            for (row in 0 until 3) {
                val r = row * 3
                for (col in 0 until 3) {
                    out[r + col] = a[r] * b[col] + a[r + 1] * b[3 + col] + a[r + 2] * b[6 + col]
                }
            }
            val tx = AFFINE_TX_INDEX
            val ty = AFFINE_TY_INDEX
            val tz = AFFINE_TZ_INDEX
            for (col in 0 until 3) {
                out[tx + col] = a[tx] * b[col] + a[ty] * b[3 + col] + a[tz] * b[6 + col] + b[tx + col]
            }
            return Affine3D(out)
        }

        fun determinant3x3(): Double {
            val c0 = m[AFF_M11] * m[AFF_M22] - m[AFF_M12] * m[AFF_M21]
            val c1 = m[AFF_M10] * m[AFF_M22] - m[AFF_M12] * m[AFF_M20]
            val c2 = m[AFF_M10] * m[AFF_M21] - m[AFF_M11] * m[AFF_M20]
            return m[0] * c0 - m[1] * c1 + m[2] * c2
        }

        companion object {
            val IDENTITY: Affine3D =
                Affine3D(
                    doubleArrayOf(
                        1.0,
                        0.0,
                        0.0,
                        0.0,
                        1.0,
                        0.0,
                        0.0,
                        0.0,
                        1.0,
                        0.0,
                        0.0,
                        0.0,
                    ),
                )
        }
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
        private const val AFFINE_TX_INDEX: Int = 9
        private const val AFFINE_TY_INDEX: Int = 10
        private const val AFFINE_TZ_INDEX: Int = 11
        private const val AFF_M10: Int = 3
        private const val AFF_M11: Int = 4
        private const val AFF_M12: Int = 5
        private const val AFF_M20: Int = 6
        private const val AFF_M21: Int = 7
        private const val AFF_M22: Int = 8
        private const val MM_PER_CM: Double = 10.0
        private const val MM_PER_INCH: Double = 25.4
        private const val MM_PER_METER: Double = 1000.0
        private const val MM_PER_MICRON: Double = 0.001
        private const val MM_PER_FOOT: Double = 304.8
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
        private val XML_DECL_ENCODING_REGEX =
            Regex("""<\?xml\b[^>]*\bencoding\s*=\s*["']([A-Za-z0-9._-]+)["']""", RegexOption.IGNORE_CASE)
        private val FORBIDDEN_DTD_REGEX = Regex("""<!\s*(DOCTYPE|ENTITY)\b""", RegexOption.IGNORE_CASE)

        internal fun validateZipEntryPath(entryName: String): String {
            val hasForbiddenChars =
                entryName.isBlank() ||
                    entryName.startsWith('/') ||
                    entryName.startsWith('\\') ||
                    entryName.contains('\\') ||
                    entryName.any { it.code < ASCII_CONTROL_LIMIT || it.code == ASCII_DEL_CODE }
            val hasDriveLetter = entryName.length >= 2 && entryName[1] == ':' && entryName[0].isLetter()
            if (hasForbiddenChars || hasDriveLetter) {
                rejectPath(entryName)
            }
            val normalized = mutableListOf<String>()
            for (segment in entryName.split('/')) {
                if (segment == "..") {
                    rejectPath(entryName)
                }
                if (segment.isNotEmpty() && segment != ".") {
                    normalized += segment
                }
            }
            val result = normalized.joinToString("/")
            if (normalized.isEmpty() || result.startsWith("..") || result.startsWith('/')) {
                rejectPath(entryName)
            }
            return result
        }

        private fun rejectPath(entryName: String): Nothing = throw SlicerException.ZipPathTraversal(entryName = entryName)

        private fun resolveArchiveReference(rawPath: String): String {
            val trimmed = rawPath.trim()
            val relative = if (trimmed.startsWith('/')) trimmed.removePrefix("/") else trimmed
            return validateZipEntryPath(relative)
        }
    }
}
