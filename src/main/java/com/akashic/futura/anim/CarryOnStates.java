/*
 * Adapted from Yes Steve Model (https://github.com/YesSteveModel/YesSteveModel, branch dev/1.20, commit 15c2c25),
 * src/main/java/com/elfmcys/ysm/client/compat/carryon/ (CarryOnPredicate, CarryOnInnerCompat) and the Carry On
 * branch of src/main/java/com/elfmcys/ysm/client/animation/predicate/VehiclePredicate.java, Apache License 2.0.
 * Changes: Carry On's data is not read (there is no Carry On on 1.7.10); another mod says who carries what and who is
 * carried through the external state {@link #KEY} (FuturaModels.setCarryOn, API 9).
 */
package com.akashic.futura.anim;

/**
 * Carrying as YSM plays it with the mod Carry On (API 9): whoever carries plays the model's {@code carryon:player}
 * ({@code carryon:entity}, {@code carryon:block}) on the {@code carry_on} controller, over the walk, so he walks
 * with his arms full; whoever is carried in someone's arms plays {@code carryon:princess} on the vehicle controller,
 * as a rider. The animations are the model's own, or the default model's (which every model falls back to). Kept as
 * the external state {@link #KEY}. Without Minecraft.
 */
public final class CarryOnStates {

    /** The external state's key. */
    public static final String KEY = "carry_on";
    /** Carries a player in his arms. */
    public static final String PLAYER = "player";
    /** Carries a mob or an animal. */
    public static final String ENTITY = "entity";
    /** Carries a block (a chest, a spawner). */
    public static final String BLOCK = "block";
    /** Is carried in someone's arms. */
    public static final String PRINCESS = "princess";

    /**
     * Where the model of the one who is carried is drawn, from the carrier's feet, in blocks: up, and forward along
     * the carrier's body yaw. Found by eye with the render harness ("only carry") on the default model and the
     * wine_fox ones, which were made for Carry On's own rider position: the back and the knees on the forearms of
     * {@code carryon:player}.
     */
    private static final float[] RIDER = { 0.4f, 0.4f };

    /** {@link #RIDER}, a copy. */
    public static float[] rider() {
        return RIDER.clone();
    }

    /** The animation the carried one plays. */
    public static final String PRINCESS_ANIMATION = "carryon:princess";

    private CarryOnStates() {}

    /**
     * The value of {@link #KEY} for a type ({@code player}, {@code entity}, {@code block} or {@code princess}), or
     * null.
     */
    public static String value(String type) {
        if (PLAYER.equals(type) || ENTITY.equals(type) || BLOCK.equals(type) || PRINCESS.equals(type)) {
            return type;
        }
        return null;
    }

    /**
     * The animation whoever carries plays ({@code carryon:player}...), or null when the value says he carries nothing.
     */
    public static String carrying(String value) {
        return PLAYER.equals(value) || ENTITY.equals(value) || BLOCK.equals(value) ? "carryon:" + value : null;
    }

    /** Whether the value says the player is carried. */
    public static boolean carried(String value) {
        return PRINCESS.equals(value);
    }

    /**
     * What the positions of the default model's {@code carryon:princess} are multiplied by on a model that has none of
     * its own. They are the default model's pixels, drawn at its {@code height_scale} (0.7): on a model drawn at 1
     * (Steve and Alex) they would lift him half a block above the arms. The rotations are left as they are. Not in
     * upstream (there those models float the same way).
     *
     * @param defaultScale the default model's {@code height_scale}
     * @param modelScale   the model's {@code height_scale}
     */
    public static float princessScale(float defaultScale, float modelScale) {
        return modelScale > 0 && defaultScale > 0 ? defaultScale / modelScale : 1f;
    }

    /** The value of {@link #KEY} among a player's states, or null. */
    public static String of(ExternalStates.Entry states) {
        return states == null ? null : states.get(KEY);
    }
}
