# Fabric Material Outline

Client-only Fabric mod for Minecraft 26.1.

## Current behavior

- Renders crisp face-border quads through Fabric's model loading and rendering API.
- Wraps baked block-state models and emits outline quads while chunks build their block meshes.
- Draws four border strips on each renderer-exposed `VoxelShape` face for full collision-shape blocks, slabs, stairs, dirt paths, soul sand, farmland, mud, and carpet top faces only.
- Uses each block state's map color as the first-pass material color proxy, then applies the same light/dark contrast rule as the shader resource pack.
- Skips glass blocks and panes whose registry path contains `glass`, even when their shape would otherwise qualify.
- Uses the translucent chunk section layer, without replacing Minecraft or Sodium terrain shaders.
- Provides a Mod Menu config screen for toggling outlines, opacity, and outline width.
- Clamps outline width to at least 1 current texture pixel and at most 30% of the face, with 1 texture pixel as the minimum adjustment step.

## Build

```sh
./gradlew build
```

The mod jar is written to `build/libs/`.

## Notes

This version no longer scans a player-radius cache or renders through `LevelRenderEvents.END_MAIN`. The next fidelity step is replacing map-color lookup with cached baked-model sprite average colors.
