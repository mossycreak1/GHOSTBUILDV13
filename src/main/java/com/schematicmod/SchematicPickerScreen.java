package com.schematicmod;

import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pick a schematic from the library. Whichever file is highlighted gets loaded in the background and
 * shown as a turning 3D-style preview next to the list, so you can see what you're about to place.
 */
public class SchematicPickerScreen extends Screen {
	private static final int PER_PAGE = 7;

	private static int page = 0;
	private static String highlighted = null;

	// Previews are loaded once and kept for the rest of the session, so flipping back and forth is instant.
	private static final Map<String, LoadedSchematic> cache = new ConcurrentHashMap<>();
	private static final Set<String> loading = ConcurrentHashMap.newKeySet();
	private static final Set<String> failed = ConcurrentHashMap.newKeySet();

	private final Screen parent;
	private List<String> files;
	private int px, py, pw, ph, lx, rx, rw, y0;
	private double mouseX, mouseY;

	public SchematicPickerScreen(Screen parent) {
		super(Text.literal("Choose schematic"));
		this.parent = parent;
	}

	private void btn(String label, int x, int y, int w, int h, int style, ButtonWidget.PressAction action) {
		addDrawableChild(new FancyButton(x, y, w, h, Text.literal(label), action, style));
	}

	private void reopen() {
		this.client.setScreen(new SchematicPickerScreen(parent));
	}

	@Override
	protected void init() {
		BlockPreview.forgetArea();
		files = SchematicManager.listFiles();
		int pages = Math.max(1, (files.size() + PER_PAGE - 1) / PER_PAGE);
		if (page >= pages) page = pages - 1;

		pw = Math.min(this.width - 16, 460);
		ph = Math.min(this.height - 8, 276);
		px = (this.width - pw) / 2;
		py = (this.height - ph) / 2;
		lx = px + 10;
		rx = px + 222;
		rw = pw - 232;
		y0 = py + 34;

		if (highlighted == null && !files.isEmpty()) {
			highlighted = files.get(0);
			requestPreview(highlighted);
		}

		// ----- library (left) -----
		int ly = y0 + 12;
		for (int i = 0; i < PER_PAGE; i++) {
			int idx = page * PER_PAGE + i;
			if (idx >= files.size()) break;
			String f = files.get(idx);
			btn(f, lx, ly + i * 20, 200, 18, f.equals(highlighted) ? 2 : 0, b -> {
				highlighted = f;
				requestPreview(f);
				reopen();
			});
		}
		int pagerY = ly + PER_PAGE * 20 + 2;
		btn("<", lx, pagerY, 24, 16, 0, b -> { if (page > 0) { page--; reopen(); } });
		btn(">", lx + 176, pagerY, 24, 16, 0, b -> { if (page < pages - 1) { page++; reopen(); } });
		btn("Upload file(s)...", lx, pagerY + 22, 200, 18, 0, b -> {
			for (String p : SchematicManager.browse()) importOne(Paths.get(p));
			reopen();
		});

		// ----- preview (right) -----
		btn("Big view", px + pw - 72, py + 4, 64, 16, 0, b -> {
			if (highlighted != null) this.client.setScreen(new PreviewScreen(this, highlighted));
		});
		btn("Use this schematic", rx, py + ph - 54, rw, 20, 1, b -> {
			if (highlighted != null) SchematicScreen.setSelected(highlighted);
			close();
		});
		btn("Cancel", rx, py + ph - 30, rw, 18, 0, b -> close());
	}

	static void requestPreview(String f) {
		if (f == null || cache.containsKey(f) || loading.contains(f) || failed.contains(f)) return;
		loading.add(f);
		Thread t = new Thread(() -> {
			try {
				LoadedSchematic s = SchematicLoader.load(SchematicManager.DIR.resolve(f));
				cache.put(f, s);
			} catch (Throwable e) {
				failed.add(f);
			} finally {
				loading.remove(f);
			}
		}, "schematic-preview-loader");
		t.setDaemon(true);
		t.setPriority(Thread.MIN_PRIORITY);
		t.start();
	}

	/** The loaded preview for a file, or null while it is still loading or if it failed. */
	static LoadedSchematic preview(String f) {
		requestPreview(f);
		return cache.get(f);
	}

	static boolean previewFailed(String f) { return failed.contains(f); }

	private void importOne(Path p) {
		try {
			String n = SchematicManager.importFile(p);
			if (n == null) SchematicManager.status = "Unsupported file type: " + p.getFileName();
			else { highlighted = n; requestPreview(n); SchematicManager.status = "Added " + n; }
		} catch (Exception e) {
			SchematicManager.status = "Couldn't add " + p.getFileName() + ": " + e.getMessage();
		}
	}

