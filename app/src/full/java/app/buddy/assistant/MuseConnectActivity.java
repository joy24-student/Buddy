package app.buddy.assistant;

import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import static app.buddy.assistant.Ui.*;

/**
 * Settings → Muse Connect: Joy's link to his Muse through his focus server. The server address
 * and the token he types here stay on this phone; the switch starts and stops the poller
 * (MuseConnectService) at once.
 */
public class MuseConnectActivity extends Screen {
    private EditText urlField;
    private EditText tokenField;
    private TextView status;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = column(this);
        root.setBackgroundColor(BG);
        LinearLayout top = row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPaddingRelative(dp(this, 4), dp(this, 4), dp(this, 16), dp(this, 4));
        ImageButton back = iconButton(this, R.drawable.ms_arrow_back, getString(R.string.perms_back));
        back.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 44), dp(this, 44)));
        back.setOnClickListener(v -> finish());
        top.addView(back);
        TextView t = title(this, getString(R.string.muse_title), 18);
        t.setPaddingRelative(dp(this, 6), 0, 0, 0);
        top.addView(t, weight1());
        root.addView(top, full());

        ScrollView sv = new ScrollView(this);
        LinearLayout body = column(this);
        body.setPaddingRelative(dp(this, 20), dp(this, 4), dp(this, 20), dp(this, 32));
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        body.addView(text(this, getString(R.string.muse_intro), 14, MUTED), full());

        LinearLayout toggle = switchRow(this, getString(R.string.muse_switch),
                getString(R.string.muse_switch_info), MuseConnect.enabled(this), on -> {
                    MuseConnect.setEnabled(this, on);
                    refreshStatus();
                });
        LinearLayout.LayoutParams tp = full();
        tp.topMargin = dp(this, 16);
        body.addView(toggle, tp);

        body.addView(label(getString(R.string.muse_url_label)));
        urlField = field(MuseConnect.url(this), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        body.addView(urlField, full());

        body.addView(label(getString(R.string.muse_pair_label)));
        EditText pairField = field("", InputType.TYPE_CLASS_NUMBER);
        pairField.setHint(getString(R.string.muse_pair_hint));
        body.addView(pairField, full());
        body.addView(text(this, getString(R.string.muse_pair_note), 13, MUTED), topGap(6));
        Button pair = button(this, getString(R.string.muse_pair_button), true);
        pair.setOnClickListener(v -> {
            MuseConnect.save(this, urlField.getText().toString(), MuseConnect.token(this));
            status.setText(getString(R.string.muse_pair_connecting));
            String code = pairField.getText().toString();
            new Thread(() -> {
                String result = MuseConnect.redeemPairing(this, code);
                runOnUiThread(() -> {
                    tokenField.setText(MuseConnect.token(this));
                    MuseConnectService.sync(this);
                    status.setText(result);
                });
            }, "muse-pair").start();
        });
        body.addView(pair, topGap(10));

        body.addView(label(getString(R.string.muse_token_label)));
        tokenField = field(MuseConnect.token(this),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        tokenField.setHint(getString(R.string.muse_token_hint));
        body.addView(tokenField, full());
        body.addView(text(this, getString(R.string.muse_token_note), 13, MUTED), topGap(6));

        LinearLayout buttons = row(this);
        LinearLayout.LayoutParams bp = full();
        bp.topMargin = dp(this, 18);
        Button save = button(this, getString(R.string.muse_save), true);
        save.setOnClickListener(v -> {
            MuseConnect.save(this, urlField.getText().toString(), tokenField.getText().toString());
            MuseConnectService.sync(this);
            Toast.makeText(this, getString(R.string.muse_saved), Toast.LENGTH_SHORT).show();
            refreshStatus();
        });
        buttons.addView(save, weight1());
        Button test = button(this, getString(R.string.muse_test), false);
        LinearLayout.LayoutParams testP = weight1();
        testP.setMarginStart(dp(this, 10));
        test.setOnClickListener(v -> {
            MuseConnect.save(this, urlField.getText().toString(), tokenField.getText().toString());
            status.setText(getString(R.string.muse_testing));
            new Thread(() -> {
                String result = MuseConnect.test(this);
                runOnUiThread(() -> status.setText(result));
            }, "muse-test").start();
        });
        buttons.addView(test, testP);
        body.addView(buttons, bp);

        status = text(this, "", 14, TEXT);
        body.addView(status, topGap(14));

        body.addView(text(this, getString(R.string.muse_permissions_note), 13, MUTED), topGap(20));
        Button access = outlinedButton(this, getString(R.string.muse_open_accessibility), TEXT);
        access.setOnClickListener(v -> FullUi.openAccessibilitySettings(this, null));
        body.addView(access, topGap(10));
        Button usage = outlinedButton(this, getString(R.string.muse_open_usage), TEXT);
        usage.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } catch (Exception ignored) {
            }
        });
        body.addView(usage, topGap(10));

        refreshStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private TextView label(String s) {
        TextView t = text(this, s, 13, MUTED);
        t.setTypeface(sans(this, 600));
        t.setPaddingRelative(0, dp(this, 16), 0, dp(this, 6));
        return t;
    }

    private EditText field(String value, int inputType) {
        EditText et = new EditText(this);
        et.setText(value);
        et.setInputType(inputType);
        et.setSingleLine(true);
        et.setTextColor(TEXT);
        et.setHintTextColor(MUTED);
        et.setTextSize(14);
        et.setPaddingRelative(dp(this, 14), dp(this, 10), dp(this, 14), dp(this, 10));
        et.setBackground(rounded(this, CARD, 14));
        return et;
    }

    private LinearLayout.LayoutParams topGap(int dpv) {
        LinearLayout.LayoutParams p = full();
        p.topMargin = dp(this, dpv);
        return p;
    }

    private void refreshStatus() {
        if (status == null) return;
        StringBuilder s = new StringBuilder();
        s.append(getString(MuseConnect.enabled(this) ? R.string.muse_state_on : R.string.muse_state_off));
        if (!MuseConnect.configured(this)) s.append('\n').append(getString(R.string.muse_state_no_token));
        s.append('\n').append(getString(MuseConnect.accessibilityOn()
                ? R.string.muse_state_access_on : R.string.muse_state_access_off));
        s.append('\n').append(getString(MuseConnect.usageAccessGranted(this)
                ? R.string.muse_state_usage_on : R.string.muse_state_usage_off));
        if (MuseConnect.focusNow()) {
            s.append('\n').append(getString(R.string.muse_state_focus, MuseConnect.allowedNow().size()));
        }
        status.setText(s.toString());
    }
}
