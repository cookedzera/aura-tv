package app.aura.home;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * The TV's own notifications button (and Fire TV's Inputs button) asks for a panel by an action of
 * its own. Sent to the home screen directly, Android 10 and later counted that as an ordinary app
 * and built a second copy of home each time; this invisible screen hands the action on to the one
 * home screen there is, where Control Center opens, and is gone before it's ever drawn.
 *
 * The remote's Apps button comes the same way where nothing catches the key first: Android 9 and
 * later answer KEYCODE_ALL_APPS on a TV (PhoneWindowManager.launchAllAppsAction) with
 * {@link Intent#ACTION_ALL_APPS}, sent to the TV's built-in launcher, or to whatever home takes it
 * once that launcher is switched off. Here it opens Aura's All Apps.
 */
public class PanelBridge extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        String act = getIntent() != null ? getIntent().getAction() : null;
        if (Intent.ACTION_ALL_APPS.equals(act)) {
            // not in a kids' profile, where the Apps button does nothing
            if (!Profiles.kids(this)) {
                try {
                    startActivity(HomeActivity.intentFor(this).putExtra("aura_apps", "")
                            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
                } catch (RuntimeException ignored) {
                }
            }
        } else if (act != null && !Profiles.kids(this)) {
            boolean inputs = "com.amazon.tv.action.NAVIGATE_TO_INPUTS".equals(act);
            boolean toggle = "android.app.action.TOGGLE_NOTIFICATION_HANDLER_PANEL".equals(act);
            if (LivePanel.isShowing() || (HomeKeys.live && !HomeActivity.inFront)) {
                if (inputs ? LivePanel.show(this, true, toggle) : HomeKeys.controls(this, toggle)) {
                    finish();
                    overridePendingTransition(0, 0);
                    return;
                }
            }
            try {
                startActivity(HomeActivity.intentFor(this).putExtra("aura_panel", act)
                        .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
            } catch (RuntimeException ignored) {
                // no home to hand it to: the button simply does nothing
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
