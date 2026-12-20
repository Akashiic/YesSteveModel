package com.akashic.futura.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.akashic.futura.net.SkinTextures;

class SkinLookupTest {

    private static final String ID = "069a79f444e94726a5befca90e38aaf5";
    private static final String URL = "http://textures.minecraft.net/texture/292009a4925b58f02c77dadc3ecef07ea4c7472f64e0fdc32ce5522489362680";

    @Test
    void findsThePremiumSkinOfAName() throws IOException {
        List<String> asked = new ArrayList<>();
        SkinLookup lookup = new SkinLookup(url -> {
            asked.add(url);
            if (url.endsWith("/users/profiles/minecraft/Notch")) {
                return "{\"id\":\"" + ID + "\",\"name\":\"Notch\"}";
            }
            if (url.endsWith("/session/minecraft/profile/" + ID)) {
                String textures = "{\"textures\":{\"SKIN\":{\"url\":\"" + URL + "\"}}}";
                return "{\"id\":\"" + ID
                    + "\",\"name\":\"Notch\",\"properties\":[{\"name\":\"textures\",\"value\":\""
                    + Base64.getEncoder()
                        .encodeToString(textures.getBytes(StandardCharsets.UTF_8))
                    + "\"}]}";
            }
            return null;
        });
        SkinTextures.Skin skin = lookup.byName("Notch");
        assertEquals(URL.replace("http:", "https:"), skin.url);
        assertFalse(skin.slim);
        assertEquals(2, asked.size());
        assertTrue(
            asked.get(0)
                .startsWith("https://api.mojang.com/"));
        assertNull(lookup.byName("Ninguem_Aqui"), "no premium account with that name");
    }

    @Test
    void namesThatAreNotMinecraftNamesNeverReachAUrl() throws IOException {
        SkinLookup lookup = new SkinLookup(url -> { throw new AssertionError("asked " + url); });
        assertNull(lookup.byName("../../x"));
        assertNull(lookup.byName("a b"));
        assertNull(lookup.byName("seventeen_letters"));
        assertNull(lookup.byName(""));
        assertNull(lookup.byName(null));
    }

    @Test
    void badAnswersAreNoSkinAndFailuresAreErrors() throws IOException {
        assertNull(new SkinLookup(url -> "{\"id\":\"not-an-id\"}").byName("Notch"));
        assertNull(
            new SkinLookup(url -> url.contains("api.mojang") ? "{\"id\":\"" + ID + "\"}" : "{}").byName("Notch"));
        assertThrows(
            IOException.class,
            () -> new SkinLookup(url -> { throw new IOException("HTTP 429"); }).byName("Notch"));
    }
}
