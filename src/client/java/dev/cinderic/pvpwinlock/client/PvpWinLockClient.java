package dev.cinderic.pvpwinlock.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

public class PvpWinLockClient implements ClientModInitializer {
	private static final Logger LOGGER = LoggerFactory.getLogger("pvp-winlock");

	@Override
	public void onInitializeClient() {
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		if (!os.contains("win")) {
			LOGGER.info("Not Windows ({}), PvP WinLock disabled.", os);
			return;
		}

		try {
			WindowsKeyHook.install();
		} catch (Throwable t) {
			LOGGER.error("Could not install the Windows key hook", t);
			return;
		}

		// Runs every tick on the game thread. The hook thread only reads the result.
		ClientTickEvents.END_CLIENT_TICK.register(client -> WindowsKeyHook.setGameplayActive(
				client.level != null
						&& client.screen == null
						&& client.isWindowActive()));

		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> WindowsKeyHook.uninstall());
		Runtime.getRuntime().addShutdownHook(new Thread(WindowsKeyHook::uninstall, "WinKey-Unhook"));
	}
}
