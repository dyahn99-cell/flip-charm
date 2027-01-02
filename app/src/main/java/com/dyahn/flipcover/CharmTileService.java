package com.dyahn.flipcover;

import androidx.annotation.NonNull;
import androidx.wear.protolayout.ActionBuilders;
import androidx.wear.protolayout.ColorBuilders;
import androidx.wear.protolayout.DimensionBuilders;
import androidx.wear.protolayout.LayoutElementBuilders;
import androidx.wear.protolayout.ModifiersBuilders;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.protolayout.TimelineBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

/**
 * Phase 3: Wear OS 1-Swipe Quick Action Tile.
 * Swipe once from the WatchFace for instant 1-tap triggers:
 *   1. 맥북 작업 시키기 (MacBook Antigravity remote command)
 *   2. 아이디어 즉시 메모 (Structured capture -> Mac Markdown)
 *   3. 최근 맥북 결과 (Glanceable latest Mac result + tap to check)
 */
public class CharmTileService extends TileService {
    private static final String RESOURCES_VERSION = "1";

    @NonNull
    @Override
    protected ListenableFuture<TileBuilders.Tile> onTileRequest(@NonNull RequestBuilders.TileRequest requestParams) {
        // Trigger non-blocking refresh of Active Memory / latest Mac result
        CharmMacBridge.refreshActiveMemoryAsync(this);

        String latest = WidgetStore.getLastMacResult(this);
        String latestLabel = (latest != null && !latest.isEmpty())
                ? (latest.length() > 18 ? latest.substring(0, 18) + "…" : latest)
                : "최근 맥북 결과 확인";

        LayoutElementBuilders.Column root = new LayoutElementBuilders.Column.Builder()
                .setWidth(DimensionBuilders.expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .addContent(
                        new LayoutElementBuilders.Text.Builder()
                                .setText("✦ FlipCharm")
                                .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                        .setSize(DimensionBuilders.sp(13f))
                                        .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                        .setColor(ColorBuilders.argb(0xFFA8DCD0))
                                        .build())
                                .build()
                )
                .addContent(spacer(10f))
                .addContent(buildActionPill("🖥  맥북 작업 시키기", 0xFF19232B, 0xFFF5F2EC, WatchCharmActivity.MODE_MAC_TASK))
                .addContent(spacer(7f))
                .addContent(buildActionPill("📝  아이디어 즉시 메모", 0xFF19232B, 0xFFA8DCD0, WatchCharmActivity.MODE_QUICK_CAPTURE))
                .addContent(spacer(7f))
                .addContent(buildActionPill("⚡  " + latestLabel, 0xFF11181E, 0xFFD0CCC4, WatchCharmActivity.MODE_LATEST_RESULT))
                .build();

        LayoutElementBuilders.Box container = new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand())
                .setHeight(DimensionBuilders.expand())
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setBackground(new ModifiersBuilders.Background.Builder()
                                .setColor(ColorBuilders.argb(0xFF000000))
                                .build())
                        .setPadding(new ModifiersBuilders.Padding.Builder()
                                .setStart(DimensionBuilders.dp(18f))
                                .setEnd(DimensionBuilders.dp(18f))
                                .build())
                        .build())
                .addContent(root)
                .build();

        TimelineBuilders.Timeline timeline = new TimelineBuilders.Timeline.Builder()
                .addTimelineEntry(new TimelineBuilders.TimelineEntry.Builder()
                        .setLayout(new LayoutElementBuilders.Layout.Builder()
                                .setRoot(container)
                                .build())
                        .build())
                .build();

        return Futures.immediateFuture(new TileBuilders.Tile.Builder()
                .setResourcesVersion(RESOURCES_VERSION)
                .setFreshnessIntervalMillis(120_000L)
                .setTileTimeline(timeline)
                .build());
    }

    @NonNull
    @Override
    protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(
            @NonNull RequestBuilders.ResourcesRequest requestParams) {
        return Futures.immediateFuture(new ResourceBuilders.Resources.Builder()
                .setVersion(RESOURCES_VERSION)
                .build());
    }

    private LayoutElementBuilders.LayoutElement buildActionPill(
            String label, int bgArgb, int textArgb, String mode) {
        ActionBuilders.AndroidActivity activity = new ActionBuilders.AndroidActivity.Builder()
                .setPackageName(getPackageName())
                .setClassName(WatchCharmActivity.class.getName())
                .addKeyToExtraMapping(
                        WatchCharmActivity.EXTRA_LAUNCH_MODE,
                        new ActionBuilders.AndroidStringExtra.Builder().setValue(mode).build())
                .build();

        ActionBuilders.LaunchAction launch = new ActionBuilders.LaunchAction.Builder()
                .setAndroidActivity(activity)
                .build();

        return new LayoutElementBuilders.Box.Builder()
                .setWidth(DimensionBuilders.expand())
                .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setClickable(new ModifiersBuilders.Clickable.Builder()
                                .setId("tile_" + mode)
                                .setOnClick(launch)
                                .build())
                        .setBackground(new ModifiersBuilders.Background.Builder()
                                .setColor(ColorBuilders.argb(bgArgb))
                                .setCorner(new ModifiersBuilders.Corner.Builder()
                                        .setRadius(DimensionBuilders.dp(20f))
                                        .build())
                                .build())
                        .setPadding(new ModifiersBuilders.Padding.Builder()
                                .setTop(DimensionBuilders.dp(10f))
                                .setBottom(DimensionBuilders.dp(10f))
                                .setStart(DimensionBuilders.dp(14f))
                                .setEnd(DimensionBuilders.dp(14f))
                                .build())
                        .build())
                .addContent(new LayoutElementBuilders.Text.Builder()
                        .setText(label)
                        .setMaxLines(1)
                        .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE_END)
                        .setFontStyle(new LayoutElementBuilders.FontStyle.Builder()
                                .setSize(DimensionBuilders.sp(13f))
                                .setWeight(LayoutElementBuilders.FONT_WEIGHT_MEDIUM)
                                .setColor(ColorBuilders.argb(textArgb))
                                .build())
                        .build())
                .build();
    }

    private LayoutElementBuilders.Spacer spacer(float dp) {
        return new LayoutElementBuilders.Spacer.Builder()
                .setHeight(DimensionBuilders.dp(dp))
                .build();
    }
}
