package com.skyd.podaura.ui.component.webview

import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import org.jetbrains.compose.resources.stringResource
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.open_link_in_browser
import podaura.shared.generated.resources.read_screen_preview_image
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.io.path.createTempFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ReaderImageLinkTest {
    @Test
    fun articleImagesPreviewIndependentlyOfTheirWebLinks() {
        val file = createTempFile(suffix = ".png").toFile()
        val thumbnail = createTempFile(suffix = ".png").toFile()
        val imageLoader = ImageLoader.Builder(PlatformContext.INSTANCE).build()
        startKoin { modules(module { single<ImageLoader> { imageLoader } }) }
        try {
            ImageIO.write(BufferedImage(120, 60, BufferedImage.TYPE_INT_RGB), "png", file)
            ImageIO.write(BufferedImage(24, 12, BufferedImage.TYPE_INT_RGB), "png", thumbnail)
            val image = file.toURI().toString()
            val small = thumbnail.toURI().toString()
            val html = """
                <a href="/wrong"></a><a href="../tickets"><span><picture><img src="$image"></picture></span>Tickets<img src="$small"></a>
                <a href="details"><img src="$image/missing"></a>
                <a href="/other"></a><img src="$image"><a href=""><img src="$image"></a>
            """.trimIndent()
            val actions = mutableListOf<String>()
            fun expectOnly(action: String) {
                assertEquals(listOf(action), actions)
                actions.clear()
            }
            val uriHandler = object : UriHandler {
                override fun openUri(uri: String) {
                    actions.add("open $uri")
                }
            }
            runDesktopComposeUiTest(width = 240, height = 800) {
                var openLink = ""
                var preview = ""
                var containerColor = Color.Unspecified
                setContent {
                    containerColor = IconButtonDefaults.filledTonalIconButtonColors().containerColor
                    openLink = stringResource(Res.string.open_link_in_browser)
                    preview = stringResource(Res.string.read_screen_preview_image)
                    CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                        PodAuraWebView(
                            content = html,
                            baseUrl = "https://example.org/show/",
                            onImageClick = { url, _ -> actions.add("preview $url") },
                        )
                    }
                }
                val images = onAllNodesWithContentDescription(preview)
                val badges = onAllNodesWithContentDescription(openLink)
                waitUntil {
                    val nodes = images.fetchSemanticsNodes()
                    nodes.size == 5 && nodes.all { it.size.height > 0 }
                }
                badges.assertCountEquals(3)
                val photo = images[0].fetchSemanticsNode().boundsInRoot
                val badge = badges[0].fetchSemanticsNode()
                val target = badge.touchBoundsInRoot
                assertEquals(photo.topRight, target.topRight)
                assertTrue(target.left >= photo.center.x)
                assertTrue(badge.boundsInRoot.width < target.width)
                val pixels = badges[0].captureToImage().toPixelMap()
                assertEquals(containerColor.toArgb(), pixels[pixels.width / 2, pixels.height / 8].toArgb())
                badges[0].performTouchInput { click() }
                expectOnly("open https://example.org/tickets")
                images[0].performTouchInput {
                    click(Offset(x = target.left - photo.left + 1f, y = target.center.y - photo.top))
                }
                expectOnly("open https://example.org/tickets")
                images[0].performTouchInput { click(centerLeft) }
                expectOnly("preview $image")
                badges[1].performTouchInput { click() }
                expectOnly("open https://example.org/tickets")
                images[1].performTouchInput { click(centerLeft) }
                expectOnly("preview $small")
                onNodeWithText("Tickets", substring = true).performTouchInput {
                    click(Offset(x = 3f, y = centerY))
                }
                expectOnly("open https://example.org/tickets")
                badges[2].performTouchInput { click() }
                expectOnly("open https://example.org/show/details")
                images[3].performTouchInput { click() }
                expectOnly("preview $image")
            }
        } finally {
            stopKoin()
            imageLoader.shutdown()
            file.delete()
            thumbnail.delete()
        }
    }
}
