package com.esp32.mirror.viewport

class SmartViewportController {
    companion object {
        private const val INITIAL_VERSION = 0x40000000
        private const val MIN_OUTPUT_WIDTH = 24
    }

    private val lock = Any()
    private var version = INITIAL_VERSION
    private var layout = ViewportLayout().sanitized()

    fun snapshot(): ViewportLayoutSnapshot = synchronized(lock) {
        ViewportLayoutSnapshot(version, layout)
    }

    fun setLayout(newLayout: ViewportLayout): ViewportLayoutSnapshot = synchronized(lock) {
        layout = newLayout.sanitized()
        version = nextVersion()
        ViewportLayoutSnapshot(version, layout)
    }

    fun panByLcdPixels(dx: Float, dy: Float): ViewportLayoutSnapshot =
        synchronized(lock) {
            val dxNorm = dx / ViewportGeometry.OUTPUT_SIZE
            val dyNorm = dy / ViewportGeometry.OUTPUT_SIZE
            layout = when (layout.mode) {
                ViewportMode.SINGLE -> layout.copy(
                    singleRegion = ViewportGeometry.moveRegion(
                        layout.singleRegion,
                        -dxNorm,
                        -dyNorm
                    )
                )
                ViewportMode.SPLIT_HORIZONTAL -> layout.copy(
                    topRegion = ViewportGeometry.moveRegion(
                        layout.topRegion,
                        -dxNorm,
                        -dyNorm * 2f
                    ),
                    bottomRegion = ViewportGeometry.moveRegion(
                        layout.bottomRegion,
                        -dxNorm,
                        -dyNorm * 2f
                    )
                )
                ViewportMode.LEGACY -> layout
            }
            version = nextVersion()
            ViewportLayoutSnapshot(version, layout)
        }

    fun zoomBy(ratio: Float): ViewportLayoutSnapshot = synchronized(lock) {
        if (ratio.isFinite() && ratio > 0f) {
            layout = when (layout.mode) {
                ViewportMode.SINGLE -> layout.copy(
                    singleRegion = scaleNormalized(layout.singleRegion, ratio)
                )
                ViewportMode.SPLIT_HORIZONTAL -> layout.copy(
                    topRegion = scaleNormalized(layout.topRegion, ratio),
                    bottomRegion = scaleNormalized(layout.bottomRegion, ratio)
                )
                ViewportMode.LEGACY -> layout
            }
            version = nextVersion()
        }
        ViewportLayoutSnapshot(version, layout)
    }

    fun reset(): ViewportLayoutSnapshot = synchronized(lock) {
        layout = when (layout.mode) {
            ViewportMode.SINGLE -> layout.copy(
                singleRegion = ViewportRegion.singleDefault()
            )
            ViewportMode.SPLIT_HORIZONTAL -> layout.copy(
                topRegion = ViewportRegion.topDefault(),
                bottomRegion = ViewportRegion.bottomDefault()
            )
            ViewportMode.LEGACY -> layout
        }
        version = nextVersion()
        ViewportLayoutSnapshot(version, layout)
    }

    private fun scaleNormalized(region: ViewportRegion, ratio: Float): ViewportRegion {
        val width = (region.normalizedWidth * ratio).coerceIn(0.02f, 1f)
        val height = (region.normalizedHeight * ratio).coerceIn(0.02f, 1f)
        return region.copy(
            normalizedWidth = width.coerceAtLeast(MIN_OUTPUT_WIDTH / 240f),
            normalizedHeight = height.coerceAtLeast(MIN_OUTPUT_WIDTH / 240f)
        ).normalized()
    }

    private fun nextVersion(): Int {
        version++
        if (version == Int.MAX_VALUE) version = INITIAL_VERSION + 1
        return version
    }
}
