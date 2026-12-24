package com.akashic.futura.client;

import java.lang.reflect.Method;

import net.minecraft.entity.player.EntityPlayer;

import com.akashic.futura.Futura3D;

/**
 * The pose Et Futurum Chrono ({@code etfuturum}) gives a player: it backports the 1.13+ swimming and crawling poses
 * (hitbox, movement, server sync) and draws them on the vanilla biped, which a player model replaces. Akashic Player
 * Backport ({@code akashicplayer}) did the same before; where it is still installed Chrono leaves the poses to it. Both
 * are read by reflection ({@code PlayerPoseAPI.getPose}, {@code PoseController.getControlledPose}), so no mod needs the
 * other.
 */
final class PoseBridge {

    enum Pose {
        NONE,
        SWIMMING,
        CRAWLING
    }

    private static boolean resolved;
    /** Static, takes the player; the pose it returns is named by {@code toString}. */
    private static Method getPose;

    private PoseBridge() {}

    /** Whether one of the mods is there (its pose then decides swimming and crawling). */
    static boolean present() {
        resolve();
        return getPose != null;
    }

    static Pose pose(EntityPlayer player) {
        resolve();
        if (getPose == null) {
            return Pose.NONE;
        }
        try {
            return byName(String.valueOf(getPose.invoke(null, player)));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Futura3D.LOG.warn("The player's pose is unreadable; swimming falls back to our own rule", e);
            getPose = null;
            return Pose.NONE;
        }
    }

    static Pose byName(String name) {
        if ("SWIMMING".equals(name)) {
            return Pose.SWIMMING;
        }
        return "CRAWLING".equals(name) ? Pose.CRAWLING : Pose.NONE;
    }

    private static void resolve() {
        if (resolved) {
            return;
        }
        resolved = true;
        getPose = find(
            "Akashic Player Backport",
            "dev.akashic.playerbackport.pose.PoseController",
            "getControlledPose");
        if (getPose == null) {
            getPose = find("Et Futurum Chrono", "ganymedes01.etfuturum.api.PlayerPoseAPI", "getPose");
        }
    }

    /** Null if the mod is not installed or, where it can tell, has its poses turned off. */
    private static Method find(String mod, String className, String method) {
        try {
            Class<?> type = Class.forName(className, true, PoseBridge.class.getClassLoader());
            Method found = type.getMethod(method, EntityPlayer.class);
            if (!isEnabled(type)) {
                return null;
            }
            Futura3D.LOG.info("{} found: its swimming and crawling poses drive the player models", mod);
            return found;
        } catch (ClassNotFoundException e) {
            return null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Futura3D.LOG.warn("{} is present but its poses are unreachable", mod, e);
            return null;
        }
    }

    private static boolean isEnabled(Class<?> type) throws ReflectiveOperationException {
        try {
            return (Boolean) type.getMethod("isEnabled")
                .invoke(null);
        } catch (NoSuchMethodException e) {
            return true;
        }
    }
}
