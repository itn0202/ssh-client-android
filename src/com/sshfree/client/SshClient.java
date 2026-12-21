package com.sshfree.client;

import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.UIKeyboardInteractive;
import com.jcraft.jsch.UserInfo;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class SshClient {

    public interface Listener {
        void onConnecting();
        void onConnected();
        void onData(byte[] data, int len);
        void onError(String message);
        void onClosed();
    }

    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String privateKey;
    private final String passphrase;
    private final Listener listener;

    private volatile boolean running;
    private volatile boolean connected;
    private Thread thread;
    private Session session;
    private ChannelShell channel;
    private InputStream in;
    private OutputStream out;
    private final Object writeLock = new Object();
    private final Object sizeLock = new Object();
    private int ptyCols = 80;
    private int ptyRows = 24;

    public SshClient(String host, int port, String username, String password,
                     String privateKey, String passphrase, Listener listener) {
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password == null ? "" : password;
        this.privateKey = privateKey == null ? "" : privateKey;
        this.passphrase = passphrase == null ? "" : passphrase;
        this.listener = listener;
    }

    public void start() {
        running = true;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "ssh-net");
        thread.start();
    }

    private void loop() {
        try {
            listener.onConnecting();
            JSch jsch = new JSch();
            boolean hasKey = !privateKey.trim().isEmpty();
            byte[] keyBytes = null;
            if (hasKey) {
                keyBytes = privateKey.getBytes(StandardCharsets.UTF_8);
                if (keyBytes.length == 0 || keyBytes[keyBytes.length - 1] != '\n') {
                    byte[] withNl = new byte[keyBytes.length + 1];
                    System.arraycopy(keyBytes, 0, withNl, 0, keyBytes.length);
                    withNl[keyBytes.length] = '\n';
                    keyBytes = withNl;
                }
                byte[] passBytes = passphrase.isEmpty() ? null : passphrase.getBytes(StandardCharsets.UTF_8);
                jsch.addIdentity("client-key", keyBytes, null, passBytes);
            }

            final String pw = password;
            Session s = jsch.getSession(username, host, port);
            s.setPassword(pw);
            s.setUserInfo(new UserInfo() {
                @Override
                public String getPassphrase() {
                    return passphrase == null ? "" : passphrase;
                }

                @Override
                public String getPassword() {
                    return pw;
                }

                @Override
                public boolean promptPassword(String message) {
                    return pw != null && !pw.isEmpty();
                }

                @Override
                public boolean promptPassphrase(String message) {
                    return true;
                }

                @Override
                public boolean promptYesNo(String message) {
                    return true;
                }

                @Override
                public void showMessage(String message) {
                }
            });
            s.setConfig("StrictHostKeyChecking", "no");
            s.setConfig("PreferredAuthentications", hasKey
                    ? "publickey,password,keyboard-interactive"
                    : "password,keyboard-interactive");
            s.setConfig("HashKnownHosts", "no");
            s.setServerAliveInterval(20000);
            s.setServerAliveCountMax(3);

            s.connect(15000);
            if (!running) {
                s.disconnect();
                return;
            }
            session = s;

            ChannelShell ch = (ChannelShell) s.openChannel("shell");
            ch.setPty(true);
            int cols;
            int rows;
            synchronized (sizeLock) {
                cols = ptyCols;
                rows = ptyRows;
            }
            ch.setPtyType("xterm-256color", cols, rows, 0, 0);
            try {
                ch.setEnv("TERM", "xterm-256color");
                ch.setEnv("LANG", "en_US.UTF-8");
                ch.setEnv("COLORTERM", "truecolor");
            } catch (Exception ignored) {
            }
            in = ch.getInputStream();
            out = ch.getOutputStream();
            ch.connect(10000);

            synchronized (sizeLock) {
                channel = ch;
                if (ptyCols != cols || ptyRows != rows) {
                    try {
                        ch.setPtySize(ptyCols, ptyRows, 0, 0);
                    } catch (Exception ignored) {
                    }
                }
            }

            connected = true;
            if (!running) {
                return;
            }
            listener.onConnected();

            byte[] buf = new byte[8192];
            int n;
            while (running && (n = in.read(buf)) != -1) {
                listener.onData(buf, n);
            }
        } catch (Exception e) {
            if (running && !connected) {
                listener.onError(describe(e));
            }
        } finally {
            boolean wasRunning = running;
            running = false;
            closeQuietly();
            if (wasRunning && connected) {
                listener.onClosed();
            }
        }
    }

    private String describe(Exception e) {
        String m = e.getMessage();
        if (m == null) {
            m = e.toString();
        }
        String low = m.toLowerCase();
        if (low.contains("auth fail") || low.contains("auth cancel") || low.contains("userauth")
                || low.contains("authentication failures") || low.contains("too many authentication")) {
            return "Неуспешно удостоверяване. Провери потребителя, паролата или ключа.";
        }
        if (low.contains("timeout") || low.contains("timed out")) {
            return "Изтече времето за свързване.";
        }
        if (low.contains("connection refused")) {
            return "Връзката е отказана от сървъра.";
        }
        if (low.contains("unknownhost") || low.contains("name or service not known")
                || low.contains("nodename") || low.contains("no address")) {
            return "Хостът не може да бъде намерен.";
        }
        if (low.contains("invalid privatekey") || low.contains("privatekey")
                || low.contains("passphrase") || low.contains("encrypted")) {
            return "Невалиден частен ключ или грешна парола за ключа.";
        }
        if (low.contains("algorithm negotiation")) {
            return "Неуспешно съгласуване на алгоритми със сървъра.";
        }
        if (low.contains("connection reset") || low.contains("broken pipe")
                || low.contains("end of io") || low.contains("socket closed")) {
            return "Връзката беше прекъсната от сървъра.";
        }
        if (low.contains("no route to host") || low.contains("network is unreachable")) {
            return "Няма мрежова връзка до сървъра.";
        }
        if (e instanceof JSchException && low.contains("reject")) {
            return "Сървърът отхвърли връзката (" + m + ").";
        }
        return m;
    }

    public void resize(int cols, int rows) {
        synchronized (sizeLock) {
            ptyCols = cols;
            ptyRows = rows;
            ChannelShell ch = channel;
            if (ch != null && ch.isConnected()) {
                try {
                    ch.setPtySize(cols, rows, 0, 0);
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void send(byte[] data) {
        if (data == null || data.length == 0 || !running) {
            return;
        }
        synchronized (writeLock) {
            OutputStream o = out;
            if (o != null) {
                try {
                    o.write(data);
                    o.flush();
                } catch (IOException ignored) {
                }
            }
        }
    }

    public void send(String text) {
        if (text != null) {
            send(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    public void close() {
        running = false;
        closeQuietly();
        if (thread != null) {
            thread.interrupt();
        }
    }

    private void closeQuietly() {
        ChannelShell ch;
        Session s;
        synchronized (sizeLock) {
            ch = channel;
            channel = null;
        }
        try {
            if (ch != null) {
                ch.disconnect();
            }
        } catch (Exception ignored) {
        }
        s = session;
        session = null;
        try {
            if (s != null) {
                s.disconnect();
            }
        } catch (Exception ignored) {
        }
    }
}
