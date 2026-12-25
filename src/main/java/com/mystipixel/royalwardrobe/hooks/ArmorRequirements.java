package com.mystipixel.royalwardrobe.hooks;

import com.mystipixel.royalwardrobe.wardrobe.ArmorSet;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The requirements of EcoArmor and EcoItems armor a player doesn't meet, in the words those plugins put on the
 * armor itself ({@code not-met-lines}). Both are optional and reached by reflection; without them nothing is
 * ever missing. Main thread only: that is where their conditions may be checked.
 */
public final class ArmorRequirements {

    private final Server server;
    private final Logger logger;
    private final Source ecoArmor = new Source("EcoArmor", EcoArmor::new);
    private final Source ecoItems = new Source("EcoItems", EcoItems::new);

    public ArmorRequirements(Server server, Logger logger) {
        this.server = server;
        this.logger = logger;
    }

    /** The lines for every piece of the set, each once, with {@code &} colour codes. */
    public List<String> unmet(Player player, ArmorSet set) {
        Set<String> lines = new LinkedHashSet<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ItemStack piece : set.pieces()) {
            if (piece != null && !piece.isEmpty()) {
                ecoArmor.collect(player, piece, seen, lines);
                ecoItems.collect(player, piece, seen, lines);
            }
        }
        return new ArrayList<>(lines);
    }

    /** Try a plugin again whose classes didn't fit, and log a failing requirement once more. */
    public void reload() {
        ecoArmor.reset();
        ecoItems.reset();
    }

    private interface Reader {
        /**
         * The libreforge {@code ProvidedHolder}s whose requirements the piece shows. {@code seen} takes what all
         * pieces of a set share, so that it is checked once.
         */
        List<Object> holders(ItemStack piece, Set<Object> seen) throws ReflectiveOperationException;
    }

    private interface ReaderFactory {
        Reader create(ClassLoader loader) throws ReflectiveOperationException;
    }

    private final class Source {

        private final String pluginName;
        private final ReaderFactory factory;
        private Plugin loadedFrom;               // a plugin manager may swap the plugin at runtime
        private Reader reader;                   // null when this version doesn't have the expected classes
        private Method notMetLines;
        private boolean failureLogged;

        Source(String pluginName, ReaderFactory factory) {
            this.pluginName = pluginName;
            this.factory = factory;
        }

        void reset() {
            loadedFrom = null;
            reader = null;
            notMetLines = null;
            failureLogged = false;
        }

        void collect(Player player, ItemStack piece, Set<Object> seen, Set<String> into) {
            Plugin source = server.getPluginManager().getPlugin(pluginName);
            if (source == null || !source.isEnabled()) {
                return;
            }
            if (source != loadedFrom) {
                load(source);
            }
            if (reader == null) {
                return;
            }
            try {
                // a copy: reading may rewrite old item data, and the stored piece must stay as it is
                for (Object holder : reader.holders(piece.clone(), seen)) {
                    for (Object line : (List<?>) notMetLines.invoke(holder, player)) {
                        String text = String.valueOf(line).replace('§', '&');
                        if (!text.isBlank()) {
                            into.add(text);
                        }
                    }
                }
            } catch (InvocationTargetException e) {
                failed(e.getCause());
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                failed(e);
            }
        }

        private void load(Plugin source) {
            loadedFrom = source;
            reader = null;
            failureLogged = false;
            try {
                ClassLoader loader = source.getClass().getClassLoader();
                notMetLines = Class.forName("com.willfp.libreforge.ProvidedHolder", true, loader)
                        .getMethod("getNotMetLines", Player.class);
                reader = factory.create(loader);
            } catch (ReflectiveOperationException | LinkageError e) {
                logger.warning("The wardrobe can't show the requirements of " + pluginName + " armor: this version ("
                        + source.getPluginMeta().getVersion() + ") doesn't have " + e.getMessage()
                        + ". Everything else works.");
            }
        }

        private void failed(Throwable cause) {
            if (!failureLogged) {
                failureLogged = true;
                logger.log(Level.WARNING, "Could not read the requirements of a piece of " + pluginName + " armor", cause);
            }
        }
    }

    private static final class EcoArmor implements Reader {

        private final Method setOnItem;
        private final Method isAdvanced;
        private final Method advancedHolder;
        private final Method regularHolder;
        private final Method pieceHolder;
        private final Constructor<?> provided;

        EcoArmor(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> utils = Class.forName("com.willfp.ecoarmor.sets.ArmorUtils", true, loader);
            Class<?> set = Class.forName("com.willfp.ecoarmor.sets.ArmorSet", true, loader);
            setOnItem = utils.getMethod("getSetOnItem", ItemStack.class);
            isAdvanced = utils.getMethod("isAdvanced", ItemStack.class);
            advancedHolder = set.getMethod("getAdvancedHolder");
            regularHolder = set.getMethod("getRegularHolder");
            pieceHolder = set.getMethod("getSpecificHolder", ItemStack.class);
            provided = Class.forName("com.willfp.libreforge.SimpleProvidedHolder", true, loader)
                    .getConstructor(Class.forName("com.willfp.libreforge.Holder", true, loader));
        }

        @Override
        public List<Object> holders(ItemStack piece, Set<Object> seen) throws ReflectiveOperationException {
            Object set = setOnItem.invoke(null, piece);
            if (set == null) {
                return List.of();
            }
            boolean advanced = (boolean) isAdvanced.invoke(null, piece);
            List<Object> holders = new ArrayList<>(2);
            Object whole = (advanced ? advancedHolder : regularHolder).invoke(set);
            if (seen.add(whole)) {
                holders.add(provided.newInstance(whole));
            }
            Object own = pieceHolder.invoke(set, piece);
            if (own != null) {
                holders.add(own);
            }
            return holders;
        }
    }

    private static final class EcoItems implements Reader {

        private final Object finder;
        private final Method find;
        private final Constructor<?> provided;

        EcoItems(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> type = Class.forName("com.willfp.ecoitems.items.EcoItemFinder", true, loader);
            finder = type.getField("INSTANCE").get(null);
            find = type.getMethod("find", ItemStack.class);
            provided = Class.forName("com.willfp.libreforge.ItemProvidedHolder", true, loader)
                    .getConstructor(Class.forName("com.willfp.libreforge.Holder", true, loader), ItemStack.class);
        }

        @Override
        public List<Object> holders(ItemStack piece, Set<Object> seen) throws ReflectiveOperationException {
            List<Object> holders = new ArrayList<>(1);
            for (Object item : (List<?>) find.invoke(finder, piece)) {
                holders.add(provided.newInstance(item, piece));
            }
            return holders;
        }
    }
}
