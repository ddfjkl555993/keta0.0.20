package com.whitemode.client;

import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.core.Direction;
import net.minecraft.core.BlockPos;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.whitemode.Net;
import com.whitemode.WhiteMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.*;

/**
 * Every 3D effect. Drawn in two passes: "solid" (normal transparency, visible against a bright sky)
 * and "glow" (additive light).
 */
final class WorldEffects {
    private static final class Effect {
        final Net.Fx fx;
        int age;
        Effect(Net.Fx fx) { this.fx = fx; }

        int life() {
            return switch (fx.kind()) {
                case Net.FX_SLASH -> 40;
                case Net.FX_THRUST -> fx.size() > 1 ? 24 : 18;
                case Net.FX_LASER -> 6;
                case Net.FX_FLURRY -> 10;
                case Net.FX_FLASH -> 40;
                case Net.FX_DASH -> 18;
                case Net.FX_TURN -> 12;
                case Net.FX_DEATH -> 50;
                case Net.FX_PUNCH -> 20;
                case Net.FX_STAB -> 16;
                case Net.FX_RUSH -> 12;
                case Net.FX_NOVA -> 220;
                case Net.FX_FLOOR -> 60;
                case Net.FX_PARRY -> 14;
                default -> 6;
            };
        }
    }

    /** A glass bead of light that stays where it was born. */
    private static final class Orb {
        Vec3 pos, velocity;
        final int life;
        final double size;
        int age;
        Orb(Vec3 pos, Vec3 velocity, int life, double size) { this.pos = pos; this.velocity = velocity; this.life = life; this.size = size; }
    }

    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(WhiteMode.ID, "textures/misc/white.png");
    private static final List<Effect> ACTIVE = new ArrayList<>();
    private static final List<Orb> ORBS = new ArrayList<>();
    private static final Random RANDOM = new Random();
    private static VertexConsumer out;
    private static Matrix4f matrix;
    private static boolean solid;

    // camera of the last frame, for drawing markers on the HUD
    private static final Matrix4f VIEW = new Matrix4f(), PROJECTION = new Matrix4f();
    private static Vec3 camera = Vec3.ZERO;
    static float shake;
    static int crackTicks = 0;

    static void clear() { MELTS.clear(); MELTED.clear(); PROBES.clear(); ACTIVE.clear(); ORBS.clear(); shake = 0; crackTicks = 0; }

    static void aura(Vec3 around) {
        Vec3 pos = around.add((RANDOM.nextDouble() - .5) * 1.7, RANDOM.nextDouble() * 2.1, (RANDOM.nextDouble() - .5) * 1.7);
        ORBS.add(new Orb(pos, new Vec3(0, .006, 0), 30 + RANDOM.nextInt(20), .0133 + RANDOM.nextDouble() * .0253));
    }

    private static void burst(Vec3 at, int count, double speed) {
        for (int i = 0; i < count; i++) {
            Vec3 v = new Vec3(RANDOM.nextGaussian(), RANDOM.nextGaussian(), RANDOM.nextGaussian()).normalize()
                    .scale(speed * (.2 + RANDOM.nextDouble()));
            ORBS.add(new Orb(at, v, 50 + RANDOM.nextInt(60), .08 + RANDOM.nextDouble() * .2));
        }
    }

    static void add(Net.Fx fx, boolean mine) {
        if (fx.kind() == Net.FX_MELT) {
            planMelt(fx);
            return;
        }
        ACTIVE.add(new Effect(fx));
        if (fx.kind() == Net.FX_DEATH) burst(fx.origin(), 700, .75);
        if (fx.kind() == Net.FX_NOVA) burst(fx.origin(), 500, 6);
        if (fx.kind() == Net.FX_FLOOR) burst(fx.origin(), fx.size() > .5f ? 900 : 150, fx.size() > .5f ? 2.5 : .9);
        if (fx.kind() == Net.FX_PARRY && fx.size() > 1.5f) burst(fx.origin(), 90, .6);
        if (fx.kind() == Net.FX_STAB && mine) crackTicks = 24;
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        float power = switch (fx.kind()) {
            case Net.FX_NOVA -> 9;
            case Net.FX_FLOOR -> fx.size() > .5f ? 9 : 2.5f;
            case Net.FX_PARRY -> fx.size() > 1.5f ? 3 : 0;
            case Net.FX_THRUST -> fx.size() > 1 ? 5 : 2.8f;
            case Net.FX_SLASH, Net.FX_STAB, Net.FX_DEATH -> 3;
            case Net.FX_PUNCH -> 2.5f;
            case Net.FX_DASH -> 4.5f;
            default -> 0;
        };
        double range = fx.kind() == Net.FX_NOVA ? 1000 : 96;
        if (mine || player.position().distanceTo(fx.origin()) < range) shake = Math.max(shake, power);
    }

