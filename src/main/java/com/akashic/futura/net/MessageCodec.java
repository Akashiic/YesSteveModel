package com.akashic.futura.net;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.akashic.futura.model.ModelSource;

/**
 * Encodes and decodes {@link Message}s. Every payload starts with the type byte; numbers are big endian
 * ({@code DataOutput}); a string is an unsigned 16-bit byte length and strict UTF-8; a nullable string is a byte (0 or
 * 1) and then the string; a hash is 32 raw bytes; a UUID is two longs.
 *
 * <pre>
 * S_HELLO        int version, int revision, int modelCount, uuid self (the player's UUID on the server)
 * S_MODEL        int revision, hash id, str name, str tips, str license, u8 n, n × str author,
 *                u8 flags (1 restricted, 2 locked, 4 memory only: version 3), u16 n, n × (str path, int size, hash)
 * S_CATALOG_END  int revision
 * S_CHUNK        hash, int total, int offset, int length, length bytes
 * S_UNAVAILABLE  hash
 * S_STATE        u8 n, n × (uuid, nstr key, nstr texture)
 * S_EMOTE        uuid, nstr name (null: stop)
 * C_HELLO        int version
 * C_REQUEST      u16 n, n × hash
 * C_SELECT       nstr key (null: default model), nstr texture, bool initial (the saved local choice on joining)
 * C_EMOTE        nstr name (null: stop)
 * version 2:
 * S_ROAMING      uuid, bool reset, u8 n, n × (str name, float value)
 * S_SYNC         uuid, u8 n, n × float
 * S_PROJECTILE_OWNER int entity id, uuid owner (version 3)
 * S_ACCESS       bool reset, bool lists unlocked, u8 n, n × str key (version 4; n at most MAX_ACCESS_KEYS)
 * S_SKIN         uuid, nstr url (null: no skin; else SkinTextures.trusted), bool slim (version 5)
 * C_ROAMING      bool reset, u8 n, n × (str name, float value)
 * C_SYNC         u8 n, n × float
 * </pre>
 *
 * Roaming names are checked with {@link Protocol#validRoamingName} and not repeated in a message, at most
 * {@link Protocol#MAX_ROAMING_PER_MESSAGE} per message; every float is finite; a sync has at most
 * {@link Protocol#MAX_SYNC_ARGS} arguments. Never Molang source: names and numbers only.
 *
 * Decoding checks every limit of {@link Protocol} before allocating, rejects trailing bytes, messages from the wrong
 * side and unknown types, and checks a catalog entry's id against its files.
 */
public final class MessageCodec {

    private MessageCodec() {}

    // ---- Encoding ----

