# RoyalWardrobe

A menu where players store complete armor sets and swap between them in one click.

- Each column holds one set, with a button to store, equip or take it off.
- `/wardrobe equip <n>` swaps without the menu.
- More slots per rank through permissions.
- Optional cooldown, combat and world rules for swapping.
- SQLite or MySQL, and a separate wardrobe per profile with RoyalSkyblock.

## Requirements

Paper 26.2 or newer and Java 25. Nothing else is required.

## Documentation

https://royalmcplugins.github.io/plugins/royalwardrobe/

Setup, menu, commands, permissions and storage.

For developers: [WardrobeEquipEvent](https://royalmcplugins.github.io/plugins/royalwardrobe/#for-developers) and [all plugin APIs](https://royalmcplugins.github.io/developers/).

### Several servers, one wardrobe

Servers that share a MySQL database must also share player inventories. See [Several servers](https://royalmcplugins.github.io/plugins/royalwardrobe/#several-servers).

## Download

https://github.com/RoyalMCPlugins/RoyalWardrobe/releases

## Building

Needs JDK 25 and Maven.

```bash
mvn clean package
```

The jar is `target/RoyalWardrobe.jar`.

## License

MIT, see [LICENSE](LICENSE).
