package local.q13w.control;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.util.Log;

// translucent trampoline requesting media projection (silent when PROJECT_MEDIA=allow)
public class ProjectionActivity extends Activity {
    private static final String TAG = "Q13WControlProj";
    private static final int REQ_CODE = 1001;
    private boolean delivered;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        overridePendingTransition(0, 0);
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            Log.e(TAG, "MediaProjectionManager unavailable");
            finish();
            overridePendingTransition(0, 0);
            return;
        }
        try {
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CODE);
        } catch (Throwable t) {
            Log.e(TAG, "createScreenCaptureIntent failed", t);
            finish();
            overridePendingTransition(0, 0);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CODE) {
            delivered = true;
            ControlService.deliverProjection(this, resultCode, data);
        }
        finish();
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onDestroy() {
        if (!delivered) {
            delivered = true;
            ControlService.deliverProjection(this, Activity.RESULT_CANCELED, null);
        }
        super.onDestroy();
    }
}
