package com.asterion.nexus;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import com.ailm.android.MainActivity;

/** Saved private navigation address only. Fusion data stays in historical
 * custody; there is no separate writable Fusion administration interface. */
public final class NexusFusionActivity extends Activity {
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        startActivity(new Intent(this,NexusPremiumHomeActivity.class)
            .setAction(MainActivity.ACTION_OPEN_AUTOMATION)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }
}
