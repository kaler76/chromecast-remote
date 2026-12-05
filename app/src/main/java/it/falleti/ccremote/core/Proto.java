package it.falleti.ccremote.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Encoder/decoder protobuf minimale (wire format) per i messaggi Android TV Remote v2. */
public final class Proto {

    private Proto() {}

    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        public Writer varint(int field, long value) {
            tag(field, 0);
            raw(value);
            return this;
        }

        public Writer bytes(int field, byte[] b) {
            tag(field, 2);
            raw(b.length);
            out.write(b, 0, b.length);
            return this;
        }

        public Writer string(int field, String s) {
            return bytes(field, s.getBytes(StandardCharsets.UTF_8));
        }

        public Writer message(int field, Writer w) {
            return bytes(field, w.toByteArray());
        }

        private void tag(int field, int wireType) {
            raw(((long) field << 3) | wireType);
        }

        private void raw(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }

        public byte[] toByteArray() {
            return out.toByteArray();
        }
    }

    public static final class Message {
        private final Map<Integer, List<Object>> fields = new HashMap<>();

        public static Message parse(byte[] d) throws IOException {
            Message m = new Message();
            int[] pos = {0};
            while (pos[0] < d.length) {
                long key = readVarint(d, pos);
                int field = (int) (key >>> 3);
                int wt = (int) (key & 7);
                Object val;
                switch (wt) {
                    case 0:
                        val = readVarint(d, pos);
                        break;
                    case 1:
                        skip(d, pos, 8);
                        continue;
                    case 2: {
                        int len = (int) readVarint(d, pos);
                        if (len < 0 || pos[0] + len > d.length) throw new IOException("Lunghezza campo non valida");
                        byte[] b = new byte[len];
                        System.arraycopy(d, pos[0], b, 0, len);
                        pos[0] += len;
                        val = b;
                        break;
                    }
                    case 5:
                        skip(d, pos, 4);
                        continue;
                    default:
                        throw new IOException("Wire type non supportato: " + wt);
                }
                m.fields.computeIfAbsent(field, k -> new ArrayList<>()).add(val);
            }
            return m;
        }

        public boolean has(int field) {
            return fields.containsKey(field);
        }

        public long getLong(int field, long def) {
            List<Object> l = fields.get(field);
            if (l == null || !(l.get(0) instanceof Long)) return def;
            return (Long) l.get(0);
        }

        public byte[] getBytes(int field) {
            List<Object> l = fields.get(field);
            if (l == null || !(l.get(0) instanceof byte[])) return null;
            return (byte[]) l.get(0);
        }

        public String getString(int field, String def) {
            byte[] b = getBytes(field);
            return b == null ? def : new String(b, StandardCharsets.UTF_8);
        }

        /** Restituisce il sotto-messaggio, oppure un messaggio vuoto se assente. */
        public Message getMessage(int field) throws IOException {
            byte[] b = getBytes(field);
            return b == null ? new Message() : parse(b);
        }

        private static long readVarint(byte[] d, int[] pos) throws IOException {
            long result = 0;
            int shift = 0;
            while (shift < 64) {
                if (pos[0] >= d.length) throw new IOException("Varint troncato");
                int b = d[pos[0]++] & 0xFF;
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) return result;
                shift += 7;
            }
            throw new IOException("Varint troppo lungo");
        }

        private static void skip(byte[] d, int[] pos, int n) throws IOException {
            if (pos[0] + n > d.length) throw new IOException("Campo troncato");
            pos[0] += n;
        }
    }

    /** Scrive un messaggio preceduto dalla sua lunghezza in varint. */
    public static void writeDelimited(OutputStream os, byte[] msg) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(msg.length + 5);
        long v = msg.length;
        while ((v & ~0x7FL) != 0) {
            buf.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        buf.write((int) v);
        buf.write(msg, 0, msg.length);
        os.write(buf.toByteArray());
        os.flush();
    }

    public static byte[] readDelimited(InputStream is) throws IOException {
        long len = 0;
        int shift = 0;
        while (true) {
            int b = is.read();
            if (b < 0) throw new EOFException("Connessione chiusa dal TV");
            len |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
            if (shift > 28) throw new IOException("Lunghezza messaggio non valida");
        }
        if (len > 1 << 20) throw new IOException("Messaggio troppo grande");
        byte[] data = new byte[(int) len];
        int off = 0;
        while (off < data.length) {
            int r = is.read(data, off, data.length - off);
            if (r < 0) throw new EOFException("Connessione chiusa dal TV");
            off += r;
        }
        return data;
    }
}
