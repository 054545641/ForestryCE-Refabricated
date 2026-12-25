package forestry.fabric.test;

import forestry.api.IForestryApi;
import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.api.apiculture.hives.IHiveFrame;
import forestry.apiculture.apiary.ApiaryBlockEntity;
import forestry.apiculture.apiary.ApiaryInventory;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;

import static forestry.fabric.test.F1RegistrationTests.id;

public final class F2HiveFrameTests {
	private static final int FIRST = ApiaryInventory.SLOT_FRAMES_1;

	@GameTest
	public void apiaryMultipliesGeneticDecayInEitherOrder(GameTestHelper test) {
		var apiary = apiary(test);
		var modifier = IForestryApi.INSTANCE.getHiveManager().createBeeHousingModifier(apiary);
		var genome = SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST).getDefaultGenome();
		apiary.setItem(FIRST, frame("impregnated_frame"));
		apiary.setItem(FIRST + 1, frame("proven_frame"));
		checkDecay(test, modifier.modifyGeneticDecay(genome, 1f), 0.12f);
		apiary.setItem(FIRST, frame("proven_frame"));
		apiary.setItem(FIRST + 1, frame("impregnated_frame"));
		checkDecay(test, modifier.modifyGeneticDecay(genome, 1f), 0.12f);
		apiary.setItem(FIRST + 2, frame("untreated_frame"));
		checkDecay(test, modifier.modifyGeneticDecay(genome, 0.5f), 0.054f);
		apiary.setItem(FIRST + 1, ItemStack.EMPTY);
		checkDecay(test, modifier.modifyGeneticDecay(genome, 1f), 0.27f);
		test.succeed();
	}

	@GameTest
	public void frameDoublesOnlyBelowProductionThreshold(GameTestHelper test) {
		var stack = frame("proven_frame");
		var modifier = ((IHiveFrame) stack.getItem()).getBeeModifier(stack);
		var genome = SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST).getDefaultGenome();
		float below = Math.nextDown(10f);
		float above = Math.nextUp(10f);
		test.assertTrue(modifier.modifyProductionSpeed(genome, below) == below * 2f, "Speed below 10 should double without a cap");
		test.assertTrue(modifier.modifyProductionSpeed(genome, 10f) == 10f, "Frame reset production at 10");
		test.assertTrue(modifier.modifyProductionSpeed(genome, above) == above, "Frame changed production above 10");
		test.succeed();
	}

	@GameTest
	public void creativeFrameSurvivesOrdinaryFrameModifiers(GameTestHelper test) {
		var apiary = apiary(test);
		var modifier = IForestryApi.INSTANCE.getHiveManager().createBeeHousingModifier(apiary);
		var bee = SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST).createIndividual();
		apiary.setItem(FIRST, frame("creative_frame"));
		apiary.setItem(FIRST + 1, frame("untreated_frame"));
		apiary.setItem(FIRST + 2, frame("proven_frame"));
		test.assertTrue(modifier.modifyProductionSpeed(bee.getGenome(), 1f) == 10000f, "Ordinary frames reset creative production");
		test.assertTrue(modifier.modifyGeneticDecay(bee.getGenome(), 1f) == 0f, "Ordinary frames restored genetic decay");
		test.assertTrue(!bee.produceStacks(apiary).isEmpty(), "Forest bee produced nothing at creative speed");
		test.succeed();
	}

	private static void checkDecay(GameTestHelper test, float actual, float expected) {
		test.assertTrue(Math.abs(actual - expected) < 1e-6f, "Expected genetic decay " + expected + ", got " + actual);
	}

	private static ApiaryBlockEntity apiary(GameTestHelper test) {
		return (ApiaryBlockEntity) F2MachineTests.place(test.getLevel(), test.absolutePos(new BlockPos(3, 2, 3)), "apiary");
	}

	private static ItemStack frame(String name) {
		return new ItemStack(BuiltInRegistries.ITEM.getValue(id(name)));
	}
}
