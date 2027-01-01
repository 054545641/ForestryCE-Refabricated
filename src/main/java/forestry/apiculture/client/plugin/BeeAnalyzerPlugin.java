package forestry.apiculture.client.plugin;

import com.google.common.collect.Lists;
import forestry.api.IForestryApi;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.api.apiculture.genetics.IBee;
import forestry.api.apiculture.genetics.IBeeSpecies;
import forestry.api.client.ForestrySprites;
import forestry.api.client.InteractableTextOptions;
import forestry.api.client.TextOptions;
import forestry.api.client.genetics.IAnalyzerGraphics;
import forestry.api.client.genetics.IAnalyzerPlugin;
import forestry.api.core.IProductProducer;
import forestry.api.core.ISpecialtyProducer;
import forestry.api.core.genetics.ILifeStage;
import forestry.api.core.genetics.ISpecies;
import forestry.api.core.genetics.alleles.BeeChromosomes;
import forestry.api.core.genetics.alleles.IChromosome;
import forestry.core.engine.genetics.flowers.TagFlowerType;
import forestry.core.platform.client.ForestryColors;
import forestry.core.platform.util.TranslationKeys;
import forestry.core.platform.config.ForestryConfig;
import forestry.core.platform.gui.GuiForestry;
import forestry.core.content.analyzer.PortableAnalyzerScreen;
import forestry.core.platform.util.GeneticsUtil;
import forestry.core.platform.util.SpeciesUtil;
import forestry.core.platform.util.Translator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

public class BeeAnalyzerPlugin implements IAnalyzerPlugin<IBeeSpecies, IBee> {
	private final Map<ISpecies<?>, ItemStack> iconStacks = GeneticsUtil.getIconStacks(BeeLifeStage.DRONE, SpeciesUtil.BEE_TYPE.get());

	private static <V> Component addHoverDescription(IAnalyzerGraphics<?, ?> graphics, IChromosome<V> chromosome, V value, InteractableTextOptions options, Component text) {
		options.setOnHover((x, y) -> {
			String effectDescription = chromosome.translationKey(value) + ".desc";

			if (Translator.canTranslateToLocal(effectDescription)) {
				graphics.drawTooltip(x, y, Component.translatable(effectDescription));
				options.setUnderlined(true);
			}
		});

		return text;
	}

	private static <V> Component addFlowerTypeTooltip(IAnalyzerGraphics<?, ?> graphics, IChromosome<V> chromosome, V value, InteractableTextOptions options, Component text) {
		if (value instanceof Identifier id && IForestryApi.INSTANCE.getFlowerTypeManager().getFlowerTypeSafe(id) instanceof TagFlowerType type) {
			options.setOnHover((x, y) -> {
				ArrayList<Component> lines = Lists.newArrayList(Component.literal("Accepts the following:"), Component.literal("#" + type.acceptableFlowers().location()));
				ArrayList<TextOptions> lineOptions = Lists.newArrayList(null, new TextOptions().setColor(ForestryColors.LIGHT_GRAY));
				if (net.minecraft.client.Minecraft.getInstance().hasShiftDown()) {
					ClientLevel level = Minecraft.getInstance().level;
					level.registryAccess().lookupOrThrow(Registries.BLOCK).get(type.acceptableFlowers()).ifPresent(list ->
						addScrollingLines(lines, lineOptions, list.size(), i -> list.get(i).value().getName()));
				} else {
					lines.add(Component.translatable(TranslationKeys.HOLD_SHIFT_FOR_DETAILS));
					lineOptions.add(new TextOptions().setColor(ForestryColors.GRAY));
				}

				graphics.drawTooltip(x, y, lines, lineOptions);
				options.setUnderlined(true);
			});
		} else {
			addHoverDescription(graphics, chromosome, value, options, text);
		}

		return text;
	}

	private static void addScrollingLines(List<Component> lines, List<TextOptions> styles, int size, IntFunction<Component> line) {
		var gray = new TextOptions().setColor(ForestryColors.GRAY);
		int offset = size > 5 ? (int) ((Minecraft.getInstance().level.getGameTime() / 40L) % size) : 0;
		for (int i = 0; i < Math.min(size, 5); i++) {
			lines.add(line.apply((offset + i) % size));
			styles.add(gray);
		}
		if (size > 5) {
			lines.add(Component.literal("…"));
			styles.add(gray);
		}
	}

	private static InteractableTextOptions specialtyOptions(IAnalyzerGraphics<?, ?> graphics, IBeeSpecies species) {
		var options = new InteractableTextOptions().setColor(ForestryColors.YELLOW);
		options.setOnHover((x, y) -> {
			var description = species.getJubilance().getDescription(species);
			if (description.isEmpty()) return;
			var lines = Lists.newArrayList(description.getFirst());
			var styles = new ArrayList<TextOptions>();
			styles.add(null);
			addScrollingLines(lines, styles, description.size() - 1, i -> description.get(i + 1));
			graphics.drawTooltip(x, y, lines, styles);
			options.setUnderlined(true);
		});
		return options;
	}

