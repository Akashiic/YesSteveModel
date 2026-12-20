package com.akashic.futura.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

class SkinTexturesTest {

    private static final String HASH = "1a4af718455d4aab528e7a61f86fa25e6a369d1768dcb13f7df319a713eb810b";

    private static String value(String json) {
        return Base64.getEncoder()
            .encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void readsMojangsTexturesValue() {
        // as sessionserver.mojang.com answers: http URL, slim in the metadata
        SkinTextures.Skin skin = SkinTextures.parse(
            value(
                "{\"timestamp\":1,\"profileId\":\"x\",\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/"
                    + HASH
                    + "\",\"metadata\":{\"model\":\"slim\"}},\"CAPE\":{\"url\":\"http://textures.minecraft.net/texture/ab\"}}}"));
        assertEquals("https://textures.minecraft.net/texture/" + HASH, skin.url, "fetched over https");
        assertTrue(skin.slim);
        assertEquals(HASH, skin.hash());
        SkinTextures.Skin wide = SkinTextures.parse(
            value("{\"textures\":{\"SKIN\":{\"url\":\"https://textures.minecraft.net/texture/" + HASH + "\"}}}"));
        assertFalse(wide.slim);
    }

    @Test
    void refusesWhatIsNotASkinOnMojangsServer() {
        assertNull(SkinTextures.parse(null));
        assertNull(SkinTextures.parse(""));
        assertNull(SkinTextures.parse("not base64 !!"));
        assertNull(SkinTextures.parse(value("[1,2]")));
        assertNull(SkinTextures.parse(value("{\"textures\":{}}")), "no skin");
        assertNull(
            SkinTextures.parse(value("{\"textures\":{\"SKIN\":{\"url\":\"https://evil.example/" + HASH + "\"}}}")));
        assertNull(
            SkinTextures
                .parse(value("{\"textures\":{\"SKIN\":{\"url\":\"https://textures.minecraft.net/texture/../x\"}}}")));
        assertNull(
            SkinTextures.parse(
                value(
                    "{\"textures\":{\"SKIN\":{\"url\":\"https://textures.minecraft.net.evil.example/texture/" + HASH
                        + "\"}}}")));
        assertFalse(SkinTextures.trusted("https://textures.minecraft.net/texture/" + HASH + "?x=1"));
        assertTrue(SkinTextures.trusted("https://textures.minecraft.net/texture/" + HASH));
    }
}
