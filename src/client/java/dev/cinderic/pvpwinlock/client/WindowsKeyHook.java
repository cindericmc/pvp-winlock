package dev.cinderic.pvpwinlock.client;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HMODULE;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.LPARAM;
import com.sun.jna.platform.win32.WinDef.LRESULT;
import com.sun.jna.platform.win32.WinDef.WPARAM;
import com.sun.jna.platform.win32.WinUser;
import com.sun.jna.platform.win32.WinUser.HHOOK;
import com.sun.jna.platform.win32.WinUser.KBDLLHOOKSTRUCT;
import com.sun.jna.platform.win32.WinUser.LowLevelKeyboardProc;
import com.sun.jna.platform.win32.WinUser.MSG;
import com.sun.jna.ptr.IntByReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Low-level keyboard hook that swallows LWIN/RWIN while the game is in active play.
 * The hook runs on its own thread with a message loop and never touches Minecraft
 * objects; it only reads a volatile flag the game thread updates each tick.
 */
public final class WindowsKeyHook {
	private static final Logger LOGGER = LoggerFactory.getLogger("pvp-winlock");

	private static final int VK_LWIN = 0x5B;
	private static final int VK_RWIN = 0x5C;
	private static final int WM_QUIT = 0x0012;
	private static final int WM_KEYDOWN = 0x0100;
	private static final int WM_KEYUP = 0x0101;
	private static final int WM_SYSKEYDOWN = 0x0104;
	private static final int WM_SYSKEYUP = 0x0105;
	private static final int LLKHF_INJECTED = 0x10;

	// If the game thread stops ticking (freeze/hang), stop blocking after 2 seconds.
	private static final long STALE_NANOS = 2_000_000_000L;

	private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
	private static volatile boolean gameplayActive = false;
	private static volatile long lastUpdateNanos = 0L;
	private static volatile HHOOK hook;
	private static volatile int hookThreadId;

	// Only touched on the hook thread. Index 0 = LWIN, 1 = RWIN.
	private static final boolean[] IS_DOWN = new boolean[2];
	private static final boolean[] SWALLOWED = new boolean[2];

	// Strong reference so the native callback is never garbage collected.
	private static LowLevelKeyboardProc proc;

	private WindowsKeyHook() {
	}

	public static void setGameplayActive(boolean active) {
		gameplayActive = active;
		lastUpdateNanos = System.nanoTime();
	}

	public static void install() {
		if (!INSTALLED.compareAndSet(false, true)) {
			return;
		}

		CountDownLatch ready = new CountDownLatch(1);
		Thread thread = new Thread(() -> runHookThread(ready), "WinKey-Hook");
		thread.setDaemon(true);
		thread.start();

		try {
			ready.await(3, TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	public static synchronized void uninstall() {
		gameplayActive = false;

		HHOOK h = hook;
		hook = null;
		if (h != null) {
			User32.INSTANCE.UnhookWindowsHookEx(h);
			LOGGER.info("Windows key hook removed.");
		}

		int threadId = hookThreadId;
		hookThreadId = 0;
		if (threadId != 0) {
			User32.INSTANCE.PostThreadMessage(threadId, WM_QUIT, new WPARAM(0), new LPARAM(0));
		}

		INSTALLED.set(false);
	}

	private static void runHookThread(CountDownLatch ready) {
		User32 user32 = User32.INSTANCE;

		try {
			hookThreadId = Kernel32.INSTANCE.GetCurrentThreadId();

			proc = new LowLevelKeyboardProc() {
				@Override
				public LRESULT callback(int nCode, WPARAM wParam, KBDLLHOOKSTRUCT info) {
					return onKey(nCode, wParam, info);
				}
			};

			HMODULE module = Kernel32.INSTANCE.GetModuleHandle(null);
			hook = user32.SetWindowsHookEx(WinUser.WH_KEYBOARD_LL, proc, module, 0);

			if (hook == null) {
				LOGGER.error("SetWindowsHookEx failed, error {}", Kernel32.INSTANCE.GetLastError());
				hookThreadId = 0;
				INSTALLED.set(false);
				return;
			}
			LOGGER.info("Windows key hook installed.");
		} finally {
			ready.countDown();
		}

		// A low-level hook only works while its thread pumps messages.
		MSG msg = new MSG();
		while (user32.GetMessage(msg, null, 0, 0) > 0) {
			user32.TranslateMessage(msg);
			user32.DispatchMessage(msg);
		}
	}

	private static LRESULT onKey(int nCode, WPARAM wParam, KBDLLHOOKSTRUCT info) {
		if (nCode >= 0 && (info.flags & LLKHF_INJECTED) == 0) {
			int vk = info.vkCode;
			if (vk == VK_LWIN || vk == VK_RWIN) {
				int i = (vk == VK_LWIN) ? 0 : 1;
				int msg = wParam.intValue();

				if (msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN) {
					// Decide once per press, so key repeat and the matching key-up agree.
					if (!IS_DOWN[i]) {
						IS_DOWN[i] = true;
						SWALLOWED[i] = shouldBlock();
					}
					if (SWALLOWED[i]) {
						return new LRESULT(1);
					}
				} else if (msg == WM_KEYUP || msg == WM_SYSKEYUP) {
					IS_DOWN[i] = false;
					boolean swallowed = SWALLOWED[i];
					SWALLOWED[i] = false;
					// Never let a key-up through for a key-down we swallowed (or the reverse).
					if (swallowed) {
						return new LRESULT(1);
					}
				}
			}
		}

		return User32.INSTANCE.CallNextHookEx(hook, nCode, wParam,
				new LPARAM(Pointer.nativeValue(info.getPointer())));
	}

	private static boolean shouldBlock() {
		if (!gameplayActive) {
			return false;
		}
		if (System.nanoTime() - lastUpdateNanos > STALE_NANOS) {
			return false;
		}

		// Second check: the foreground window must belong to this process.
		HWND foreground = User32.INSTANCE.GetForegroundWindow();
		if (foreground == null) {
			return false;
		}
		IntByReference pid = new IntByReference();
		User32.INSTANCE.GetWindowThreadProcessId(foreground, pid);
		return pid.getValue() == Kernel32.INSTANCE.GetCurrentProcessId();
	}
}
