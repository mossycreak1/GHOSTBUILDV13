package com.schematicmod;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.model.BakedQuad;
import net.minecraft.client.render.model.BlockModelPart;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.texture.Sprite;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.random.Random;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.EmptyBlockView;
import org.joml.Vector3fc;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Interactive textured 3D preview. Drag to turn, right-drag to move, scroll to zoom. Frames are drawn on a
 * background thread and only when the view changes; low resolution while moving, sharp once you stop.
 */
public final class BlockPreview {
	private BlockPreview() {}

	private static final Identifier ID = Identifier.of("schematicmod", "preview");
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "schematic-preview-draw");
		t.setDaemon(true);
		t.setPriority(Thread.MIN_PRIORITY);
		return t;
	});

	private record Request(PreviewRaster.Camera cam, int w, int h) {}
	private record Frame(LoadedSchematic s, Request req, int[] pixels) {}

	private static LoadedSchematic forSchematic;
	private static PreviewRaster.Mesh mesh;
	private static CompletableFuture<Frame> pending;
	private static Request shown;
	private static NativeImageBackedTexture texture;
	private static int texW, texH;

	// camera
	private static double yaw, pitch, zoom, panX, panY;
	private static boolean touched;
	private static long movedAt, openedAt;

	// where the preview was last drawn, for mouse handling
	private static int areaX, areaY, areaW, areaH, dragButton = -1;

	public static void reset() {
		yaw = Math.toRadians(45);
		pitch = Math.toRadians(30);
		zoom = 1;
		panX = panY = 0;
		touched = false;
		openedAt = System.currentTimeMillis();
	}

	private static boolean inside(double x, double y) {
		return x >= areaX && y >= areaY && x < areaX + areaW && y < areaY + areaH;
	}

	/** Call from a screen's init so a preview that isn't on screen can't catch the mouse. */
	public static void forgetArea() {
		areaW = areaH = 0;
		dragButton = -1;
	}

	public static boolean press(double x, double y, int button) {
		if (!inside(x, y)) return false;
		dragButton = button;
		return true;
	}

	public static boolean drag(double dx, double dy) {
		if (dragButton < 0) return false;
		if (dragButton == 0) {
			yaw -= dx * 0.012;
			pitch = Math.max(-Math.PI / 2, Math.min(Math.PI / 2, pitch + dy * 0.012));
		} else {
			panX += dx;
			panY += dy;
		}
		moved();
		return true;
	}

	public static void release() { dragButton = -1; }

	public static boolean scroll(double x, double y, double amount) {
		if (!inside(x, y)) return false;
		double old = zoom;
		zoom = Math.max(0.5, Math.min(40, zoom * Math.pow(1.2, amount)));
		// keep the point under the cursor where it is
		double f = zoom / old, mx = x - (areaX + areaW / 2.0), my = y - (areaY + areaH / 2.0);
		panX = mx + (panX - mx) * f;
		panY = my + (panY - my) * f;
		moved();
		return true;
	}

	private static void moved() {
		touched = true;
		movedAt = System.currentTimeMillis();
	}

	public static void draw(DrawContext c, LoadedSchematic s, int x, int y, int w, int h) {
		areaX = x; areaY = y; areaW = w; areaH = h;
		if (w <= 0 || h <= 0) return;
		MinecraftClient mc = MinecraftClient.getInstance();
		if (s != forSchematic) {
			forSchematic = s;
			mesh = buildMesh(mc, s);
			shown = null;
			reset();
		}

		if (pending != null && pending.isDone()) {
			if (!pending.isCompletedExceptionally()) {
				Frame f = pending.join();
				if (f.s() == forSchematic) upload(mc, f);
			}
			pending = null;
		}
		if (pending == null) {
			long now = System.currentTimeMillis();
			// slow turntable until the player takes over
			double turn = touched ? 0 : (now - openedAt) / 100 * 0.035;
			boolean moving = !touched || now - movedAt < 200;
			double res = Math.max(1, mc.getWindow().getScaleFactor());
			if (moving) res = Math.min(res, touched ? 1 : 2);
			Request req = new Request(new PreviewRaster.Camera(yaw + turn, pitch, zoom, panX * res, panY * res),
					(int) (w * res), (int) (h * res));
			if (!req.equals(shown)) {
				PreviewRaster.Mesh m = mesh;
				pending = CompletableFuture.supplyAsync(
						() -> new Frame(s, req, PreviewRaster.render(m, req.cam(), req.w(), req.h())), WORKER);
			}
		}

		if (shown != null) {
			c.drawTexture(RenderPipelines.GUI_TEXTURED, ID, x, y, 0f, 0f, w, h, texW, texH, texW, texH);
		}
	}

	private static void upload(MinecraftClient mc, Frame f) {
		int w = f.req().w(), h = f.req().h();
		if (texture == null || w != texW || h != texH) {
			texture = new NativeImageBackedTexture(() -> "ghostbuilds preview", new NativeImage(w, h, true));
			mc.getTextureManager().registerTexture(ID, texture); // closes the previous one
			texW = w; texH = h;
		}
		NativeImage img = texture.getImage();
		int[] p = f.pixels();
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) img.setColorArgb(x, y, p[y * w + x]);
		}
		texture.upload();
		shown = f.req();
	}

	// ----- turning the schematic into textured quads (main thread, once per schematic) -----

	private static final float[][] SHADES = {{0.5f}, {1f}, {0.8f}, {0.8f}, {0.6f}, {0.6f}}; // down up north south west east

	private static PreviewRaster.Mesh buildMesh(MinecraftClient mc, LoadedSchematic s) {
		Map<Identifier, PreviewRaster.Tex> textures = new HashMap<>();
		Map<BlockState, PreviewRaster.Quad[]> models = new HashMap<>();
		int n = s.count + s.tiles.size() + s.fluids.size();
		float[] x = new float[n], y = new float[n], z = new float[n];
		PreviewRaster.Quad[][] quads = new PreviewRaster.Quad[n][];
		byte[] hidden = new byte[n];

		// which cells hold a solid cube, so faces pressed against them can be skipped
		long vol = (long) s.sx * s.sy * s.sz;
		java.util.BitSet solid = vol > 0 && vol < Integer.MAX_VALUE ? new java.util.BitSet((int) vol) : null;
		if (solid != null) {
			for (int i = 0; i < s.count; i++) {
				if (s.states[i].isOpaqueFullCube()) solid.set((s.ys[i] * s.sz + s.zs[i]) * s.sx + s.xs[i]);
			}
		}

		int k = 0;
		for (int i = 0; i < s.count; i++, k++) {
			x[k] = s.xs[i]; y[k] = s.ys[i]; z[k] = s.zs[i];
			quads[k] = models.computeIfAbsent(s.states[i], st -> modelQuads(mc, st, textures));
			if (solid == null) continue;
			for (Direction d : Direction.values()) {
				int nx = s.xs[i] + d.getOffsetX(), ny = s.ys[i] + d.getOffsetY(), nz = s.zs[i] + d.getOffsetZ();
				if (nx >= 0 && ny >= 0 && nz >= 0 && nx < s.sx && ny < s.sy && nz < s.sz
						&& solid.get((ny * s.sz + nz) * s.sx + nx)) hidden[k] |= (byte) (1 << d.ordinal());
			}
		}
		// chests, signs, beds, heads...: their outline as a box with the block's main texture
		Map<BlockState, PreviewRaster.Quad[]> boxes = new HashMap<>();
		for (LoadedSchematic.TileData t : s.tiles) {
			x[k] = t.x(); y[k] = t.y(); z[k] = t.z();
			quads[k++] = boxes.computeIfAbsent(t.state(), st -> {
				VoxelShape shape = st.getOutlineShape(EmptyBlockView.INSTANCE, BlockPos.ORIGIN);
				if (shape.isEmpty()) return new PreviewRaster.Quad[0];
				Sprite sprite = mc.getBlockRenderManager().getModel(st).particleSprite();
				List<PreviewRaster.Quad> out = new ArrayList<>();
				box(out, shape.getBoundingBox(), texture(mc, sprite, textures), 0xFFFFFF, false, 63);
				return out.toArray(PreviewRaster.Quad[]::new);
			});
		}
		for (LoadedSchematic.Fluid f : s.fluids) {
			x[k] = f.x(); y[k] = f.y(); z[k] = f.z();
			PreviewRaster.Tex tex = texture(mc, Identifier.ofVanilla(f.lava() ? "block/lava_still" : "block/water_still"), textures);
			List<PreviewRaster.Quad> out = new ArrayList<>();
			// the schematic's face bits are up, down, north, south, west, east; Direction starts with down, up
			int m = f.faces();
			int faces = (m & 60) | ((m & 1) << 1) | ((m & 2) >> 1);
			box(out, new Box(0, 0, 0, 1, f.height(), 1), tex, f.lava() ? 0xFFFFFF : 0x3F76E4, !f.lava(), faces);
			quads[k++] = out.toArray(PreviewRaster.Quad[]::new);
		}
		return new PreviewRaster.Mesh(s.sx, s.sy, s.sz, x, y, z, quads, hidden);
	}

	private static PreviewRaster.Quad[] modelQuads(MinecraftClient mc, BlockState state, Map<Identifier, PreviewRaster.Tex> textures) {
		List<PreviewRaster.Quad> out = new ArrayList<>();
		for (BlockModelPart part : mc.getBlockRenderManager().getModel(state).getParts(Random.create(42L))) {
			for (Direction d : Direction.values()) {
				for (BakedQuad q : part.getQuads(d)) out.add(convert(mc, state, q, 1 << d.ordinal(), textures));
			}
			for (BakedQuad q : part.getQuads(null)) out.add(convert(mc, state, q, 0, textures));
		}
		return out.toArray(PreviewRaster.Quad[]::new);
	}

	private static PreviewRaster.Quad convert(MinecraftClient mc, BlockState state, BakedQuad q, int cullBit,
	                                          Map<Identifier, PreviewRaster.Tex> textures) {
		Sprite sprite = q.sprite();
		float[] pos = new float[12], uv = new float[8];
		for (int i = 0; i < 4; i++) {
			Vector3fc p = q.getPosition(i);
			pos[i * 3] = p.x(); pos[i * 3 + 1] = p.y(); pos[i * 3 + 2] = p.z();
			// two floats packed into a long, in atlas coordinates
			long packed = q.getTexcoords(i);
			float u = Float.intBitsToFloat((int) (packed >>> 32)), v = Float.intBitsToFloat((int) packed);
			uv[i * 2] = (u - sprite.getMinU()) / (sprite.getMaxU() - sprite.getMinU());
			uv[i * 2 + 1] = (v - sprite.getMinV()) / (sprite.getMaxV() - sprite.getMinV());
		}
		int tint = q.tintIndex() < 0 ? 0xFFFFFF : mc.getBlockColors().getColor(state, null, null, q.tintIndex()) & 0xFFFFFF;
		PreviewRaster.Tex tex = texture(mc, sprite, textures);
		return new PreviewRaster.Quad(pos, uv, tex, tint, SHADES[q.face().ordinal()][0], seeThrough(tex), cullBit);
	}

	private static boolean seeThrough(PreviewRaster.Tex t) {
		for (int i = 0; i < t.w * t.h; i++) {
			int a = t.argb[i] >>> 24;
			if (a >= 25 && a < 250) return true;
		}
		return false;
	}

	private static void box(List<PreviewRaster.Quad> out, Box b, PreviewRaster.Tex tex, int tint, boolean translucent, int faces) {
		float x0 = (float) b.minX, y0 = (float) b.minY, z0 = (float) b.minZ;
		float x1 = (float) b.maxX, y1 = (float) b.maxY, z1 = (float) b.maxZ;
		float[][] f = {
				{x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1}, // down
				{x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0}, // up
				{x1, y1, z0, x1, y0, z0, x0, y0, z0, x0, y1, z0}, // north
				{x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1}, // south
				{x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1}, // west
				{x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0}, // east
		};
		float[] uv = {0, 0, 0, 1, 1, 1, 1, 0};
		for (int d = 0; d < 6; d++) {
			if ((faces & (1 << d)) != 0) out.add(new PreviewRaster.Quad(f[d], uv, tex, tint, SHADES[d][0], translucent, 0));
		}
	}

	private static PreviewRaster.Tex texture(MinecraftClient mc, Sprite sprite, Map<Identifier, PreviewRaster.Tex> cache) {
		return texture(mc, sprite.getContents().getId(), cache);
	}

	/** Reads a block texture's pixels from the active resource packs (first frame only if animated). */
	private static PreviewRaster.Tex texture(MinecraftClient mc, Identifier id, Map<Identifier, PreviewRaster.Tex> cache) {
		return cache.computeIfAbsent(id, key -> {
			Identifier path = Identifier.of(key.getNamespace(), "textures/" + key.getPath() + ".png");
			try (InputStream in = mc.getResourceManager().getResource(path).orElseThrow().getInputStream();
			     NativeImage img = NativeImage.read(in)) {
				int w = img.getWidth(), h = Math.min(img.getHeight(), img.getWidth());
				int[] argb = new int[w * h];
				for (int y = 0; y < h; y++) {
					for (int x = 0; x < w; x++) argb[y * w + x] = img.getColorArgb(x, y);
				}
				return new PreviewRaster.Tex(w, h, argb);
			} catch (Exception e) {
				return new PreviewRaster.Tex(1, 1, new int[]{0xFF808080});
			}
		});
	}
}
