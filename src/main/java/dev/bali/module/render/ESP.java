package dev.bali.module.render;

import dev.bali.event.EventHandler;
import dev.bali.event.events.Events;
import dev.bali.mixin.LivingEntityRendererInvoker;
import dev.bali.module.Category;
import dev.bali.module.Module;
import dev.bali.setting.BoolSetting;
import dev.bali.setting.ColorSetting;
import dev.bali.setting.EnumSetting;
import dev.bali.setting.NumberSetting;
import dev.bali.util.EntityUtil;
import dev.bali.util.Render3D;
import net.minecraft.client.model.ModelPart;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.render.entity.model.EntityModel;
import net.minecraft.client.render.entity.state.LivingEntityRenderState;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;

public final class ESP extends Module {
    public enum Mode { Box, Outline, Fill, Wireframe, Solid }

    private final EnumSetting<Mode> mode = mode("Mode", Mode.Box, "Box = fill + outline; Wireframe = an outline around each limb (a crystal: its cubes), posed like the model; Solid = Wireframe with each limb filled see-through");
    private final NumberSetting lineWidth = number("Line Width", 1.5, 0.5, 5, 0.1, "Outline width");
    private final NumberSetting fillAlpha = number("Fill Alpha", 40, 0, 255, 1, "Fill transparency").visibleWhen(() -> !mode.is(Mode.Outline) && !mode.is(Mode.Wireframe));
    private final BoolSetting handOutline = bool("Hand Outline", false, "A line around the item in your own first-person hand, in the ESP color (the rainbow with Rainbow on)");
    private final NumberSetting handWidth = number("Hand Width", 2, 0.5, 5, 0.1, "Hand Outline width").visibleWhen(() -> handOutline.on());
    private final BoolSetting pop = bool("Pop", false, "When a player pops a totem, what ESP drew on them that moment stays where it was, then fades");
    private final NumberSetting popTime = number("Pop Time", 1, 0.2, 5, 0.1, "Seconds the pop snapshot stays before it fades").visibleWhen(() -> pop.on());
    private final BoolSetting rainbow = bool("Rainbow", false, "Cycle the colors through the rainbow, all in sync (friends keep their color)");
    private final NumberSetting rainbowSpeed = number("Rainbow Speed", 1, 0.1, 5, 0.1, "Rainbow cycles per 4 seconds").visibleWhen(() -> rainbow.on());
    private final NumberSetting rainbowContrast = number("Rainbow Contrast", 85, 0, 100, 1, "How strong the rainbow colors are: 0 = white, 100 = full color").visibleWhen(() -> rainbow.on());
    private final BoolSetting players = bool("Players", true, "Show players");
    private final BoolSetting hostiles = bool("Hostiles", false, "Show hostile mobs");
    private final BoolSetting passives = bool("Passives", false, "Show passive mobs");
    private final BoolSetting items = bool("Items", false, "Show dropped items");
    private final BoolSetting crystals = bool("Crystals", false, "Show end crystals");
    private final ColorSetting playerColor = color("Player Color", 0xFFFF4040, "Players");
    private final ColorSetting friendColor = color("Friend Color", 0xFF40FFFF, "Friends");
    private final ColorSetting hostileColor = color("Hostile Color", 0xFFFF8020, "Hostile mobs");
    private final ColorSetting passiveColor = color("Passive Color", 0xFF40FF40, "Passive mobs");
    private final ColorSetting itemColor = color("Item Color", 0xFFFFFF40, "Items");
    private final ColorSetting crystalColor = color("Crystal Color", 0xFFC040FF, "Crystals");

    public ESP() {
        super("ESP", "See entities through walls", Category.RENDER);
    }

    @EventHandler
    private void onRender(Events.Render3D e) {
        capture = debugBoxes;
        debugBoxes = null;
        try {
            renderAll(e);
        } finally {
            capture = null;
        }
    }

