package press.frontend.reader

object ReaderLayoutModel:
  enum LayoutMode:
    case Compact
    case Medium
    case Wide

  private final case class PaneWidths(subscriptionPx: Int, listingPx: Int)

  private val minSubscriptionPanePx = 180
  private val maxSubscriptionPanePx = 1600
  private val minListingPanePx = 280
  private val maxListingPanePx = 1600

  val minListingPaneWidth: Int = minListingPanePx
  val maxListingPaneWidth: Int = maxListingPanePx
  private val minPreviewPanePx = 320
  private val compactBreakpointPx = 980
  private val wideBreakpointPx = 1350

  val defaultSubscriptionPanePx: Int = 240
  val defaultListingPanePx: Int = 460

  val minSubscriptionPaneWidth: Int = minSubscriptionPanePx
  val maxSubscriptionPaneWidth: Int = maxSubscriptionPanePx

  def clamp(value: Int, min: Int, max: Int): Int =
    math.max(min, math.min(max, value))

  def layoutModeForWidth(viewportWidth: Int): LayoutMode =
    if viewportWidth >= wideBreakpointPx then LayoutMode.Wide
    else if viewportWidth >= compactBreakpointPx then LayoutMode.Medium
    else LayoutMode.Compact

  def layoutModeNameForWidth(viewportWidth: Int): String =
    layoutModeForWidth(viewportWidth).toString

  private def minPreviewPanePxFor(layoutMode: LayoutMode): Int =
    layoutMode match
      case LayoutMode.Wide => minPreviewPanePx
      case LayoutMode.Medium => 280
      case LayoutMode.Compact => 0

  def minPreviewWidthFor(layoutMode: LayoutMode): Int =
    minPreviewPanePxFor(layoutMode)

  private def computePaneWidths(
      viewportWidth: Int,
      subscriptionPanePx: Int,
      listingPanePx: Int,
      subscriptionCollapsed: Boolean,
      layoutMode: LayoutMode
  ): PaneWidths =
    val compactMode = layoutMode == LayoutMode.Compact
    val effectiveSubscriptionCollapsed = subscriptionCollapsed || compactMode
    val subPx =
      if effectiveSubscriptionCollapsed then 0
      else
        val maxSubscriptionFromViewport =
          math.max(minSubscriptionPanePx, viewportWidth - listingPanePx - minPreviewPanePxFor(layoutMode) - 48)
        clamp(subscriptionPanePx, minSubscriptionPanePx, maxSubscriptionFromViewport)
    val listingPx =
      layoutMode match
        case LayoutMode.Compact => 0
        case LayoutMode.Medium =>
          val available = viewportWidth - subPx - 48
          val preferredFromViewport = (available * 0.45).toInt
          val preferred = math.min(listingPanePx, preferredFromViewport)
          val maxListingFromViewport =
            math.max(minListingPanePx, viewportWidth - subPx - minPreviewPanePxFor(layoutMode) - 48)
          clamp(preferred, minListingPanePx, maxListingFromViewport)
        case LayoutMode.Wide =>
          val maxListingFromViewport =
            math.max(minListingPanePx, viewportWidth - subPx - minPreviewPanePxFor(layoutMode) - 48)
          clamp(listingPanePx, minListingPanePx, maxListingFromViewport)
    PaneWidths(subPx, listingPx)

  def effectivePaneWidthsFor(
      viewportWidth: Int,
      subscriptionPanePx: Int,
      listingPanePx: Int,
      subscriptionCollapsed: Boolean
  ): (Int, Int) =
    val mode = layoutModeForWidth(viewportWidth)
    val widths = computePaneWidths(viewportWidth, subscriptionPanePx, listingPanePx, subscriptionCollapsed, mode)
    (widths.subscriptionPx, widths.listingPx)
