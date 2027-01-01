package forestry.fabric.test;

import forestry.Forestry;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.locale.Language;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3ChineseLanguageClientTest implements FabricClientGameTest {
	// The Chinese allele name or preceding page already contains this text.
	private static final Set<String> MERGED_TEXT = Set.of(
		"for.gui.life",
		"for.gui.book.patchouli.entry.arboriculture.mutations2",
		"for.gui.book.patchouli.entry.farming.structure.farm_structure.control2"
	);
	private static final Pattern TOKENS = Pattern.compile("%%|%(?:(\\d+)\\$)?s|%[A-Z]+|\\$\\((?:l:|k:|item:)[^)]*\\)");

	@Override
	public void runTest(ClientGameTestContext context) {
		context.runOnClient(client -> {
			var resources = client.getResourceManager();
			var english = load(resources, "en_us");
			var chinese = load(resources, "zh_cn");
			english.forEach((key, value) -> {
				var translation = chinese.get(key);
				require(translation != null, "Missing Simplified Chinese translation for " + key);
				require(!translation.isBlank() || value.isBlank() || MERGED_TEXT.contains(key), "Empty translation for " + key);
				// ItemResearchNote supplies the author even though the English title omits it.
				var expected = key.equals("item.forestry.research_note") ? List.of("1") : tokens(value);
				require(expected.equals(tokens(translation)), "Broken translation arguments or link in " + key);
			});
			Map.of(
				"item.forestry.creative_portable_analyzer", "创造便携式分析仪",
				"for.gui.broken_tags", "标签错误",
				"block.forestry.smelter", "熔炼机",
				"block.forestry.balsa_fireproof_slab", "抗燃轻木台阶",
				"block.forestry.balsa_default_leaves_fruit", "结果的轻木树叶",
				"for.gui.book.patchouli.entry.core.worktable", "工作站",
				"item.forestry.catalog", "贸易目录",
				"itemGroup.factory", "林业丨机器",
				"for.gui.socket.remove", "用鼠标拿起烙铁，再点击此插槽拆卸",
				"jade.forestry.bee_progress", "蜂群进度：%s%%"
			).forEach((key, value) -> require(value.equals(chinese.get(key)), "Unexpected translation for " + key));
			Forestry.LOGGER.info("FORESTRY_ZH_CN_PASSED english={} chinese={} selected={}",
				english.size(), chinese.size(), client.getLanguageManager().getSelected());
		});
	}

	private static Map<String, String> load(ResourceManager resources, String language) {
		var entries = new HashMap<String, String>();
		// Read the individual file so the English fallback cannot mask missing keys.
		try (var input = resources.open(id("lang/" + language + ".json"))) {
			Language.loadFromJson(input, entries::put);
		} catch (IOException error) {
			throw new UncheckedIOException(error);
		}
		return entries;
	}

	private static List<String> tokens(String text) {
		var tokens = new ArrayList<String>();
		var matcher = TOKENS.matcher(text);
		int index = 1;
		while (matcher.find()) {
			String token = matcher.group();
			if (token.equals("%%")) continue;
			if (token.equals("%s")) tokens.add(Integer.toString(index++));
			else tokens.add(matcher.group(1) == null ? token : matcher.group(1));
		}
		tokens.sort(null);
		return tokens;
	}
}