    static void tick() {
        tickMelt();
        ACTIVE.removeIf(e -> ++e.age > e.life());
        ORBS.removeIf(o -> {
            o.pos = o.pos.add(o.velocity);
            o.velocity = o.velocity.scale(.93);
            return ++o.age > o.life;
        });
        shake *= .85f;
        if (shake < .05f) shake = 0;
        if (crackTicks > 0) crackTicks--;
    }

    /** Screen position (GUI pixels) of a world point, or null when behind the camera. */
    static float[] project(Vec3 p, int width, int height) {
        Vec3 r = p.subtract(camera);
        Vector4f v = new Vector4f((float) r.x, (float) r.y, (float) r.z, 1);
        VIEW.transform(v);
        PROJECTION.transform(v);
        if (v.w <= .05f) return null;
        return new float[]{(v.x / v.w * .5f + .5f) * width, (.5f - v.y / v.w * .5f) * height};
    }

    static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        Minecraft mc = Minecraft.getInstance();
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        PoseStack pose = event.getPoseStack();
        Vec3 cam = event.getCamera().getPosition();
        camera = cam;
        VIEW.set(event.getModelViewMatrix());
        PROJECTION.set(event.getProjectionMatrix());
        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        matrix = pose.last().pose();
        var buffers = mc.renderBuffers().bufferSource();
        RenderType[] types = {RenderType.entityTranslucentEmissive(TEXTURE), RenderType.lightning()};
        for (int pass = 0; pass < 2; pass++) {
            solid = pass == 0;
            out = buffers.getBuffer(types[pass]);
            for (Effect e : ACTIVE) draw(e, e.age + partial);
            for (Orb o : ORBS) orb(o, partial);
            for (Melt m : MELTS) melt(m, partial);
            trails(partial);
            streaks(partial);
            buffers.endBatch(types[pass]);
        }
        pose.popPose();
    }

    private static void orb(Orb o, float partial) {
        Vec3 at = o.pos.add(o.velocity.scale(partial));
        double fade = Math.min(1, (o.life - o.age) / 12.0);
        if (solid) {
            sphere(at, o.size, 5, 8, 225, 242, 255, (int) (105 * fade));
            sphere(at, o.size * .4, 4, 6, 255, 255, 255, (int) (245 * fade));
        } else {
            sphere(at, o.size * 1.5, 5, 8, 200, 230, 255, (int) (60 * fade));
        }
    }

    // ---- white-hot surfaces: drawn on the blocks that are left, nothing is placed in the world ----

    /** One glowing block face, cooling down from the white of the sun. */
    private static final class Melt {
        final BlockPos pos;
        final Direction face;
        final float seed = RANDOM.nextFloat();
        final int life = 130 + RANDOM.nextInt(50);
        final long key;
        int age;
        Melt(BlockPos pos, Direction face) {
            this.pos = pos;
            this.face = face;
            this.key = pos.asLong() * 6 + face.ordinal();
        }
    }

    /** Where to look for a surface once the blocks are gone: walk from "from" along "out" until something solid. */
    private record Probe(Vec3 from, Vec3 out, int ready) {}

    private static final int MELT_LIMIT = 2200;
    private static final ArrayDeque<Melt> MELTS = new ArrayDeque<>();
    private static final Set<Long> MELTED = new HashSet<>();
    private static final List<Probe> PROBES = new ArrayList<>();
    private static int meltClock;

    private static void planMelt(Net.Fx fx) {
        var player = Minecraft.getInstance().player;
        var level = Minecraft.getInstance().level;
        if (player == null || level == null || PROBES.size() > 30000) return;
        Vec3 o = fx.origin(), eye = player.position();
        Vec3 info = fx.dirs().get(fx.dirs().size() - 1);
        List<Vec3> dirs = fx.dirs().subList(0, fx.dirs().size() - 1);
        double range = info.x, radius = info.y;
        int ready = meltClock + (int) info.z + 4;
        float shape = fx.size();
        if (shape < .5f) { // the walls of a tunnel
            Vec3 d = dirs.get(0);
            Vec3[] base = basis(d);
            int around = (int) Math.ceil(Math.PI * 2 * radius / 1.15);
            for (double s = 1; s < Math.min(range, 180) && PROBES.size() < 30000; s += 1.1) {
                Vec3 axis = o.add(d.scale(s));
                if (axis.distanceToSqr(eye) > 100 * 100) continue;
                for (int i = 0; i < around; i++) {
                    double angle = Math.PI * 2 * i / around;
                    Vec3 out = base[0].scale(Math.cos(angle)).add(base[1].scale(Math.sin(angle)));
                    PROBES.add(new Probe(axis.add(out.scale(radius - .3)), out, ready));
                }
            }
        } else if (shape < 1.5f && !dirs.isEmpty()) { // both sides of a cut
            Vec3 plane = dirs.get(0).cross(dirs.get(dirs.size() - 1));
            Vec3 normal = plane.lengthSqr() > 1e-3 ? plane.normalize() : new Vec3(0, 1, 0);
            for (double s = 2; s < Math.min(range, 80) && PROBES.size() < 30000; s += 1.2) {
                Vec3 previous = null;
                for (Vec3 dir : dirs) {
                    Vec3 at = o.add(dir.scale(s));
                    if (previous != null && at.distanceToSqr(previous) < 1.1) continue;
                    previous = at;
                    PROBES.add(new Probe(at.add(normal.scale(radius - .3)), normal, ready));
                    PROBES.add(new Probe(at.subtract(normal.scale(radius - .3)), normal.scale(-1), ready));
                }
            }
        } else { // the rim of the great explosion
            for (int i = 0; i < 6000; i++) {
                double angle = RANDOM.nextDouble() * Math.PI * 2, r = radius - 2 + RANDOM.nextDouble() * 16;
                double x = o.x + Math.cos(angle) * r, z = o.z + Math.sin(angle) * r;
                if (!level.hasChunk((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4)) continue;
                double top = level.getHeight(Heightmap.Types.WORLD_SURFACE, (int) Math.floor(x), (int) Math.floor(z));
                PROBES.add(new Probe(new Vec3(x, top + 1.5, z), new Vec3(0, -1, 0), ready));
            }
        }
    }

    private static void tickMelt() {
        var level = Minecraft.getInstance().level;
        if (level == null) return;
        meltClock++;
        int budget = 900;
        for (Iterator<Probe> it = PROBES.iterator(); it.hasNext() && budget > 0; ) {
            Probe probe = it.next();
            if (probe.ready() > meltClock) continue;
            budget--;
            it.remove();
            for (double step = 0; step <= 2.5; step += .5) {
                BlockPos pos = BlockPos.containing(probe.from().add(probe.out().scale(step)));
                if (!level.getBlockState(pos).canOcclude()) continue;
                Vec3 in = probe.out().scale(-1);
                Direction face = Direction.getNearest(in.x, in.y, in.z);
                if (level.getBlockState(pos.relative(face)).canOcclude()) break;
                Melt melt = new Melt(pos, face);
                if (MELTED.add(melt.key)) {
                    MELTS.addLast(melt);
                    if (MELTS.size() > MELT_LIMIT) MELTED.remove(MELTS.removeFirst().key);
                }
                break;
            }
        }
        int sparks = 0;
        for (Iterator<Melt> it = MELTS.iterator(); it.hasNext(); ) {
            Melt m = it.next();
            if (++m.age > m.life || (m.age % 10 == 0 && !level.getBlockState(m.pos).canOcclude())) {
                MELTED.remove(m.key);
                it.remove();
            } else if (sparks < 5 && m.age < 60 && RANDOM.nextInt(500) == 0) { // sparks of light lifting off
                sparks++;
                Vec3 at = Vec3.atCenterOf(m.pos).add(Vec3.atLowerCornerOf(m.face.getNormal()).scale(.6));
                ORBS.add(new Orb(at, new Vec3(0, .03 + RANDOM.nextDouble() * .05, 0), 20 + RANDOM.nextInt(20), .04));
            }
        }
    }

    /** White, then gold, then orange, then a dull red ember. */
    private static void melt(Melt m, float partial) {
        double heat = 1 - (m.age + partial) / m.life;
        if (heat <= 0) return;
        double shimmer = .08 * Math.sin((m.age + partial) * .3 + m.seed * 30);
        double h = Math.max(0, Math.min(1, heat + (m.seed - .5) * .25 + shimmer));
        int g = h > .7 ? 255 : h > .4 ? (int) (170 + 85 * (h - .4) / .3) : (int) (40 + 130 * h / .4);
        int b = h > .8 ? 245 : h > .55 ? (int) (60 + 185 * (h - .55) / .25) : (int) (15 + 45 * h / .55);
        int alpha = (int) (245 * Math.min(1, heat * 2.2));
        int r = 255;
        Vec3 n = Vec3.atLowerCornerOf(m.face.getNormal());
        Vec3 u = m.face.getAxis() == Direction.Axis.Y ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
        Vec3 v = n.cross(u);
        Vec3 c = Vec3.atCenterOf(m.pos).add(n.scale(solid ? .508 : .53));
        Vec3 up = u.scale(.5), side = v.scale(.5);
        // the lower edge is hotter, as if the stone were running downwards
        quad(c.add(up).subtract(side), c.add(up).add(side), c.subtract(up).add(side), c.subtract(up).subtract(side),
                r, g, b, solid ? alpha * 3 / 4 : (int) (alpha * .3), solid ? alpha : (int) (alpha * .55));
        if (m.seed < .08f && m.face != Direction.UP) { // a molten drop stretching off the surface
            double length = Math.min(1.4, (m.age + partial) * .02) * (.5 + m.seed * 6);
            Vec3 from = m.face == Direction.DOWN ? c : c.subtract(up);
            spindle(from, new Vec3(0, -1, 0), length, solid ? .07 : .15, .015, r, g, b, solid ? alpha : alpha / 3);
        }
    }

    private static double ease(double p) {
        p = Math.max(0, Math.min(1, p));
        return 1 - (1 - p) * (1 - p) * (1 - p);
    }

    /** A 3D shock ring: fast and dense at first, then slower and fainter. */
    private static void shock(Vec3 at, Vec3 axis, double maxRadius, double age, double life, int r, int g, int b) {
        if (age < 0 || age >= life) return;
        double p = age / life;
        double radius = .6 + maxRadius * ease(p);
        int alpha = (int) (255 * (1 - p) * (1 - p * .4));
        if (solid) torus(at, axis, radius, .25 + radius * .018, r, g, b, alpha);
        else {
            torus(at, axis, radius, .5 + radius * .04, r, g, b, alpha / 3);
            ring(at, axis, radius * .8, radius * .2, r, g, b, 0, alpha / 4);
        }
    }

    private static void draw(Effect e, float t) {
        Vec3 o = e.fx.origin();
        List<Vec3> dirs = e.fx.dirs();
        Vec3 d = dirs.isEmpty() ? new Vec3(0, 1, 0) : dirs.get(0);
        double fade = Math.max(0, 1 - t / e.life());
        float size = e.fx.size();
        switch (e.fx.kind()) {
            case Net.FX_SLASH -> {
                double front = 140 * Math.min(1, t / 8);
                double back = Math.max(1.5, front - 60);
                int a = (int) (235 * fade);
                for (int i = 0; i + 1 < dirs.size(); i++) {
                    Vec3 x = dirs.get(i), y = dirs.get(i + 1);
                    Vec3 p = o.add(x.scale(front)), q = o.add(y.scale(front));
                    Vec3 up = new Vec3(0, size + t * .08, 0); // the rift keeps opening
                    quad(p.subtract(up), q.subtract(up), q, p, 255, 255, 255, 0, a);
                    quad(p, q, q.add(up), p.add(up), 255, 255, 255, a, 0);
                    if (!solid) {
                        quad(o.add(x.scale(back)), o.add(y.scale(back)), q, p, 200, 230, 255, 0, a / 2);
                        for (int k = 1; k <= 2; k++) { // after-images
                            double f = front * (1 - k * .16);
                            quad(o.add(x.scale(f - 2)), o.add(y.scale(f - 2)), o.add(y.scale(f)), o.add(x.scale(f)), 180, 220, 255, 0, a / (k + 1));
                        }
                    }
                }
            }
            case Net.FX_THRUST -> {
                double range = 200 * size, duration = size > 1 ? 16 : 10;
                double scale = size > 1 ? 1.6 : 1; // the charged one is bigger
                double ringSize = size > 1 ? 12 : 6; // the torn air, kept small
                if (t <= duration + 3) { // the bullet: very long, very thin, very fast
                    double length = 200 * scale;
                    double tip = range * Math.min(1, t / duration);
                    double tail = t <= duration ? Math.max(1, tip - length) : Math.max(1, range - length + range * (t - duration) / 3);
                    tail = Math.min(tail, tip - 1);
                    Vec3 from = o.add(d.scale(tail));
                    if (solid) spindle(from, d, tip - tail, .83 * scale, .17 * scale, 255, 255, 255, 255);
                    else {
                        spindle(from, d, tip - tail, 1.2 * scale, .2 * scale, 255, 255, 255, 255);
                        spindle(from, d, tip - tail, 2.3 * scale, .27 * scale, 225, 240, 255, 110);
                    }
                }
                shock(o.add(d.scale(3)), d, ringSize, t, 16, 240, 248, 255); // leaving the blade
                if (size > 1) shock(o.add(d.scale(range * .3)), d, ringSize * .8, t - duration * .3, 16, 210, 232, 255);
            }
            case Net.FX_LASER -> {
                Vec3 from = o.add(d.scale(1.2)).subtract(0, .12, 0);
                if (solid) beam(from, d, size, .22, 255, 0, 20, 255);
                else beam(from, d, size, .45, 255, 20, 30, 200);
            }
            case Net.FX_FLURRY -> { // the dash slash: the sweeping cut at close range
                double front = 10 * Math.min(1, t / 3);
                int a = (int) (235 * fade);
                for (int i = 0; i + 1 < dirs.size(); i++) {
                    Vec3 x = dirs.get(i), y = dirs.get(i + 1);
                    Vec3 p = o.add(x.scale(front)), q = o.add(y.scale(front));
                    Vec3 up = new Vec3(0, 1.1 + t * .08, 0);
                    quad(p.subtract(up), q.subtract(up), q, p, 255, 255, 255, 0, a);
                    quad(p, q, q.add(up), p.add(up), 255, 255, 255, a, 0);
                    if (!solid) quad(o.add(x.scale(front * .5)), o.add(y.scale(front * .5)), q, p, 200, 230, 255, 0, a / 2);
                }
            }
            case Net.FX_FLASH -> {
                for (int k = 0; k < 3; k++) shock(o, d, 22 * size * (1 - k * .2), t - k * 3, 34, 255, 20, 35);
                if (t < 12) {
                    double r = .3 + t * .12;
                    sphere(o, r, 8, 12, 255, 30, 40, (int) (220 * (1 - t / 12)));
                }
            }
            case Net.FX_DASH -> {
                for (int k = 0; k < 5; k++) shock(o.add(d.scale(k * 3)), d, 26 - k * 3, t - k, 18, 235, 245, 255);
                if (size > 1) shock(o.subtract(0, .9, 0), new Vec3(0, 1, 0), 20, t, 18, 255, 255, 255);
                if (t < 10) sphere(o, 1 + 7 * ease(t / 10), 10, 18, 255, 255, 255, (int) (170 * (1 - t / 10)));
            }
            case Net.FX_TURN -> shock(o, d, 10, t, 12, 255, 255, 255);
            case Net.FX_DEATH -> {
                for (int k = 0; k < 3; k++) shock(o, new Vec3(k == 1 ? 1 : 0, k == 0 ? 1 : 0, k == 2 ? 1 : 0), 22, t - k * 3, 34, 255, 255, 255);
                if (!solid && t < 30) cylinder(o.subtract(0, 1, 0), new Vec3(0, 1, 0), 80, .9 * (1 - t / 30), 255, 255, 255, 220);
                if (t < 20) sphere(o, .5 + 6 * ease(t / 20), 10, 16, 255, 255, 255, (int) (160 * (1 - t / 20)));
            }
            case Net.FX_PUNCH -> {
                sphere(o, 1 + 9 * ease(t / 10), 10, 18, 255, 255, 255, (int) (190 * fade * fade));
                for (int k = 0; k < 4; k++) shock(o.add(d.scale(k * 9)), d, 11, t - k * 1.5, 16, 240, 248, 255);
            }
            case Net.FX_STAB -> {
                // the blade driven right through the target
                if (solid) spindle(o.subtract(d.scale(2.2)), d, 4.6, .16, .02, 255, 255, 255, 250);
                else spindle(o.subtract(d.scale(2.4)), d, 5.2, .3, .03, 225, 240, 255, 170);
                shock(o, d, 14, t, 12, 255, 40, 50);
                sphere(o, .4 + t * .25, 8, 12, 255, 40, 40, (int) (200 * fade));
            }
            case Net.FX_NOVA -> {
                if (t < 6) // a heart sized red blast rushing out to 30 blocks and fading as it grows
                    sphere(o, .4 + 29.6 * ease(t / 6), 20, 36, 255, 12, 30, (int) (250 * (1 - t / 6.5)));
                float w = t - 6; // the white blast follows right after
                if (w >= 0) {
                double p = Math.min(1, w / 160.0);
                double radius = 1 + size * ease(p);
                double out2 = Math.min(1, (e.life() - t) / 60.0);
                int a = (int) ((245 * Math.pow(1 - p, 1.6) + 45) * out2);
                if (solid) sphere(o, radius, 22, 44, 255, 255, 255, a);
                else sphere(o, radius * 1.03, 18, 36, 225, 240, 255, a / 3);
                shock(o, new Vec3(0, 1, 0), size * 1.15, w, 190, 255, 255, 255);
                shock(o, new Vec3(.45, 1, 0).normalize(), size * 1.05, w - 5, 180, 235, 245, 255);
                shock(o, new Vec3(0, 1, .45).normalize(), size * 1.05, w - 10, 180, 235, 245, 255);
                }
            }
            case Net.FX_FLOOR -> {
                if (size < .5f) { // a hit that only cracks the glass
                    shock(o, new Vec3(0, 1, 0), 18, t, 20, 150, 170, 200);
                    break;
                }
                for (int k = 0; k < 4; k++) shock(o, new Vec3(0, 1, 0), 110 - k * 18, t - k * 4, 45, 190, 205, 230);
                if (t < 25) sphere(o, 1 + 40 * ease(t / 25), 16, 30, 255, 255, 255, (int) (220 * (1 - t / 25)));
            }
            case Net.FX_PARRY -> {
                if (size > 1.5f) { // a successful parry rings out
                    shock(o, d, 7, t, 14, 255, 255, 255);
                    shock(o, d, 4, t - 2, 10, 190, 225, 255);
                    if (t < 6) sphere(o, .3 + t * .35, 10, 16, 255, 255, 255, (int) (200 * (1 - t / 6)));
                } else shock(o, d, 1.2, t, 8, 220, 240, 255);
            }
            case Net.FX_RUSH -> {
                if (!solid) spindle(o, d, Math.max(2, size), 1.6, .2, 230, 245, 255, (int) (180 * fade));
                for (int k = 0; k < 4; k++) shock(o.add(d.scale(size * k / 4.0)), d, 7, t - k, 10, 255, 255, 255);
            }
            default -> {
                shock(o, d, 2, t, 6, 220, 240, 255);
                if (!solid) ring(o, d, 0, .4 + t * .1, 220, 240, 255, (int) (90 * fade), 0);
            }
        }
    }

    /** Speed lines rushing past anyone who is dashing. */
    private static void streaks(float partial) {
        var level = Minecraft.getInstance().level;
        if (solid) return;
        for (var player : level.players()) {
            if (!ClientState.get(player.getUUID()).dashing) continue;
            Vec3 moved = player.position().subtract(player.xo, player.yo, player.zo);
            if (moved.lengthSqr() < 1) continue;
            Vec3 d = moved.normalize(), at = player.getPosition(partial).add(0, 1, 0);
            Vec3[] base = basis(d);
            Random r = new Random(level.getGameTime());
            for (int k = 0; k < 47; k++) {
                Vec3 p = around(at.add(d.scale(r.nextDouble() * 30 - 14)), base, r.nextDouble() * Math.PI * 2, 2 + r.nextDouble() * 7);
                Vec3 q = p.subtract(d.scale(4 + r.nextDouble() * 9)), w = base[r.nextInt(2)].scale(.07);
                quad(p, p.add(w), q.add(w), q, 235, 245, 255, 190, 0);
            }
            for (int k = 0; k < 1; k++) ring(at.add(d.scale(2.5 - k * 1.2)), d, 1.6 + k * 1.1, .5, 225, 240, 255, 150 - k * 50, 0);
        }
    }

    private static void trails(float partial) {
        var level = Minecraft.getInstance().level;
        for (var entry : ClientState.all()) {
            var player = level.getPlayerByUUID(entry.getKey());
            if (player == null || entry.getValue().trail.size() < 2) continue;
            Vec3 eye = player.getEyePosition(partial);
            Vec3 prev = null;
            int i = 0, n = entry.getValue().trail.size();
            for (Vec3 dir : entry.getValue().trail) {
                if (prev != null) {
                    int a = 150 * i / n;
                    quad(eye.add(prev.scale(1.2)), eye.add(dir.scale(1.2)), eye.add(dir.scale(3.4)), eye.add(prev.scale(3.4)),
                            225, 240, 255, 0, a);
                }
                prev = dir;
                i++;
            }
        }
    }

    // ---- shapes ----
    private static Vec3[] basis(Vec3 d) {
        Vec3 u = d.cross(new Vec3(0, 1, 0));
        u = u.lengthSqr() < 1e-4 ? new Vec3(1, 0, 0) : u.normalize();
        return new Vec3[]{u, u.cross(d).normalize()};
    }

    private static Vec3 around(Vec3 c, Vec3[] b, double angle, double r) {
        return c.add(b[0].scale(Math.cos(angle) * r)).add(b[1].scale(Math.sin(angle) * r));
    }

    private static void sphere(Vec3 c, double r, int lat, int lon, int red, int g, int b, int a) {
        if (a <= 0) return;
        for (int i = 0; i < lat; i++) {
            double p0 = Math.PI * i / lat - Math.PI / 2, p1 = Math.PI * (i + 1) / lat - Math.PI / 2;
            for (int j = 0; j < lon; j++) {
                double y0 = 2 * Math.PI * j / lon, y1 = 2 * Math.PI * (j + 1) / lon;
                quad(point(c, r, p0, y0), point(c, r, p0, y1), point(c, r, p1, y1), point(c, r, p1, y0), red, g, b, a, a);
            }
        }
    }

    private static Vec3 point(Vec3 c, double r, double pitch, double yaw) {
        return c.add(Math.cos(pitch) * Math.cos(yaw) * r, Math.sin(pitch) * r, Math.cos(pitch) * Math.sin(yaw) * r);
    }

    private static void torus(Vec3 c, Vec3 axis, double radius, double tube, int r, int g, int b, int a) {
        if (a <= 0) return;
        Vec3[] base = basis(axis);
        int major = radius > 20 ? 48 : 28;
        for (int i = 0; i < major; i++) {
            double x = 2 * Math.PI * i / major, y = 2 * Math.PI * (i + 1) / major;
            Vec3 r0 = base[0].scale(Math.cos(x)).add(base[1].scale(Math.sin(x)));
            Vec3 r1 = base[0].scale(Math.cos(y)).add(base[1].scale(Math.sin(y)));
            for (int j = 0; j < 6; j++) {
                double u = Math.PI * j / 3, v = Math.PI * (j + 1) / 3;
                quad(c.add(r0.scale(radius + Math.cos(u) * tube)).add(axis.scale(Math.sin(u) * tube)),
                        c.add(r1.scale(radius + Math.cos(u) * tube)).add(axis.scale(Math.sin(u) * tube)),
                        c.add(r1.scale(radius + Math.cos(v) * tube)).add(axis.scale(Math.sin(v) * tube)),
                        c.add(r0.scale(radius + Math.cos(v) * tube)).add(axis.scale(Math.sin(v) * tube)), r, g, b, a, a);
            }
        }
    }

    private static void ring(Vec3 c, Vec3 axis, double radius, double width, int r, int g, int b, int inner, int outer) {
        Vec3[] base = basis(axis);
        for (int i = 0; i < 32; i++) {
            double x = i * Math.PI / 16, y = (i + 1) * Math.PI / 16;
            quad(around(c, base, x, radius), around(c, base, y, radius),
                    around(c, base, y, radius + width), around(c, base, x, radius + width), r, g, b, inner, outer);
        }
    }

    private static void segment(Vec3 a, Vec3 b, Vec3[] base, double r0, double r1, int r, int g, int bl, int alpha) {
        for (int i = 0; i < 12; i++) {
            double x = i * Math.PI / 6, y = (i + 1) * Math.PI / 6;
            quad(around(a, base, x, r0), around(a, base, y, r0), around(b, base, y, r1), around(b, base, x, r1), r, g, bl, alpha, alpha);
        }
    }

    /** Pointed at both ends, widest in the middle. */
    private static void spindle(Vec3 from, Vec3 d, double length, double max, double tip, int r, int g, int b, int a) {
        Vec3[] base = basis(d);
        int n = 14;
        for (int k = 0; k < n; k++) {
            double s0 = (double) k / n, s1 = (double) (k + 1) / n;
            segment(from.add(d.scale(length * s0)), from.add(d.scale(length * s1)), base,
                    tip + (max - tip) * Math.pow(Math.sin(Math.PI * s0), .7),
                    tip + (max - tip) * Math.pow(Math.sin(Math.PI * s1), .7), r, g, b, a);
        }
    }

    private static void cylinder(Vec3 from, Vec3 d, double length, double radius, int r, int g, int b, int a) {
        segment(from, from.add(d.scale(length)), basis(d), radius, radius, r, g, b, a);
    }

    private static void beam(Vec3 from, Vec3 d, double length, double radius, int r, int g, int b, int a) {
        // pieces, so clipping far away does not hide the whole beam
        for (double s = 0; s < length; s += 20) cylinder(from.add(d.scale(s)), d, Math.min(20, length - s), radius, r, g, b, a);
    }

    /** Vertices a,b get alpha1; c,d get alpha2. */
    private static void quad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int r, int g, int bl, int alpha1, int alpha2) {
        vertex(a, r, g, bl, alpha1); vertex(b, r, g, bl, alpha1); vertex(c, r, g, bl, alpha2); vertex(d, r, g, bl, alpha2);
        if (!solid) { // the glow layer culls back faces
            vertex(d, r, g, bl, alpha2); vertex(c, r, g, bl, alpha2); vertex(b, r, g, bl, alpha1); vertex(a, r, g, bl, alpha1);
        }
    }

    private static void vertex(Vec3 p, int r, int g, int b, int a) {
        var v = out.addVertex(matrix, (float) p.x, (float) p.y, (float) p.z).setColor(r, g, b, a);
        if (solid) v.setUv(.5f, .5f).setOverlay(OverlayTexture.NO_OVERLAY).setLight(15728880).setNormal(0, 1, 0);
    }
}
