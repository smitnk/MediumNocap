package com.smitnk.easymocap.render

import android.opengl.GLES30

/**
 * OpenGL ES 3.0 (`#version 300 es`) shader program wrapper and GLSL compiler helper.
 *
 * Provides:
 * - [createLitMeshProgram]: Two-sided Phong/Lambert lit shader for `SkelModel` & SMPL body meshes.
 * - [createUnlitColorProgram]: Per-vertex colored line/point shader for the floor grid,
 *   camera frustums, and 3D Stick Figure lines, head ring, and joint markers.
 */
class ShaderProgram(val programId: Int) {

    fun use() {
        GLES30.glUseProgram(programId)
    }

    fun uniformLocation(name: String): Int = GLES30.glGetUniformLocation(programId, name)

    fun release() {
        if (programId != 0) {
            GLES30.glDeleteProgram(programId)
        }
    }

    companion object {
        const val LIT_MESH_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;

uniform mat4 uMvp;
uniform int uUseVertexColor;
uniform vec3 uBaseColor;

out vec3 vWorldPos;
out vec3 vNormal;
out vec3 vColor;

void main() {
    gl_Position = uMvp * vec4(aPosition, 1.0);
    vWorldPos = aPosition;
    vNormal = aNormal;
    vColor = (uUseVertexColor != 0) ? aColor : uBaseColor;
}
"""

        const val LIT_MESH_FRAGMENT_SHADER = """#version 300 es
precision mediump float;

in vec3 vWorldPos;
in vec3 vNormal;
in vec3 vColor;

uniform vec3 uLightDir;
uniform vec3 uCameraPos;
uniform float uAlpha;

out vec4 fragColor;

void main() {
    vec3 n = normalize(vNormal);
    if (!gl_FrontFacing) {
        n = -n;
    }

    vec3 keyDir = normalize(uLightDir);
    vec3 fillDir = normalize(vec3(-0.6, 0.4, -0.5));
    vec3 viewDir = normalize(uCameraPos - vWorldPos);

    float diffKey = max(dot(n, keyDir), 0.0);
    float diffFill = max(dot(n, fillDir), 0.0);

    vec3 halfVec = normalize(keyDir + viewDir);
    float spec = pow(max(dot(n, halfVec), 0.0), 32.0);

    float hemi = 0.24 + 0.10 * (n.y * 0.5 + 0.5);
    vec3 lit = vColor * (hemi + 0.68 * diffKey + 0.22 * diffFill) + vec3(0.22) * spec;
    fragColor = vec4(clamp(lit, 0.0, 1.0), uAlpha);
}
"""

        const val UNLIT_COLOR_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPosition;
layout(location = 1) in vec3 aColor;

uniform mat4 uMvp;
uniform float uPointSize;

out vec3 vColor;

void main() {
    gl_Position = uMvp * vec4(aPosition, 1.0);
    gl_PointSize = uPointSize;
    vColor = aColor;
}
"""

        const val UNLIT_COLOR_FRAGMENT_SHADER = """#version 300 es
precision mediump float;

in vec3 vColor;

uniform int uRoundPoints;
uniform float uAlpha;

out vec4 fragColor;

void main() {
    float alpha = uAlpha;
    if (uRoundPoints != 0) {
        vec2 coord = gl_PointCoord - vec2(0.5);
        float r2 = dot(coord, coord);
        if (r2 > 0.25) {
            discard;
        }
        alpha *= smoothstep(0.25, 0.18, r2);
    }
    fragColor = vec4(vColor, alpha);
}
"""

        /** Compiles and links the lit Phong/Lambert mesh shader program. */
        fun createLitMeshProgram(): ShaderProgram =
            compile(LIT_MESH_VERTEX_SHADER, LIT_MESH_FRAGMENT_SHADER)

        /** Compiles and links the unlit per-vertex colored line/point shader program. */
        fun createUnlitColorProgram(): ShaderProgram =
            compile(UNLIT_COLOR_VERTEX_SHADER, UNLIT_COLOR_FRAGMENT_SHADER)

        /** Compiles vertex and fragment GLSL shaders and links them into a [ShaderProgram]. */
        fun compile(vertexSource: String, fragmentSource: String): ShaderProgram {
            val vertexShader = compileStage(GLES30.GL_VERTEX_SHADER, vertexSource)
            val fragmentShader = try {
                compileStage(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
            } catch (t: Throwable) {
                GLES30.glDeleteShader(vertexShader)
                throw t
            }

            val programId = GLES30.glCreateProgram()
            if (programId == 0) {
                GLES30.glDeleteShader(vertexShader)
                GLES30.glDeleteShader(fragmentShader)
                throw IllegalStateException("Failed to create OpenGL ES program object")
            }

            GLES30.glAttachShader(programId, vertexShader)
            GLES30.glAttachShader(programId, fragmentShader)
            GLES30.glLinkProgram(programId)

            val linkStatus = IntArray(1)
            GLES30.glGetProgramiv(programId, GLES30.GL_LINK_STATUS, linkStatus, 0)

            GLES30.glDeleteShader(vertexShader)
            GLES30.glDeleteShader(fragmentShader)

            if (linkStatus[0] == 0) {
                val log = GLES30.glGetProgramInfoLog(programId)
                GLES30.glDeleteProgram(programId)
                throw IllegalStateException("OpenGL ES program link failed: $log")
            }
            return ShaderProgram(programId)
        }

        private fun compileStage(type: Int, source: String): Int {
            val shaderId = GLES30.glCreateShader(type)
            if (shaderId == 0) {
                throw IllegalStateException("Failed to create OpenGL ES shader (type=$type)")
            }
            GLES30.glShaderSource(shaderId, source)
            GLES30.glCompileShader(shaderId)

            val status = IntArray(1)
            GLES30.glGetShaderiv(shaderId, GLES30.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES30.glGetShaderInfoLog(shaderId)
                GLES30.glDeleteShader(shaderId)
                throw IllegalStateException("OpenGL ES shader compile failed (type=$type): $log")
            }
            return shaderId
        }
    }
}
