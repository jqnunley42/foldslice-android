package com.foldslice.viewport3d.gl

import android.opengl.GLES30

/**
 * OpenGL ES 3.0 (`#version 300 es`) shader sources and validated compile/link helpers.
 */
internal object Shaders {
    val COLOR_VERTEX_SHADER: String =
        """
        #version 300 es
        precision highp float;

        layout(location = 0) in vec3 aPosition;
        layout(location = 1) in vec4 aColor;

        uniform mat4 uViewProj;
        uniform float uBrightness;
        uniform float uHighlightMix;

        out vec4 vColor;

        void main() {
            gl_Position = uViewProj * vec4(aPosition, 1.0);
            vec3 boosted = mix(aColor.rgb * uBrightness, vec3(1.0), uHighlightMix);
            vColor = vec4(clamp(boosted, 0.0, 1.0), aColor.a);
        }
        """.trimIndent()

    val COLOR_FRAGMENT_SHADER: String =
        """
        #version 300 es
        precision highp float;

        in vec4 vColor;
        out vec4 fragColor;

        void main() {
            fragColor = vColor;
        }
        """.trimIndent()

    val MESH_VERTEX_SHADER: String =
        """
        #version 300 es
        precision highp float;

        layout(location = 0) in vec3 aPosition;
        layout(location = 1) in vec3 aNormal;

        uniform mat4 uModel;
        uniform mat4 uViewProj;
        uniform mat3 uNormalMatrix;

        out vec3 vWorldPos;
        out vec3 vWorldNormal;

        void main() {
            vec4 worldPos = uModel * vec4(aPosition, 1.0);
            vWorldPos = worldPos.xyz;
            vec3 transformedNormal = uNormalMatrix * aNormal;
            float nLen = length(transformedNormal);
            vWorldNormal = nLen > 1e-5 ? (transformedNormal / nLen) : vec3(0.0, 0.0, 1.0);
            gl_Position = uViewProj * worldPos;
        }
        """.trimIndent()

    val MESH_FRAGMENT_SHADER: String =
        """
        #version 300 es
        precision highp float;

        in vec3 vWorldPos;
        in vec3 vWorldNormal;

        uniform vec3 uCameraPos;
        uniform vec3 uBaseColor;
        uniform float uAlpha;
        uniform float uIsSelected;
        uniform float uIsOutOfBounds;
        uniform float uShowOverhangHeatTint;
        uniform float uOverhangThresholdDeg;
        uniform float uOverhangMinZMm;
        uniform vec3 uSelectionAccentColor;
        uniform vec3 uWarningRedColor;
        uniform vec3 uAmbientSkyColor;
        uniform vec3 uAmbientGroundColor;

        out vec4 fragColor;

        void main() {
            float rawLen = length(vWorldNormal);
            vec3 outwardN = rawLen > 1e-5 ? (vWorldNormal / rawLen) : vec3(0.0, 0.0, 1.0);
            vec3 n = gl_FrontFacing ? outwardN : -outwardN;
            vec3 viewDir = normalize(uCameraPos - vWorldPos);

            vec3 albedo = uBaseColor;

            // Overhang heat-tint blends downward-facing surfaces above the build plate into amber/magenta
            float downwardComponent = -outwardN.z;
            float thresholdSin = sin(radians(clamp(uOverhangThresholdDeg, 5.0, 89.0)));
            if (uShowOverhangHeatTint > 0.5 && vWorldPos.z > uOverhangMinZMm && downwardComponent >= thresholdSin) {
                float severity = clamp((downwardComponent - thresholdSin) / max(1.0 - thresholdSin, 0.01), 0.0, 1.0);
                vec3 amberTint = vec3(1.0, 0.65, 0.0);
                vec3 magentaTint = vec3(0.95, 0.14, 0.58);
                vec3 heatColor = mix(amberTint, magentaTint, severity);
                albedo = mix(albedo, heatColor, 0.80);
            }

            // Out-of-bounds warning highlight overrides base color with crisp warning red
            if (uIsOutOfBounds > 0.5) {
                albedo = mix(albedo, uWarningRedColor, 0.72);
            }

            // Key + fill directional lights + hemisphere ambient + Blinn-Phong specular
            vec3 keyDir = normalize(vec3(0.55, -0.45, 0.72));
            vec3 fillDir = normalize(vec3(-0.65, 0.55, 0.35));

            float hemiFactor = n.z * 0.5 + 0.5;
            vec3 ambient = mix(uAmbientGroundColor, uAmbientSkyColor, hemiFactor) * 0.42;

            float keyDiff = max(dot(n, keyDir), 0.0);
            float fillDiff = max(dot(n, fillDir), 0.0);

            vec3 halfVec = normalize(keyDir + viewDir);
            float spec = pow(max(dot(n, halfVec), 0.0), 36.0) * 0.28;

            vec3 lit = albedo * (ambient + keyDiff * 0.72 + fillDiff * 0.30) + vec3(spec);

            // Fresnel rim for selected or out-of-bounds objects
            float fresnel = pow(1.0 - max(dot(n, viewDir), 0.0), 2.5);
            if (uIsSelected > 0.5) {
                vec3 rimTint = uIsOutOfBounds > 0.5 ? uWarningRedColor : uSelectionAccentColor;
                lit = mix(lit, rimTint, 0.14 + fresnel * 0.62);
            } else if (uIsOutOfBounds > 0.5) {
                lit = mix(lit, uWarningRedColor, fresnel * 0.48);
            }

            fragColor = vec4(clamp(lit, 0.0, 1.0), uAlpha);
        }
        """.trimIndent()

