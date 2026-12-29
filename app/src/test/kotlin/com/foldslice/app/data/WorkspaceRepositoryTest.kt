package com.foldslice.app.data

import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.PlateObject
import com.foldslice.slicercore.model.SlicerConfig
import com.foldslice.slicercore.model.Transform3D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspaceRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun savesRestoresMultiPlateWorkspaceAndPrunesOrphanedMeshes() {
        val workspaceDir = tempFolder.newFolder("workspace")
        val cacheDir = tempFolder.newFolder("cache")
        val repo = FileWorkspaceRepository(workspaceDir, cacheDir, logger = {})

        val cube = DemoMeshes.calibrationCube20mm()
        val obj1 =
            PlateObject(
                id = "obj_1",
                name = "Cube A",
                mesh = cube,
                transform = Transform3D(translationX = 100.0, translationY = 120.0, rotationZDeg = 90.0),
                amsSlot1Based = 2,
                hotendIndex = 0,
            )
        val obj2 =
            PlateObject(
                id = "obj_2",
                name = "Arch B",
                mesh = DemoMeshes.overhangTestArch(),
                transform = Transform3D(translationX = 150.0, translationY = 110.0, scaleXPercent = 125.0),
                amsSlot1Based = 3,
                hotendIndex = 1,
            )
        val config = SlicerConfig.fromPresets().copy(layerHeightMm = 0.16, scarfSeamLengthMm = 12.0)

        repo.saveWorkspace(
            WorkspaceSnapshot(
                activePlateIndex = 1,
                plates =
                listOf(
                    WorkspacePlateSnapshot(id = "plate_1", name = "Plate 1", objects = listOf(obj1), selectedObjectId = obj1.id),
                    WorkspacePlateSnapshot(id = "plate_2", name = "Plate 2", objects = listOf(obj2), selectedObjectId = obj2.id),
                ),
                activeConfig = config,
            ),
        )

        val restored = repo.loadWorkspace()
        assertNotNull(restored)
        assertEquals(1, restored!!.activePlateIndex)
        assertEquals(2, restored.plates.size)
        assertEquals(0.16, restored.activeConfig.layerHeightMm, 1e-6)
        assertEquals(12.0, restored.activeConfig.scarfSeamLengthMm, 1e-6)
        assertEquals(obj1.transform.translationX, restored.plates[0].objects.single().transform.translationX, 1e-5)
        assertEquals(cube.triangles.size, restored.plates[0].objects.single().mesh.triangles.size)
        assertEquals(2, restored.plates[0].objects.single().amsSlot1Based)
        assertEquals(1, restored.plates[1].objects.single().hotendIndex)

        val meshesDir = File(workspaceDir, FileWorkspaceRepository.MESHES_DIR_NAME)
        assertEquals(2, meshesDir.listFiles()?.size)

        // Removing Plate 2 should prune its orphaned STL file.
        repo.saveWorkspace(
            WorkspaceSnapshot(
                activePlateIndex = 0,
                plates = listOf(
                    WorkspacePlateSnapshot(id = "plate_1", name = "Plate 1", objects = listOf(obj1), selectedObjectId = obj1.id),
                ),
                activeConfig = config,
            ),
        )
        assertEquals(1, meshesDir.listFiles()?.size)
    }

    @Test
    fun sweepStaleGcodeCacheDeletesOnlyManagedSliceAndExportFiles() {
        val workspaceDir = tempFolder.newFolder("ws_sweep")
        val cacheDir = tempFolder.newFolder("cache_sweep")
        val staleGcode = File(cacheDir, "foldslice_plate_abc.gcode").apply { writeText("G28\n") }
        val stale3mf = File(cacheDir, "foldslice_export_xyz.3mf").apply { writeText("PK") }
        val unrelated = File(cacheDir, "keep_me.txt").apply { writeText("stay") }

        val deleted = FileWorkspaceRepository.sweepStaleGcodeCache(cacheDir)
        assertEquals(2, deleted)
        assertFalse(staleGcode.exists())
        assertFalse(stale3mf.exists())
        assertTrue(unrelated.exists())

        // Corrupt manifest falls back cleanly to null.
        workspaceDir.mkdirs()
        File(workspaceDir, FileWorkspaceRepository.MANIFEST_FILE_NAME).writeText("{not-json")
        val repo = FileWorkspaceRepository(workspaceDir, cacheDir, logger = {})
        assertNull(repo.loadWorkspace())
    }
}
