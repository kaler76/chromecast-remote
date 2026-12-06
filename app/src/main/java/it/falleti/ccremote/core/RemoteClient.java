package it.falleti.ccremote.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/** Canale di controllo (porta 6466): tasti, avvio app, testo, volume. Callback su thread di rete. */
public final class RemoteClient {

    public static final int PORT = 6466;

    // RemoteMessage
    private static final int F_CONFIGURE = 1, F_SET_ACTIVE = 2, F_ERROR = 3, F_PING_REQ = 8, F_PING_RESP = 9,
            F_KEY_INJECT = 10, F_IME_KEY_INJECT = 20, F_IME_BATCH_EDIT = 21, F_IME_SHOW = 22, F_START = 40,
            F_SET_VOLUME = 50, F_APP_LINK = 90;

    // Feature: PING | KEY | IME | POWER | VOLUME | APP_LINK
    private static final int FEATURES = 1 | 2 | 4 | 32 | 64 | 512;

    public static final int SHORT = 3, START_LONG = 1, END_LONG = 2;

    public interface Listener {
        void onConnected(String vendor, String model);

        void onPairingRequired();

        void onDisconnected(String reason);

        void onPowerState(boolean on);

        void onVolume(int level, int max, boolean muted);

        void onCurrentApp(String packageName);
    }

    private final SSLContext ctx;
    private final String host;
    private final int port;
    private final String phoneModel;
    private final String phoneVendor;
    private final Listener listener;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();

    private volatile SSLSocket socket;
    private volatile OutputStream out;
    private volatile boolean closed;
    private volatile boolean configured;
    private volatile long imeCounter, imeFieldCounter;
    private boolean hasImeCounter, hasImeFieldCounter;

    public RemoteClient(SSLContext ctx, String host, String phoneModel, String phoneVendor, Listener listener) {
        this(ctx, host, PORT, phoneModel, phoneVendor, listener);
    }

    public RemoteClient(SSLContext ctx, String host, int port, String phoneModel, String phoneVendor, Listener listener) {
        this.ctx = ctx;
        this.host = host;
        this.port = port;
        this.phoneModel = phoneModel;
        this.phoneVendor = phoneVendor;
        this.listener = listener;
    }

    public void connect() {
        Thread t = new Thread(this::run, "atv-remote");
        t.setDaemon(true);
        t.start();
    }

    public boolean isReady() {
        return configured && !closed;
    }

