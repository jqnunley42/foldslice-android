package com.foldslice.bambu3mf

object Bambu3mfFormatConstants {
    const val EXTENSION_3MF: String = "3mf"
    const val EXTENSION_GCODE_3MF: String = "gcode.3mf"

    const val CONTENT_TYPES_ENTRY_PATH: String = "[Content_Types].xml"
    const val ROOT_RELS_ENTRY_PATH: String = "_rels/.rels"
    const val MODEL_ENTRY_PATH: String = "3D/3dmodel.model"
    const val PLATE_1_GCODE_ENTRY_PATH: String = "Metadata/plate_1.gcode"
    const val PLATE_1_GCODE_MD5_ENTRY_PATH: String = "Metadata/plate_1.gcode.md5"
    const val PLATE_1_THUMBNAIL_ENTRY_PATH: String = "Metadata/plate_1.png"
    const val SLICE_INFO_ENTRY_PATH: String = "Metadata/slice_info.config"
    const val MODEL_SETTINGS_ENTRY_PATH: String = "Metadata/model_settings.config"
    const val PROJECT_SETTINGS_ENTRY_PATH: String = "Metadata/project_settings.config"

    const val NAMESPACE_OPC_CONTENT_TYPES: String =
        "http://schemas.openxmlformats.org/package/2006/content-types"
    const val NAMESPACE_OPC_RELATIONSHIPS: String =
        "http://schemas.openxmlformats.org/package/2006/relationships"
    const val NAMESPACE_3MF_CORE: String =
        "http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"
    const val NAMESPACE_BAMBU_STUDIO: String =
        "http://schemas.bambulab.com/package/2021"

    const val REL_TYPE_3D_MODEL: String =
        "http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"
    const val REL_TYPE_THUMBNAIL: String =
        "http://schemas.openxmlformats.org/package/2006/relationships/metadata/thumbnail"

    fun plateGcodeEntryPath(plateIndex1Based: Int): String {
        require(plateIndex1Based >= 1) { "Plate index must be >= 1, got $plateIndex1Based" }
        return "Metadata/plate_$plateIndex1Based.gcode"
    }

    fun plateGcodeMd5EntryPath(plateIndex1Based: Int): String {
        require(plateIndex1Based >= 1) { "Plate index must be >= 1, got $plateIndex1Based" }
        return "Metadata/plate_$plateIndex1Based.gcode.md5"
    }

    fun plateThumbnailEntryPath(plateIndex1Based: Int): String {
        require(plateIndex1Based >= 1) { "Plate index must be >= 1, got $plateIndex1Based" }
        return "Metadata/plate_$plateIndex1Based.png"
    }
}
