package pro.sketchware.activities.github;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.gson.JsonObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * GitHub sign-in screen. Uses the OAuth Device Flow: we show a short user_code,
 * the user opens github.com/login/device in any browser, enters it, and we poll
 * GitHub until the token arrives - no redirect URL and no client secret needed.
 */
public class GitHubAuthActivity extends BaseAppCompatActivity {

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private TextView statusText;
    private Button signInButton;
    private boolean signingIn;

    @SuppressLint("SetTextI18n")
    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_github_auth);

        MaterialToolbar toolbar = findViewById(R.id.topAppBar);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));

        statusText = findViewById(R.id.statusText);
        signInButton = findViewById(R.id.signInButton);
        signInButton.setOnClickListener(v -> startSignIn());

        if (GitHubSession.hasToken(this)) {
            goToRepos();
        } else {
            statusText.setText(getString(R.string.gh_auth_body));
        }
    }

    private void goToRepos() {
        startActivity(new Intent(this, GitHubReposActivity.class));
        finish();
    }

    private void startSignIn() {
        if (signingIn) return;
        signingIn = true;
        signInButton.setEnabled(false);

        executor.execute(() -> {
            try {
                GitHubApiClient.DeviceCodeResponse flow = GitHubApiClient.startDeviceFlow();
                runOnUiThread(() -> showDeviceCodeDialog(flow));
                pollUntilDone(flow);
            } catch (Exception e) {
                runOnUiThread(() -> {
                    signingIn = false;
                    signInButton.setEnabled(true);
                    statusText.setText(getString(R.string.gh_auth_failed, e.getMessage()));
                });
            }
        });
    }

    @SuppressLint("SetTextI18n")
    private void showDeviceCodeDialog(GitHubApiClient.DeviceCodeResponse flow) {
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.gh_device_code_title)
                .setMessage(getString(R.string.gh_device_code_msg, flow.userCode))
                .setPositiveButton(R.string.gh_open_github, (d, w) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(flow.verificationUri)));
                    } catch (Exception ignored) {
                    }
                })
                .setNeutralButton(R.string.gh_copy_code, (d, w) -> {
                    ClipboardManager clipboard =
                            (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    clipboard.setPrimaryClip(ClipData.newPlainText("code", flow.userCode));
                    SketchwareUtil.toast(Helper.getResString(R.string.gh_code_copied));
                })
                .setNegativeButton(R.string.common_word_cancel, (d, w) -> {
                    signingIn = false;
                    signInButton.setEnabled(true);
                    statusText.setText(getString(R.string.gh_auth_body));
                });
        builder.show();
    }

    private void pollUntilDone(GitHubApiClient.DeviceCodeResponse flow) {
        int interval = Math.max(flow.interval, 5);
        long deadline = System.currentTimeMillis() + flow.expiresIn * 1000L;
        int slowDownExtra = 0;

        while (System.currentTimeMillis() < deadline && signingIn) {
            try {
                Thread.sleep((interval + slowDownExtra) * 1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            try {
                String token = GitHubApiClient.pollDeviceToken(flow);
                GitHubSession.saveToken(this, token);
                JsonObject user = GitHubApiClient.getUser(token);
                GitHubSession.saveUser(this, user);
                runOnUiThread(this::goToRepos);
                return;
            } catch (GitHubApiClient.PendingException ignored) {
            } catch (GitHubApiClient.SlowDownException e) {
                slowDownExtra += 5;
            } catch (GitHubApiClient.ExpiredException e) {
                runOnUiThread(() -> {
                    signingIn = false;
                    signInButton.setEnabled(true);
                    statusText.setText(getString(R.string.gh_code_expired));
                });
                return;
            } catch (Exception e) {
                runOnUiThread(() -> {
                    signingIn = false;
                    signInButton.setEnabled(true);
                    statusText.setText(getString(R.string.gh_auth_failed, e.getMessage()));
                });
                return;
            }
        }
        runOnUiThread(() -> {
            signingIn = false;
            signInButton.setEnabled(true);
        });
    }
}
