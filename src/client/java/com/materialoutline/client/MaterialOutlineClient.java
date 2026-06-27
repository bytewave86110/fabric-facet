package com.materialoutline.client;

import java.util.function.Predicate;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.platform.InputConstants;
import org.joml.Vector3f;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.resources.model.ModelDebugName;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.model.loading.v1.wrapper.WrapperBlockStateModel;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.ShadeMode;
import net.fabricmc.fabric.api.util.TriState;

public final class MaterialOutlineClient implements ClientModInitializer {
	private static final double MIN_FACE_SIZE = 0.01;
	private static final double EDGE_EPSILON = 1.0e-6;
	private static final double SURFACE_BIAS = 1.0 / 1024.0;
	private static final double HOVER_SURFACE_BIAS = 1.0 / 256.0;
	private static final double HOVER_FACE_EPSILON = 1.0e-3;
	private static final int EXPERIMENTAL_OUTLINE_RADIUS = 12;
	private static final float OUTLINE_UV = 0.5f;
	private static final float NEUTRAL_SATURATION_THRESHOLD = 0.25f;
	private static final float OUTLINE_SATURATION_SCALE = 0.55f;
	private static final float MIN_OUTLINE_LUMINANCE_DELTA = 0.30f;
	private static final Material OUTLINE_TEXTURE = new Material(Identifier.withDefaultNamespace("block/white_concrete"), true);
	private static final ModelDebugName OUTLINE_DEBUG_NAME = () -> "material_outline:outline";
	private static KeyMapping toggleOutlineKeyMapping;
	private static KeyMapping toggleHoverOutlineKeyMapping;

	@Override
	public void onInitializeClient() {
		MaterialOutlineConfig.load();
		registerKeyMappings();
		if (!usesExperimentalLineOutlines()) {
			ModelLoadingPlugin.register(MaterialOutlineClient::registerModelModifiers);
		}
		LevelRenderEvents.END_MAIN.register(MaterialOutlineClient::renderMaterialOutlines);
		LevelRenderEvents.END_MAIN.register(MaterialOutlineClient::renderHoverOutline);
		ClientTickEvents.END_CLIENT_TICK.register(MaterialOutlineClient::handleKeyMappings);
	}

