package com.asterion.nexus;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

/** Compatibility target only. The single player owns queue restoration,
 * track selection, checkpoints and progress for old as well as new opens. */
public final class NexusPlaybackActivity extends Activity {
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        try {
            Intent source=getIntent();
            Uri selected=source==null?null:source.getData();
            if(selected==null||!("content".equals(selected.getScheme())||"file".equals(selected.getScheme())))
                throw new IllegalArgumentException();
            Intent target=new Intent(this,NexusRounderPlaybackActivity.class)
                .setDataAndType(selected,source.getType())
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            // Explicit, unexported same-app component. Do not forward a
            // selector, external destination, launch flags or write grants.
            if(source.getExtras()!=null)target.putExtras(source.getExtras());
            startActivity(target);
        } catch(RuntimeException unavailable) {
            Toast.makeText(this,"This original could not be opened. Reopen it in Library.",Toast.LENGTH_LONG).show();
        } finally {
            finish();
        }
    }
}
