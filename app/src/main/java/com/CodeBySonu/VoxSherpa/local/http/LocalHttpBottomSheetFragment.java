package com.CodeBySonu.VoxSherpa.local.http;

import android.Manifest;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentManager;
import com.CodeBySonu.VoxSherpa.R;
import com.CodeBySonu.VoxSherpa.ui.SafeBottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import java.util.List;

/**
 * Clean BottomSheetDialogFragment for toggling and configuring the VoxSherpa Local HTTP Server
 * directly inside Settings without introducing an extra Activity.
 */
public class LocalHttpBottomSheetFragment extends BottomSheetDialogFragment
        implements VoxHttpServerService.ServerObserver {

    public static final String TAG = "local_http_bottom_sheet";
    private static final String DOCS_URL = "https://codebysonu95.github.io/VoxSherpa-TTS/docs/site/docs/local-http.html";

    private SwitchCompat switchServer;
    private SwitchCompat switchAllowLan;
    private SwitchCompat switchApiToken;
    private TextView tvStatusBadge;
    private TextView tvLoopbackUrl;
    private TextView tvLanUrl;
    private LinearLayout layoutLanUrlRow;
    private View cardApiToken;
    private EditText etPort;
    private EditText etApiToken;

    private boolean isUpdatingUi = false;

    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                Context ctx = getContext();
                if (ctx == null) return;
                if (granted) {
                    startServerWithSavedConfig(ctx);
                } else {
                    Toast.makeText(ctx, "Notification permission required to run background server.", Toast.LENGTH_SHORT).show();
                    refreshUi();
                }
            });

    public static void show(FragmentManager fragmentManager) {
        if (fragmentManager == null || fragmentManager.isStateSaved()) {
            return;
        }
        if (fragmentManager.findFragmentByTag(TAG) == null) {
            new LocalHttpBottomSheetFragment().show(fragmentManager, TAG);
        }
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        return new SafeBottomSheetDialog(requireContext(), getTheme());
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bottom_sheet_local_http, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        switchServer = view.findViewById(R.id.switch_http_server);
        switchAllowLan = view.findViewById(R.id.switch_allow_lan);
        switchApiToken = view.findViewById(R.id.switch_api_token);
        tvStatusBadge = view.findViewById(R.id.tv_http_status_badge);
        tvLoopbackUrl = view.findViewById(R.id.tv_loopback_url);
        tvLanUrl = view.findViewById(R.id.tv_lan_url);
        layoutLanUrlRow = view.findViewById(R.id.layout_lan_url_row);
        cardApiToken = view.findViewById(R.id.card_api_token);
        etPort = view.findViewById(R.id.et_http_port);
        etApiToken = view.findViewById(R.id.et_api_token);

        View btnCopyLoopback = view.findViewById(R.id.btn_copy_loopback);
        View btnCopyLan = view.findViewById(R.id.btn_copy_lan);
        View btnCopyToken = view.findViewById(R.id.btn_copy_token);
        View cardOpenDocs = view.findViewById(R.id.card_open_docs);

        switchServer.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isUpdatingUi) return;
            Context ctx = getContext();
            if (ctx == null) return;
            if (isChecked) {
                if (!persistPortInput(ctx)) {
                    refreshUi();
                    return;
                }
                requestNotificationAndStart(ctx);
            } else {
                VoxHttpServerService.stopServer(ctx);
            }
        });

        switchAllowLan.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isUpdatingUi) return;
            Context ctx = getContext();
            if (ctx == null) return;
            HttpServerConfig.setAllowLan(ctx, isChecked);
            if (isChecked) {
                HttpServerConfig.setApiTokenEnabled(ctx, true);
                String token = HttpServerConfig.ensureTokenExists(ctx);
                isUpdatingUi = true;
                try {
                    switchApiToken.setChecked(true);
                    cardApiToken.setVisibility(View.VISIBLE);
                    etApiToken.setText(token);
                } finally {
                    isUpdatingUi = false;
                }
            }
            refreshUrls(ctx);
            if (VoxHttpServerService.isRunning()) {
                VoxHttpServerService.restartServer(ctx);
            }
        });

        switchApiToken.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (isUpdatingUi) return;
            Context ctx = getContext();
            if (ctx == null) return;
            HttpServerConfig.setApiTokenEnabled(ctx, isChecked);
            if (isChecked) {
                String token = HttpServerConfig.ensureTokenExists(ctx);
                isUpdatingUi = true;
                try {
                    etApiToken.setText(token);
                } finally {
                    isUpdatingUi = false;
                }
            }
            cardApiToken.setVisibility(isChecked ? View.VISIBLE : View.GONE);
        });

        etApiToken.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (isUpdatingUi) return;
                Context ctx = getContext();
                if (ctx != null) {
                    HttpServerConfig.setApiToken(ctx, s != null ? s.toString() : "");
                }
            }
        });

        btnCopyLoopback.setOnClickListener(v -> copyText("Device URL", tvLoopbackUrl.getText().toString()));
        btnCopyToken.setOnClickListener(v -> {
            String tok = etApiToken.getText() != null ? etApiToken.getText().toString().trim() : "";
            if (!tok.isEmpty()) {
                copyText("API Token", tok);
            }
        });
        btnCopyLan.setOnClickListener(v -> {
            Context ctx = getContext();
            if (ctx == null) return;
            String lan = NetworkUtils.buildLanUrl(HttpServerConfig.getPort(ctx));
            if (lan != null) {
                copyText("Wi-Fi URL", lan);
            } else {
                Toast.makeText(ctx, "Connect to Wi-Fi or enable Hotspot first.", Toast.LENGTH_SHORT).show();
            }
        });

        cardOpenDocs.setOnClickListener(v -> {
            Context ctx = getContext();
            if (ctx == null) return;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(DOCS_URL)));
            } catch (Throwable t) {
                Toast.makeText(ctx, "No browser found to open documentation.", Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog instanceof BottomSheetDialog) {
            View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (sheet != null) {
                sheet.setBackgroundColor(Color.TRANSPARENT);
                BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                behavior.setSkipCollapsed(true);
            }
        }
        VoxHttpServerService.addObserver(this);
        refreshUi();
    }

    @Override
    public void onStop() {
        VoxHttpServerService.removeObserver(this);
        super.onStop();
    }

    @Override
    public void onStateChanged(boolean isRunning, String errorMessage) {
        if (!isAdded()) return;
        refreshUi();
        if (!isRunning && errorMessage != null && !errorMessage.isEmpty() && getContext() != null) {
            Toast.makeText(getContext(), errorMessage, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onLogsChanged(List<String> logs) {
        // Logs intentionally omitted from user-facing sheet to keep UI clean and minimal
    }

    private void requestNotificationAndStart(Context ctx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            return;
        }
        startServerWithSavedConfig(ctx);
    }

    private void startServerWithSavedConfig(Context ctx) {
        if (persistPortInput(ctx)) {
            VoxHttpServerService.startServer(ctx);
        }
    }

    private boolean persistPortInput(Context ctx) {
        String raw = etPort.getText() != null ? etPort.getText().toString().trim() : "";
        int port;
        try {
            port = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            port = -1;
        }
        if (!HttpServerConfig.isValidPort(port)) {
            Toast.makeText(ctx, "Enter a valid port (" + HttpServerConfig.MIN_PORT + "-" + HttpServerConfig.MAX_PORT + ")",
                    Toast.LENGTH_SHORT).show();
            return false;
        }
        HttpServerConfig.setPort(ctx, port);
        refreshUrls(ctx);
        return true;
    }

    private void refreshUi() {
        Context ctx = getContext();
        if (ctx == null) return;

        isUpdatingUi = true;
        try {
            boolean running = VoxHttpServerService.isRunning();
            int port = HttpServerConfig.getPort(ctx);
            boolean allowLan = HttpServerConfig.isAllowLan(ctx);
            boolean tokenEnabled = HttpServerConfig.isApiTokenEnabled(ctx);

            switchServer.setChecked(running);
            switchAllowLan.setChecked(allowLan);
            switchApiToken.setChecked(tokenEnabled);

            etPort.setEnabled(!running);
            etPort.setAlpha(running ? 0.55f : 1.0f);
            if (!etPort.hasFocus()) {
                etPort.setText(String.valueOf(port));
            }

            cardApiToken.setVisibility(tokenEnabled ? View.VISIBLE : View.GONE);
            if (!etApiToken.hasFocus()) {
                etApiToken.setText(HttpServerConfig.getApiToken(ctx));
            }

            if (running) {
                tvStatusBadge.setText("Active • Port " + port);
                tvStatusBadge.setTextColor(Color.parseColor("#34D399"));
            } else {
                tvStatusBadge.setText("Stopped • Port " + port);
                tvStatusBadge.setTextColor(Color.parseColor("#94A3B8"));
            }

            refreshUrls(ctx);
        } finally {
            isUpdatingUi = false;
        }
    }

    private void refreshUrls(Context ctx) {
        int port = HttpServerConfig.getPort(ctx);
        boolean allowLan = HttpServerConfig.isAllowLan(ctx);
        tvLoopbackUrl.setText(NetworkUtils.buildLoopbackUrl(port));
        if (allowLan) {
            layoutLanUrlRow.setVisibility(View.VISIBLE);
            String lanUrl = NetworkUtils.buildLanUrl(port);
            tvLanUrl.setText(lanUrl != null ? lanUrl : "Wi-Fi / Hotspot IP unavailable");
        } else {
            layoutLanUrlRow.setVisibility(View.GONE);
        }
    }

    private void copyText(String label, String text) {
        Context ctx = getContext();
        if (ctx == null) return;
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(ctx, label + " copied!", Toast.LENGTH_SHORT).show();
        }
    }
}