	private static void registerKeyMappings() {
		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("material_outline", "keybinds"));
		toggleOutlineKeyMapping = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.material_outline.toggle_outline",
				InputConstants.Type.KEYSYM,
				InputConstants.UNKNOWN.getValue(),
				category));
		toggleHoverOutlineKeyMapping = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.material_outline.toggle_hover_outline",
				InputConstants.Type.KEYSYM,
				InputConstants.UNKNOWN.getValue(),
				category));
	}

	private static void handleKeyMappings(Minecraft minecraft) {
		while (toggleOutlineKeyMapping.consumeClick()) {
			MaterialOutlineConfig.setEnabled(!MaterialOutlineConfig.enabled());
		}

		while (toggleHoverOutlineKeyMapping.consumeClick()) {
			MaterialOutlineConfig.setHoverEnabled(!MaterialOutlineConfig.hoverEnabled());
		}
	}

	private static void registerModelModifiers(ModelLoadingPlugin.Context context) {
		context.modifyBlockModelAfterBake().register((model, modifierContext) -> {
			BlockState state = modifierContext.state();

			if (state.isAir() || isGlassBlock(state) || state.getRenderShape() != RenderShape.MODEL || model instanceof OutlineBlockStateModel) {
				return model;
			}

			Material.Baked outlineMaterial = modifierContext.baker().materials().get(OUTLINE_TEXTURE, OUTLINE_DEBUG_NAME);
			MaterialOutlineConfig.setTextureResolution(outlineMaterial.sprite().contents().width());
			return new OutlineBlockStateModel(model, outlineMaterial);
		});
	}

	private static boolean isGlassBlock(BlockState state) {
		return BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().contains("glass");
	}

	private static boolean isIncludedThinFullLikeBlock(BlockState state) {
		String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
		return path.equals("dirt_path") || path.equals("soul_sand") || path.equals("farmland") || path.equals("mud");
	}

	private static boolean shouldRenderOutline(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		if (isGlassBlock(state)) {
			return false;
		}

		return state.isCollisionShapeFullBlock(level, pos)
				|| state.getBlock() instanceof SlabBlock
				|| state.getBlock() instanceof StairBlock
				|| state.getBlock() instanceof CarpetBlock
				|| isIncludedThinFullLikeBlock(state);
	}

	private static boolean usesExperimentalLineOutlines() {
		return true;
	}

	private static int outlineColor(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		int rgb = state.getMapColor(level, pos).col;
		float red = ((rgb >> 16) & 0xFF) / 255.0f;
		float green = ((rgb >> 8) & 0xFF) / 255.0f;
		float blue = (rgb & 0xFF) / 255.0f;
		float luminance = luminance(red, green, blue);
		float max = Math.max(red, Math.max(green, blue));
		float min = Math.min(red, Math.min(green, blue));
		float saturation = max == 0.0f ? 0.0f : (max - min) / max;
		float[] outlineRgb = saturation < NEUTRAL_SATURATION_THRESHOLD
				? neutralOutlineColor(luminance)
				: hsvToRgb(hue(red, green, blue, max, min), saturation * OUTLINE_SATURATION_SCALE, max);

		enforceLuminanceDelta(outlineRgb, luminance);

		return ARGB.colorFromFloat(
				MaterialOutlineConfig.opacity(),
				outlineRgb[0],
				outlineRgb[1],
				outlineRgb[2]);
	}

	private static float luminance(float red, float green, float blue) {
		return red * 0.2126f + green * 0.7152f + blue * 0.0722f;
	}

	private static float hue(float red, float green, float blue, float max, float min) {
		float delta = max - min;

		if (delta == 0.0f) {
			return 0.0f;
		}

		float hue;

		if (max == red) {
			hue = ((green - blue) / delta) % 6.0f;
		} else if (max == green) {
			hue = (blue - red) / delta + 2.0f;
		} else {
			hue = (red - green) / delta + 4.0f;
		}

		hue /= 6.0f;
		return hue < 0.0f ? hue + 1.0f : hue;
	}

	private static float[] neutralOutlineColor(float mapLuminance) {
		if (mapLuminance < 0.5f) {
			return new float[] {0.58f, 0.68f, 0.76f};
		}

		return new float[] {0.23f, 0.31f, 0.38f};
	}

	private static float[] hsvToRgb(float hue, float saturation, float value) {
		float chroma = value * saturation;
		float hueSection = hue * 6.0f;
		float x = chroma * (1.0f - Math.abs(hueSection % 2.0f - 1.0f));
		float match = value - chroma;
		float red = 0.0f;
		float green = 0.0f;
		float blue = 0.0f;

		if (hueSection < 1.0f) {
			red = chroma;
			green = x;
		} else if (hueSection < 2.0f) {
			red = x;
			green = chroma;
		} else if (hueSection < 3.0f) {
			green = chroma;
			blue = x;
		} else if (hueSection < 4.0f) {
			green = x;
			blue = chroma;
		} else if (hueSection < 5.0f) {
			red = x;
			blue = chroma;
		} else {
			red = chroma;
			blue = x;
		}

		return new float[] {red + match, green + match, blue + match};
	}

	private static void enforceLuminanceDelta(float[] rgb, float mapLuminance) {
		float outlineLuminance = luminance(rgb[0], rgb[1], rgb[2]);

		if (Math.abs(outlineLuminance - mapLuminance) >= MIN_OUTLINE_LUMINANCE_DELTA) {
			return;
		}

		float targetLuminance = mapLuminance < 0.5f
				? mapLuminance + MIN_OUTLINE_LUMINANCE_DELTA
				: mapLuminance - MIN_OUTLINE_LUMINANCE_DELTA;
		float mix = targetLuminance > outlineLuminance
				? (targetLuminance - outlineLuminance) / (1.0f - outlineLuminance)
				: 1.0f - targetLuminance / outlineLuminance;

		if (targetLuminance > outlineLuminance) {
			rgb[0] += (1.0f - rgb[0]) * mix;
			rgb[1] += (1.0f - rgb[1]) * mix;
			rgb[2] += (1.0f - rgb[2]) * mix;
		} else {
			rgb[0] *= 1.0f - mix;
			rgb[1] *= 1.0f - mix;
			rgb[2] *= 1.0f - mix;
		}
	}

	private static boolean touchesExteriorFace(AABB box, AABB bounds, Direction direction) {
		return switch (direction) {
			case DOWN -> Math.abs(box.minY - bounds.minY) <= EDGE_EPSILON;
			case UP -> Math.abs(box.maxY - bounds.maxY) <= EDGE_EPSILON;
			case NORTH -> Math.abs(box.minZ - bounds.minZ) <= EDGE_EPSILON;
			case SOUTH -> Math.abs(box.maxZ - bounds.maxZ) <= EDGE_EPSILON;
			case WEST -> Math.abs(box.minX - bounds.minX) <= EDGE_EPSILON;
			case EAST -> Math.abs(box.maxX - bounds.maxX) <= EDGE_EPSILON;
		};
	}

	private static void renderHoverOutline(LevelRenderContext context) {
		if (!MaterialOutlineConfig.hoverEnabled()) {
			return;
		}

		Minecraft minecraft = Minecraft.getInstance();

		if (!(minecraft.hitResult instanceof BlockHitResult hitResult) || hitResult.getType() != HitResult.Type.BLOCK) {
			return;
		}

		ClientLevel level = minecraft.level;

		if (level == null) {
			return;
		}

		BlockPos pos = hitResult.getBlockPos();

		if (!level.isLoaded(pos)) {
			return;
		}

		BlockState state = level.getBlockState(pos);

		if (state.isAir()) {
			return;
		}

		Direction direction = hitResult.getDirection();
		Vec3 hitLocation = hitResult.getLocation();
		Vec3 localHit = new Vec3(hitLocation.x - pos.getX(), hitLocation.y - pos.getY(), hitLocation.z - pos.getZ());
		VoxelShape shape = state.getShape(level, pos);
		AABB box = shape.isEmpty() ? null : hoverFaceBox(shape, direction, localHit);

		if (box == null) {
			box = new AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0);
		}

		CameraRenderState camera = context.levelState().cameraRenderState;

		if (camera == null || camera.pos == null) {
			return;
		}

		VertexConsumer consumer = context.bufferSource().getBuffer(RenderTypes.lines());
		renderHoverFace(context.poseStack(), consumer, pos, camera.pos, box, direction);
		context.bufferSource().endLastBatch();
	}

	private static void renderMaterialOutlines(LevelRenderContext context) {
		if (!usesExperimentalLineOutlines() || !MaterialOutlineConfig.enabled()) {
			return;
		}

		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = minecraft.level;
		CameraRenderState camera = context.levelState().cameraRenderState;

		if (level == null || camera == null || camera.pos == null) {
			return;
		}

		int centerX = (int) Math.floor(camera.pos.x);
		int centerY = (int) Math.floor(camera.pos.y);
		int centerZ = (int) Math.floor(camera.pos.z);
		int color = breathingOutlineColor();
		float width = MaterialOutlineConfig.hoverWidth();
		VertexConsumer consumer = context.bufferSource().getBuffer(RenderTypes.lines());
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		BlockPos.MutableBlockPos neighborPos = new BlockPos.MutableBlockPos();

		for (int y = centerY - EXPERIMENTAL_OUTLINE_RADIUS; y <= centerY + EXPERIMENTAL_OUTLINE_RADIUS; y++) {
			for (int z = centerZ - EXPERIMENTAL_OUTLINE_RADIUS; z <= centerZ + EXPERIMENTAL_OUTLINE_RADIUS; z++) {
				for (int x = centerX - EXPERIMENTAL_OUTLINE_RADIUS; x <= centerX + EXPERIMENTAL_OUTLINE_RADIUS; x++) {
					pos.set(x, y, z);

					if (!level.isLoaded(pos)) {
						continue;
					}

					BlockState state = level.getBlockState(pos);

					if (!shouldRenderOutline(level, pos, state)) {
						continue;
					}

					renderBlockOutlineLines(context.poseStack(), consumer, level, pos, state, camera.pos, neighborPos, color, width);
				}
			}
		}

		context.bufferSource().endLastBatch();
	}

	private static void renderBlockOutlineLines(PoseStack poseStack, VertexConsumer consumer, ClientLevel level, BlockPos pos, BlockState state, Vec3 camera,
			BlockPos.MutableBlockPos neighborPos, int color, float width) {
		VoxelShape shape = state.getShape(level, pos);

		if (shape.isEmpty()) {
			return;
		}

		AABB bounds = shape.bounds();

		shape.forAllBoxes((minX, minY, minZ, maxX, maxY, maxZ) -> {
			AABB box = new AABB(minX, minY, minZ, maxX, maxY, maxZ);

			for (Direction direction : Direction.values()) {
				boolean isCarpet = state.getBlock() instanceof CarpetBlock;
				boolean isCarpetTop = isCarpet && direction == Direction.UP;

				if (isCarpet && !isCarpetTop) {
					continue;
				}

				neighborPos.setWithOffset(pos, direction);

				if ((isCarpetTop || Block.shouldRenderFace(state, level.getBlockState(neighborPos), direction)) && touchesExteriorFace(box, bounds, direction)) {
					renderOutlineFaceLines(poseStack, consumer, pos, camera, box, direction, SURFACE_BIAS, color, width);
				}
			}
		});
	}

	private static int breathingOutlineColor() {
		double phase = (System.nanoTime() % 2_400_000_000L) / 2_400_000_000.0;
		float gray = (float) (0.30 + 0.55 * (0.5 + 0.5 * Math.sin(phase * Math.PI * 2.0)));
		return ARGB.colorFromFloat(MaterialOutlineConfig.opacity(), gray, gray, gray);
	}

	private static AABB hoverFaceBox(VoxelShape shape, Direction direction, Vec3 localHit) {
		AABB[] bestBox = new AABB[1];
		double[] bestDistance = {Double.MAX_VALUE};

		shape.forAllBoxes((minX, minY, minZ, maxX, maxY, maxZ) -> {
			AABB box = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
			double distance = faceDistance(box, direction, localHit);

			if (distance <= HOVER_FACE_EPSILON && distance < bestDistance[0]) {
				bestBox[0] = box;
				bestDistance[0] = distance;
			}
		});

		return bestBox[0];
	}

	private static double faceDistance(AABB box, Direction direction, Vec3 localHit) {
		return switch (direction) {
			case DOWN -> contains(localHit.x, box.minX, box.maxX) && contains(localHit.z, box.minZ, box.maxZ)
					? Math.abs(localHit.y - box.minY) : Double.MAX_VALUE;
			case UP -> contains(localHit.x, box.minX, box.maxX) && contains(localHit.z, box.minZ, box.maxZ)
					? Math.abs(localHit.y - box.maxY) : Double.MAX_VALUE;
			case NORTH -> contains(localHit.x, box.minX, box.maxX) && contains(localHit.y, box.minY, box.maxY)
					? Math.abs(localHit.z - box.minZ) : Double.MAX_VALUE;
			case SOUTH -> contains(localHit.x, box.minX, box.maxX) && contains(localHit.y, box.minY, box.maxY)
					? Math.abs(localHit.z - box.maxZ) : Double.MAX_VALUE;
			case WEST -> contains(localHit.z, box.minZ, box.maxZ) && contains(localHit.y, box.minY, box.maxY)
					? Math.abs(localHit.x - box.minX) : Double.MAX_VALUE;
			case EAST -> contains(localHit.z, box.minZ, box.maxZ) && contains(localHit.y, box.minY, box.maxY)
					? Math.abs(localHit.x - box.maxX) : Double.MAX_VALUE;
		};
	}

	private static boolean contains(double value, double min, double max) {
		return value >= min - HOVER_FACE_EPSILON && value <= max + HOVER_FACE_EPSILON;
	}

	private static void renderHoverFace(PoseStack poseStack, VertexConsumer consumer, BlockPos pos, Vec3 camera, AABB box, Direction direction) {
		renderOutlineFaceLines(poseStack, consumer, pos, camera, box, direction, HOVER_SURFACE_BIAS, -1, MaterialOutlineConfig.hoverWidth());
	}

	private static void renderOutlineFaceLines(PoseStack poseStack, VertexConsumer consumer, BlockPos pos, Vec3 camera, AABB box, Direction direction,
			double surfaceBias, int color, float width) {
		double biasX = direction.getStepX() * surfaceBias;
		double biasY = direction.getStepY() * surfaceBias;
		double biasZ = direction.getStepZ() * surfaceBias;

		switch (direction) {
			case DOWN -> renderHorizontalHoverFace(poseStack, consumer, pos, camera, box, box.minY + biasY, biasX, 0.0, biasZ, color, width);
			case UP -> renderHorizontalHoverFace(poseStack, consumer, pos, camera, box, box.maxY + biasY, biasX, 0.0, biasZ, color, width);
			case NORTH -> renderZHoverFace(poseStack, consumer, pos, camera, box, box.minZ + biasZ, biasX, biasY, 0.0, color, width);
			case SOUTH -> renderZHoverFace(poseStack, consumer, pos, camera, box, box.maxZ + biasZ, biasX, biasY, 0.0, color, width);
			case WEST -> renderXHoverFace(poseStack, consumer, pos, camera, box, box.minX + biasX, 0.0, biasY, biasZ, color, width);
			case EAST -> renderXHoverFace(poseStack, consumer, pos, camera, box, box.maxX + biasX, 0.0, biasY, biasZ, color, width);
		}
	}

	private static void renderHorizontalHoverFace(PoseStack poseStack, VertexConsumer consumer, BlockPos pos, Vec3 camera, AABB box, double y, double biasX, double biasY, double biasZ, int color, float width) {
		double minX = box.minX + biasX;
		double maxX = box.maxX + biasX;
		double minZ = box.minZ + biasZ;
		double maxZ = box.maxZ + biasZ;

		emitOutlineLine(poseStack, consumer, pos, camera, minX, y + biasY, minZ, maxX, y + biasY, minZ, 0, color, width);
		emitOutlineLine(poseStack, consumer, pos, camera, maxX, y + biasY, minZ, maxX, y + biasY, maxZ, 1, color, width);
		emitOutlineLine(poseStack, consumer, pos, camera, maxX, y + biasY, maxZ, minX, y + biasY, maxZ, 2, color, width);
		emitOutlineLine(poseStack, consumer, pos, camera, minX, y + biasY, maxZ, minX, y + biasY, minZ, 3, color, width);
	}

	private static void renderZHoverFace(PoseStack poseStack, VertexConsumer consumer, BlockPos pos, Vec3 camera, AABB box, double z, double biasX, double biasY, double biasZ, int color, float width) {
		double minX = box.minX + biasX;
		double maxX = box.maxX + biasX;
		double minY = box.minY + biasY;
		double maxY = box.maxY + biasY;

		emitOutlineLine(poseStack, consumer, pos, camera, minX, minY, z + biasZ, maxX, minY, z + biasZ, 0, color, width);
		emitOutlineLine(poseStack, consumer, pos, camera, maxX, minY, z + biasZ, maxX, maxY, z + biasZ, 1, color, width);
		emitOutlineLine(poseStack, consumer, pos, camera, maxX, maxY, z + biasZ, minX, maxY, z + biasZ, 2, color, width);
		emitOutlineLine(poseStack, consumer, pos, camera, minX, maxY, z + biasZ, minX, minY, z + biasZ, 3, color, width);
	}

	private static void renderXHoverFace(PoseStack poseStack, VertexConsumer consumer, BlockPos pos, Vec3 camera, AABB box, double x, double biasX, double biasY, double biasZ, int color, float width) {
		double minY = box.minY + biasY;
		double maxY = box.maxY + biasY;
		double minZ = box.minZ + biasZ;
		double maxZ = box.maxZ + biasZ;

		emitOutlineLine(poseStack, consumer, pos, camera, x + biasX, minY, minZ, x + biasX, minY, maxZ, 0, color, width);
		emitOutlineLine(poseStack, consumer, pos, camera, x + biasX, minY, maxZ, x + biasX, maxY, maxZ, 1, color, width);
		emitOutlineLine(poseStack, consumer, pos, camera, x + biasX, maxY, maxZ, x + biasX, maxY, minZ, 2, color, width);
		emitOutlineLine(poseStack, consumer, pos, camera, x + biasX, maxY, minZ, x + biasX, minY, minZ, 3, color, width);
	}

	private static void emitOutlineLine(PoseStack poseStack, VertexConsumer consumer, BlockPos pos, Vec3 camera,
			double x1, double y1, double z1,
			double x2, double y2, double z2,
			int colorIndex, int color, float width) {
		float startX = (float) (pos.getX() + x1 - camera.x);
		float startY = (float) (pos.getY() + y1 - camera.y);
		float startZ = (float) (pos.getZ() + z1 - camera.z);
		float endX = (float) (pos.getX() + x2 - camera.x);
		float endY = (float) (pos.getY() + y2 - camera.y);
		float endZ = (float) (pos.getZ() + z2 - camera.z);
		float deltaX = endX - startX;
		float deltaY = endY - startY;
		float deltaZ = endZ - startZ;

		if (deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ <= 1.0e-8f) {
			return;
		}

		Vector3f normal = new Vector3f(deltaX, deltaY, deltaZ).normalize();
		int startColor = color == -1 ? hoverColor(colorIndex) : color;
		int endColor = color == -1 ? hoverColor(colorIndex + 1) : color;

		consumer.addVertex(poseStack.last(), startX, startY, startZ)
				.setColor(startColor)
				.setNormal(poseStack.last(), normal)
				.setLineWidth(width);
		consumer.addVertex(poseStack.last(), endX, endY, endZ)
				.setColor(endColor)
				.setNormal(poseStack.last(), normal)
				.setLineWidth(width);
	}

	private static int hoverColor(int offset) {
		float hue = (float) ((System.nanoTime() % 4_000_000_000L) / 4_000_000_000.0);
		int alpha = Math.round(MaterialOutlineConfig.hoverOpacity() * 255.0f);
		return Mth.hsvToArgb(Mth.positiveModulo(hue + offset * 0.16f, 1.0f), 1.0f, 1.0f, alpha);
	}

	private static final class OutlineBlockStateModel extends WrapperBlockStateModel {
		private final Material.Baked outlineMaterial;

		private OutlineBlockStateModel(BlockStateModel wrapped, Material.Baked outlineMaterial) {
			super(wrapped);
			this.outlineMaterial = outlineMaterial;
		}

		@Override
		public void emitQuads(QuadEmitter emitter, BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random, Predicate<Direction> cullTest) {
			super.emitQuads(emitter, level, pos, state, random, cullTest);
			emitOutlineQuads(emitter, level, pos, state, cullTest);
		}

		@Override
		public Object createGeometryKey(BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random) {
			return null;
		}

		private void emitOutlineQuads(QuadEmitter emitter, BlockAndTintGetter level, BlockPos pos, BlockState state, Predicate<Direction> cullTest) {
			if (usesExperimentalLineOutlines()) {
				return;
			}

			if (!MaterialOutlineConfig.enabled() || !shouldRenderOutline(level, pos, state)) {
				return;
			}

			VoxelShape shape = state.getShape(level, pos);

			if (shape.isEmpty()) {
				return;
			}

			AABB bounds = shape.bounds();
			int color = outlineColor(level, pos, state);

			shape.forAllBoxes((minX, minY, minZ, maxX, maxY, maxZ) -> {
				AABB box = new AABB(minX, minY, minZ, maxX, maxY, maxZ);

				for (Direction direction : Direction.values()) {
					boolean isCarpet = state.getBlock() instanceof CarpetBlock;
					boolean isCarpetTop = isCarpet && direction == Direction.UP;

					if (isCarpet && !isCarpetTop) {
						continue;
					}

					if ((isCarpetTop || !cullTest.test(direction)) && touchesExteriorFace(box, bounds, direction)) {
						emitFaceBorder(emitter, box, direction, color);
					}
				}
			});
		}

		private void emitFaceBorder(QuadEmitter emitter, AABB box, Direction direction, int color) {
			switch (direction) {
				case DOWN -> emitHorizontalFaceBorder(emitter, box, box.minY - SURFACE_BIAS, Direction.DOWN, color);
				case UP -> emitHorizontalFaceBorder(emitter, box, box.maxY + SURFACE_BIAS, Direction.UP, color);
				case NORTH -> emitZFaceBorder(emitter, box, box.minZ - SURFACE_BIAS, Direction.NORTH, color);
				case SOUTH -> emitZFaceBorder(emitter, box, box.maxZ + SURFACE_BIAS, Direction.SOUTH, color);
				case WEST -> emitXFaceBorder(emitter, box, box.minX - SURFACE_BIAS, Direction.WEST, color);
				case EAST -> emitXFaceBorder(emitter, box, box.maxX + SURFACE_BIAS, Direction.EAST, color);
			}
		}

		private void emitHorizontalFaceBorder(QuadEmitter emitter, AABB box, double y, Direction face, int color) {
			if (box.maxX - box.minX < MIN_FACE_SIZE || box.maxZ - box.minZ < MIN_FACE_SIZE) {
				return;
			}

			double edgeWidth = MaterialOutlineConfig.effectiveEdgeWidth();
			double widthX = Math.min(edgeWidth, box.maxX - box.minX);
			double widthZ = Math.min(edgeWidth, box.maxZ - box.minZ);

			emitQuad(emitter, face, color, box.minX, y, box.minZ, box.maxX, y, box.minZ, box.maxX, y, box.minZ + widthZ, box.minX, y, box.minZ + widthZ);
			emitQuad(emitter, face, color, box.minX, y, box.maxZ - widthZ, box.maxX, y, box.maxZ - widthZ, box.maxX, y, box.maxZ, box.minX, y, box.maxZ);
			emitQuad(emitter, face, color, box.minX, y, box.minZ, box.minX + widthX, y, box.minZ, box.minX + widthX, y, box.maxZ, box.minX, y, box.maxZ);
			emitQuad(emitter, face, color, box.maxX - widthX, y, box.minZ, box.maxX, y, box.minZ, box.maxX, y, box.maxZ, box.maxX - widthX, y, box.maxZ);
		}

		private void emitZFaceBorder(QuadEmitter emitter, AABB box, double z, Direction face, int color) {
			if (box.maxX - box.minX < MIN_FACE_SIZE || box.maxY - box.minY < MIN_FACE_SIZE) {
				return;
			}

			double edgeWidth = MaterialOutlineConfig.effectiveEdgeWidth();
			double widthX = Math.min(edgeWidth, box.maxX - box.minX);
			double widthY = Math.min(edgeWidth, box.maxY - box.minY);

			emitQuad(emitter, face, color, box.minX, box.minY, z, box.maxX, box.minY, z, box.maxX, box.minY + widthY, z, box.minX, box.minY + widthY, z);
			emitQuad(emitter, face, color, box.minX, box.maxY - widthY, z, box.maxX, box.maxY - widthY, z, box.maxX, box.maxY, z, box.minX, box.maxY, z);
			emitQuad(emitter, face, color, box.minX, box.minY, z, box.minX + widthX, box.minY, z, box.minX + widthX, box.maxY, z, box.minX, box.maxY, z);
			emitQuad(emitter, face, color, box.maxX - widthX, box.minY, z, box.maxX, box.minY, z, box.maxX, box.maxY, z, box.maxX - widthX, box.maxY, z);
		}

		private void emitXFaceBorder(QuadEmitter emitter, AABB box, double x, Direction face, int color) {
			if (box.maxZ - box.minZ < MIN_FACE_SIZE || box.maxY - box.minY < MIN_FACE_SIZE) {
				return;
			}

			double edgeWidth = MaterialOutlineConfig.effectiveEdgeWidth();
			double widthZ = Math.min(edgeWidth, box.maxZ - box.minZ);
			double widthY = Math.min(edgeWidth, box.maxY - box.minY);

			emitQuad(emitter, face, color, x, box.minY, box.minZ, x, box.minY, box.maxZ, x, box.minY + widthY, box.maxZ, x, box.minY + widthY, box.minZ);
			emitQuad(emitter, face, color, x, box.maxY - widthY, box.minZ, x, box.maxY - widthY, box.maxZ, x, box.maxY, box.maxZ, x, box.maxY, box.minZ);
			emitQuad(emitter, face, color, x, box.minY, box.minZ, x, box.minY, box.minZ + widthZ, x, box.maxY, box.minZ + widthZ, x, box.maxY, box.minZ);
			emitQuad(emitter, face, color, x, box.minY, box.maxZ - widthZ, x, box.minY, box.maxZ, x, box.maxY, box.maxZ, x, box.maxY, box.maxZ - widthZ);
		}

		private void emitQuad(QuadEmitter emitter, Direction face, int color,
				double x1, double y1, double z1,
				double x2, double y2, double z2,
				double x3, double y3, double z3,
				double x4, double y4, double z4) {
			float normalX = face.getStepX();
			float normalY = face.getStepY();
			float normalZ = face.getStepZ();
			boolean reverseWinding = face == Direction.UP || face == Direction.NORTH || face == Direction.EAST;

			emitter.clear()
					.pos(0, (float) x1, (float) y1, (float) z1)
					.pos(1, reverseWinding ? (float) x4 : (float) x2, reverseWinding ? (float) y4 : (float) y2, reverseWinding ? (float) z4 : (float) z2)
					.pos(2, (float) x3, (float) y3, (float) z3)
					.pos(3, reverseWinding ? (float) x2 : (float) x4, reverseWinding ? (float) y2 : (float) y4, reverseWinding ? (float) z2 : (float) z4)
					.color(0, color)
					.color(1, color)
					.color(2, color)
					.color(3, color)
					.uv(0, OUTLINE_UV, OUTLINE_UV)
					.uv(1, OUTLINE_UV, OUTLINE_UV)
					.uv(2, OUTLINE_UV, OUTLINE_UV)
					.uv(3, OUTLINE_UV, OUTLINE_UV)
					.materialBake(outlineMaterial, MutableQuadView.BAKE_NORMALIZED)
					.normal(0, normalX, normalY, normalZ)
					.normal(1, normalX, normalY, normalZ)
					.normal(2, normalX, normalY, normalZ)
					.normal(3, normalX, normalY, normalZ)
					.nominalFace(face)
					.chunkLayer(ChunkSectionLayer.TRANSLUCENT)
					.emissive(true)
					.diffuseShade(false)
					.ambientOcclusion(TriState.FALSE)
					.shadeMode(ShadeMode.VANILLA)
					.tintIndex(-1)
					.emit();
		}
	}
}
