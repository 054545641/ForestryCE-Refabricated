package forestry.fabric.test;

import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.api.apiculture.IBeeJubilance;
import forestry.api.core.genetics.ClimateHelper;
import forestry.apiculture.bees.genetics.BlockMatcher;
import forestry.apiculture.bees.genetics.RequiresResourceBeeJubilance;
import forestry.core.platform.util.SpeciesUtil;
import forestry.core.platform.util.TranslationKeys;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class F2JubilanceTests {
	@GameTest
	public void descriptionsUseSpeciesRulesAndClimate(GameTestHelper test) {
		var forest = SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST);
		var hermit = SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.HERMITIC);
		require(forest.getJubilance().getDescription(forest).equals(List.of(Component.translatable(TranslationKeys.JUBILANCE_DEFAULT,
			ClimateHelper.toDisplay(forest.getTemperature()), ClimateHelper.toDisplay(forest.getHumidity())))), "Incorrect climate condition");
		require(hermit.getJubilance().getDescription(hermit).equals(List.of(Component.translatable(TranslationKeys.JUBILANCE_HERMIT))),
			"Hermitic bees must describe their isolation requirement");
		IBeeJubilance addon = (species, genome, housing) -> true;
		require(addon.getDescription(forest).isEmpty(), "Legacy rules without descriptions must not invent a condition");
		test.succeed();
	}

	@GameTest
	public void resourceDescriptionsPreserveTagsAndBlockNames(GameTestHelper test) {
		var bee = SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST);
		var logs = new RequiresResourceBeeJubilance(new BlockMatcher.Tag(BlockTags.LOGS));
		var single = new RequiresResourceBeeJubilance(new BlockMatcher.Direct(List.of(Blocks.IRON_BLOCK)));
		var multiple = new RequiresResourceBeeJubilance(new BlockMatcher.Direct(List.of(Blocks.IRON_BLOCK, Blocks.GOLD_BLOCK)));
		require(logs.getDescription(bee).equals(List.of(Component.translatable(TranslationKeys.JUBILANCE_REQUIRES_RESOURCE, "#minecraft:logs"))),
			"Resource tag was not preserved");
		require(single.getDescription(bee).equals(List.of(Component.translatable(TranslationKeys.JUBILANCE_REQUIRES_RESOURCE, Blocks.IRON_BLOCK.getName()))),
			"Missing localized single-block condition");
		require(multiple.getDescription(bee).equals(List.of(Component.translatable(TranslationKeys.JUBILANCE_REQUIRES_ANY_RESOURCE),
			Blocks.IRON_BLOCK.getName(), Blocks.GOLD_BLOCK.getName())), "Alternative blocks lost or reordered");
		test.succeed();
	}
}