    private void renderAll(Events.Render3D e) {
        int rgb = rainbow();
        for (Entity ent : mc.world.getEntities()) {
            if (ent == mc.player && mc.options.getPerspective().isFirstPerson()) continue;
            Integer color = colorFor(ent);
            if (color == null) continue;
            if (rainbow.on() && !EntityUtil.isFriend(ent)) color = rgb;
            int fill = (color & 0x00FFFFFF) | (fillAlpha.getI() << 24);
            recording = popped.contains(ent.getId()) ? new Ghost(color, fill, lineWidth.getF(), mode.get()) : null;
            try {
                drawEntity(ent, e.tickDelta, color, fill);
            } finally {
                if (recording != null) ghosts.add(recording);
                recording = null;
            }
        }
        popped.clear();
        drawGhosts();
    }

    private void drawEntity(Entity ent, float tickDelta, int color, int fill) {
        if (mode.is(Mode.Wireframe) || mode.is(Mode.Solid)) {
            if (ent instanceof LivingEntity living && wireframe(living, tickDelta, color)) return;
            if (ent instanceof EndCrystalEntity crystal && wireframe(crystal, tickDelta, color)) return;
        }
        Vec3d lerp = ent.getLerpedPos(tickDelta);
        Box box = ent.getBoundingBox().offset(lerp.subtract(ent.getEntityPos()));
        if (recording != null) recording.box = box;
        drawBox(box, mode.get(), color, fill, lineWidth.getF());
    }

    private static void drawBox(Box box, Mode mode, int color, int fill, float width) {
        switch (mode) {
            case Box, Solid -> Render3D.box(box, fill, color, width);
            case Fill -> Render3D.boxFill(box, fill);
            default -> Render3D.boxOutline(box, color, width);
        }
    }

    private static final long POP_FADE_MS = 500;

    private static final class Ghost {
        final long born = System.currentTimeMillis();
        final int color, fill;
        final float width;
        final Mode mode;
        final java.util.List<Vec3d[]> cuboids = new java.util.ArrayList<>();
        Box box;

        Ghost(int color, int fill, float width, Mode mode) {
            this.color = color;
            this.fill = fill;
            this.width = width;
            this.mode = mode;
        }
    }

    private final java.util.Set<Integer> popped = new java.util.HashSet<>();
    private final java.util.List<Ghost> ghosts = new java.util.ArrayList<>();
    private Ghost recording;

    @EventHandler
    private void onPop(Events.TotemPop e) {
        if (pop.on()) popped.add(e.player.getId());
    }

    @EventHandler
    private void onJoin(Events.Join e) {
        ghosts.clear();
        popped.clear();
    }

    @Override
    protected void onDisable() {
        ghosts.clear();
        popped.clear();
    }

    private void drawGhosts() {
        if (ghosts.isEmpty()) return;
        long now = System.currentTimeMillis(), hold = Math.round(popTime.getD() * 1000);
        ghosts.removeIf(g -> now - g.born >= hold + POP_FADE_MS);
        for (Ghost g : ghosts) {
            long age = now - g.born;
            float f = age <= hold ? 1f : 1f - (age - hold) / (float) POP_FADE_MS;
            int line = fade(g.color, f), fill = fade(g.fill, f);
            for (Vec3d[] p : g.cuboids) {
                if (g.mode == Mode.Solid) for (int[] fc : FACES) Render3D.quad(p[fc[0]], p[fc[1]], p[fc[2]], p[fc[3]], fill);
                for (int[] edge : EDGES) Render3D.line(p[edge[0]], p[edge[1]], line, g.width);
            }
            if (g.box != null) drawBox(g.box, g.mode, line, fill, g.width);
        }
    }

    private static int fade(int argb, float f) {
        int a = Math.round(((argb >>> 24) & 0xFF) * MathHelper.clamp(f, 0f, 1f));
        return (argb & 0x00FFFFFF) | (a << 24);
    }

    public int ghostCount() { return ghosts.size(); }

