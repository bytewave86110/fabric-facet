# Fabric Material Outline

Client-only Fabric mod for Minecraft 26.1.

## Current behavior

- Renders crisp face-border quads through Fabric's model loading and rendering API.
- Wraps baked block-state models and emits outline quads while chunks build their block meshes.
- Draws four border strips on each renderer-exposed `VoxelShape` face for full collision-shape blocks, slabs, stairs, dirt paths, soul sand, farmland, mud, and carpet top faces only.
- Uses each block state's `MapColor` as a low-cost material color proxy.
- Applies a fixed two-rule outline color pass:
  - Blocks with perceived `MapColor` luminance from `0.0` to `0.25` keep their brightness and use `-25%` contrast.
  - All other blocks use `-60%` brightness and keep their original contrast.
- Skips glass blocks and panes whose registry path contains `glass`, even when their shape would otherwise qualify.
- Uses the translucent chunk section layer for the baked outline quads.
- Includes a small terrain shader override that identifies outline quads through their vertex alpha marker and brightens only those outline pixels within 15 blocks of the player.
- Provides a Mod Menu config screen for toggling outlines, opacity, outline width, hover outline opacity, and hover outline width.
- Clamps outline width to at least 0.5 current texture pixels and at most 30% of the face, with 0.5 texture pixel as the minimum adjustment step.

## Controls

- Outline toggle keybind: unbound by default.
- Hover outline toggle keybind: unbound by default.
- Mod Menu opens the config screen.

## Build

```sh
./gradlew build
```

The mod jar is written to `build/libs/`.

This project targets Java 25 through Gradle.

## Notes

This version no longer scans a player-radius cache or renders the material outline through `LevelRenderEvents.END_MAIN`. The material outline is chunk-baked; only the hover outline still uses an end-of-main render callback.

The next fidelity step is replacing `MapColor` lookup with cached baked-model sprite average colors.
