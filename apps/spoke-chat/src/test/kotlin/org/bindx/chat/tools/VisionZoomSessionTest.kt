package org.bindx.chat.tools

import org.bindx.chat.ui.components.SettingsSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionZoomSessionTest {
    private fun session4k(
        origW: Int = 4000,
        origH: Int = 3000,
        sentW: Int = 816,
        sentH: Int = 624,
        onCrop: (PixelRect, String) -> CroppedView = { rect, label ->
            CroppedView(
                uri = "file:///cache/$label.jpg",
                sentWidth = minOf(rect.width, 816),
                sentHeight = minOf(rect.height, 624),
            )
        },
    ): Pair<VisionZoomSession, MutableList<Pair<PixelRect, String>>> {
        val crops = mutableListOf<Pair<PixelRect, String>>()
        val session = VisionZoomSession(
            sources = listOf(
                SourceImageInfo(
                    id = "image_1",
                    uri = "file:///orig/photo.jpg",
                    origWidth = origW,
                    origHeight = origH,
                    sentWidth = sentW,
                    sentHeight = sentH,
                ),
            ),
            cropper = { _, rect, label ->
                crops += rect to label
                onCrop(rect, label)
            },
        )
        return session to crops
    }

    @Test
    fun `overview hint only emitted when image is downscaled below 95 percent`() {
        val (downscaled, _) = session4k(origW = 4000, origH = 3000, sentW = 816, sentH = 624)
        assertTrue(downscaled.hasDownscaledImages())
        val hint = downscaled.overviewHint()
        assertTrue(hint.contains("image_1: 4000x3000 shown at 20% scale"))
        assertTrue(hint.contains("zoom_image"))

        val (native, _) = session4k(origW = 800, origH = 600, sentW = 800, sentH = 600)
        assertFalse(native.hasDownscaledImages())
        assertEquals("", native.overviewHint())
    }

    @Test
    fun `zoom_image applies padding and maps multi-region boxes to native pixels`() {
        val (session, crops) = session4k { rect, label ->
            CroppedView("file:///cache/$label.jpg", sentWidth = rect.width, sentHeight = rect.height)
        }
        val run = session.zoom(
            """
            {
              "source": "image_1",
              "regions": [
                {"left": 400, "top": 400, "right": 600, "bottom": 600},
                {"left": 800, "top": 800, "right": 1000, "bottom": 1000}
              ]
            }
            """.trimIndent(),
        )
        assertFalse(run.error)
        assertTrue(run.attachImageToModel)
        assertEquals(listOf("file:///cache/view_1.jpg", "file:///cache/view_2.jpg"), run.effectiveImageUris())
        assertTrue(session.hasZoomedViews())

        // Box 1: width=200 -> 10% pad = 20 -> [380, 380, 620, 620] of 4000x3000 = (1520, 1140, 2480, 1860)
        assertEquals(PixelRect(1520, 1140, 2480, 1860), crops[0].first)
        // Box 2: width=200 -> pad 20 -> clamped [780, 780, 1000, 1000] = (3120, 2340, 4000, 3000)
        assertEquals(PixelRect(3120, 2340, 4000, 3000), crops[1].first)
        assertTrue(run.text.contains("100% native resolution"))
        assertFalse(run.text.contains("zoom further"))
    }

    @Test
    fun `recursive zoom composes view_1 coordinates and stops hinting at 100 percent`() {
        val (session, crops) = session4k(
            origW = 6000,
            origH = 4000,
            sentW = 816,
            sentH = 544,
        ) { rect, label ->
            // Simulate model input cap of 1000px wide: first zoom (3000px wide) is ~33%, second (750px wide) is 100%
            val sentW = minOf(rect.width, 1000)
            val sentH = ((rect.height.toDouble() / rect.width) * sentW).toInt().coerceAtLeast(1)
            CroppedView("file:///cache/$label.jpg", sentWidth = sentW, sentHeight = sentH)
        }

        val r1 = session.zoom("""{"source":"image_1","regions":[{"left":250,"top":250,"right":750,"bottom":750}]}""")
        assertFalse(r1.error)
        assertTrue(r1.text.contains("still downscaled — call zoom_image on view_1"))

        val r2 = session.zoom("""{"source":"view_1","regions":[{"left":0,"top":0,"right":200,"bottom":200}]}""")
        assertFalse(r2.error)
        assertTrue(r2.text.contains("100% native resolution"))
        assertFalse(r2.text.contains("zoom further"))
        assertEquals(2, crops.size)
        assertTrue(crops[1].first.left >= crops[0].first.left)
        assertTrue(crops[1].first.right <= crops[0].first.right)

        // Zooming into view_2 (already 100%) is rejected
        val r3 = session.zoom("""{"source":"view_2","regions":[{"left":0,"top":0,"right":500,"bottom":500}]}""")
        assertTrue(r3.error)
        assertTrue(r3.text.contains("100% native resolution"))
    }

    @Test
    fun `zoom_image guardrails reject full-frame and invalid boxes`() {
        val (session, _) = session4k()
        assertTrue(session.zoom("""{"regions":[{"left":0,"top":0,"right":980,"bottom":980}]}""").error)
        assertTrue(session.zoom("""{"regions":[{"left":50,"top":50,"right":890,"bottom":890}]}""").error)
        assertTrue(session.zoom("""{"regions":[{"left":500,"top":100,"right":400,"bottom":200}]}""").error)
        assertTrue(
            session.zoom(
                """{"regions":[
                    {"left":0,"top":0,"right":100,"bottom":100},
                    {"left":100,"top":0,"right":200,"bottom":100},
                    {"left":200,"top":0,"right":300,"bottom":100},
                    {"left":300,"top":0,"right":400,"bottom":100},
                    {"left":400,"top":0,"right":500,"bottom":100}
                ]}""",
            ).error,
        )
    }

    @Test
    fun `pan_image supports all 8 directions with 75 percent step and edge clamping`() {
        val (session, crops) = session4k(origW = 4000, origH = 4000, sentW = 800, sentH = 800) { rect, label ->
            CroppedView("file:///cache/$label.jpg", rect.width, rect.height)
        }
        // Center box: [450, 450, 550, 550] -> padded +/-20 -> [430, 430, 570, 570] = 560x560px at (1720, 1720, 2280, 2280)
        val z = session.zoom("""{"source":"image_1","regions":[{"left":450,"top":450,"right":550,"bottom":550}]}""")
        assertFalse(z.error)
        val start = crops[0].first
        val step = (start.width * 0.75).toInt()

        val directions = listOf(
            "up" to (0 to -step),
            "down" to (0 to step),
            "left" to (-step to 0),
            "right" to (step to 0),
            "up_left" to (-step to -step),
            "up_right" to (step to -step),
            "down_left" to (-step to step),
            "down_right" to (step to step),
        )
        for ((dir, delta) in directions) {
            val pan = session.pan("""{"source":"view_1","direction":"$dir"}""")
            assertFalse("Expected pan $dir to succeed: ${pan.text}", pan.error)
            val rect = crops.last().first
            assertEquals(start.left + delta.first, rect.left)
            assertEquals(start.top + delta.second, rect.top)
            assertEquals(start.width, rect.width)
            assertEquals(start.height, rect.height)
        }

        // Panning to top-left corner and trying up_left again fails
        val corner = session.zoom("""{"source":"image_1","regions":[{"left":0,"top":0,"right":100,"bottom":100}]}""")
        assertFalse(corner.error)
        val edgeErr = session.pan("""{"direction":"up_left"}""")
        assertTrue(edgeErr.error)
        assertTrue(edgeErr.text.contains("Already at the up_left edge"))
    }

    @Test
    fun `SpokeTools gates zoom_image and pan_image dynamically and groups Vision section`() {
        val settings = SpokeToolSettings(master = true, zoomImage = true)
        val round0 = SpokeTools.offered(
            settings = settings,
            templateSupportsTools = true,
            pictures = PictureAvailability(centerSeesImages = true, hasDownscaledImage = true, hasZoomedView = false),
        ).map { it.functionName }
        assertTrue("zoom_image" in round0)
        assertFalse("pan_image" in round0)

        val round1 = SpokeTools.offered(
            settings = settings,
            templateSupportsTools = true,
            pictures = PictureAvailability(centerSeesImages = true, hasDownscaledImage = true, hasZoomedView = true),
        ).map { it.functionName }
        assertTrue("zoom_image" in round1)
        assertTrue("pan_image" in round1)

        val visionIds = SettingsSearch.visionTools().map { it.id }.toSet()
        assertEquals(
            setOf(
                SpokeToolId.ZOOM_IMAGE,
                SpokeToolId.ZOOM_POINT,
                SpokeToolId.ZOOM_TILE,
                SpokeToolId.ASK_PICTURE,
                SpokeToolId.GENERATE_IMAGE,
            ),
            visionIds,
        )

        val pointOnly = SpokeTools.offered(
            settings = SpokeToolSettings(master = true, zoomImage = false, zoomPoint = true),
            templateSupportsTools = true,
            pictures = PictureAvailability(centerSeesImages = true, hasDownscaledImage = true, hasZoomedView = true),
        ).map { it.functionName }
        assertFalse("zoom_image" in pointOnly)
        assertTrue("zoom_point" in pointOnly)
        assertTrue("pan_image" in pointOnly)
    }

    @Test
    fun `zoom_point crops 100 percent native window centered at x y with edge clamping and optional zoom`() {
        val (session, crops) = session4k(origW = 4000, origH = 3000, sentW = 800, sentH = 600) { rect, label ->
            CroppedView("file:///cache/$label.jpg", sentWidth = minOf(rect.width, 800), sentHeight = minOf(rect.height, 600))
        }
        val hint = session.overviewHint(hasZoomBox = false, hasZoomPoint = true)
        assertTrue(hint.contains("zoom_point"))
        assertFalse(hint.contains("zoom_image"))

        // Multi-point: center (500,500) + near-corner (980,980) -> both 800x600 native windows
        val r1 = session.zoomPoint("""{"source":"image_1","points":[{"x":500,"y":500},{"x":980,"y":980}]}""")
        assertFalse(r1.error)
        assertTrue(r1.attachImageToModel)
        assertEquals(PixelRect(1600, 1200, 2400, 1800), crops[0].first)
        assertEquals(PixelRect(3200, 2400, 4000, 3000), crops[1].first)
        assertTrue(r1.text.contains("100% native resolution"))

        // Explicit zoom=2.0 on 4000x3000 -> 2000x1500 window centered at (500,500) = (1000,750,3000,2250)
        val r2 = session.zoomPoint("""{"source":"image_1","x":500,"y":500,"zoom":2.0}""")
        assertFalse(r2.error)
        assertEquals(PixelRect(1000, 750, 3000, 2250), crops[2].first)
        assertTrue(r2.text.contains("40% scale"))

        // Pan works from a zoomPoint view
        val pan = session.pan("""{"source":"view_1","direction":"left"}""")
        assertFalse(pan.error)
        assertEquals(PixelRect(1000, 1200, 1800, 1800), crops[3].first)
    }

    @Test
    fun `zoom_tile crops named grid cells with overlap padding and supports recursive tile zoom`() {
        val (session, crops) = session4k(origW = 3000, origH = 3000, sentW = 600, sentH = 600) { rect, label ->
            CroppedView("file:///cache/$label.jpg", sentWidth = minOf(rect.width, 600), sentHeight = minOf(rect.height, 600))
        }
        val hint = session.overviewHint(hasZoomBox = false, hasZoomPoint = false, hasZoomTile = true)
        assertTrue(hint.contains("zoom_tile"))
        assertFalse(hint.contains("zoom_image"))

        // 3x3 center + bot-right alias
        val r1 = session.zoomTile("""{"source":"image_1","grid":"3x3","cells":["center","bot-right"]}""")
        assertFalse(r1.error)
        assertTrue(r1.attachImageToModel)
        // center cell [333..667] with 10% pad (~33) -> [300..700] of 3000 = 900..2100
        assertEquals(PixelRect(900, 900, 2100, 2100), crops[0].first)
        // bottom_right cell [667..1000] with 10% pad (~33) -> [634..1000] of 3000 = 1902..3000
        assertEquals(PixelRect(1902, 1902, 3000, 3000), crops[1].first)

        // 3x1 bottom strip on view_1 (recursive)
        val r2 = session.zoomTile("""{"source":"view_1","grid":"3x1","cell":"bottom"}""")
        assertFalse(r2.error)
        assertTrue(crops[2].first.top >= crops[0].first.top)
        assertEquals(crops[0].first.bottom, crops[2].first.bottom)

        // Pan works from a zoomTile view
        val pan = session.pan("""{"source":"view_1","direction":"up"}""")
        assertFalse(pan.error)
        assertEquals(0, crops[3].first.top)
    }
}
