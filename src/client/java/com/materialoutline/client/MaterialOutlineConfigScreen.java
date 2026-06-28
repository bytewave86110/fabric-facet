package com.materialoutline.client;

import java.util.Locale;
import java.util.function.DoubleConsumer;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class MaterialOutlineConfigScreen extends Screen {
	private final Screen parent;
	private ValueSlider opacitySlider;
	private ValueSlider edgeWidthSlider;
	private ValueSlider hoverOpacitySlider;
	private ValueSlider hoverWidthSlider;

	public MaterialOutlineConfigScreen(Screen parent) {
		super(Component.literal("Material Outline"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		int centerX = this.width / 2;
		int x = centerX - 155;
		int rowGap = 22;
		int y = Math.max(10, this.height / 6 - 30);

		addRenderableOnly(new StringWidget(x, y, 310, 20, this.title, this.font));
		y += rowGap;

		addRenderableWidget(Button.builder(enabledMessage(), button -> {
			MaterialOutlineConfig.setEnabled(!MaterialOutlineConfig.enabled());
			button.setMessage(enabledMessage());
		}).bounds(x, y, 310, 20).build());
		y += rowGap;

		addRenderableWidget(Button.builder(hoverEnabledMessage(), button -> {
			MaterialOutlineConfig.setHoverEnabled(!MaterialOutlineConfig.hoverEnabled());
			button.setMessage(hoverEnabledMessage());
		}).bounds(x, y, 310, 20).build());
		y += rowGap;

		opacitySlider = new ValueSlider(
				x,
				y,
				220,
				20,
				"Opacity",
				0.0,
				1.0,
				MaterialOutlineConfig.opacity(),
				value -> MaterialOutlineConfig.setOpacity((float) value),
				value -> String.format(Locale.ROOT, "%.2f", value));
		addRenderableWidget(opacitySlider);
		addRenderableWidget(Button.builder(Component.literal("Reset"), button -> {
			MaterialOutlineConfig.resetOpacity();
			opacitySlider.setActualValue(MaterialOutlineConfig.opacity());
		}).bounds(x + 230, y, 80, 20).build());
		y += rowGap;

		edgeWidthSlider = new ValueSlider(
				x,
				y,
				220,
				20,
				"Width",
				MaterialOutlineConfig.minEdgeWidth(),
				MaterialOutlineConfig.maxEdgeWidth(),
				MaterialOutlineConfig.effectiveEdgeWidth(),
				MaterialOutlineConfig::setEdgeWidth,
				MaterialOutlineConfigScreen::formatEdgeWidth,
				MaterialOutlineConfig.minEdgeWidth());
		addRenderableWidget(edgeWidthSlider);
		addRenderableWidget(Button.builder(Component.literal("Reset"), button -> {
			MaterialOutlineConfig.resetEdgeWidth();
			edgeWidthSlider.setActualValue(MaterialOutlineConfig.effectiveEdgeWidth());
		}).bounds(x + 230, y, 80, 20).build());
		y += rowGap;

		hoverOpacitySlider = new ValueSlider(
				x,
				y,
				220,
				20,
				"Hover Opacity",
				0.0,
				1.0,
				MaterialOutlineConfig.hoverOpacity(),
				value -> MaterialOutlineConfig.setHoverOpacity((float) value),
				value -> String.format(Locale.ROOT, "%.2f", value));
		addRenderableWidget(hoverOpacitySlider);
		addRenderableWidget(Button.builder(Component.literal("Reset"), button -> {
			MaterialOutlineConfig.resetHoverOpacity();
			hoverOpacitySlider.setActualValue(MaterialOutlineConfig.hoverOpacity());
		}).bounds(x + 230, y, 80, 20).build());
		y += rowGap;

		hoverWidthSlider = new ValueSlider(
				x,
				y,
				220,
				20,
				"Hover Width",
				MaterialOutlineConfig.MIN_HOVER_WIDTH,
				MaterialOutlineConfig.MAX_HOVER_WIDTH,
				MaterialOutlineConfig.hoverWidth(),
				MaterialOutlineConfig::setHoverWidth,
				MaterialOutlineConfigScreen::formatHoverWidth,
				MaterialOutlineConfig.HOVER_WIDTH_STEP);
		addRenderableWidget(hoverWidthSlider);
		addRenderableWidget(Button.builder(Component.literal("Reset"), button -> {
			MaterialOutlineConfig.resetHoverWidth();
			hoverWidthSlider.setActualValue(MaterialOutlineConfig.hoverWidth());
		}).bounds(x + 230, y, 80, 20).build());
		y += 30;

		addRenderableWidget(Button.builder(Component.literal("Done"), button -> onClose()).bounds(centerX - 100, y, 200, 20).build());
	}

	@Override
	public void onClose() {
		this.minecraft.setScreen(parent);
	}

	private static Component enabledMessage() {
		return Component.literal("Outline: " + (MaterialOutlineConfig.enabled() ? "On" : "Off"));
	}

	private static Component hoverEnabledMessage() {
		return Component.literal("Hover Outline: " + (MaterialOutlineConfig.hoverEnabled() ? "On" : "Off"));
	}

	private static String formatEdgeWidth(double value) {
		return String.format(Locale.ROOT, "%.5f block / %.2f px", value, value * MaterialOutlineConfig.textureResolution());
	}

	private static String formatHoverWidth(double value) {
		return String.format(Locale.ROOT, "%.2f px", value);
	}

	private interface ValueFormatter {
		String format(double value);
	}

	private static final class ValueSlider extends AbstractSliderButton {
		private final String label;
		private final double min;
		private final double max;
		private final DoubleConsumer setter;
		private final ValueFormatter formatter;
		private final double step;

		private ValueSlider(int x, int y, int width, int height, String label, double min, double max, double value, DoubleConsumer setter, ValueFormatter formatter) {
			this(x, y, width, height, label, min, max, value, setter, formatter, 0.0);
		}

		private ValueSlider(int x, int y, int width, int height, String label, double min, double max, double value, DoubleConsumer setter, ValueFormatter formatter, double step) {
			super(x, y, width, height, Component.empty(), normalize(snap(value, min, max, step), min, max));
			this.label = label;
			this.min = min;
			this.max = max;
			this.setter = setter;
			this.formatter = formatter;
			this.step = step;
			updateMessage();
		}

		private void setActualValue(double value) {
			this.value = normalize(snap(value, min, max, step), min, max);
			updateMessage();
		}

		@Override
		protected void updateMessage() {
			setMessage(Component.literal(label + ": " + formatter.format(actualValue())));
		}

		@Override
		protected void applyValue() {
			setter.accept(actualValue());
		}

		private double actualValue() {
			return snap(min + (max - min) * this.value, min, max, step);
		}

		private static double normalize(double value, double min, double max) {
			return (Math.max(min, Math.min(max, value)) - min) / (max - min);
		}

		private static double snap(double value, double min, double max, double step) {
			double clamped = Math.max(min, Math.min(max, value));

			if (step <= 0.0) {
				return clamped;
			}

			double snapped = Math.round(clamped / step) * step;
			return Math.max(min, Math.min(max, snapped));
		}
	}
}
