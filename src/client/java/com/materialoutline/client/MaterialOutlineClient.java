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
	private static final float OUTLINE_UV = 0.5f;
	private static final float OUTLINE_ALPHA_MARKER_MAX = 254.0f / 255.0f;
	private static final float DARK_LUMINANCE_MAX = 0.25f;
	private static final float DARK_CONTRAST_ADJUSTMENT = -0.25f;
	private static final float DEFAULT_BRIGHTNESS_ADJUSTMENT = -0.60f;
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
		return false;
	}

	private static int outlineColor(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		int rgb = state.getMapColor(level, pos).col;
		float red = ((rgb >> 16) & 0xFF) / 255.0f;
		float green = ((rgb >> 8) & 0xFF) / 255.0f;
		float blue = (rgb & 0xFF) / 255.0f;
		float luminance = red * 0.2126f + green * 0.7152f + blue * 0.0722f;

		if (luminance <= DARK_LUMINANCE_MAX) {
			red = adjustContrast(red, DARK_CONTRAST_ADJUSTMENT);
			green = adjustContrast(green, DARK_CONTRAST_ADJUSTMENT);
			blue = adjustContrast(blue, DARK_CONTRAST_ADJUSTMENT);
		} else {
			red = adjustBrightness(red, DEFAULT_BRIGHTNESS_ADJUSTMENT);
			green = adjustBrightness(green, DEFAULT_BRIGHTNESS_ADJUSTMENT);
			blue = adjustBrightness(blue, DEFAULT_BRIGHTNESS_ADJUSTMENT);
		}

		return ARGB.colorFromFloat(outlineAlpha(), red, green, blue);
	}

	private static float adjustBrightness(float value, float adjustment) {
		return clamp01(value * (1.0f + adjustment));
	}

	private static float adjustContrast(float value, float adjustment) {
		return clamp01((value - 0.5f) * (1.0f + adjustment) + 0.5f);
	}

	private static float clamp01(float value) {
		return Math.max(0.0f, Math.min(1.0f, value));
	}

	private static float outlineAlpha() {
		return Math.min(MaterialOutlineConfig.opacity(), OUTLINE_ALPHA_MARKER_MAX);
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
