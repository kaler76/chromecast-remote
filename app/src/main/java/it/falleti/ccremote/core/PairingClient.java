package it.falleti.ccremote.core;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Locale;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

/**
 * Pairing "Polo" (porta 6467). Flusso:
 * start() → il TV mostra un codice esadecimale di 6 caratteri → finish(codice).
 */
public final class PairingClient implements Closeable {

    public static final int PORT = 6467;

    // OuterMessage
    private static final int F_PROTOCOL_VERSION = 1, F_STATUS = 2, F_PAIRING_REQUEST = 10, F_PAIRING_REQUEST_ACK = 11,
            F_OPTIONS = 20, F_CONFIGURATION = 30, F_CONFIGURATION_ACK = 31, F_SECRET = 40, F_SECRET_ACK = 41;
    private static final int STATUS_OK = 200, STATUS_BAD_SECRET = 402;
    private static final int ENCODING_HEX = 3, ROLE_INPUT = 1, SYMBOL_LENGTH = 6;

    public static final class PairingException extends Exception {
        public final boolean badCode;

        PairingException(String msg, boolean badCode) {
            super(msg);
            this.badCode = badCode;
        }
    }

    private final SSLContext ctx;
    private final X509Certificate clientCert;
    private final int port;
    private SSLSocket socket;
    private InputStream in;
    private OutputStream out;
    private X509Certificate serverCert;

    public PairingClient(SSLContext ctx, X509Certificate clientCert) {
        this(ctx, clientCert, PORT);
    }

    public PairingClient(SSLContext ctx, X509Certificate clientCert, int port) {
        this.ctx = ctx;
        this.clientCert = clientCert;
        this.port = port;
    }

    public void start(String host, String clientName) throws Exception {
        socket = (SSLSocket) ctx.getSocketFactory().createSocket();
        socket.connect(new InetSocketAddress(host, port), 6000);
        socket.setSoTimeout(15000);
        socket.startHandshake();
        serverCert = (X509Certificate) socket.getSession().getPeerCertificates()[0];
        in = socket.getInputStream();
        out = socket.getOutputStream();

        send(outer().message(F_PAIRING_REQUEST, new Proto.Writer()
                .string(1, "atvremote")
                .string(2, clientName)));
        expect(F_PAIRING_REQUEST_ACK);

        send(outer().message(F_OPTIONS, new Proto.Writer()
                .message(1, encoding())
                .varint(3, ROLE_INPUT)));
        expect(F_OPTIONS);

        send(outer().message(F_CONFIGURATION, new Proto.Writer()
                .message(1, encoding())
                .varint(2, ROLE_INPUT)));
        expect(F_CONFIGURATION_ACK);
        // Ora il TV mostra il codice. Lasciamo tempo all'utente per digitarlo.
        socket.setSoTimeout(0);
    }

    /**
     * Invia il codice. Se il codice è palesemente errato (verifica locale sul primo byte dell'hash)
     * lancia PairingException con badCode=true senza chiudere la connessione: si può riprovare.
     */
    public void finish(String rawCode) throws Exception {
        String code = rawCode.trim().toUpperCase(Locale.ROOT);
        if (!code.matches("[0-9A-F]{6}")) throw new PairingException("Il codice deve avere 6 caratteri (0-9, A-F)", true);
        byte[] hash = secret(clientCert, serverCert, code);
        if ((hash[0] & 0xFF) != Integer.parseInt(code.substring(0, 2), 16)) {
            throw new PairingException("Codice errato, ricontrolla quello mostrato sul TV", true);
        }
        socket.setSoTimeout(15000);
        send(outer().message(F_SECRET, new Proto.Writer().bytes(1, hash)));
        expect(F_SECRET_ACK);
        close();
    }

    static byte[] secret(X509Certificate client, X509Certificate server, String code) throws Exception {
        RSAPublicKey c = (RSAPublicKey) client.getPublicKey();
        RSAPublicKey s = (RSAPublicKey) server.getPublicKey();
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(unsigned(c.getModulus()));
        md.update(unsigned(c.getPublicExponent()));
        md.update(unsigned(s.getModulus()));
        md.update(unsigned(s.getPublicExponent()));
        md.update(hex(code.substring(2)));
        return md.digest();
    }

    private static byte[] unsigned(BigInteger v) {
        byte[] b = v.toByteArray();
        int i = 0;
        while (i < b.length - 1 && b[i] == 0) i++;
        return Arrays.copyOfRange(b, i, b.length);
    }

    private static byte[] hex(String s) {
        byte[] r = new byte[s.length() / 2];
        for (int i = 0; i < r.length; i++) r[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return r;
    }

    private static Proto.Writer encoding() {
        return new Proto.Writer().varint(1, ENCODING_HEX).varint(2, SYMBOL_LENGTH);
    }

    private static Proto.Writer outer() {
        return new Proto.Writer().varint(F_PROTOCOL_VERSION, 2).varint(F_STATUS, STATUS_OK);
    }

    private void send(Proto.Writer w) throws IOException {
        Proto.writeDelimited(out, w.toByteArray());
    }

    private Proto.Message expect(int field) throws Exception {
        Proto.Message m = Proto.Message.parse(Proto.readDelimited(in));
        long status = m.getLong(F_STATUS, 0);
        if (status == STATUS_BAD_SECRET) throw new PairingException("Codice rifiutato dal TV", true);
        if (status != STATUS_OK) throw new PairingException("Il TV ha risposto con stato " + status, false);
        if (!m.has(field)) throw new PairingException("Risposta inattesa dal TV durante il pairing", false);
        return m;
    }

    @Override
    public void close() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
    }
}
