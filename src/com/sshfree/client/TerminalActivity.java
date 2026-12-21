package com.sshfree.client;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

public class TerminalActivity extends Activity implements SshClient.Listener, TerminalView.Listener {

    private TerminalView terminal;
    private SshClient client;

    private LinearLayout toolbar;
    private LinearLayout keysRow;
    private HorizontalScrollView keysScroll;
    private TextView statusView;
    private LinearLayout overlay;
    private ProgressBar progress;
    private TextView overlayText;
    private TextView showBar;
    private Button btnCtrl;

    private boolean ctrlArmed;
    private boolean errorShown;
    private boolean overlayHidden;
    private boolean keyboardVisible;

    private int colorAccent;
    private int colorText;

    private String host;
    private String user;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                        | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        setContentView(R.layout.activity_terminal);

        colorAccent = getResources().getColor(R.color.accent);
        colorText = getResources().getColor(R.color.text_primary);

        terminal = findViewById(R.id.terminal);
        toolbar = findViewById(R.id.toolbar);
        keysRow = findViewById(R.id.keysRow);
        keysScroll = findViewById(R.id.keysScroll);
        statusView = findViewById(R.id.status);
        overlay = findViewById(R.id.overlay);
        progress = findViewById(R.id.progress);
        overlayText = findViewById(R.id.overlayText);
        showBar = findViewById(R.id.showBar);

        Button btnKeyboard = findViewById(R.id.btnKeyboard);
        Button btnPaste = findViewById(R.id.btnPaste);
        Button btnHide = findViewById(R.id.btnHide);
        Button btnExit = findViewById(R.id.btnExit);

        Intent intent = getIntent();
        host = intent.getStringExtra("host");
        int port = intent.getIntExtra("port", 22);
        user = intent.getStringExtra("user");
        String password = intent.getStringExtra("password");
        String key = intent.getStringExtra("key");
        String passphrase = intent.getStringExtra("passphrase");
        if (host == null || host.isEmpty() || user == null || user.isEmpty()) {
            finish();
            return;
        }

        overlayText.setText(getString(R.string.connecting_to, user, host, port));

