package com.schematicmod;

import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;

/** The preview filling the whole window. */
public class PreviewScreen extends Screen {
	private final Screen parent;
	private final String file;
	private double mouseX, mouseY;

	public PreviewScreen(Screen parent, String file) {
		super(Text.literal("Preview"));
		this.parent = parent;
		this.file = file;
	}

	@Override
	protected void init() {
		BlockPreview.forgetArea();
		addDrawableChild(new FancyButton(this.width - 138, 6, 64, 16, Text.literal("Reset view"), b -> BlockPreview.reset(), 0));
		addDrawableChild(new FancyButton(this.width - 70, 6, 64, 16, Text.literal("Back"), b -> close(), 1));
	}

	@Override
	public void renderBackground(DrawContext c, int mouseX, int mouseY, float delta) {
		c.fill(0, 0, this.width, this.height, Theme.dim());
		c.fill(4, 26, this.width - 4, this.height - 16, Theme.panel());
	}

	@Override
	public void render(DrawContext c, int mouseX, int mouseY, float delta) {
		super.render(c, mouseX, mouseY, delta);
		this.mouseX = mouseX;
		this.mouseY = mouseY;
		Marquee.draw(c, file, 8, 10, this.width - 156, Theme.title());
		LoadedSchematic s = SchematicPickerScreen.preview(file);
		if (s != null) {
			BlockPreview.draw(c, s, 6, 28, this.width - 12, this.height - 46);
		} else {
			String msg = SchematicPickerScreen.previewFailed(file) ? "Couldn't preview this file" : "Loading preview...";
			c.drawCenteredTextWithShadow(this.textRenderer, Text.literal(msg), this.width / 2, this.height / 2, Theme.dimText());
		}
		c.drawCenteredTextWithShadow(this.textRenderer, Text.literal("Drag: turn   Right-drag: move   Scroll: zoom   Double-click: reset"),
				this.width / 2, this.height - 11, Theme.dimText());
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
