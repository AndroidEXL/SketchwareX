package pro.sketchware.activities.github;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.TextView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.gson.JsonObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.SheetGithubDeviceCodeBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * GitHub sign-in screen. Uses the OAuth Device Flow: we show a short user_code
 * in a persistent bottom sheet, the user opens github.com/login/device in any
 * browser, enters it, and we poll GitHub until the token arrives - no redirect
 * URL and no client secret needed.
 *
 * The sheet is deliberately sticky: tapping "copy code" or "open github.com"
 * never dismisses it, and it is re-shown in onResume() when the user returns
 * from the browser (or after a configuration change), so the code is always
 * reachable while sign-in is in progress.
 */
public class GitHubAuthActivity extends BaseAppCompatActivity {

    private static final String STATE_USER_CODE = "gh_state_user_code";
    private static final String STATE_DEVICE_CODE = "gh_state_device_code";
    private static final String STATE_VERIFICATION_URI = "gh_state_verification_uri";
    private static final String STATE_INTERVAL = "gh_state_interval";
    private static final String STATE_EXPIRES_IN = "gh_state_expires_in";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView statusText;
    private Button signInButton;
    private boolean signingIn;
    private BottomSheetDialog deviceSheet;
    private GitHubApiClient.DeviceCodeResponse pendingFlow;

    @SuppressLint("SetTextI18n")
    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_github_auth);

        MaterialToolbar toolbar = findViewById(R.id.topAppBar);
        toolbar.setNavigationOnClickListener(v -> onBackPressed());

        statusText = findViewById(R.id.statusText);
        signInButton = findViewById(R.id.signInButton);
        signInButton.setOnClickListener(v -> startSignIn());

        if (GitHubSession.hasToken(this)) {
            goToRepos();
            return;
        }
        statusText.setText(getString(R.string.gh_auth_body));
        restoreFromInstanceState(savedInstanceState);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        GitHubApiClient.DeviceCodeResponse flow = pendingFlow;
        if (flow != null) {
            outState.putString(STATE_USER_CODE, flow.userCode);
            outState.putString(STATE_DEVICE_CODE, flow.deviceCode);
            outState.putString(STATE_VERIFICATION_URI, flow.verificationUri);
            outState.putInt(STATE_INTERVAL, flow.interval);
            outState.putInt(STATE_EXPIRES_IN, flow.expiresIn);
        }
    }

    /** Continues an interrupted device flow (activity was recreated meanwhile). */
    private void restoreFromInstanceState(Bundle state) {
        if (state == null) return;
        String userCode = state.getString(STATE_USER_CODE);
        if (userCode == null || userCode.isEmpty() || GitHubSession.hasToken(this)) return;

        GitHubApiClient.DeviceCodeResponse flow = new GitHubApiClient.DeviceCodeResponse();
        flow.userCode = userCode;
        flow.deviceCode = state.getString(STATE_DEVICE_CODE);
        flow.verificationUri = state.getString(STATE_VERIFICATION_URI);
        flow.interval = state.getInt(STATE_INTERVAL, 5);
        flow.expiresIn = state.getInt(STATE_EXPIRES_IN, 900);
        resumeSignIn(flow);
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
                runOnUiThread(() -> showDeviceCodeSheet(flow));
                pollUntilDone(flow);
            } catch (Exception e) {
                runOnUiThread(() -> {
                    closeSheet();
                    signingIn = false;
                    pendingFlow = null;
                    signInButton.setEnabled(true);
                    statusText.setText(getString(R.string.gh_auth_failed, e.getMessage()));
                });
            }
        });
    }

    /** Continues polling for an already started flow (after recreation). */
    private void resumeSignIn(GitHubApiClient.DeviceCodeResponse flow) {
        pendingFlow = flow;
        signingIn = true;
        signInButton.setEnabled(false);
        statusText.setText(getString(R.string.gh_waiting_authorization));
        executor.execute(() -> pollUntilDone(flow));
    }

    /**
     * Shows the device code in a sticky bottom sheet. None of the buttons here
     * dismiss the sheet - the user can switch to the browser and come back;
     * the code remains visible until sign-in completes or is cancelled.
     */
    private void showDeviceCodeSheet(GitHubApiClient.DeviceCodeResponse flow) {
        pendingFlow = flow;
        SheetGithubDeviceCodeBinding binding =
                SheetGithubDeviceCodeBinding.inflate(getLayoutInflater());
        binding.codeText.setText(flow.userCode);
        binding.copyButton.setOnClickListener(v -> {
            ClipboardManager clipboard =
                    (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("code", flow.userCode));
                SketchwareUtil.toast(Helper.getResString(R.string.gh_code_copied));
            }
        });
        binding.openButton.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(flow.verificationUri)));
            } catch (Exception ignored) {
            }
        });
        binding.cancelButton.setOnClickListener(v -> cancelSignIn());

        deviceSheet = new BottomSheetDialog(this);
        deviceSheet.setContentView(binding.getRoot());
        // Swipe-down cancels the sheet view but NOT the sign-in; the sheet is
        // brought back shortly (and again in onResume) while still signing in.
        deviceSheet.setOnCancelListener(dialog -> {
            if (deviceSheet == dialog) {
                deviceSheet = null;
            }
            handler.postDelayed(() -> {
                if (signingIn && pendingFlow != null
                        && (deviceSheet == null || !deviceSheet.isShowing())) {
                    showDeviceCodeSheet(pendingFlow);
                }
            }, 350);
        });
        deviceSheet.show();
    }

    private void cancelSignIn() {
        signingIn = false;
        pendingFlow = null;
        closeSheet();
        signInButton.setEnabled(true);
        statusText.setText(getString(R.string.gh_auth_body));
    }

    private void closeSheet() {
        BottomSheetDialog sheet = deviceSheet;
        deviceSheet = null;
        if (sheet != null && sheet.isShowing()) {
            sheet.dismiss();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        // Returning from the browser (or after recreation): the sheet with the
        // code must be visible again - it is the only place showing the code.
        if (signingIn && pendingFlow != null
                && (deviceSheet == null || !deviceSheet.isShowing())) {
            showDeviceCodeSheet(pendingFlow);
        }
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
                runOnUiThread(() -> {
                    closeSheet();
                    goToRepos();
                });
                return;
            } catch (GitHubApiClient.PendingException ignored) {
            } catch (GitHubApiClient.SlowDownException e) {
                slowDownExtra += 5;
            } catch (GitHubApiClient.ExpiredException e) {
                runOnUiThread(() -> {
                    closeSheet();
                    signingIn = false;
                    pendingFlow = null;
                    signInButton.setEnabled(true);
                    statusText.setText(getString(R.string.gh_code_expired));
                });
                return;
            } catch (Exception e) {
                runOnUiThread(() -> {
                    closeSheet();
                    signingIn = false;
                    pendingFlow = null;
                    signInButton.setEnabled(true);
                    statusText.setText(getString(R.string.gh_auth_failed, e.getMessage()));
                });
                return;
            }
        }
        runOnUiThread(() -> {
            closeSheet();
            signingIn = false;
            pendingFlow = null;
            signInButton.setEnabled(true);
        });
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        closeSheet();
    }
}
