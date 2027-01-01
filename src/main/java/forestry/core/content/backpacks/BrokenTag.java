package forestry.core.content.backpacks;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import forestry.Forestry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagEntry;
import net.minecraft.tags.TagFile;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Diagnostic details come from server data packs. Filtering itself always uses the live item tags. */
public record BrokenTag(String tag, Reason reason, String entry, String pack) {
	private static final FileToIdConverter FILES = FileToIdConverter.json(Registries.tagsDirPath(Registries.ITEM));
	private static final int MAX_SHOWN = 3;
	// Nine strings of at most 128 UTF-16 code units fit in the 4096-byte menu payload, even as UTF-8.
	private static final int MAX_FIELD = 128;

	public enum Reason { MISSING_ENTRY, UNREADABLE, UNDEFINED }

	public Component getMessage() {
		return switch (this.reason) {
			case MISSING_ENTRY -> Component.translatable("for.gui.broken_tags.missing_entry", "#" + this.tag, this.entry, this.pack);
			case UNREADABLE -> Component.translatable("for.gui.broken_tags.unreadable", "#" + this.tag, this.pack);
			case UNDEFINED -> Component.translatable("for.gui.broken_tags.undefined", "#" + this.tag);
		};
	}

	public record Summary(List<BrokenTag> shown, int total) {
		public static final Summary EMPTY = new Summary(List.of(), 0);

		public Summary {
			shown = List.copyOf(shown);
			if (total < 0 || shown.size() != Math.min(total, MAX_SHOWN)) throw new IllegalArgumentException("Invalid tag diagnostic count");
		}

		public void write(FriendlyByteBuf buffer) {
			if (this.total == 0) return;
			buffer.writeVarInt(this.total);
			for (var issue : this.shown) {
				buffer.writeEnum(issue.reason);
				buffer.writeUtf(limit(issue.tag), MAX_FIELD);
				buffer.writeUtf(limit(issue.entry), MAX_FIELD);
				buffer.writeUtf(limit(issue.pack), MAX_FIELD);
			}
		}

		private static String limit(String value) {
			if (value.length() <= MAX_FIELD) return value;
			int end = MAX_FIELD - 1;
			if (Character.isHighSurrogate(value.charAt(end - 1))) end--;
			return value.substring(0, end) + "…";
		}

		public static Summary read(FriendlyByteBuf buffer) {
			// Older servers and healthy backpacks send only the parent identity and size.
			if (!buffer.isReadable()) return EMPTY;
			int total = buffer.readVarInt();
			var shown = new ArrayList<BrokenTag>();
			for (int i = 0; i < Math.min(total, MAX_SHOWN); i++) {
				var reason = buffer.readEnum(Reason.class);
				shown.add(new BrokenTag(buffer.readUtf(MAX_FIELD), reason, buffer.readUtf(MAX_FIELD), buffer.readUtf(MAX_FIELD)));
			}
			return new Summary(shown, total);
		}
	}

	private record Source(TagEntry entry, String pack) {}
	private record Visit(Identifier tag, Identifier parent, String pack, boolean leaving) {}

	/** Follow only required edges, honour higher-priority replacements, and bound recursion with an explicit stack. */
	static Summary inspect(ResourceManager manager, TagKey<Item> allow, TagKey<Item> reject) {
		var pending = new ArrayDeque<Visit>();
		pending.push(new Visit(reject.location(), null, "", false));
		pending.push(new Visit(allow.location(), null, "", false));
		var active = new HashSet<Identifier>();
		var visited = new HashSet<Identifier>();
		var problems = new ArrayList<BrokenTag>();
		while (!pending.isEmpty()) {
			var visit = pending.pop();
			var tag = visit.tag;
			if (visit.leaving) {
				active.remove(tag);
				continue;
			}
			if (active.contains(tag)) {
				problems.add(new BrokenTag(visit.parent.toString(), Reason.MISSING_ENTRY, "#" + tag, visit.pack));
				continue;
			}
			if (!visited.add(tag)) continue;
			var resources = manager.getResourceStack(FILES.idToFile(tag));
			if (resources.isEmpty()) {
				problems.add(visit.parent == null
					? new BrokenTag(tag.toString(), Reason.UNDEFINED, "", "")
					: new BrokenTag(visit.parent.toString(), Reason.MISSING_ENTRY, "#" + tag, visit.pack));
				continue;
			}
			active.add(tag);
			pending.push(new Visit(tag, null, "", true));
			var entries = new ArrayList<Source>();
			var unreadable = new ArrayList<BrokenTag>();
			for (var resource : resources) {
				try (var reader = resource.openAsReader()) {
					var file = TagFile.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
					if (file.replace()) {
						entries.clear();
						unreadable.clear();
					}
					for (var entry : file.entries()) entries.add(new Source(entry, resource.sourcePackId()));
				} catch (IOException | RuntimeException error) {
					unreadable.add(new BrokenTag(tag.toString(), Reason.UNREADABLE, "", resource.sourcePackId()));
				}
			}
			problems.addAll(unreadable);
			for (var source : entries) {
				// Vanilla skips both predicates for optional entries, including absent optional tags.
				if (!source.entry.verifyIfPresent(BuiltInRegistries.ITEM::containsKey, child -> {
					pending.push(new Visit(child, tag, source.pack, false));
					return true;
				})) {
					problems.add(new BrokenTag(tag.toString(), Reason.MISSING_ENTRY, source.entry.toString(), source.pack));
				}
			}
		}
		if (problems.isEmpty()) return Summary.EMPTY;
		Forestry.LOGGER.warn("Backpack tag errors for {} and {}: {}", allow.location(), reject.location(), problems);
		return new Summary(problems.subList(0, Math.min(problems.size(), MAX_SHOWN)), problems.size());
	}
}
