package org.bindx.runtime.engine

import java.nio.ByteBuffer

/**
 * One image of a vision turn, as the worker maps it from its Lane 3 region.
 * [pixels] holds RGBA_8888 bytes, or JPEG/PNG bytes when the client sent compressed data.
 * A turn carries these in the order the user attached them.
 */
class VisionImage(
    val pixels: ByteBuffer,
    val width: Int,
    val height: Int,
)