        btnKeyboard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleKeyboard();
            }
        });

        btnPaste.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteFromClipboard();
            }
        });

        btnHide.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setBarHidden(true);
            }
        });

        showBar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setBarHidden(false);
            }
        });

        btnExit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                disconnectAndFinish();
            }
        });

        buildKeysRow();

        terminal.setListener(this);
        terminal.requestFocus();
        setupImeResize();

        client = new SshClient(host, port, user, password, key, passphrase, this);
        client.start();

        enterImmersive();
    }

    private void setupImeResize() {
        final View decorView = getWindow().getDecorView();
        final View contentView = findViewById(android.R.id.content);
        if (contentView == null) {
            return;
        }
        final Rect visibleRect = new Rect();
        final int[] loc = new int[2];
        final int threshold = dp(80);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            contentView.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom;
                    boolean imeShown = insets.isVisible(WindowInsets.Type.ime()) && imeBottom > 0;
                    keyboardVisible = imeShown;

                    int pad = 0;
                    if (imeShown && decorView.getHeight() > 0) {
                        contentView.getLocationInWindow(loc);
                        int contentBottom = loc[1] + contentView.getHeight();
                        int alreadyResized = Math.max(0, decorView.getHeight() - contentBottom);
                        pad = Math.max(0, imeBottom - alreadyResized);
                    }
                    if (contentView.getPaddingBottom() != pad) {
                        contentView.setPadding(0, 0, 0, pad);
                    }
                    return v.onApplyWindowInsets(insets);
                }
            });
        } else {
            decorView.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override
                public void onGlobalLayout() {
                    decorView.getWindowVisibleDisplayFrame(visibleRect);
                    contentView.getLocationInWindow(loc);
                    int contentBottom = loc[1] + contentView.getHeight();
                    int overlap = Math.max(0, contentBottom - visibleRect.bottom);
                    keyboardVisible = overlap > threshold;
                    int pad = keyboardVisible ? overlap : 0;
                    if (contentView.getPaddingBottom() != pad) {
                        contentView.setPadding(0, 0, 0, pad);
                    }
                }
            });
        }
    }

    private void setBarHidden(boolean hidden) {
        toolbar.setVisibility(hidden ? View.GONE : View.VISIBLE);
        showBar.setVisibility(hidden ? View.VISIBLE : View.GONE);
    }

    private void updateCtrlButton() {
        if (btnCtrl == null) {
            return;
        }
        btnCtrl.setBackgroundResource(ctrlArmed ? R.drawable.btn_bar_active : R.drawable.btn_bar);
        btnCtrl.setTextColor(ctrlArmed ? colorAccent : colorText);
    }

    private void toggleKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm == null) {
            return;
        }
        if (keyboardVisible) {
            imm.hideSoftInputFromWindow(terminal.getWindowToken(), 0);
        } else {
            showKeyboard();
        }
    }

    private void showKeyboard() {
        terminal.requestFocus();
        terminal.post(new Runnable() {
            @Override
            public void run() {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT);
                }
            }
        });
    }

    private void pasteFromClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            return;
        }
        CharSequence cs = clip.getItemAt(0).coerceToText(this);
        if (cs != null && cs.length() > 0) {
            terminal.pasteText(cs.toString());
        }
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private Button makeKeyButton(String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13f);
        b.setTextColor(colorText);
        b.setBackgroundResource(R.drawable.btn_bar);
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        b.setPadding(dp(11), 0, dp(11), 0);
        b.setSingleLine(true);
        b.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        return b;
    }

    private void addSpecial(int labelRes, final String seq) {
        keysRow.addView(makeKeyButton(getString(labelRes), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                terminal.sendSpecial(seq);
            }
        }));
    }

    private void buildKeysRow() {
        btnCtrl = makeKeyButton(getString(R.string.key_ctrl), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ctrlArmed = !ctrlArmed;
                terminal.setCtrlArmed(ctrlArmed);
                updateCtrlButton();
            }
        });
        keysRow.addView(btnCtrl);
        updateCtrlButton();

        addSpecial(R.string.key_esc, "\u001b");
        addSpecial(R.string.key_tab, "\t");
        addSpecial(R.string.key_backtab, "\u001b[Z");
        addSpecial(R.string.key_ctrl_c, "\u0003");
        addSpecial(R.string.key_ctrl_d, "\u0004");
        addSpecial(R.string.key_ctrl_z, "\u001a");
        addSpecial(R.string.key_ctrl_l, "\u000c");
        addSpecial(R.string.key_left, "\u001b[D");
        addSpecial(R.string.key_up, "\u001b[A");
        addSpecial(R.string.key_down, "\u001b[B");
        addSpecial(R.string.key_right, "\u001b[C");
        addSpecial(R.string.key_home, "\u001b[H");
        addSpecial(R.string.key_end, "\u001b[F");
        addSpecial(R.string.key_pgup, "\u001b[5~");
        addSpecial(R.string.key_pgdn, "\u001b[6~");
        addSpecial(R.string.key_ins, "\u001b[2~");
        addSpecial(R.string.key_del, "\u001b[3~");
    }

    private void enterImmersive() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            enterImmersive();
        }
    }

    private void hideOverlay() {
        if (!overlayHidden) {
            overlayHidden = true;
            overlay.setVisibility(View.GONE);
        }
    }

    @Override
    public void onConnecting() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) {
                    statusView.setText(R.string.connecting);
                }
            }
        });
    }

    @Override
    public void onConnected() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                statusView.setText(getString(R.string.status_connected) + " · " + user + "@" + host);
                hideOverlay();
            }
        });
    }

    @Override
    public void onData(final byte[] data, final int len) {
        terminal.feed(data, len);
        if (!overlayHidden) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing()) {
                        hideOverlay();
                    }
                }
            });
        }
    }

    @Override
    public void onError(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed() || errorShown) {
                    return;
                }
                errorShown = true;
                hideOverlay();
                statusView.setText(message);
                new AlertDialog.Builder(TerminalActivity.this)
                        .setTitle(R.string.error)
                        .setMessage(message)
                        .setCancelable(false)
                        .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                disconnectAndFinish();
                            }
                        })
                        .show();
            }
        });
    }

    @Override
    public void onClosed() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !errorShown) {
                    hideOverlay();
                    statusView.setText(R.string.status_closed);
                }
            }
        });
    }

    @Override
    public void onTerminalInput(byte[] data) {
        if (client != null) {
            client.send(data);
        }
    }

    @Override
    public void onTerminalResize(int cols, int rows) {
        if (client != null) {
            client.resize(cols, rows);
        }
    }

    @Override
    public void onRequestKeyboard() {
        showKeyboard();
    }

    @Override
    public void onCtrlConsumed() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                ctrlArmed = false;
                updateCtrlButton();
            }
        });
    }

    private void disconnectAndFinish() {
        if (client != null) {
            client.close();
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        disconnectAndFinish();
    }

    @Override
    protected void onDestroy() {
        if (client != null) {
            client.close();
        }
        super.onDestroy();
    }
}