    fun compileProgram(
        label: String,
        vertexSource: String,
        fragmentSource: String,
    ): Int {
        val vertexShader = compileShader(label = "$label vertex", type = GLES30.GL_VERTEX_SHADER, source = vertexSource)
        val fragmentShader =
            try {
                compileShader(label = "$label fragment", type = GLES30.GL_FRAGMENT_SHADER, source = fragmentSource)
            } catch (e: IllegalStateException) {
                GLES30.glDeleteShader(vertexShader)
                throw e
            }

        val program = GLES30.glCreateProgram()
        if (program == 0) {
            GLES30.glDeleteShader(vertexShader)
            GLES30.glDeleteShader(fragmentShader)
            error("glCreateProgram returned 0 for $label shader program.")
        }

        GLES30.glAttachShader(program, vertexShader)
        GLES30.glAttachShader(program, fragmentShader)
        GLES30.glLinkProgram(program)

        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)

        if (linkStatus[0] == GLES30.GL_FALSE) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            error("Failed to link $label shader program: $log")
        }
        return program
    }

    private fun compileShader(
        label: String,
        type: Int,
        source: String,
    ): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) {
            error("glCreateShader returned 0 for $label shader.")
        }
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)

        val compileStatus = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compileStatus, 0)
        if (compileStatus[0] == GLES30.GL_FALSE) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            error("Failed to compile $label shader: $log")
        }
        return shader
    }
}

internal class ColorProgram(
    val programId: Int,
) {
    val uViewProjLoc: Int = GLES30.glGetUniformLocation(programId, "uViewProj")
    val uBrightnessLoc: Int = GLES30.glGetUniformLocation(programId, "uBrightness")
    val uHighlightMixLoc: Int = GLES30.glGetUniformLocation(programId, "uHighlightMix")

    fun release() {
        GLES30.glDeleteProgram(programId)
    }

    companion object {
        const val POSITION_LOCATION: Int = 0
        const val COLOR_LOCATION: Int = 1

        fun create(): ColorProgram =
            ColorProgram(
                Shaders.compileProgram(
                    label = "Color",
                    vertexSource = Shaders.COLOR_VERTEX_SHADER,
                    fragmentSource = Shaders.COLOR_FRAGMENT_SHADER,
                ),
            )
    }
}

internal class MeshProgram(
    val programId: Int,
) {
    val uModelLoc: Int = GLES30.glGetUniformLocation(programId, "uModel")
    val uViewProjLoc: Int = GLES30.glGetUniformLocation(programId, "uViewProj")
    val uNormalMatrixLoc: Int = GLES30.glGetUniformLocation(programId, "uNormalMatrix")
    val uCameraPosLoc: Int = GLES30.glGetUniformLocation(programId, "uCameraPos")
    val uBaseColorLoc: Int = GLES30.glGetUniformLocation(programId, "uBaseColor")
    val uAlphaLoc: Int = GLES30.glGetUniformLocation(programId, "uAlpha")
    val uIsSelectedLoc: Int = GLES30.glGetUniformLocation(programId, "uIsSelected")
    val uIsOutOfBoundsLoc: Int = GLES30.glGetUniformLocation(programId, "uIsOutOfBounds")
    val uShowOverhangHeatTintLoc: Int = GLES30.glGetUniformLocation(programId, "uShowOverhangHeatTint")
    val uOverhangThresholdDegLoc: Int = GLES30.glGetUniformLocation(programId, "uOverhangThresholdDeg")
    val uOverhangMinZMmLoc: Int = GLES30.glGetUniformLocation(programId, "uOverhangMinZMm")
    val uSelectionAccentColorLoc: Int = GLES30.glGetUniformLocation(programId, "uSelectionAccentColor")
    val uWarningRedColorLoc: Int = GLES30.glGetUniformLocation(programId, "uWarningRedColor")
    val uAmbientSkyColorLoc: Int = GLES30.glGetUniformLocation(programId, "uAmbientSkyColor")
    val uAmbientGroundColorLoc: Int = GLES30.glGetUniformLocation(programId, "uAmbientGroundColor")

    fun release() {
        GLES30.glDeleteProgram(programId)
    }

    companion object {
        const val POSITION_LOCATION: Int = 0
        const val NORMAL_LOCATION: Int = 1
        const val FLOATS_PER_VERTEX: Int = 6
        const val BYTES_PER_FLOAT: Int = 4
        const val STRIDE_BYTES: Int = FLOATS_PER_VERTEX * BYTES_PER_FLOAT
        const val NORMAL_OFFSET_BYTES: Int = 3 * BYTES_PER_FLOAT

        fun create(): MeshProgram =
            MeshProgram(
                Shaders.compileProgram(
                    label = "MeshPhongOverhang",
                    vertexSource = Shaders.MESH_VERTEX_SHADER,
                    fragmentSource = Shaders.MESH_FRAGMENT_SHADER,
                ),
            )
    }
}
