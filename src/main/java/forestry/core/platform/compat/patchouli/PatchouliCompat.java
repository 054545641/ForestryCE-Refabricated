package forestry.core.platform.compat.patchouli;

import forestry.core.manual.ManualAccess;

public final class PatchouliCompat {
	private PatchouliCompat() {
	}

	// Only load the adapter after Fabric Loader has detected Patchouli.
	public static void init() {
		ManualAccess.install(new PatchouliManualAccess());
	}
}
