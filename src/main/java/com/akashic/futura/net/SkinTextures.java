package com.akashic.futura.net;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Pattern;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The {@code textures} property of a Minecraft profile: base64 of
 * {@code {"textures":{"SKIN":{"url":"...","metadata":{"model":"slim"}}}}}. Only skins on Mojang's texture server are
 * taken ({@code textures.minecraft.net/texture/<hash>}): a server sends players a URL their clients will fetch, and a
 * skin plugin (SkinsRestorer, MineSkin) puts its skins there too. No Minecraft classes.
 */
public final class SkinTextures {

    private static final Pattern TRUSTED = Pattern
        .compile("^https?://textures\\.minecraft\\.net/texture/[0-9a-fA-F]{16,128}$");

    /** A skin: where it is and whether it is drawn on the slim (Alex) arms. */
    public static final class Skin {

        public final String url;
        public final boolean slim;

        public Skin(String url, boolean slim) {
            this.url = url;
            this.slim = slim;
        }

        /** The texture hash, the last part of the URL. */
        public String hash() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Skin && ((Skin) o).url.equals(url) && ((Skin) o).slim == slim;
        }

        @Override
        public int hashCode() {
            return url.hashCode() * 31 + (slim ? 1 : 0);
        }

        @Override
        public String toString() {
            return (slim ? "slim " : "") + url;
        }
    }

    private SkinTextures() {}

    /** Whether a skin URL is one clients may download: Mojang's texture server, by hash. */
    public static boolean trusted(String url) {
        return url != null && url.length() <= Protocol.MAX_SKIN_URL_BYTES
            && TRUSTED.matcher(url)
                .matches();
    }

    /**
     * @param value the property's value (base64 JSON)
     * @return its skin, or null without one (no SKIN, a URL elsewhere, or not a textures value)
     */
    public static Skin parse(String value) {
        if (value == null || value.isEmpty() || value.length() > 16384) {
            return null;
        }
        try {
            String json = new String(
                Base64.getDecoder()
                    .decode(
                        value.trim()
                            .replace("\n", "")
                            .replace("\r", "")),
                StandardCharsets.UTF_8);
            JsonElement root = new JsonParser().parse(json);
            JsonObject textures = object(root.isJsonObject() ? root.getAsJsonObject() : null, "textures");
            JsonObject skin = object(textures, "SKIN");
            if (skin == null || !skin.has("url")
                || !skin.get("url")
                    .isJsonPrimitive()) {
                return null;
            }
            String url = skin.get("url")
                .getAsString();
            if (url.startsWith("http://")) {
                url = "https://" + url.substring("http://".length());
            }
            if (!trusted(url)) {
                return null;
            }
            JsonObject metadata = object(skin, "metadata");
            boolean slim = metadata != null && metadata.has("model")
                && metadata.get("model")
                    .isJsonPrimitive()
                && "slim".equalsIgnoreCase(
                    metadata.get("model")
                        .getAsString());
            return new Skin(url, slim);
        } catch (RuntimeException e) {
            return null; // bad base64 or JSON
        }
    }

    private static JsonObject object(JsonObject parent, String key) {
        if (parent == null || !parent.has(key)) {
            return null;
        }
        JsonElement e = parent.get(key);
        return e.isJsonObject() ? e.getAsJsonObject() : null;
    }
}
