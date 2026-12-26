package io.github.lifetimeline;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ExecutorService;

final class CalDavSetupDialog {
    private final Activity activity;
    private final ExecutorService worker;
    private AlertDialog dialog;

    CalDavSetupDialog(Activity activity, ExecutorService worker) {
        this.activity = activity;
        this.worker = worker;
    }
    private EditText url;
    private EditText username;
    private EditText password;
    private TextView status;

    void show() {
        ScrollView scroll = new ScrollView(activity);
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        form.setPadding(padding, padding, padding, padding);
        scroll.addView(form);

        TextView description = new TextView(activity);
        description.setText(R.string.caldav_instructions);
        form.addView(description);

        url = field(form, R.string.caldav_url, InputType.TYPE_TEXT_VARIATION_URI);
        username = field(form, R.string.caldav_username, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        password = field(form, R.string.caldav_password, InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        CalendarExport.Setting current = CalendarExport.setting(activity);
        if (current != null && current.caldav() != null) {
            url.setText(current.caldav().url());
            username.setText(current.caldav().username());
        }
        status = new TextView(activity);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(status);
        dialog = new AlertDialog.Builder(activity).setTitle(R.string.caldav_direct)
                .setView(scroll).setPositiveButton(R.string.caldav_test_enable, null)
                .setNegativeButton(android.R.string.cancel, null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> testAndEnable());
    }

    private EditText field(LinearLayout form, int label, int variation) {
        EditText text = new EditText(activity);
        text.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        text.setSingleLine(true);
        text.setHint(label);
        form.addView(text);
        return text;
    }

    private void testAndEnable() {
        String user = username.getText().toString().trim();
        String entered = password.getText().toString();
        CalDavClient client;
        try {
            client = new CalDavClient(url.getText().toString().trim(), user, entered);
        } catch (IllegalArgumentException error) {
            status.setText(R.string.caldav_details_required);
            return;
        }

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        status.setText(R.string.caldav_checking);
        worker.execute(() -> {
            try {
                client.checkCalendar();
                String encrypted = CalendarPassword.encrypt(entered);
                activity.runOnUiThread(() -> {
                    if (activity.isDestroyed() || !dialog.isShowing()) return;
                    if (CalendarExport.enableCalDav(activity, client.collectionUrl(), user, encrypted)) {
                        password.getText().clear();
                        Toast.makeText(activity, R.string.auto_calendar_saved, Toast.LENGTH_LONG).show();
                        dialog.dismiss();
                    } else {
                        showError(R.string.calendar_settings_failed);
                    }
                });
            } catch (CalDavClient.Rejected error) {
                int message = switch (error.status) {
                    case 401, 403 -> R.string.caldav_login_failed;
                    default -> error.retryable() ? R.string.caldav_unreachable : R.string.caldav_wrong_url;
                };
                activity.runOnUiThread(() -> showError(message));
            } catch (IOException error) {
                activity.runOnUiThread(() -> showError(R.string.caldav_unreachable));
            } catch (GeneralSecurityException error) {
                activity.runOnUiThread(() -> showError(R.string.calendar_settings_failed));
            }
        });
    }

    private void showError(int message) {
        if (activity.isDestroyed() || !dialog.isShowing()) return;
        status.setText(message);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
    }

}
