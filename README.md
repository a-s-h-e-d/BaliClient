# Bali
**NOTE**: this client was mainly made for personal use and official releases and builds will not be published in correspondence with the most recent version. If your smart enough to build the jar yourself then go ahead and let me know what you think!

A Fabric utility mod for Minecraft **1.21.11**, built for 2b2t and other anarchy servers running the **Grim** anticheat.

Open the menu with **Right Shift**. Commands use the `.` prefix (`.help`).

## Highlights

- **ElytraFly**: Bounce, Boost and Pitch40 modes (plus Packet, for servers without Grim). Pitch40 climbs and dives between two heights, and it uses rockets only when a climb stalls or when you start a glide too slowly.
- **ElytraMace**: dives at a target on an elytra, swaps the chestplate in at the right moment and lands mace smashes.
- **ElytraAura**: flies in formation right beside a flying target on rockets and hits it on every charged swing, leading fast targets so the server still takes the hit.
- **AirCrystal**: places obsidian in midair next to a flying target, puts a crystal on it and breaks it, timed for where the target will be when it goes off.
- **ElytraPvPBot**: runs an elytra fight on its own, picking mace dives, midair crystals or sword formation flight to fit what the target is doing.
- **AutoCrystal**: places and breaks end crystals, using damage calculations and rotations that pass Grim.
- **StashFinder + StashFinderBot**: highlights chunks that may hold a stash or base, and flies an elytra-and-rocket bot that searches the map for them.
- **Recorder**: logs packets, setbacks and module decisions to `bali/logs`, so you can find out why something got flagged.

## Modules

**Combat**: AirCrystal, AntiMace, AutoArmor, AutoCrystal, AutoLog, AutoTotem, AutoTrap, Criticals, CrystalMode, ElytraAura, ElytraMace, ElytraPvPBot, HoleFiller, KillAura, MaceDtap, MaceMode, Surround, Velocity

**Movement**: AutoWalk, Blink, ElytraFly, ElytraRecast, ElytraSwap, NoFall, NoSlow, RocketControl, Scaffold, Speed, Sprint, YawLock

**Player**: AntiDrop, AntiHunger, AutoEat, AutoRespawn, AutoTool, FastPlace, MiddleClick, PacketMine, Replenish, XPThrower

**Render**: BlockESP, CityESP, ESP, FootESP, Freecam, Fullbright, HoleESP, LogoutSpots, Nametags, NewChunks, NoParticles, NoRender, ShulkerViewer, StashFinder, StorageESP, Tracers, ViewModel, Xray

**Misc**: AutoReconnect, FakePlayer, LoginLogout, PopCounter, StashFinderBot, Watermark

**Client**: ClickGui, HUD, Notifications, Recorder, Rotations

## Building

```
./gradlew build
```

The jar is written to `build/libs/`. Put it in your `mods` folder along with Fabric API.

## License

[MIT](LICENSE)
