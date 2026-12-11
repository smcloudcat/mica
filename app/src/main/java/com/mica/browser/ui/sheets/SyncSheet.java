package com.mica.browser.ui.sheets;

import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.app.AppExecutors;
import com.mica.browser.i18n.I18n;
import com.mica.browser.sync.SyncCredentials;
import com.mica.browser.sync.SyncData;
import com.mica.browser.sync.SyncTask;
import com.mica.browser.sync.WebDavClient;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicit, foreground-only snapshot transfer. No credentials or server bodies are logged. */
public final class SyncSheet {
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private SyncSheet() {}

    public static void show(MainActivity a, Theme t) {
        Owner owner = new Owner();
        Sheet sheet = new Sheet(a, t) {
            @Override public void dismiss() {
                owner.close();
                super.dismiss();
            }
        };
        sheet.title(I18n.s(R.string.sync_title));
        sheet.maxHeightRatio(0.92f);
        LinearLayout body = sheet.body();
        sheet.onDismiss(owner::close);
        sheet.overlayView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {}
            @Override public void onViewDetachedFromWindow(View view) { owner.close(); }
        });
        body.setPadding(Ui.dpi(a, 20), 0, Ui.dpi(a, 20), Ui.dpi(a, 24));
        body.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        TextView description = Ui.text(a, I18n.s(R.string.sync_description), 13f, t.textSecondary);
        body.addView(description);
        EditText endpoint = field(a, t, body, R.string.sync_endpoint,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText user = field(a, t, body, R.string.sync_user,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        EditText password = field(a, t, body, R.string.sync_password,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        user.setSaveEnabled(false);
        endpoint.setSaveEnabled(false);
        TextView status = Ui.text(a, "", 13f, t.textSecondary);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(status);
        List<View> controls = new ArrayList<>();
        controls.add(endpoint);
        controls.add(user);
        controls.add(password);
        TextView save = action(a, t, body, R.string.sync_save);
        TextView upload = action(a, t, body, R.string.sync_upload);
        TextView download = action(a, t, body, R.string.sync_download);
        TextView forget = action(a, t, body, R.string.sync_forget);
        controls.add(save);
        controls.add(upload);
        controls.add(download);
        controls.add(forget);
        upload.setOnClickListener(v -> PromptSheet.confirm(a, t, I18n.s(R.string.sync_upload),
                I18n.s(R.string.sync_upload_confirm), I18n.s(R.string.sync_upload), () -> {
                    String url = endpoint.getText().toString().trim();
                    String username = user.getText().toString();
                    String secret = password.getText().toString();
                    run(a, sheet, owner, status, controls, task -> {
                        WebDavClient client = new WebDavClient(url, username, secret);
                        SyncCredentials.save(a, url, username, secret);
                        byte[] data = SyncData.exportData(a);
                        task.check();
                        WebDavClient.Remote previous = client.get(task);
                        client.put(data, previous, task);
                    }, R.string.sync_uploaded, null);
                }));
        download.setOnClickListener(v -> PromptSheet.confirm(a, t, I18n.s(R.string.sync_download),
                I18n.s(R.string.sync_download_confirm), I18n.s(R.string.sync_download), () -> {
                    String url = endpoint.getText().toString().trim();
                    String username = user.getText().toString();
                    String secret = password.getText().toString();
                    run(a, sheet, owner, status, controls, task -> {
                        WebDavClient client = new WebDavClient(url, username, secret);
                        SyncCredentials.save(a, url, username, secret);
                        WebDavClient.Remote remote = client.get(task);
                        if (remote.body == null) throw new IllegalStateException("No remote snapshot");
                        task.check();
                        SyncData.importData(a, remote.body);
                    }, R.string.sync_downloaded, () -> {
                        sheet.dismiss();
                        a.recreate();
                    });
                }));
        forget.setOnClickListener(v -> run(a, sheet, owner, status, controls, task -> SyncCredentials.clear(a),
                R.string.sync_forgotten, () -> {
                    endpoint.setText(""); user.setText(""); password.setText("");
                }));
        // Never touch editable views from the worker: capture fields on the UI thread.
        save.setOnClickListener(v -> {
            String url = endpoint.getText().toString().trim();
            String username = user.getText().toString();
            String secret = password.getText().toString();
            run(a, sheet, owner, status, controls, task -> SyncCredentials.save(a, url, username, secret),
                    R.string.sync_saved, null);
        });
        sheet.show();
        for (View control : controls) control.setEnabled(false);
        AppExecutors.runSerial(() -> {
            if (owner.tasks.isClosed()) return;
            String[] values;
            try { values = SyncCredentials.load(a); }
            catch (Exception e) {
                AppExecutors.main(() -> {
                    if (!owner.active(a, sheet)) return;
                    status.setText(I18n.s(R.string.sync_failed));
                    for (View control : controls) control.setEnabled(true);
                });
                return;
            }
            AppExecutors.main(() -> {
                if (!owner.active(a, sheet)) return;
                endpoint.setText(values[0]); user.setText(values[1]); password.setText(values[2]);
                for (View control : controls) control.setEnabled(true);
            });
        });
    }

    private static final class Owner {
        private final SyncTask.Owner tasks = new SyncTask.Owner();
        void close() { tasks.close(); }
        boolean attach(SyncTask candidate) { return tasks.attach(candidate); }
        boolean active(MainActivity activity, Sheet sheet) {
            return !tasks.isClosed() && sheet.isShown() && !activity.isDestroyed() && !activity.isFinishing();
        }
    }

    private interface Work { void execute(SyncTask task) throws Exception; }

    private static void run(MainActivity a, Sheet sheet, Owner owner, TextView status, List<View> controls,
                            Work work, int success, Runnable onSuccess) {
        if (!owner.active(a, sheet)) return;
        if (!BUSY.compareAndSet(false, true)) {
            status.setText(I18n.s(R.string.sync_busy));
            return;
        }
        SyncTask task = new SyncTask();
        if (!owner.attach(task)) { BUSY.set(false); task.finish(); return; }
        status.setText(I18n.s(R.string.sync_busy));
        for (View control : controls) control.setEnabled(false);
        AppExecutors.runSerial(() -> {
            int message;
            try { task.check(); work.execute(task); task.check(); message = success; }
            catch (WebDavClient.ConflictException e) { message = R.string.sync_conflict; }
            catch (SyncData.PartialImportException e) { message = R.string.sync_partial_import; }
            catch (Exception e) { message = R.string.sync_failed; }
            finally { task.finish(); BUSY.set(false); }
            int result = message;
            AppExecutors.main(() -> {
                if (!owner.active(a, sheet) || !owner.tasks.complete(task) || task.isCancelled()) return;
                for (View control : controls) control.setEnabled(true);
                if (result == success) {
                    task.deliverResult(() -> {
                        status.setText(I18n.s(result));
                        if (onSuccess != null) onSuccess.run();
                    }, () -> status.setText(I18n.s(R.string.sync_failed)));
                } else status.setText(I18n.s(result));
            });
        });
    }

    private static EditText field(MainActivity a, Theme t, LinearLayout body, int label, int type) {
        TextView title = Ui.text(a, I18n.s(label), 13f, t.textSecondary);
        title.setPadding(0, Ui.dpi(a, 12), 0, 0);
        body.addView(title);
        EditText edit = new EditText(a);
        edit.setId(View.generateViewId());
        edit.setSingleLine(true);
        edit.setInputType(type);
        edit.setTextColor(t.textPrimary);
        edit.setTextSize(14f);
        edit.setContentDescription(I18n.s(label));
        edit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        body.addView(edit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(a, 52)));
        title.setLabelFor(edit.getId());
        return edit;
    }

    private static TextView action(MainActivity a, Theme t, LinearLayout body, int label) {
        TextView button = Ui.boldText(a, I18n.s(label), 14f, t.accent);
        button.setPadding(0, Ui.dpi(a, 14), 0, Ui.dpi(a, 14));
        button.setFocusable(true);
        body.addView(button);
        return button;
    }
}
