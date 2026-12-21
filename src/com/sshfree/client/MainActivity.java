package com.sshfree.client;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

public class MainActivity extends Activity {

    private EditText hostField;
    private EditText portField;
    private EditText userField;
    private EditText passwordField;
    private EditText keyField;
    private EditText passphraseField;
    private TextView statusView;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        hostField = findViewById(R.id.host);
        portField = findViewById(R.id.port);
        userField = findViewById(R.id.username);
        passwordField = findViewById(R.id.password);
        keyField = findViewById(R.id.key);
        passphraseField = findViewById(R.id.passphrase);
        statusView = findViewById(R.id.status);
        Button connect = findViewById(R.id.connect);

        prefs = getSharedPreferences("ssh_settings", MODE_PRIVATE);
        hostField.setText(prefs.getString("host", ""));
        portField.setText(String.valueOf(prefs.getInt("port", 22)));
        userField.setText(prefs.getString("user", ""));
        statusView.setText(R.string.status_ready);

        connect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                connect();
            }
        });
    }

    private void connect() {
        String host = hostField.getText().toString().trim();
        String portText = portField.getText().toString().trim();
        String user = userField.getText().toString().trim();

        if (host.startsWith("ssh://")) {
            host = host.substring(6);
        }
        if (host.endsWith("/")) {
            host = host.substring(0, host.length() - 1);
        }

        int port = 22;
        int colon = host.lastIndexOf(':');
        if (colon > 0 && colon < host.length() - 1 && host.indexOf(']') < colon) {
            String maybePort = host.substring(colon + 1);
            try {
                port = Integer.parseInt(maybePort);
                host = host.substring(0, colon);
            } catch (NumberFormatException ignored) {
            }
        } else if (!portText.isEmpty()) {
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException ignored) {
            }
        }

        if (host.isEmpty()) {
            hostField.setError(getString(R.string.err_host));
            hostField.requestFocus();
            return;
        }
        if (port < 1 || port > 65535) {
            portField.setError(getString(R.string.err_port));
            portField.requestFocus();
            return;
        }
        if (user.isEmpty()) {
            userField.setError(getString(R.string.err_user));
            userField.requestFocus();
            return;
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }

        prefs.edit().putString("host", host).putInt("port", port).putString("user", user).apply();

        hideKeyboard();

        statusView.setText(getString(R.string.connecting_to, user, host, port));

        Intent intent = new Intent(this, TerminalActivity.class);
        intent.putExtra("host", host);
        intent.putExtra("port", port);
        intent.putExtra("user", user);
        intent.putExtra("password", passwordField.getText().toString());
        intent.putExtra("key", keyField.getText().toString());
        intent.putExtra("passphrase", passphraseField.getText().toString());
        startActivity(intent);
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus != null) {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
        }
    }
}
