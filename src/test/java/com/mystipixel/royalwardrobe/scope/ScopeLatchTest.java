package com.mystipixel.royalwardrobe.scope;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScopeLatchTest {

    private static final Logger LOG = Logger.getLogger("test");
    private static final String PLACEHOLDER = "%myprofiles_current%";

    @TempDir
    Path dir;

    @Test
    void perProfileModeSurvivesARestart() {
        Path file = dir.resolve("per-profile-scope.txt");
        ScopeLatch first = new ScopeLatch(file, LOG);
        assertFalse(first.seen(PLACEHOLDER), "fresh server: per-player until the expansion shows up");
        first.remember(PLACEHOLDER);
        assertTrue(first.seen(PLACEHOLDER));

        // next boot, the profile plugin failed to load: the shared wardrobe must stay closed
        assertTrue(new ScopeLatch(file, LOG).seen(PLACEHOLDER));
    }

    @Test
    void aChangedOrBlankPlaceholderIsNotLatched() {
        Path file = dir.resolve("per-profile-scope.txt");
        new ScopeLatch(file, LOG).remember(PLACEHOLDER);
        ScopeLatch next = new ScopeLatch(file, LOG);
        assertFalse(next.seen(""), "blanking the placeholder chooses per-player wardrobes");
        assertFalse(next.seen("%otherprofiles_id%"));
    }

    @Test
    void anUnwritableFolderOnlyWarns() throws Exception {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "a file, not a folder");
        ScopeLatch latch = new ScopeLatch(blocker.resolve("per-profile-scope.txt"), LOG);
        latch.remember(PLACEHOLDER);
        assertTrue(latch.seen(PLACEHOLDER), "still latched in memory for this run");
    }

    @Test
    void theMarkOfAnOlderVersionIsStillUnderstood() throws Exception {
        Path file = dir.resolve("per-profile-scope.txt");
        assertFalse(new ScopeLatch(file, LOG).seenSkyblock());
        Files.writeString(file, "%RoyalSkyblock_profile_id%\n");
        assertTrue(new ScopeLatch(file, LOG).seenSkyblock());
        new ScopeLatch(file, LOG).remember(PLACEHOLDER);
        assertFalse(new ScopeLatch(file, LOG).seenSkyblock());
    }
}
