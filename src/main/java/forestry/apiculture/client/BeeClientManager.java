package forestry.apiculture.client;

import forestry.api.apiculture.IBeeHousing;
import forestry.api.client.apiculture.IBeeClientManager;
import forestry.api.core.genetics.IGenome;
import forestry.api.core.genetics.ILifeStage;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public class BeeClientManager implements IBeeClientManager {
	private final BeeModelCatalog registeredModels;

	public BeeClientManager(IdentityHashMap<ILifeStage, Identifier> defaultModels, IdentityHashMap<ILifeStage, Map<Identifier, Identifier>> customModels) {
		this.registeredModels = new BeeModelCatalog(defaultModels, customModels);
	}

	public BeeModelCatalog registeredModels() {
		return this.registeredModels;
	}

	@Override
	public Identifier getModelLocation(ILifeStage stage, Identifier speciesId) {
		return this.registeredModels.active().getModelLocation(stage, speciesId);
	}

	@Override
	public Identifier getDefaultModelLocation(ILifeStage stage) {
		return this.registeredModels.getDefaultModelLocation(stage);
	}

	@Override
	public Collection<Identifier> getAllModelLocations(ILifeStage stage) {
		return this.registeredModels.active().getAllModelLocations(stage);
	}

	@Override
	public void addBeeHiveParticles(IBeeHousing housing, IGenome genome, List<BlockPos> flowerPositions) {
		BeeParticleRender.addBeeHiveFX(housing, genome, flowerPositions);
	}
}
