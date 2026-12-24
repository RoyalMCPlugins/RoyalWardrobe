package com.mystipixel.royalwardrobe.gui;

import com.mystipixel.royalcommon.hooks.SkyblockSave;
import com.mystipixel.royalwardrobe.RoyalWardrobePlugin;
import com.mystipixel.royalwardrobe.scope.ScopeResolver;
import com.mystipixel.royalwardrobe.storage.WardrobeStorage;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** RoyalSkyblock never answers the first save of a stopping server; its own shutdown save answers the second. */
class SaveOnDisableTest {

    private static final String SCOPE = "default";

    private final UUID owner = UUID.randomUUID();
    private final RoyalWardrobePlugin plugin = mock(RoyalWardrobePlugin.class);
    private final WardrobeStorage storage = mock(WardrobeStorage.class);
    private final SkyblockSave skyblock = mock(SkyblockSave.class);
    private final Player player = mock(Player.class);
    private final List<CompletableFuture<Boolean>> requests = new ArrayList<>();
    private int confirmed;
    private WardrobeMenu menu;

    @BeforeEach
    void setUp() {
        ScopeResolver scopes = mock(ScopeResolver.class);
        when(scopes.scopeFor(player)).thenReturn(SCOPE);
        when(player.getUniqueId()).thenReturn(owner);
        when(plugin.gui()).thenReturn(new YamlConfiguration());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.scopes()).thenReturn(scopes);
        when(plugin.storage()).thenReturn(storage);
        when(plugin.skyblockSave()).thenReturn(skyblock);
        when(skyblock.isActive()).thenReturn(true);
        when(skyblock.saveNowAsync(any())).thenAnswer(call -> {
            requests.add(new CompletableFuture<>());
            return requests.getLast();
        });
        when(storage.needsPlayerSave(owner, SCOPE)).thenReturn(true);
        when(storage.playerSave(owner, SCOPE)).thenReturn(() -> confirmed++);
        menu = new WardrobeMenu(plugin, mock(TextInput.class), mock(SwapRules.class));
    }

    @Test
    void theShutdownSaveConfirmsThePlayer() {
        menu.saveOnDisable(player);
        assertEquals(2, requests.size());
        assertEquals(0, confirmed);
        requests.getLast().complete(true);
        assertEquals(1, confirmed);
        verify(player, times(1)).saveData();
    }

    @Test
    void aFailedShutdownSaveConfirmsNothing() {
        menu.saveOnDisable(player);
        requests.getLast().complete(false);
        assertEquals(0, confirmed);
    }

    @Test
    void aPieceOnTheCursorIsPutBackFirst() {
        // an ItemStack can't be made without a server
        try (MockedStatic<WardrobeMenu> cursor = mockStatic(WardrobeMenu.class, CALLS_REAL_METHODS)) {
            cursor.when(() -> WardrobeMenu.cursorEmpty(player)).thenReturn(false);
            doAnswer(call -> {
                cursor.when(() -> WardrobeMenu.cursorEmpty(player)).thenReturn(true);
                return null;
            }).when(player).closeInventory();
            menu.saveOnDisable(player);
            requests.getLast().complete(true);
        }
        assertEquals(1, confirmed);
    }

    @Test
    void nothingIsAskedForWithoutUnsavedChanges() {
        when(storage.needsPlayerSave(owner, SCOPE)).thenReturn(false);
        menu.saveOnDisable(player);
        assertEquals(0, requests.size());
        verify(player, never()).closeInventory();
    }
}
