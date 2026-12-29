package com.schematicmod;

import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.concurrent.ThreadLocalRandom;

/** Sometimes shows "mossycreak" at the top of the title screen. */
public final class TitleBrand {
	private TitleBrand() {}

	/** 1 in CHANCE visits to the title screen. */
	private static final int CHANCE = 3;
	private static Screen last;
	private static boolean show;

	public static void register() {
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if (!(screen instanceof TitleScreen)) return;
			if (screen != last) { // roll once per visit, not again on window resize
				last = screen;
				show = ThreadLocalRandom.current().nextInt(CHANCE) == 0;
			}
			if (!show) return;
			ScreenEvents.afterRender(screen).register((s, c, mouseX, mouseY, delta) ->
					c.drawCenteredTextWithShadow(MinecraftClient.getInstance().textRenderer,
							Text.literal("mossycreak").formatted(Formatting.BOLD), s.width / 2, 8, 0xFF7FBF5F));
		});
	}
}
