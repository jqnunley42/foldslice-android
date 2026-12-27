package com.foldslice.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.foldslice.slicercore.model.BuiltInFilaments
import com.foldslice.slicercore.model.BuiltInPrinters
import com.foldslice.slicercore.model.DemoMeshes
import com.foldslice.slicercore.model.SlicerConfig

private val FoldSliceDarkColors =
    darkColorScheme(
        primary = Color(0xFF00AE42),
        secondary = Color(0xFF4FC3F7),
        background = Color(0xFF0E171F),
        surface = Color(0xFF162635),
    )

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = FoldSliceDarkColors) {
                FoldSliceBootstrapScreen()
            }
        }
    }
}

@Composable
fun FoldSliceBootstrapScreen(modifier: Modifier = Modifier) {
    val defaultPrinter = BuiltInPrinters.DEFAULT
    val defaultFilament = BuiltInFilaments.DEFAULT
    val defaultConfig =
        remember {
            SlicerConfig.fromPresets(printer = defaultPrinter, filament = defaultFilament)
        }
    val sampleCube = remember { DemoMeshes.calibrationCube20mm() }

    Scaffold(modifier = modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "FoldSlice",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "On-Device Foldable 3D Slicer & Bambu Lab LAN Studio",
                style = MaterialTheme.typography.bodyLarge,
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Active Target: ${defaultPrinter.displayName} (${defaultPrinter.bambuModelId})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text =
                            "Build Volume: ${defaultPrinter.printableWidthMm.toInt()} x " +
                                "${defaultPrinter.printableDepthMm.toInt()} x " +
                                "${defaultPrinter.printableHeightMm.toInt()} mm (Dual Overlap: " +
                                "${defaultPrinter.dualOverlapWidthMm.toInt()} mm)",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text =
                            "Profile: ${defaultFilament.displayName} • " +
                                "${defaultConfig.nozzleDiameterMm} mm Nozzle • " +
                                "${defaultConfig.layerHeightMm} mm Layer",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "Ready Mesh: ${sampleCube.name} (${sampleCube.triangleCount} triangles)",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}