	@Override
	public void drawPage1(IAnalyzerGraphics<IBeeSpecies, IBee> graphics, IBee individual, ILifeStage stage, ItemStack specimen) {
		graphics.setHaploid(ForestryConfig.SERVER.useHaploidDrones.get() && stage == BeeLifeStage.DRONE);
		graphics.drawSpeciesIconsRow(this.iconStacks::get);
		graphics.drawChromosomeRow(BeeChromosomes.SPECIES);
		graphics.addLineSpacing(1);
		graphics.drawChromosomeRow(BeeChromosomes.LIFESPAN);
		graphics.drawChromosomeRow(BeeChromosomes.SPEED);
		graphics.drawChromosomeRow(BeeChromosomes.POLLINATION);
		graphics.drawChromosomeRow(BeeChromosomes.FLOWER_TYPE, (active, chromosome, allele, options, text) -> addFlowerTypeTooltip(graphics, chromosome, allele, options, text));
		graphics.drawFertilityRow(BeeChromosomes.FERTILITY, ForestrySprites.ANALYZER_BEE_FERTILITY);
		graphics.drawChromosomeRow(BeeChromosomes.TERRITORY);
		graphics.drawChromosomeRow(BeeChromosomes.EFFECT, (active, chromosome, allele, options, text) -> addHoverDescription(graphics, chromosome, allele, options, text));
	}

	@Override
	public void drawPage2(IAnalyzerGraphics<IBeeSpecies, IBee> graphics, IBee individual, ILifeStage stage, ItemStack specimen) {
		graphics.setHaploid(ForestryConfig.SERVER.useHaploidDrones.get() && stage == BeeLifeStage.DRONE);
		graphics.drawSpeciesIconsRow(null);
		graphics.drawClimatePreferences(BeeChromosomes.TEMPERATURE_TOLERANCE, BeeChromosomes.HUMIDITY_TOLERANCE);
		graphics.drawChromosomeRow(BeeChromosomes.ACTIVITY);
		graphics.drawChromosomeRow(BeeChromosomes.TOLERATES_RAIN, (active, c, a, options, text) -> {
			options.setColor(PortableAnalyzerScreen.getColorCoding(false));
			return text;
		});
		graphics.drawChromosomeRow(BeeChromosomes.CAVE_DWELLING, (active, c, a, options, text) -> {
			options.setColor(PortableAnalyzerScreen.getColorCoding(false));
			return text;
		});

		if (stage == BeeLifeStage.PRINCESS || stage == BeeLifeStage.QUEEN) {
			boolean pristine = individual.isPristine();
			Component text = Component.translatable(pristine ? "for.bees.stock.pristine" : "for.bees.stock.ignoble")
				.withStyle(style -> style
					.withColor(0x14d50b)
					.withItalic(pristine));
			graphics.drawText(text, graphics.center(text), new InteractableTextOptions().setColor(0x14d50b).setItalic(pristine));
			graphics.addLineSpacing(1);
			if (individual.getGeneration() > 0) {
				Component generations = Component.translatable("for.gui.beealyzer.generations", individual.getGeneration());
				graphics.drawText(generations, 0, new InteractableTextOptions().setColor(0x14d50b));
				graphics.addLineSpacing(1);
			}
		}
	}

	@Override
	public void drawPage3(IAnalyzerGraphics<IBeeSpecies, IBee> graphics, IBee individual, ILifeStage stage, ItemStack specimen) {
		graphics.setHaploid(ForestryConfig.SERVER.useHaploidDrones.get() && stage == BeeLifeStage.DRONE);
		graphics.drawText(Component.translatable("for.gui.beealyzer.produce").append(Component.literal(":")));
		graphics.addLineSpacing(1);
		graphics.drawProductList(IProductProducer::getProducts);

		graphics.addLineSpacing(4);

		// set as haploid to exclude inactive specialties
		graphics.setHaploid(true);
		graphics.drawText(Component.translatable("for.gui.beealyzer.specialty").append(":"), 0, specialtyOptions(graphics, individual.getSpecies()));
		graphics.addLineSpacing(1);
		graphics.drawProductList(ISpecialtyProducer::getSpecialties);

	}

	@Override
	public void drawPage4(IAnalyzerGraphics<IBeeSpecies, IBee> graphics, IBee individual, ILifeStage stage, ItemStack specimen) {
		graphics.drawMutationsPage(this.iconStacks::get);
	}

	@Override
	public List<String> getHints() {
		return GuiForestry.HINTS.get("beealyzer");
	}
}
