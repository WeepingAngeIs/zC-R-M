package dev.anya.crmp.probe;

import net.neoforged.fml.common.Mod;

/** Test driver only; never shipped in the production JAR. */
@Mod("crmp_probe")
public final class PackagedProbe {
    public PackagedProbe() {
        if (!"true".equals(System.getenv("GITHUB_ACTIONS"))) {
            throw new IllegalStateException("The packaged CRMP probe runs only in hosted CI");
        }
    }
}