    /**
     * @throws IllegalArgumentException if a field is over its limit or the payload over {@link Protocol#MAX_PAYLOAD}
     */
    public static byte[] encode(Message m) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
        DataOutputStream out = new DataOutputStream(bytes);
        try {
            out.writeByte(m.type());
            write(m, out);
            out.flush();
        } catch (IOException e) {
            throw new IllegalStateException(e); // a ByteArrayOutputStream does not throw
        }
        byte[] payload = bytes.toByteArray();
        if (payload.length > Protocol.MAX_PAYLOAD) {
            throw new IllegalArgumentException("Message " + m.type() + " is " + payload.length + " bytes");
        }
        return payload;
    }

    private static void write(Message m, DataOutputStream out) throws IOException {
        switch (m.type()) {
            case Protocol.S_HELLO: {
                Message.ServerHello h = (Message.ServerHello) m;
                out.writeInt(h.version);
                out.writeInt(h.revision);
                out.writeInt(h.modelCount);
                writeUuid(h.self, out);
                break;
            }
            case Protocol.S_MODEL: {
                Message.ModelEntry e = (Message.ModelEntry) m;
                out.writeInt(e.revision);
                writeEntry(e.entry, out);
                break;
            }
            case Protocol.S_CATALOG_END:
                out.writeInt(((Message.CatalogEnd) m).revision);
                break;
            case Protocol.S_CHUNK: {
                Message.FileChunk c = (Message.FileChunk) m;
                check(c.data.length <= Protocol.CHUNK_DATA, "chunk too big");
                c.hash.writeTo(out);
                out.writeInt(c.total);
                out.writeInt(c.offset);
                out.writeInt(c.data.length);
                out.write(c.data);
                break;
            }
            case Protocol.S_UNAVAILABLE:
                ((Message.FileUnavailable) m).hash.writeTo(out);
                break;
            case Protocol.S_STATE: {
                List<Message.PlayerState> states = ((Message.PlayerStates) m).states;
                check(states.size() <= Protocol.MAX_STATES, "too many states");
                out.writeByte(states.size());
                for (Message.PlayerState s : states) {
                    writeUuid(s.player, out);
                    writeNullable(s.key, Protocol.MAX_KEY_BYTES, out);
                    writeNullable(s.texture, Protocol.MAX_TEXTURE_BYTES, out);
                }
                break;
            }
            case Protocol.S_EMOTE: {
                Message.Emote e = (Message.Emote) m;
                writeUuid(e.player, out);
                writeNullable(e.name, Protocol.MAX_ANIMATION_BYTES, out);
                break;
            }
            case Protocol.C_HELLO:
                out.writeInt(((Message.ClientHello) m).version);
                break;
            case Protocol.C_REQUEST: {
                List<Sha256> hashes = ((Message.RequestFiles) m).hashes;
                check(hashes.size() <= Protocol.MAX_REQUEST, "too many hashes");
                out.writeShort(hashes.size());
                for (Sha256 h : hashes) {
                    h.writeTo(out);
                }
                break;
            }
            case Protocol.C_SELECT: {
                Message.Select s = (Message.Select) m;
                writeNullable(s.key, Protocol.MAX_KEY_BYTES, out);
                writeNullable(s.texture, Protocol.MAX_TEXTURE_BYTES, out);
                out.writeBoolean(s.initial);
                break;
            }
            case Protocol.C_EMOTE:
                writeNullable(((Message.EmoteRequest) m).name, Protocol.MAX_ANIMATION_BYTES, out);
                break;
            case Protocol.S_ROAMING: {
                Message.Roaming r = (Message.Roaming) m;
                writeUuid(r.player, out);
                out.writeBoolean(r.reset);
                writeRoaming(r.values, out);
                break;
            }
            case Protocol.S_SYNC: {
                Message.Sync sync = (Message.Sync) m;
                writeUuid(sync.player, out);
                writeFloats(sync.args, out);
                break;
            }
            case Protocol.S_PROJECTILE_OWNER: {
                Message.ProjectileOwner o = (Message.ProjectileOwner) m;
                out.writeInt(o.entityId);
                writeUuid(o.owner, out);
                break;
            }
            case Protocol.S_ACCESS: {
                Message.Access a = (Message.Access) m;
                if (a.keys.size() > Protocol.MAX_ACCESS_KEYS) {
                    throw new IllegalArgumentException("Too many keys in one access message: " + a.keys.size());
                }
                out.writeBoolean(a.reset);
                out.writeBoolean(a.listsUnlocked);
                out.writeByte(a.keys.size());
                for (String key : a.keys) {
                    if (!Protocol.validKey(key)) {
                        throw new IllegalArgumentException("Bad model key: " + key);
                    }
                    writeString(key, Protocol.MAX_KEY_BYTES, out);
                }
                break;
            }
            case Protocol.S_SKIN: {
                Message.Skin k = (Message.Skin) m;
                if (k.url != null && !SkinTextures.trusted(k.url)) {
                    throw new IllegalArgumentException("Skin URL not on textures.minecraft.net: " + k.url);
                }
                writeUuid(k.player, out);
                writeNullable(k.url, Protocol.MAX_SKIN_URL_BYTES, out);
                out.writeBoolean(k.slim);
                break;
            }
            case Protocol.C_ROAMING: {
                Message.RoamingUpdate r = (Message.RoamingUpdate) m;
                out.writeBoolean(r.reset);
                writeRoaming(r.values, out);
                break;
            }
            case Protocol.C_SYNC:
                writeFloats(((Message.SyncRequest) m).args, out);
                break;
            default:
                throw new IllegalArgumentException("Unknown message type " + m.type());
        }
    }

    private static void writeEntry(CatalogEntry e, DataOutputStream out) throws IOException {
        e.id.writeTo(out);
        writeString(e.name, Protocol.MAX_NAME_BYTES, out);
        writeString(e.tips, Protocol.MAX_TIPS_BYTES, out);
        writeString(e.license, Protocol.MAX_LICENSE_BYTES, out);
        check(e.authors.size() <= Protocol.MAX_AUTHORS, "too many authors");
        out.writeByte(e.authors.size());
        for (String a : e.authors) {
            writeString(a, Protocol.MAX_AUTHOR_BYTES, out);
        }
        out.writeByte((e.restricted ? 1 : 0) | (e.locked ? 2 : 0) | (e.memoryOnly ? 4 : 0));
        check(!e.files.isEmpty() && e.files.size() <= Protocol.MAX_FILES, "file count");
        out.writeShort(e.files.size());
        for (FileRef f : e.files) {
            writeString(f.path, Protocol.MAX_PATH_BYTES, out);
            out.writeInt(f.size);
            f.hash.writeTo(out);
        }
    }

    private static void writeRoaming(Map<String, Float> values, DataOutputStream out) throws IOException {
        check(values.size() <= Protocol.MAX_ROAMING_PER_MESSAGE, "too many roaming variables");
        out.writeByte(values.size());
        for (Map.Entry<String, Float> e : values.entrySet()) {
            check(Protocol.validRoamingName(e.getKey()), "bad roaming name " + e.getKey());
            check(e.getValue() != null && finite(e.getValue()), "roaming value not finite");
            writeString(e.getKey(), Protocol.MAX_ROAMING_NAME_BYTES, out);
            out.writeFloat(e.getValue());
        }
    }

    private static void writeFloats(float[] values, DataOutputStream out) throws IOException {
        check(values.length <= Protocol.MAX_SYNC_ARGS, "too many sync arguments");
        out.writeByte(values.length);
        for (float v : values) {
            check(finite(v), "sync argument not finite");
            out.writeFloat(v);
        }
    }

    /** Whether a float is neither NaN nor infinite (Java 8 has no {@code Float.isFinite} on every target). */
    public static boolean finite(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v);
    }

    private static void writeUuid(UUID id, DataOutputStream out) throws IOException {
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
    }

    private static void writeString(String s, int maxBytes, DataOutputStream out) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        check(b.length <= maxBytes, "string over " + maxBytes + " bytes");
        out.writeShort(b.length);
        out.write(b);
    }

    private static void writeNullable(String s, int maxBytes, DataOutputStream out) throws IOException {
        out.writeBoolean(s != null);
        if (s != null) {
            writeString(s, maxBytes, out);
        }
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new IllegalArgumentException(what);
        }
    }

    /** Cuts a string to at most {@code maxBytes} of UTF-8 without splitting a character. */
    public static String truncate(String s, int maxBytes) {
        if (s == null) {
            return "";
        }
        if (s.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return s;
        }
        int bytes = 0;
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int len = cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
            if (bytes + len > maxBytes) {
                break;
            }
            bytes += len;
            i += Character.charCount(cp);
        }
        return s.substring(0, i);
    }

    // ---- Decoding ----

    /** Decodes a payload the server sent. */
    public static Message decodeFromServer(byte[] payload) throws ProtocolException {
        Message m = decode(payload);
        if (!m.fromServer()) {
            throw new ProtocolException("Client message " + m.type() + " from the server");
        }
        return m;
    }

    /** Decodes a payload a client sent. */
    public static Message decodeFromClient(byte[] payload) throws ProtocolException {
        Message m = decode(payload);
        if (m.fromServer()) {
            throw new ProtocolException("Server message " + m.type() + " from a client");
        }
        return m;
    }

    static Message decode(byte[] payload) throws ProtocolException {
        if (payload.length == 0 || payload.length > Protocol.MAX_PAYLOAD) {
            throw new ProtocolException("Payload of " + payload.length + " bytes");
        }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
        try {
            Message m = read(in.readUnsignedByte(), in);
            if (in.available() > 0) {
                throw new ProtocolException("Trailing bytes after message " + m.type());
            }
            return m;
        } catch (EOFException e) {
            throw new ProtocolException("Truncated message");
        } catch (ProtocolException e) {
            throw e;
        } catch (IOException e) {
            throw new ProtocolException("Unreadable message: " + e.getMessage());
        }
    }

    private static Message read(int type, DataInputStream in) throws IOException {
        switch (type) {
            case Protocol.S_HELLO: {
                int version = in.readInt();
                int revision = in.readInt();
                int count = in.readInt();
                range(count, 0, Protocol.MAX_MODELS, "model count");
                return new Message.ServerHello(version, revision, count, readUuid(in));
            }
            case Protocol.S_MODEL: {
                int revision = in.readInt();
                return new Message.ModelEntry(revision, readEntry(in));
            }
            case Protocol.S_CATALOG_END:
                return new Message.CatalogEnd(in.readInt());
            case Protocol.S_CHUNK: {
                Sha256 hash = readHash(in);
                int total = in.readInt();
                range(total, 0, Protocol.MAX_FILE_BYTES, "file size");
                int offset = in.readInt();
                range(offset, 0, total, "chunk offset");
                int length = in.readInt();
                range(length, 0, Math.min(Protocol.CHUNK_DATA, total - offset), "chunk length");
                byte[] data = new byte[length];
                in.readFully(data);
                return new Message.FileChunk(hash, total, offset, data);
            }
            case Protocol.S_UNAVAILABLE:
                return new Message.FileUnavailable(readHash(in));
            case Protocol.S_STATE: {
                int count = in.readUnsignedByte();
                range(count, 0, Protocol.MAX_STATES, "state count");
                List<Message.PlayerState> states = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    UUID player = readUuid(in);
                    String key = readKey(in);
                    String texture = readName(in, Protocol.MAX_TEXTURE_BYTES);
                    states.add(new Message.PlayerState(player, key, texture));
                }
                return new Message.PlayerStates(states);
            }
            case Protocol.S_EMOTE: {
                UUID player = readUuid(in);
                return new Message.Emote(player, readName(in, Protocol.MAX_ANIMATION_BYTES));
            }
            case Protocol.C_HELLO:
                return new Message.ClientHello(in.readInt());
            case Protocol.C_REQUEST: {
                int count = in.readUnsignedShort();
                range(count, 1, Protocol.MAX_REQUEST, "request count");
                List<Sha256> hashes = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    hashes.add(readHash(in));
                }
                return new Message.RequestFiles(hashes);
            }
            case Protocol.C_SELECT: {
                String key = readKey(in);
                String texture = readName(in, Protocol.MAX_TEXTURE_BYTES);
                int initial = in.readUnsignedByte();
                range(initial, 0, 1, "initial flag");
                return new Message.Select(key, texture, initial == 1);
            }
            case Protocol.C_EMOTE:
                return new Message.EmoteRequest(readName(in, Protocol.MAX_ANIMATION_BYTES));
            case Protocol.S_ROAMING: {
                UUID player = readUuid(in);
                boolean reset = readBool(in);
                return new Message.Roaming(player, reset, readRoaming(in));
            }
            case Protocol.S_SYNC: {
                UUID player = readUuid(in);
                return new Message.Sync(player, readFloats(in));
            }
            case Protocol.S_PROJECTILE_OWNER: {
                int entityId = in.readInt();
                return new Message.ProjectileOwner(entityId, readUuid(in));
            }
            case Protocol.S_ACCESS: {
                boolean reset = readBool(in);
                boolean listsUnlocked = readBool(in);
                int n = in.readUnsignedByte();
                range(n, 0, Protocol.MAX_ACCESS_KEYS, "access key count");
                List<String> keys = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    String key = readString(in, Protocol.MAX_KEY_BYTES);
                    if (!Protocol.validKey(key)) {
                        throw new ProtocolException("Bad model key: " + key);
                    }
                    keys.add(key);
                }
                return new Message.Access(reset, listsUnlocked, keys);
            }
            case Protocol.S_SKIN: {
                UUID player = readUuid(in);
                String url = readNullable(in, Protocol.MAX_SKIN_URL_BYTES);
                if (url != null && !SkinTextures.trusted(url)) {
                    throw new ProtocolException("Skin URL not on textures.minecraft.net");
                }
                return new Message.Skin(player, url, readBool(in));
            }
            case Protocol.C_ROAMING: {
                boolean reset = readBool(in);
                return new Message.RoamingUpdate(reset, readRoaming(in));
            }
            case Protocol.C_SYNC:
                return new Message.SyncRequest(readFloats(in));
            default:
                throw new ProtocolException("Unknown message type " + type);
        }
    }

    private static CatalogEntry readEntry(DataInputStream in) throws IOException {
        Sha256 id = readHash(in);
        String name = printable(readString(in, Protocol.MAX_NAME_BYTES), "name");
        String tips = readString(in, Protocol.MAX_TIPS_BYTES);
        String license = printable(readString(in, Protocol.MAX_LICENSE_BYTES), "license");
        int authorCount = in.readUnsignedByte();
        range(authorCount, 0, Protocol.MAX_AUTHORS, "author count");
        List<String> authors = new ArrayList<>(authorCount);
        for (int i = 0; i < authorCount; i++) {
            authors.add(printable(readString(in, Protocol.MAX_AUTHOR_BYTES), "author"));
        }
        int flags = in.readUnsignedByte();
        range(flags, 0, 7, "flags");
        int fileCount = in.readUnsignedShort();
        range(fileCount, 1, Protocol.MAX_FILES, "file count");
        List<FileRef> files = new ArrayList<>(fileCount);
        Set<String> paths = new HashSet<>();
        long total = 0;
        for (int i = 0; i < fileCount; i++) {
            String path = readString(in, Protocol.MAX_PATH_BYTES);
            if (!validPath(path) || !paths.add(path)) {
                throw new ProtocolException("Bad or repeated path: " + path);
            }
            int size = in.readInt();
            range(size, 0, Protocol.MAX_FILE_BYTES, "file size");
            total += size;
            if (total > Protocol.MAX_MODEL_BYTES) {
                throw new ProtocolException("Model over " + Protocol.MAX_MODEL_BYTES + " bytes");
            }
            files.add(new FileRef(path, size, readHash(in)));
        }
        if (!paths.contains("ysm.json")) {
            throw new ProtocolException("Model without ysm.json");
        }
        if (!CatalogEntry.computeId(files)
            .equals(id)) {
            throw new ProtocolException("Model id does not match its files");
        }
        return new CatalogEntry(
            id,
            name,
            tips,
            license,
            authors,
            (flags & 1) != 0,
            (flags & 2) != 0,
            (flags & 4) != 0,
            files);
    }

    /** A path as {@link ModelSource#clean} leaves it, without empty parts or control characters. */
    public static boolean validPath(String path) {
        if (path.isEmpty() || !Protocol.printable(path) || path.contains("//") || path.endsWith("/")) {
            return false;
        }
        try {
            return ModelSource.clean(path)
                .equals(path);
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean readBool(DataInputStream in) throws IOException {
        int b = in.readUnsignedByte();
        range(b, 0, 1, "boolean");
        return b == 1;
    }

    private static Map<String, Float> readRoaming(DataInputStream in) throws IOException {
        int count = in.readUnsignedByte();
        range(count, 0, Protocol.MAX_ROAMING_PER_MESSAGE, "roaming count");
        Map<String, Float> values = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            String name = readString(in, Protocol.MAX_ROAMING_NAME_BYTES);
            if (!Protocol.validRoamingName(name) || values.containsKey(name)) {
                throw new ProtocolException("Bad or repeated roaming name");
            }
            float value = in.readFloat();
            if (!finite(value)) {
                throw new ProtocolException("Roaming value not finite");
            }
            values.put(name, value);
        }
        return values;
    }

    private static float[] readFloats(DataInputStream in) throws IOException {
        int count = in.readUnsignedByte();
        range(count, 0, Protocol.MAX_SYNC_ARGS, "sync argument count");
        float[] values = new float[count];
        for (int i = 0; i < count; i++) {
            values[i] = in.readFloat();
            if (!finite(values[i])) {
                throw new ProtocolException("Sync argument not finite");
            }
        }
        return values;
    }

    private static String readKey(DataInputStream in) throws IOException {
        String key = readNullable(in, Protocol.MAX_KEY_BYTES);
        if (key != null && !Protocol.validKey(key)) {
            throw new ProtocolException("Bad model key: " + key);
        }
        return key;
    }

    private static String readName(DataInputStream in, int maxBytes) throws IOException {
        String s = readNullable(in, maxBytes);
        return s == null ? null : printable(s, "name");
    }

    private static String printable(String s, String what) throws ProtocolException {
        if (!Protocol.printable(s)) {
            throw new ProtocolException("Control character in " + what);
        }
        return s;
    }

    private static UUID readUuid(DataInputStream in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    private static Sha256 readHash(DataInputStream in) throws IOException {
        byte[] raw = new byte[Sha256.BYTES];
        in.readFully(raw);
        return Sha256.wrap(raw);
    }

    private static String readNullable(DataInputStream in, int maxBytes) throws IOException {
        int present = in.readUnsignedByte();
        range(present, 0, 1, "null flag");
        return present == 0 ? null : readString(in, maxBytes);
    }

    private static String readString(DataInputStream in, int maxBytes) throws IOException {
        int length = in.readUnsignedShort();
        range(length, 0, maxBytes, "string length");
        byte[] raw = new byte[length];
        in.readFully(raw);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw))
                .toString();
        } catch (CharacterCodingException e) {
            throw new ProtocolException("Invalid UTF-8");
        }
    }

    private static void range(long value, long min, long max, String what) throws ProtocolException {
        if (value < min || value > max) {
            throw new ProtocolException(what + " " + value + " outside " + min + ".." + max);
        }
    }
}
