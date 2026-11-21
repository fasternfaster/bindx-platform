package org.bindx.chat.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewPageToolTest {

    @Test
    fun offeredOnlyForVisionCapableWebApiModelsWithWebAccess() {
        val settings = SpokeToolSettings(
            master = true,
            webAccess = true,
            viewPage = true,
        )
        val visionCenter = PictureAvailability(centerSeesImages = true)
        val textCenter = PictureAvailability(centerSeesImages = false)

        val offeredWebApiVision = SpokeTools.offered(
            settings = settings,
            templateSupportsTools = true,
            pictures = visionCenter,
            localModel = false,
        ).map { it.id }
        assertTrue(SpokeToolId.VIEW_PAGE in offeredWebApiVision)
        assertTrue(SpokeToolId.SCROLL_PAGE in offeredWebApiVision)
        assertTrue(SpokeToolId.CLICK_PAGE in offeredWebApiVision)

        val offeredLocalVision = SpokeTools.offered(
            settings = settings,
            templateSupportsTools = true,
            pictures = visionCenter,
            localModel = true,
        ).map { it.id }
        assertFalse(SpokeToolId.VIEW_PAGE in offeredLocalVision)
        assertFalse(SpokeToolId.SCROLL_PAGE in offeredLocalVision)
        assertFalse(SpokeToolId.CLICK_PAGE in offeredLocalVision)

        val offeredWebApiTextOnly = SpokeTools.offered(
            settings = settings,
            templateSupportsTools = true,
            pictures = textCenter,
            localModel = false,
        ).map { it.id }
        assertFalse(SpokeToolId.VIEW_PAGE in offeredWebApiTextOnly)
        assertFalse(SpokeToolId.SCROLL_PAGE in offeredWebApiTextOnly)
        assertFalse(SpokeToolId.CLICK_PAGE in offeredWebApiTextOnly)

        val offeredWebAccessOff = SpokeTools.offered(
            settings = settings.copy(webAccess = false),
            templateSupportsTools = true,
            pictures = visionCenter,
            localModel = false,
        ).map { it.id }
        assertFalse(SpokeToolId.VIEW_PAGE in offeredWebAccessOff)
        assertFalse(SpokeToolId.SCROLL_PAGE in offeredWebAccessOff)
        assertFalse(SpokeToolId.CLICK_PAGE in offeredWebAccessOff)
    }

    @Test
    fun viewPageLeavesPhoneAndScrollAndClickStayLocal() {
        assertTrue(SpokeTools.leavesPhone("view_page"))
        assertFalse(SpokeTools.leavesPhone("scroll_page"))
        assertFalse(SpokeTools.leavesPhone("click_page"))
        assertEquals(ApprovalPolicy.DYNAMIC_NETWORK, SpokeTools.VIEW_PAGE.approval)
        assertEquals(ApprovalPolicy.AUTO, SpokeTools.SCROLL_PAGE.approval)
        assertEquals(ApprovalPolicy.AUTO, SpokeTools.CLICK_PAGE.approval)
        assertFalse(SpokeTools.CLICK_PAGE.inSettings)
    }

    @Test
    fun runnerDispatchesViewScrollAndClickPageAndFlagsModelImage() {
        val calls = mutableListOf<String>()
        val fakeViewer = object : PageViewer {
            override fun view(url: String, refresh: Boolean, cancelled: () -> Boolean): PageViewResult {
                calls += "view:$url:$refresh"
                return PageViewResult(
                    text = "url: $url\nscroll_y: 0\ncan_scroll_down: true",
                    imageUri = "file:///tmp/page_0.jpg",
                    error = false,
                    finalUrl = url,
                )
            }

            override fun scroll(direction: String, screens: Double, url: String?, cancelled: () -> Boolean): PageViewResult {
                calls += "scroll:$direction:$screens"
                return PageViewResult(
                    text = "url: https://example.com\nscroll_y: 1224\ncan_scroll_down: false",
                    imageUri = "file:///tmp/page_1.jpg",
                    error = false,
                    finalUrl = "https://example.com",
                )
            }

            override fun click(x: Double, y: Double, url: String?, cancelled: () -> Boolean): PageViewResult {
                calls += "click:$x:$y:$url"
                return PageViewResult(
                    text = "url: https://example.com/next\nscroll_y: 0\ncan_scroll_down: false",
                    imageUri = "file:///tmp/page_2.jpg",
                    error = false,
                    finalUrl = "https://example.com/next",
                    debugImageUri = "file:///tmp/page_2_click.jpg",
                )
            }
        }
        val ctx = ToolTurnContext(pageViewer = fakeViewer)

        val viewRun = SpokeToolRunner.run(
            "view_page",
            """{"url":"https://example.com"}""",
            ctx,
        )
        assertFalse(viewRun.error)
        assertEquals("file:///tmp/page_0.jpg", viewRun.imageUri)
        assertTrue(viewRun.attachImageToModel)

        val scrollRun = SpokeToolRunner.run(
            "scroll_page",
            """{"direction":"down","screens":1.5}""",
            ctx,
        )
        assertFalse(scrollRun.error)
        assertEquals("file:///tmp/page_1.jpg", scrollRun.imageUri)
        assertTrue(scrollRun.attachImageToModel)

        val clickRun = SpokeToolRunner.run(
            "click_page",
            """{"x":500,"y":250}""",
            ctx,
        )
        assertFalse(clickRun.error)
        assertEquals("file:///tmp/page_2.jpg", clickRun.imageUri)
        assertEquals("file:///tmp/page_2_click.jpg", clickRun.debugImageUri)
        assertTrue(clickRun.attachImageToModel)

        val missingCoordsRun = SpokeToolRunner.run(
            "click_page",
            """{"x":500}""",
            ctx,
        )
        assertTrue(missingCoordsRun.error)
        assertFalse(missingCoordsRun.attachImageToModel)

        assertEquals(
            listOf(
                "view:https://example.com:false",
                "scroll:down:1.5",
                "click:500.0:250.0:null",
            ),
            calls,
        )
    }

    @Test
    fun normalizedCoordinatesMapToViewportPixels() {
        assertEquals(0, WebViewPageViewer.normalizedToViewportPx(0.0, 900))
        assertEquals(450, WebViewPageViewer.normalizedToViewportPx(500.0, 900))
        assertEquals(899, WebViewPageViewer.normalizedToViewportPx(1000.0, 900))
        assertEquals(0, WebViewPageViewer.normalizedToViewportPx(0.0, 1440))
        assertEquals(720, WebViewPageViewer.normalizedToViewportPx(500.0, 1440))
        assertEquals(1439, WebViewPageViewer.normalizedToViewportPx(1000.0, 1440))
    }
}
