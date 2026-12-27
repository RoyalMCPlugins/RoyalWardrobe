package com.mystipixel.royalwardrobe.scope;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Remembers on disk that wardrobes on this server have been scoped per profile with another profile plugin's
 * placeholder. RoyalSkyblock's own was kept here too before {@code ProfileScope} remembered it by itself.
 * Without it, a boot where the profile plugin failed to load would quietly hand out the shared per-player
 * wardrobe, and whatever was stored there would vanish again on the next good restart. Blanking or
 * changing the placeholder is how an owner moves off per-profile mode, so the latch only holds for the
 * placeholder it was written with.
 */
public final class ScopeLatch {

    private final Path file;
    private final Logger logger;
    private String remembered;

    public ScopeLatch(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
        this.remembered = read(file, logger);
    }

    /** Whether per-profile mode was seen for {@code placeholder} on an earlier run or this one. */
    public boolean seen(String placeholder) {
        return placeholder != null && !placeholder.isEmpty() && placeholder.equals(remembered);
    }

    /** Whether an older version noted here that this server uses RoyalSkyblock's profiles. */
    public boolean seenSkyblock() {
        return ScopeResolver.isSkyblock(remembered);
    }

    /** Record that per-profile mode is in use for {@code placeholder}. Writes only when it changes. */
    public void remember(String placeholder) {
        if (placeholder == null || placeholder.isEmpty() || placeholder.equals(remembered)) {
            return;
        }
        remembered = placeholder;
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, placeholder + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not write " + file + "; per-profile wardrobes are still used this run,"
                    + " but a restart without the profile plugin would not know to refuse the shared wardrobe.", e);
        }
    }

    private static String read(Path file, Logger logger) {
        if (!Files.exists(file)) {
            return null;
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8).trim();
            return text.isEmpty() ? null : text;
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not read " + file + "; treating per-profile mode as not seen yet.", e);
            return null;
        }
    }
}
