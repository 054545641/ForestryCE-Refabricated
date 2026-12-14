package forestry.core.engine.genetics;

import javax.annotation.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

import com.google.common.collect.ImmutableMap;

import net.minecraft.resources.Identifier;

import forestry.api.ForestryTags;
import forestry.api.apiculture.ForestryFlowerTypes;
import forestry.api.apiculture.IFlowerType;
import forestry.api.core.genetics.IFlowerTypeManager;
import forestry.core.engine.genetics.flowers.TagFlowerType;

/**
 * The live flower types. Owned by base rather than by apiculture because both bees and butterflies
 * carry a flower type chromosome, and a butterfly must resolve its flowers whether or not the
 * apiculture jar is installed.
 *
 * <p>Holds two maps. The code-registered base comes from plugins through
 * {@code IGeneticRegistration.registerFlowerType}; the effective map is that base overlaid by the
 * datapack-loaded (or sync-delivered) definitions, datapack winning on id.
 */
public class ForestryFlowerTypeManager implements IFlowerTypeManager {
	private ImmutableMap<Identifier, IFlowerType> codeFlowerTypes = ImmutableMap.of();
	private final forestry.core.platform.data.LogicalData<ImmutableMap<Identifier, IFlowerType>> flowerTypes = new forestry.core.platform.data.LogicalData<>(ImmutableMap.of());

	@Nullable
	@Override
	public IFlowerType getFlowerType(Identifier id) {
		return this.flowerTypes.get().get(id);
	}

	@Override
	public IFlowerType getFlowerTypeSafe(Identifier id) {
		var current = this.flowerTypes.get();
		IFlowerType type = current.get(id);
		if (type == null) type = current.get(ForestryFlowerTypes.VANILLA);
		return type != null ? type : Fallback.VANILLA;
	}

	// The ordinary vanilla definition is itself data-driven. Never insert a temporary fallback into the registry.
	private static final class Fallback {
		static final IFlowerType VANILLA = new TagFlowerType(ForestryTags.Blocks.VANILLA_FLOWERS, true);
	}

	@Override
	public Map<Identifier, IFlowerType> getAllFlowerTypes() {
		return this.flowerTypes.get();
	}

	@Override
	public void setFlowerTypes(Map<Identifier, IFlowerType> flowerTypes) {
		this.flowerTypes.set(ImmutableMap.copyOf(flowerTypes));
	}

	/**
	 * Called once during plugin registration with the flower types registered in code.
	 *
	 * @param codeFlowerTypes The code-registered flower types, keyed by id
	 */
	public void setCodeFlowerTypes(ImmutableMap<Identifier, IFlowerType> codeFlowerTypes) {
		this.codeFlowerTypes = codeFlowerTypes;
		// bootstrap: code base alone until the first datapack load
		this.flowerTypes.initializeBoth(codeFlowerTypes);
	}

	/**
	 * Installs the effective flower types: the code-registered base overlaid by the datapack-loaded
	 * or sync-delivered definitions, datapack winning on id.
	 *
	 * @param dataDefinitions The datapack-loaded flower types, keyed by id
	 */
	public void rebuild(Map<Identifier, IFlowerType> dataDefinitions) {
		Map<Identifier, IFlowerType> effective = new LinkedHashMap<>(this.codeFlowerTypes);
		effective.putAll(dataDefinitions);
		this.flowerTypes.set(ImmutableMap.copyOf(effective));
	}
}
