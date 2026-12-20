package com.lensmeasure.app.ar

import android.opengl.GLES20
import com.lensmeasure.app.math.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lightweight OpenGL ES 2.0 renderer for 3D measurement lines, anchor points, and translucent fills.
 */
class LineAndPointRenderer {

    private var program = 0
    private var mvpUniform = 0
    private var colorUniform = 0
    private var pointSizeUniform = 0
    private var isPointUniform = 0
    private var positionAttrib = 0

    fun createOnGlThread() {
        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        program = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vShader)
            GLES20.glAttachShader(it, fShader)
            GLES20.glLinkProgram(it)
        }
        mvpUniform = GLES20.glGetUniformLocation(program, "u_MvpMatrix")
        colorUniform = GLES20.glGetUniformLocation(program, "u_Color")
        pointSizeUniform = GLES20.glGetUniformLocation(program, "u_PointSize")
        isPointUniform = GLES20.glGetUniformLocation(program, "u_IsPoint")
        positionAttrib = GLES20.glGetAttribLocation(program, "a_Position")
    }

    fun drawLines(vpMatrix: FloatArray, segments: List<Pair<Vec3, Vec3>>, colorRgba: FloatArray, lineWidth: Float = 8f) {
        if (segments.isEmpty()) return
        val coords = FloatArray(segments.size * 6)
        var idx = 0
        for ((a, b) in segments) {
            coords[idx++] = a.x; coords[idx++] = a.y; coords[idx++] = a.z
            coords[idx++] = b.x; coords[idx++] = b.y; coords[idx++] = b.z
        }
        drawVertices(vpMatrix, coords, GLES20.GL_LINES, colorRgba, lineWidth, 1f, isPoint = false)
    }

    fun drawPoints(vpMatrix: FloatArray, points: List<Vec3>, colorRgba: FloatArray, pointSizePx: Float = 26f) {
        if (points.isEmpty()) return
        val coords = FloatArray(points.size * 3)
        var idx = 0
        for (p in points) {
            coords[idx++] = p.x; coords[idx++] = p.y; coords[idx++] = p.z
        }
        drawVertices(vpMatrix, coords, GLES20.GL_POINTS, colorRgba, 1f, pointSizePx, isPoint = true)
    }

    fun drawPolygonFill(vpMatrix: FloatArray, vertices: List<Vec3>, colorRgba: FloatArray) {
        if (vertices.size < 3) return
        val coords = FloatArray(vertices.size * 3)
        var idx = 0
        for (p in vertices) {
            coords[idx++] = p.x; coords[idx++] = p.y; coords[idx++] = p.z
        }
        drawVertices(vpMatrix, coords, GLES20.GL_TRIANGLE_FAN, colorRgba, 1f, 1f, isPoint = false)
    }

    private fun drawVertices(
        vpMatrix: FloatArray,
        coords: FloatArray,
        mode: Int,
        colorRgba: FloatArray,
        lineWidth: Float,
        pointSize: Float,
        isPoint: Boolean
    ) {
        val buffer = ByteBuffer.allocateDirect(coords.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(coords)
                position(0)
            }

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(mvpUniform, 1, false, vpMatrix, 0)
        GLES20.glUniform4fv(colorUniform, 1, colorRgba, 0)
        GLES20.glUniform1f(pointSizeUniform, pointSize)
        GLES20.glUniform1i(isPointUniform, if (isPoint) 1 else 0)
        GLES20.glLineWidth(lineWidth)

        GLES20.glEnableVertexAttribArray(positionAttrib)
        GLES20.glVertexAttribPointer(positionAttrib, 3, GLES20.GL_FLOAT, false, 0, buffer)

        GLES20.glDrawArrays(mode, 0, coords.size / 3)

        GLES20.glDisableVertexAttribArray(positionAttrib)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        return shader
    }

    companion object {
        private const val VERTEX_SHADER = """
            uniform mat4 u_MvpMatrix;
            uniform float u_PointSize;
            attribute vec3 a_Position;
            void main() {
                gl_Position = u_MvpMatrix * vec4(a_Position, 1.0);
                gl_PointSize = u_PointSize;
            }
        """

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec4 u_Color;
            uniform int u_IsPoint;
            void main() {
                if (u_IsPoint == 1) {
                    vec2 c = gl_PointCoord - vec2(0.5);
                    float r = length(c);
                    if (r > 0.5) discard;
                    float alpha = smoothstep(0.5, 0.35, r);
                    gl_FragColor = vec4(u_Color.rgb, u_Color.a * alpha);
                } else {
                    gl_FragColor = u_Color;
                }
            }
        """
    }
}