    private void run() {
        boolean tcpConnected = false;
        try {
            SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket();
            socket = s;
            s.connect(new InetSocketAddress(host, port), 6000);
            tcpConnected = true;
            s.setSoTimeout(20000); // il TV invia un ping ogni ~5 s
            s.startHandshake();
            out = s.getOutputStream();
            InputStream in = s.getInputStream();
            while (!closed) handle(Proto.Message.parse(Proto.readDelimited(in)));
        } catch (Exception e) {
            if (closed) return;
            closed = true;
            closeSocket();
            if (tcpConnected && !configured && (e instanceof SSLException || e instanceof IOException)
                    && !(e instanceof SocketTimeoutException)) {
                // Il TV rifiuta il nostro certificato: dispositivo non (più) abbinato.
                listener.onPairingRequired();
            } else {
                listener.onDisconnected(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            }
        } finally {
            writer.shutdown();
        }
    }

    private void handle(Proto.Message m) throws IOException {
        if (m.has(F_CONFIGURE)) {
            Proto.Message info = m.getMessage(F_CONFIGURE).getMessage(2);
            send(new Proto.Writer().message(F_CONFIGURE, new Proto.Writer()
                    .varint(1, FEATURES)
                    .message(2, new Proto.Writer()
                            .string(1, phoneModel)
                            .string(2, phoneVendor)
                            .varint(3, 1)
                            .string(4, "1")
                            .string(5, "atvremote")
                            .string(6, "1.0.0"))));
            configured = true;
            listener.onConnected(info.getString(2, ""), info.getString(1, ""));
        } else if (m.has(F_SET_ACTIVE)) {
            send(new Proto.Writer().message(F_SET_ACTIVE, new Proto.Writer().varint(1, FEATURES)));
        } else if (m.has(F_PING_REQ)) {
            long v = m.getMessage(F_PING_REQ).getLong(1, 0);
            send(new Proto.Writer().message(F_PING_RESP, new Proto.Writer().varint(1, v)));
        } else if (m.has(F_START)) {
            listener.onPowerState(m.getMessage(F_START).getLong(1, 0) != 0);
        } else if (m.has(F_SET_VOLUME)) {
            Proto.Message v = m.getMessage(F_SET_VOLUME);
            listener.onVolume((int) v.getLong(7, 0), (int) v.getLong(6, 0), v.getLong(8, 0) != 0);
        } else if (m.has(F_IME_KEY_INJECT)) {
            Proto.Message k = m.getMessage(F_IME_KEY_INJECT);
            Proto.Message app = k.getMessage(1);
            imeCounter = app.getLong(1, 0);
            imeFieldCounter = k.getMessage(2).getLong(1, 0);
            hasImeCounter = imeCounter != 0;
            hasImeFieldCounter = imeFieldCounter != 0;
            String pkg = app.getString(12, "");
            if (!pkg.isEmpty()) listener.onCurrentApp(pkg);
        } else if (m.has(F_IME_SHOW)) {
            Proto.Message show = m.getMessage(F_IME_SHOW);
            if (show.has(2)) {
                imeFieldCounter = show.getMessage(2).getLong(1, 0);
                hasImeFieldCounter = true;
            }
        } else if (m.has(F_IME_BATCH_EDIT)) {
            Proto.Message b = m.getMessage(F_IME_BATCH_EDIT);
            if (!hasImeCounter) imeCounter = b.getLong(1, 0);
            if (!hasImeFieldCounter) imeFieldCounter = b.getLong(2, 0);
        } else if (m.has(F_ERROR)) {
            // Errore lato TV su un comando: ignorato, la sessione resta valida.
        }
    }

    // ---------------------------------------------------------------- comandi

    public void sendKey(int keyCode) {
        sendKey(keyCode, SHORT);
    }

    public void sendKey(int keyCode, int direction) {
        sendAsync(new Proto.Writer().message(F_KEY_INJECT, new Proto.Writer()
                .varint(1, keyCode)
                .varint(2, direction)));
    }

    public void launchApp(String appLink) {
        sendAsync(new Proto.Writer().message(F_APP_LINK, new Proto.Writer().string(1, appLink)));
    }

    /** Inserisce testo nel campo attivo sul TV (tastiera a schermo aperta). */
    public void sendText(String text) {
        if (text == null || text.isEmpty()) return;
        if (imeCounter == 0 && imeFieldCounter == 0) {
            // Nessun campo di testo segnalato dal TV: digitazione tasto per tasto.
            for (char ch : text.toLowerCase(java.util.Locale.ROOT).toCharArray()) {
                int k = charToKey(ch);
                if (k > 0) sendKey(k);
            }
            return;
        }
        int len = text.length();
        sendAsync(new Proto.Writer().message(F_IME_BATCH_EDIT, new Proto.Writer()
                .varint(1, imeCounter)
                .varint(2, imeFieldCounter)
                .message(3, new Proto.Writer()
                        .varint(1, 1)
                        .message(2, new Proto.Writer()
                                .varint(1, len)
                                .varint(2, len)
                                .string(3, text)))));
    }

    static int charToKey(char c) {
        if (c >= 'a' && c <= 'z') return 29 + (c - 'a');
        if (c >= '0' && c <= '9') return 7 + (c - '0');
        switch (c) {
            case ' ': return 62;
            case '.': return 56;
            case ',': return 55;
            case '-': return 69;
            case '=': return 70;
            case '@': return 77;
            case '/': return 76;
            case '+': return 81;
            case '*': return 17;
            case '#': return 18;
            case ';': return 74;
            case '\'': return 75;
            default: return -1;
        }
    }

    private void sendAsync(Proto.Writer w) {
        if (!isReady()) return;
        byte[] data = w.toByteArray();
        try {
            writer.execute(() -> {
                try {
                    send(data);
                } catch (IOException ignored) {
                    // la chiusura viene segnalata dal thread di lettura
                }
            });
        } catch (Exception ignored) {
            // executor già chiuso
        }
    }

    private void send(Proto.Writer w) throws IOException {
        send(w.toByteArray());
    }

    private void send(byte[] data) throws IOException {
        OutputStream o = out;
        if (o == null) throw new IOException("Non connesso");
        synchronized (this) {
            Proto.writeDelimited(o, data);
        }
    }

    /** Chiude la connessione. Sicuro da chiamare dal thread UI: la chiusura TLS avviene in background. */
    public void close() {
        closed = true;
        writer.shutdownNow();
        Thread t = new Thread(this::closeSocket, "atv-close");
        t.setDaemon(true);
        t.start();
    }

    private void closeSocket() {
        try {
            SSLSocket s = socket;
            if (s != null) s.close();
        } catch (Exception ignored) {
        }
    }
}
