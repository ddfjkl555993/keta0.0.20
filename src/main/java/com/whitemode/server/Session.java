package com.whitemode.server;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/** Short-lived per-player combat state (not saved). */
final class Session {
    boolean leftHeld, rightHeld, rHeld, dashing, guarding, parryHit;
    int guardTicks, parry, parryCd, queued;
    Vec3 aimPos, aimDir;
    int leftTicks, rightTicks, rTicks, leftCd, sweepCd, flurryCd, dashCd, specialCd, slashCd, dimCd, regenTicks;
    long lastFlurry;
    int flurrySide = 1;
    long aimTime;
    LivingEntity lock;
    Vec3 dashDir = Vec3.ZERO;
    final List<Vec3> samples = new ArrayList<>();

    /** While attacking with a held button or skill the automatic guard is off. */
    boolean busy() { return leftHeld || rightHeld || rHeld; }

    void reset() {
        leftHeld = rightHeld = rHeld = dashing = guarding = false;
        parry = 0;
        queued = 0;
        lock = null;
    }

    void cooldowns() {
        if (leftCd > 0) leftCd--;
        if (sweepCd > 0) sweepCd--;
        if (flurryCd > 0) flurryCd--;
        if (parryCd > 0) parryCd--;
        if (dashCd > 0) dashCd--;
        if (specialCd > 0) specialCd--;
        if (slashCd > 0) slashCd--;
        if (dimCd > 0) dimCd--;
    }
}
