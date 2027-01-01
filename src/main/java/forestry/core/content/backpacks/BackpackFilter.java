package forestry.core.content.backpacks;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import java.lang.ref.WeakReference;
import java.util.function.Predicate;
/** Uses live native tags; absent rejection tags represent the empty set. */
public final class BackpackFilter implements Predicate<ItemStack> {
    private final TagKey<Item> acceptKey, rejectKey;
    private WeakReference<ResourceManager> checked = new WeakReference<>(null);
    private BrokenTag.Summary diagnostics = BrokenTag.Summary.EMPTY;
    public BackpackFilter(TagKey<Item> acceptKey, TagKey<Item> rejectKey) { this.acceptKey = acceptKey; this.rejectKey = rejectKey; }
    public BrokenTag.Summary getBrokenTags(ResourceManager manager) {
        if (!checked.refersTo(manager)) {
            diagnostics = BrokenTag.inspect(manager, acceptKey, rejectKey);
            checked = new WeakReference<>(manager);
        }
        return diagnostics;
    }
    @Override public boolean test(ItemStack stack) { return !stack.isEmpty() && stack.is(acceptKey) && !stack.is(rejectKey); }
}
