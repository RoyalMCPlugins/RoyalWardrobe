package com.mystipixel.royalwardrobe.scope;

import com.mystipixel.royalcommon.profile.ProfileScope;
import com.mystipixel.royalcommon.profile.Skyblock.State;
import com.mystipixel.royalcommon.profile.testing.PretendSkyblock;
import com.mystipixel.royalwardrobe.scope.ScopeResolver.Closed;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScopeResolverTest {

    private static final Logger LOG = Logger.getLogger("scope-test");
    private static final String SETTING = ScopeResolver.SKYBLOCK_PLACEHOLDER;
    private static final String OTHER = "%myprofiles_current%";

    private final UUID id = UUID.randomUUID();
    private final Player player = mock(Player.class);

    @TempDir
    Path plugins;

    @Test
    void theExpansionIsTheTextBeforeTheFirstUnderscore() {
        assertEquals("royalskyblock", ScopeResolver.expansionOf("%royalskyblock_profile_id%"));
        assertEquals("myprofiles", ScopeResolver.expansionOf("%MyProfiles_current%"));
    }

    @Test
    void anythingThatIsNotAPlaceholderHasNoExpansion() {
        assertNull(ScopeResolver.expansionOf(""));
        assertNull(ScopeResolver.expansionOf("royalskyblock_profile_id"));
        assertNull(ScopeResolver.expansionOf("%_profile%"));
        assertNull(ScopeResolver.expansionOf("%noseparator%"));
        assertNull(ScopeResolver.expansionOf(null));
    }

    @Test
    void withRoyalSkyblockTheProfileComesFromItWhateverTheSetting() throws Exception {
        latch().remember(OTHER);                     // also when wardrobes were kept by another plugin's before
        PretendSkyblock skyblock = new PretendSkyblock();
        ProfileScope profiles = start(skyblock);
        UUID solo = skyblock.create(id, "solo");
        for (String setting : new String[] {SETTING, "%RoyalSkyblock_profile_id%", "", "   ", null, OTHER}) {
            skyblock.quit(id);
            Logger logger = mock(Logger.class);
            ScopeResolver resolver = new ScopeResolver(profiles, setting, null, latch(), logger, false);
            assertTrue(resolver.perProfile(), setting);
            assertNull(resolver.scopeFor(player()), "no profile loaded: closed");
            assertEquals(Closed.NO_PROFILE, resolver.whyClosed(player()));
            skyblock.join(id, solo);
            assertEquals(solo.toString(), resolver.scopeFor(player()));

            new ScopeResolver(profiles, setting, resolver, latch(), logger, false).perProfile();
            verify(logger, times(ScopeResolver.isSkyblock(setting) ? 0 : 1)).warning(contains("not used"));
        }
    }

    @Test
    void withoutRoyalSkyblockEachPlayerHasOneWardrobe() throws Exception {
        ProfileScope profiles = start(new PretendSkyblock(State.ABSENT));
        for (String setting : new String[] {SETTING, "", OTHER}) {
            ScopeResolver resolver = new ScopeResolver(profiles, setting, null, latch(), LOG, false);
            assertFalse(resolver.perProfile());
            assertEquals(ScopeResolver.GLOBAL, resolver.scopeFor(player()));
        }
        assertFalse(Files.exists(folder().resolve("per-profile-scope.txt")));
    }

    @Test
    void royalSkyblockGoingAwayClosesWardrobes() throws Exception {
        PretendSkyblock skyblock = new PretendSkyblock();
        ProfileScope profiles = start(skyblock);
        skyblock.join(id, skyblock.create(id, "solo"));
        ScopeResolver resolver = new ScopeResolver(profiles, "", null, latch(), LOG, false);
        assertTrue(resolver.scopeFor(player()) != null);
        skyblock.stop();
        assertNull(resolver.scopeFor(player()), "never the shared wardrobe");
        assertEquals(Closed.UNAVAILABLE, resolver.whyClosed(player()));
    }

    @Test
    void anotherProfilePluginsWardrobesWaitForIt() throws Exception {
        latch().remember(OTHER);
        ProfileScope profiles = start(new PretendSkyblock(State.ABSENT));
        ScopeResolver resolver = new ScopeResolver(profiles, OTHER, null, latch(), LOG, false);
        assertTrue(resolver.perProfile());
        assertNull(resolver.scopeFor(player()));
        assertEquals(Closed.UNAVAILABLE, resolver.whyClosed(player()));
        ScopeResolver blanked = new ScopeResolver(profiles, "", resolver, latch(), LOG, false);
        assertEquals(ScopeResolver.GLOBAL, blanked.scopeFor(player()));
    }

    private Player player() {
        when(player.getUniqueId()).thenReturn(id);
        return player;
    }

    private Path folder() {
        return plugins.resolve("RoyalWardrobe");
    }

    private ScopeLatch latch() {
        return new ScopeLatch(folder().resolve("per-profile-scope.txt"), LOG);
    }

    private ProfileScope start(PretendSkyblock skyblock) throws Exception {
        Files.createDirectories(folder());
        ProfileScope profiles = ProfileScope.builder(folder().toFile(), LOG).skyblock(skyblock)
                .perPlayerWord(ScopeResolver.GLOBAL).build();
        profiles.start();
        return profiles;
    }
}
