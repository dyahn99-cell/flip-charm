package com.dyahn.flipcover;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;

/**
 * Ultra-lightweight transparent trigger activity mapped to Samsung Power Button Double-Press
 * (Muse Charm style!) so double-clicking Power opens FlipCharm's AI Vision Camera on the cover screen.
 */
public class VisionTriggerActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        if (!CoverOverlayService.isVisionOpenStatic()) {
            VoiceSessionService.start(this, true);
        }
        CoverOverlayService.toggleVisionCameraFromTrigger();
        finish();
        overridePendingTransition(0, 0);
    }
}
