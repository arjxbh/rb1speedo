package club.midlife.rb1speed;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/** Accept only the fixed pairing link. The private setup screen owns confirmation and enrollment. */
public final class PairLinkActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Intent request = getIntent();
        String link = request.getDataString();
        if (Intent.ACTION_VIEW.equals(request.getAction()) && link != null &&
                link.matches("rb1speed://pair/[A-Za-z0-9_-]{43}")) {
            startActivity(new Intent(this, DashcamActivity.class)
                .putExtra("memberPairCode", link.substring("rb1speed://pair/".length())));
        } else {
            Toast.makeText(this, "Scan a new pairing QR from the Midlife Motor members page.", Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
