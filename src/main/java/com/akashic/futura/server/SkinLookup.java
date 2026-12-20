package com.akashic.futura.server;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import com.akashic.futura.net.SkinTextures;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A player's skin by his name, from Mojang (the premium account with that name): for offline-mode servers, where a
 * player's profile has no {@code textures} (no proxy forwarding them, no skin plugin). Two requests: the name's UUID
 * ({@code api.mojang.com}), then its profile ({@code sessionserver.mojang.com}). Blocking: run it off the server
 * thread. No Minecraft classes.
 */
public final class SkinLookup {

    /** A GET: the body of a 200 answer, null for 204 or 404 (no such player). */
    public interface Http {

        String get(String url) throws IOException;
    }

    /** Minecraft names: what Mojang accepts, so nothing else ever goes into a URL. */
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9_]{1,16}$");
    private static final Pattern ID = Pattern.compile("^[0-9a-fA-F]{32}$");
    private static final int MAX_BODY = 64 * 1024;

    private final Http http;

    public SkinLookup(Http http) {
        this.http = http;
    }

    /** Over the network, with the JDK's own HTTP client. */
    public static SkinLookup mojang() {
        return new SkinLookup(SkinLookup::httpGet);
    }

    public static boolean validName(String name) {
        return name != null && NAME.matcher(name)
            .matches();
    }

    /**
     * @return the skin of the premium account named {@code name}, or null if there is none (no such account, or it has
     *         no skin)
     * @throws IOException the lookup failed (network, Mojang's rate limit): try again later
     */
    public SkinTextures.Skin byName(String name) throws IOException {
        if (!validName(name)) {
            return null;
        }
        String idBody = http.get("https://api.mojang.com/users/profiles/minecraft/" + name);
        String id = idBody == null ? null : string(parse(idBody), "id");
        if (id == null || !ID.matcher(id)
            .matches()) {
            return null;
        }
        String profile = http.get("https://sessionserver.mojang.com/session/minecraft/profile/" + id);
        return profile == null ? null : SkinTextures.parse(texturesOf(profile));
    }

    /** The {@code textures} property's value in a profile JSON, or null. */
    static String texturesOf(String profileJson) {
        JsonObject root = parse(profileJson);
        if (root == null || !root.has("properties")
            || !root.get("properties")
                .isJsonArray()) {
            return null;
        }
        JsonArray properties = root.getAsJsonArray("properties");
        for (JsonElement e : properties) {
            if (e.isJsonObject() && "textures".equals(string(e.getAsJsonObject(), "name"))) {
                return string(e.getAsJsonObject(), "value");
            }
        }
        return null;
    }

    private static JsonObject parse(String json) {
        try {
            JsonElement e = new JsonParser().parse(json);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String string(JsonObject o, String key) {
        if (o == null || !o.has(key)
            || !o.get(key)
                .isJsonPrimitive()) {
            return null;
        }
        return o.get(key)
            .getAsString();
    }

    private static String httpGet(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8_000);
        c.setReadTimeout(8_000);
        c.setRequestProperty("User-Agent", "futura3d");
        try {
            int code = c.getResponseCode();
            if (code == 204 || code == 404) {
                return null;
            }
            if (code != 200) {
                throw new IOException("HTTP " + code + " from " + new URL(url).getHost());
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (out.size() + n > MAX_BODY) {
                        throw new IOException("answer over " + MAX_BODY + " bytes");
                    }
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }
}