    private int rainbow() {
        double hue = System.currentTimeMillis() / 4000.0 * rainbowSpeed.getD();
        return 0xFF000000 | MathHelper.hsvToRgb((float) (hue - Math.floor(hue)), rainbowContrast.getF() / 100f, 1f);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private boolean wireframe(LivingEntity ent, float tickDelta, int color) {
        EntityRenderer<?, ?> any = mc.getEntityRenderDispatcher().getRenderer(ent);
        if (!(any instanceof LivingEntityRenderer renderer)) return false;
        LivingEntityRenderState state = (LivingEntityRenderState) renderer.getAndUpdateRenderState(ent, tickDelta);
        EntityModel model = renderer.getModel();
        model.setAngles(state);

        Vec3d cam = Render3D.cameraPos();
        Vec3d off = renderer.getPositionOffset(state);
        MatrixStack ms = new MatrixStack();
        ms.translate(state.x - cam.x + off.x, state.y - cam.y + off.y, state.z - cam.z + off.z);
        float base = state.baseScale;
        ms.scale(base, base, base);
        LivingEntityRendererInvoker inv = (LivingEntityRendererInvoker) renderer;
        inv.bali$setupTransforms(state, ms, state.bodyYaw, base);
        ms.scale(-1, -1, 1);
        inv.bali$scale(state, ms);
        ms.translate(0, -1.501f, 0);

        return trace(model.getRootPart(), ms, cam, ent instanceof PlayerEntity, color);
    }

    private boolean wireframe(EndCrystalEntity crystal, float tickDelta, int color) {
        EntityRenderer<?, ?> any = mc.getEntityRenderDispatcher().getRenderer(crystal);
        if (!(any instanceof net.minecraft.client.render.entity.EndCrystalEntityRenderer renderer)) return false;
        var state = renderer.getAndUpdateRenderState(crystal, tickDelta);
        var model = ((dev.bali.mixin.EndCrystalEntityRendererAccessor) renderer).bali$getModel();
        model.setAngles(state);
        Vec3d cam = Render3D.cameraPos();
        MatrixStack ms = new MatrixStack();
        ms.translate(state.x - cam.x, state.y - cam.y, state.z - cam.z);
        ms.scale(2, 2, 2);
        ms.translate(0, -0.5f, 0);
        return trace(model.getRootPart(), ms, cam, false, color);
    }

    private boolean trace(ModelPart root, MatrixStack ms, Vec3d cam, boolean player, int color) {
        float width = lineWidth.getF();
        boolean[] any = {false};
        root.forEachCuboid(ms, (entry, path, index, cuboid) -> {
            if (player && path.indexOf('/', 1) > 0) return;
            if (!drawn(root, path)) return;
            any[0] = true;
            drawCuboid(entry.getPositionMatrix(), cuboid, cam, color, width);
        });
        return any[0];
    }

    private static boolean drawn(ModelPart root, String path) {
        ModelPart part = root;
        if (!part.visible) return false;
        for (String name : path.split("/")) {
            if (name.isEmpty()) continue;
            part = part.getChild(name);
            if (!part.visible) return false;
        }
        return !part.hidden;
    }

    private static final int[][] FACES = {{0, 2, 6, 4}, {1, 3, 7, 5}, {0, 1, 5, 4}, {2, 3, 7, 6}, {0, 1, 3, 2}, {4, 5, 7, 6}};

    public static volatile boolean drawingHand;

    public static void handOutline(MatrixStack matrices, net.minecraft.client.render.command.OrderedRenderCommandQueue queue,
                                   java.util.List<net.minecraft.client.render.model.BakedQuad> quads) {
        ESP esp = dev.bali.Bali.MODULES == null ? null : dev.bali.Bali.MODULES.get(ESP.class);
        if (esp == null || !esp.isEnabled() || !esp.handOutline.on() || quads.isEmpty()) return;
        int color = esp.rainbow.on() ? esp.rainbow() : esp.playerColor.argb() | 0xFF000000;
        float width = esp.handWidth.getF();
        Outline o = OUTLINES.computeIfAbsent(quads.get(0), k -> outlineOf(quads));
        if (OUTLINES.size() > 256) OUTLINES.clear();
        float[][] lines = o.lines();
        if (lines.length == 0) return;
        handQuadsDrawn += lines.length;
        lastHandLines = lines;
        queue.submitCustom(matrices, net.minecraft.client.render.RenderLayers.LINES, (entry, vc) -> {
            float z = 0;
            if (o.flat()) {
                Matrix4f m = entry.getPositionMatrix();
                float back = m.transformPosition(0.5f, 0.5f, o.zMin(), new Vector3f()).lengthSquared();
                float front = m.transformPosition(0.5f, 0.5f, o.zMax(), new Vector3f()).lengthSquared();
                z = front <= back ? o.zMax() + 0.002f : o.zMin() - 0.002f;
            }
            for (float[] l : lines) {
                float z1 = o.flat() ? z : l[2], z2 = o.flat() ? z : l[5];
                float dx = l[3] - l[0], dy = l[4] - l[1], dz = z2 - z1;
                float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (len < 1e-6f) continue;
                dx /= len;
                dy /= len;
                dz /= len;
                vc.vertex(entry, l[0], l[1], z1).color(color).normal(entry, dx, dy, dz).lineWidth(width);
                vc.vertex(entry, l[3], l[4], z2).color(color).normal(entry, dx, dy, dz).lineWidth(width);
            }
        });
    }

    private record Outline(float[][] lines, boolean flat, float zMin, float zMax) {}

    private static final java.util.Map<net.minecraft.client.render.model.BakedQuad, Outline> OUTLINES = new java.util.concurrent.ConcurrentHashMap<>();

    private static Outline outlineOf(java.util.List<net.minecraft.client.render.model.BakedQuad> quads) {
        float zMin = Float.MAX_VALUE, zMax = -Float.MAX_VALUE;
        for (var q : quads) for (int k = 0; k < 4; k++) {
            zMin = Math.min(zMin, q.getPosition(k).z());
            zMax = Math.max(zMax, q.getPosition(k).z());
        }
        boolean flat = zMax - zMin <= 1.5f / 16;
        java.util.List<float[]> out = new java.util.ArrayList<>();
        if (!flat) {
            for (var q : quads) for (int k = 0; k < 4; k++) {
                var a = q.getPosition(k);
                var b = q.getPosition((k + 1) % 4);
                out.add(new float[]{a.x(), a.y(), a.z(), b.x(), b.y(), b.z()});
            }
            return new Outline(out.toArray(new float[0][]), false, 0, 0);
        }
        java.util.Map<Long, int[]> edges = new java.util.LinkedHashMap<>();
        for (var q : quads) {
            var face = q.face();
            if (face.getAxis() == net.minecraft.util.math.Direction.Axis.Z) continue;
            int nx = face.getOffsetX(), ny = face.getOffsetY(), dx = -ny, dy = nx;
            int ax = Integer.MAX_VALUE, ay = 0, bx = 0, by = 0;
            int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
            for (int k = 0; k < 4; k++) {
                int x = Math.round(q.getPosition(k).x() * 16), y = Math.round(q.getPosition(k).y() * 16);
                int along = x * dx + y * dy;
                if (along < lo) { lo = along; ax = x; ay = y; }
                if (along > hi) { hi = along; bx = x; by = y; }
            }
            if (ax == Integer.MAX_VALUE || (bx - ax) * nx + (by - ay) * ny != 0) continue;
            for (int s = 0; s < hi - lo; s++) {
                int x1 = ax + dx * s, y1 = ay + dy * s, x2 = x1 + dx, y2 = y1 + dy;
                if (edges.remove(edgeKey(x2, y2, x1, y1)) != null) continue;
                edges.putIfAbsent(edgeKey(x1, y1, x2, y2), new int[]{x1, y1, x2, y2, nx, ny});
            }
        }
        java.util.List<int[]> list = new java.util.ArrayList<>(edges.values());
        java.util.Map<Long, java.util.List<Integer>> from = new java.util.HashMap<>();
        for (int i = 0; i < list.size(); i++) from.computeIfAbsent(key(list.get(i)[0], list.get(i)[1]), k -> new java.util.ArrayList<>()).add(i);
        boolean[] used = new boolean[list.size()];
        final double offset = 0.25, px = 1.0 / 16;
        for (int start = 0; start < list.size(); start++) {
            if (used[start]) continue;
            java.util.List<int[]> loop = new java.util.ArrayList<>();
            for (int cur = start; cur != -1 && !used[cur]; ) {
                used[cur] = true;
                int[] e = list.get(cur);
                loop.add(e);
                int dx = e[2] - e[0], dy = e[3] - e[1], next = -1, best = 2;
                for (int c : from.getOrDefault(key(e[2], e[3]), java.util.List.of())) {
                    if (used[c]) continue;
                    int[] f = list.get(c);
                    int turn = dx * (f[3] - f[1]) - dy * (f[2] - f[0]);
                    if (turn < best) {
                        best = turn;
                        next = c;
                    }
                }
                cur = next;
            }
            int m = loop.size();
            if (m < 4) continue;
            boolean closed = loop.get(m - 1)[2] == loop.get(0)[0] && loop.get(m - 1)[3] == loop.get(0)[1];
            java.util.List<double[]> pts = new java.util.ArrayList<>();
            for (int i = 0; i < m; i++) {
                int[] in = loop.get((i - 1 + m) % m), cur = loop.get(i);
                boolean ends = !closed && i == 0;
                if (!ends && in[4] == cur[4] && in[5] == cur[5]) continue;
                double ox = ends ? cur[4] : in[4] + cur[4], oy = ends ? cur[5] : in[5] + cur[5];
                pts.add(new double[]{cur[0] + ox * offset, cur[1] + oy * offset});
            }
            if (!closed) {
                int[] last = loop.get(m - 1);
                pts.add(new double[]{last[2] + last[4] * offset, last[3] + last[5] * offset});
            }
            int segments = closed ? pts.size() : pts.size() - 1;
            for (int i = 0; i < segments; i++) {
                double[] a = pts.get(i), b = pts.get((i + 1) % pts.size());
                out.add(new float[]{(float) (a[0] * px), (float) (a[1] * px), 0, (float) (b[0] * px), (float) (b[1] * px), 0});
            }
        }
        return new Outline(out.toArray(new float[0][]), true, zMin, zMax);
    }

    private static long key(int x, int y) { return ((long) x << 32) ^ (y & 0xFFFFFFFFL); }

    private static long edgeKey(int x1, int y1, int x2, int y2) {
        return ((long) (x1 & 0xFFFF) << 48) | ((long) (y1 & 0xFFFF) << 32) | ((long) (x2 & 0xFFFF) << 16) | (y2 & 0xFFFF);
    }

    public static volatile int handQuadsDrawn;
    public static volatile float[][] lastHandLines;

    private static final int[][] EDGES = {{0, 1}, {0, 2}, {0, 4}, {1, 3}, {1, 5}, {2, 3}, {2, 6}, {3, 7}, {4, 5}, {4, 6}, {5, 7}, {6, 7}};

    public static volatile java.util.List<Vec3d[]> debugBoxes;
    private java.util.List<Vec3d[]> capture;

    private void drawCuboid(Matrix4f m, ModelPart.Cuboid c, Vec3d cam, int color, float width) {
        Vec3d[] p = new Vec3d[8];
        for (int i = 0; i < 8; i++) {
            Vector3f v = m.transformPosition(((i & 1) == 0 ? c.minX : c.maxX) / 16f, ((i & 2) == 0 ? c.minY : c.maxY) / 16f,
                ((i & 4) == 0 ? c.minZ : c.maxZ) / 16f, new Vector3f());
            p[i] = new Vec3d(cam.x + v.x, cam.y + v.y, cam.z + v.z);
        }
        if (mode.is(Mode.Solid)) {
            int fill = (color & 0x00FFFFFF) | (fillAlpha.getI() << 24);
            for (int[] f : FACES) Render3D.quad(p[f[0]], p[f[1]], p[f[2]], p[f[3]], fill);
        }
        for (int[] edge : EDGES) Render3D.line(p[edge[0]], p[edge[1]], color, width);
        if (capture != null) capture.add(p);
        if (recording != null) recording.cuboids.add(p);
    }

    private Integer colorFor(Entity ent) {
        if (ent instanceof ItemEntity) return items.on() ? itemColor.argb() : null;
        if (ent instanceof EndCrystalEntity) return crystals.on() ? crystalColor.argb() : null;
        if (ent instanceof PlayerEntity p) {
            if (!players.on() || p.isSpectator()) return null;
            return EntityUtil.isFriend(p) ? friendColor.argb() : playerColor.argb();
        }
        return switch (EntityUtil.kind(ent)) {
            case HOSTILE -> hostiles.on() ? hostileColor.argb() : null;
            case PASSIVE -> passives.on() ? passiveColor.argb() : null;
            default -> null;
        };
    }
}
