package com.akashic.futura.anim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import org.junit.jupiter.api.Test;

import com.akashic.futura.model.ClasspathModelSource;
import com.akashic.futura.model.LoadedModel;
import com.akashic.futura.model.ModelLoader;

/** Carry On's carrying, as YSM 1.20 plays it, driven by the external state {@link CarryOnStates#KEY}. */
class CarryOnStatesTest {

    private static ModelAnimations load(String rel) throws IOException {
        LoadedModel model = ModelLoader.load(new ClasspathModelSource("/assets/futura3d/builtin/" + rel + "/"));
        return ModelAnimations.compile(model);
    }

    @Test
    void theValuesNameTheAnimations() {
        assertEquals("carryon:player", CarryOnStates.carrying(CarryOnStates.PLAYER));
        assertEquals("carryon:entity", CarryOnStates.carrying(CarryOnStates.ENTITY));
        assertEquals("carryon:block", CarryOnStates.carrying(CarryOnStates.BLOCK));
        assertNull(CarryOnStates.carrying(CarryOnStates.PRINCESS));
        assertNull(CarryOnStates.carrying(null));
        assertTrue(CarryOnStates.carried(CarryOnStates.PRINCESS));
        assertFalse(CarryOnStates.carried(CarryOnStates.PLAYER));
        assertNull(CarryOnStates.value("chest"));
        assertNull(CarryOnStates.value(null));
        assertEquals(CarryOnStates.PRINCESS, CarryOnStates.value("princess"));
    }

    @Test
    void theRiderIsACopy() {
        float[] rider = CarryOnStates.rider();
        rider[0] = 99;
        assertEquals(0.4f, CarryOnStates.rider()[0], 0);
    }

    @Test
    void theDefaultPrincessIsScaledToTheModelsSize() {
        assertEquals(0.7f, CarryOnStates.princessScale(0.7f, 1f), 1e-6);
        assertEquals(1f, CarryOnStates.princessScale(0.7f, 0.7f), 0);
        assertEquals(1f, CarryOnStates.princessScale(0.7f, 0f), 0);
    }

    @Test
    void theCarrierPlaysCarryOnPlayerAndTheCarriedPrincess() throws IOException {
        ModelAnimations anims = load("default");
        PlayerAnimator carrier = new PlayerAnimator(anims);
        PlayerAnimator carried = new PlayerAnimator(anims);
        PlayerSnapshot c = snapshot(CarryOnStates.PLAYER, false);
        PlayerSnapshot r = snapshot(CarryOnStates.PRINCESS, true);
        run(carrier, c);
        run(carried, r);
        assertEquals("carryon:player", carrier.playing(PlayerControllers.CATEGORY + ".carry_on"));
        assertEquals(CarryOnStates.PRINCESS_ANIMATION, carried.playing(PlayerControllers.CATEGORY + ".vehicle"));

        c.external.set(CarryOnStates.KEY, null);
        run(carrier, c);
        assertNull(carrier.playing(PlayerControllers.CATEGORY + ".carry_on"));
    }

    @Test
    void steveFallsBackToTheDefaultPrincessAtItsSize() throws IOException {
        ModelAnimations steve = load("misc/2_steve");
        ModelAnimations fox = load("wine_fox/07_jk");
        assertEquals(0.7f, steve.princessScale, 1e-6);
        assertEquals(1f, fox.princessScale, 0);
        assertEquals(1f, load("default").princessScale, 0);

        PlayerAnimator carried = new PlayerAnimator(steve);
        run(carried, snapshot(CarryOnStates.PRINCESS, true));
        int o = steve.root * BonePose.FLOATS;
        // the default's Root position, 25.5 pixels up, at the default model's size
        assertEquals(25.5f * 0.7f / 16f, carried.pose().values[o + 4], 1e-3);
    }

    private static PlayerSnapshot snapshot(String carry, boolean riding) {
        PlayerSnapshot s = new PlayerSnapshot();
        s.external = new ExternalStates.Entry();
        s.external.set(CarryOnStates.KEY, carry);
        if (riding) {
            s.riding = true;
            s.vehicleKind = PlayerInputs.VehicleKind.OTHER;
            s.riderSits = true;
        }
        return s;
    }

    private static void run(PlayerAnimator a, PlayerSnapshot s) {
        int start = s.ticksExisted;
        for (int frame = 0; frame < 60; frame++) {
            s.ticksExisted = start + frame / 3;
            s.partialTicks = (frame % 3) / 3f;
            a.update(s, s.ticksExisted + s.partialTicks);
        }
    }
}