	@Override
	public void onFilesDropped(List<Path> paths) {
		for (Path p : paths) importOne(p);
		reopen();
	}

	@Override
	public void renderBackground(DrawContext c, int mouseX, int mouseY, float delta) {
		c.fill(0, 0, this.width, this.height, Theme.dim());
		Theme.frame(c, px - 1, py - 1, px + pw + 1, py + ph + 1, Theme.edge());
		c.fill(px, py, px + pw, py + ph, Theme.panel());
		c.fillGradient(px, py, px + pw, py + 24, Theme.mix(Theme.panel(), Theme.accent(), 0.18f) & 0x70FFFFFF, Theme.panel());
		c.fill(px, py + 24, px + pw, py + 25, Theme.accent());
		c.fill(lx - 4, y0 - 4, lx + 204, py + ph - 38, 0x30000000);
		c.fill(rx - 4, y0 - 4, rx + rw + 4, py + ph - 60, 0x30000000);
	}

	@Override
	public void render(DrawContext c, int mouseX, int mouseY, float delta) {
		super.render(c, mouseX, mouseY, delta);
		this.mouseX = mouseX;
		this.mouseY = mouseY;

		c.drawTextWithShadow(this.textRenderer, Text.literal("CHOOSE SCHEMATIC").formatted(Formatting.BOLD), px + 12, py + 8, Theme.title());
		c.drawTextWithShadow(this.textRenderer, Text.literal("LIBRARY"), lx, y0, Theme.dimText());
		c.drawTextWithShadow(this.textRenderer, Text.literal("PREVIEW"), rx, y0, Theme.dimText());

		int pages = Math.max(1, (files.size() + PER_PAGE - 1) / PER_PAGE);
		String pg = (page + 1) + " / " + pages;
		c.drawCenteredTextWithShadow(this.textRenderer, Text.literal(pg), lx + 100, y0 + 12 + PER_PAGE * 20 + 6, Theme.text());
		if (files.isEmpty()) {
			c.drawCenteredTextWithShadow(this.textRenderer, Text.literal("No schematics yet"), lx + 100, y0 + 40, Theme.text());
			c.drawCenteredTextWithShadow(this.textRenderer, Text.literal("Drop files here or press Upload"), lx + 100, y0 + 54, Theme.dimText());
		}

		int boxX = rx, boxY = y0 + 12, boxW = rw, boxH = (py + ph - 60) - boxY;
		if (highlighted == null) {
			c.drawCenteredTextWithShadow(this.textRenderer, Text.literal("Pick a schematic to preview it"), boxX + boxW / 2, boxY + boxH / 2, Theme.dimText());
		} else if (failed.contains(highlighted)) {
			c.drawCenteredTextWithShadow(this.textRenderer, Text.literal("Couldn't preview this file"), boxX + boxW / 2, boxY + boxH / 2, Theme.dimText());
		} else {
			LoadedSchematic s = cache.get(highlighted);
			if (s == null) {
				c.drawCenteredTextWithShadow(this.textRenderer, Text.literal("Loading preview..."), boxX + boxW / 2, boxY + boxH / 2, Theme.dimText());
			} else {
				BlockPreview.draw(c, s, boxX + 2, boxY + 2, boxW - 4, boxH - 16);
				String info = s.sx + " x " + s.sy + " x " + s.sz + "  (" + s.count + " blocks)";
				c.drawCenteredTextWithShadow(this.textRenderer, Text.literal(info), boxX + boxW / 2, boxY + boxH - 10, Theme.dimText());
			}
		}
	}

	@Override
	public boolean mouseClicked(Click click, boolean doubled) {
		if (super.mouseClicked(click, doubled)) return true;
		if (!BlockPreview.press(mouseX, mouseY, click.button())) return false;
		if (doubled) BlockPreview.reset();
		return true;
	}

	@Override
	public boolean mouseDragged(Click click, double offsetX, double offsetY) {
		return BlockPreview.drag(offsetX, offsetY) || super.mouseDragged(click, offsetX, offsetY);
	}

	@Override
	public boolean mouseReleased(Click click) {
		BlockPreview.release();
		return super.mouseReleased(click);
	}

	@Override
	public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
		return BlockPreview.scroll(x, y, vertical) || super.mouseScrolled(x, y, horizontal, vertical);
	}

	@Override
	public void close() {
		this.client.setScreen(parent);
	}

	@Override
	public boolean shouldPause() {
		return false;
	}
}
