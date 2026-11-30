package dev.bali.util;

import net.minecraft.entity.Entity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayDeque;

public final class TargetTrack {
    private static final int TURN_SPAN = 4;
    private static final double MAX_TURN = Math.toRadians(18), MAX_ARC = Math.PI;

    private Entity tracked;
    private Vec3d prev, vel = Vec3d.ZERO;
    private double turn;
    private final ArrayDeque<Vec3d> path = new ArrayDeque<>();

    public Entity entity() { return tracked; }

    public void clear() {
        tracked = null;
        prev = null;
        vel = Vec3d.ZERO;
        turn = 0;
        path.clear();
    }

    public void update(Entity t) {
        if (t == null) {
            clear();
            return;
        }
        Vec3d pos = t.getEntityPos();
        if (tracked != t || prev == null) {
            tracked = t;
            vel = new Vec3d(t.getX() - t.lastX, t.getY() - t.lastY, t.getZ() - t.lastZ);
            turn = 0;
            path.clear();
        } else {
            Vec3d raw = pos.subtract(prev);
            if (raw.lengthSquared() > 16) {
                raw = vel;
                path.clear();
            }
            vel = vel.multiply(0.5).add(raw.multiply(0.5));
        }
        prev = pos;
        path.addLast(pos);
        while (path.size() > 2 * TURN_SPAN + 1) path.removeFirst();
        turn = estimateTurn(t);
    }

    public Vec3d velocity() { return vel; }

    public double turnRate() { return turn; }

    private double estimateTurn(Entity t) {
        if (t.isOnGround() || path.size() < 2 * TURN_SPAN + 1) return turn * 0.5;
        Vec3d[] p = path.toArray(new Vec3d[0]);
        Vec3d a = p[0], b = p[TURN_SPAN], c = p[2 * TURN_SPAN];
        double ax = b.x - a.x, az = b.z - a.z, bx = c.x - b.x, bz = c.z - b.z;
        double min = 0.35 * TURN_SPAN;
        if (Math.hypot(ax, az) < min || Math.hypot(bx, bz) < min) return 0;
        double raw = MathHelper.clamp(Math.atan2(ax * bz - az * bx, ax * bx + az * bz) / TURN_SPAN, -MAX_TURN, MAX_TURN);
        return turn * 0.5 + raw * 0.5;
    }

    public Vec3d predict(double ticks) {
        Entity t = tracked;
        if (t == null) return Vec3d.ZERO;
        Vec3d v = t.isOnGround() ? new Vec3d(vel.x, 0, vel.z) : vel;
        double w = turn;
        if (Math.abs(w) < 0.005 || ticks <= 0) return t.getEntityPos().add(v.multiply(Math.max(0, ticks)));
        double c = Math.cos(w), s = Math.sin(w), c0 = Math.cos(1.5 * w), s0 = Math.sin(1.5 * w);
        double vx = v.x * c0 - v.z * s0, vz = v.x * s0 + v.z * c0;
        double x = 0, z = 0, turned = 1.5 * Math.abs(w);
        int whole = (int) ticks;
        for (int i = 0; i < whole; i++) {
            x += vx;
            z += vz;
            if (turned < MAX_ARC) {
                double nx = vx * c - vz * s;
                vz = vx * s + vz * c;
                vx = nx;
                turned += Math.abs(w);
            }
        }
        double frac = ticks - whole;
        return t.getEntityPos().add(x + vx * frac, v.y * ticks, z + vz * frac);
    }

    public Box boxAt(double ticks) {
        Entity t = tracked;
        if (t == null) return null;
        return t.getBoundingBox().offset(predict(ticks).subtract(t.getEntityPos()));
    }

    public Vec3d velocityAt(double ticks) {
        return predict(ticks + 1).subtract(predict(ticks));
    }
}
