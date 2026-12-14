package forestry.fabric.test;

import com.google.gson.JsonObject;
import forestry.core.platform.data.ForestryDataMapRuntime;
import forestry.core.platform.data.GeneticDataLoader;
import forestry.core.platform.network.packets.PacketPlatformSnapshot;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.EncoderException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.resource.v1.DataResourceStore;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.MinecraftServer;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class N11SnapshotTests {
    static final int LIMIT = 262_000;

    static PacketPlatformSnapshot snapshot(MinecraftServer server) {
        return PacketPlatformSnapshot.create(ForestryDataMapRuntime.snapshot(server),
            ((DataResourceStore) server).getOrThrow(GeneticDataLoader.KEY), server.registryAccess());
    }

    // Measure the actual wire JSON after the version and revision, independently of the preflight.
    static int length(MinecraftServer server, PacketPlatformSnapshot packet) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), server.registryAccess());
        try {
            PacketPlatformSnapshot.encode(buffer, packet);
            require(buffer.readVarInt() == 2 && buffer.readVarLong() == packet.revision(), "Changed snapshot header");
            return buffer.readUtf(LIMIT).length();
        } finally {
            buffer.release();
        }
    }

    @GameTest
    public void fullSnapshotLimitMatchesWireEncoding(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var base = snapshot(server);
        JsonObject genetics = base.genetics().deepCopy();
        var packet = new PacketPlatformSnapshot(base.revision(), base.maps(), base.config(), genetics);
        var mutations = genetics.getAsJsonObject("mutations");
        var sample = mutations.entrySet().iterator().next().getValue().deepCopy().getAsJsonObject();
        mutations.add("forestrytest:n11", sample);
        sample.addProperty("id", "forestrytest:old");
        sample.addProperty("escaped", "\"\\\n🌲");
        int room = LIMIT - length(server, packet);
        for (int delta : new int[]{-1, 0, 1}) {
            sample.addProperty("id", "forestrytest:old" + "a".repeat(room + delta));
            if (delta > 0) {
                require(genetics.toString().length() < LIMIT, "Fixture must overflow only when combined");
                try {
                    packet.validateSize();
                    throw new AssertionError("Accepted oversized combined snapshot");
                } catch (IllegalArgumentException expected) {
                    require(expected.getMessage().contains("262001"), "Missing combined size");
                }
                try {
                    length(server, packet);
                    throw new AssertionError("Wire accepted oversized snapshot");
                } catch (EncoderException expected) { }
            } else {
                packet.validateSize();
                require(length(server, packet) == LIMIT + delta, "Wrong snapshot length at the wire limit");
                var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), server.registryAccess());
                try {
                    PacketPlatformSnapshot.encode(buffer, packet);
                    var decoded = PacketPlatformSnapshot.decode(buffer);
                    // Gson floats become lazy numbers after parsing. Compare serialized values, including aliases.
                    require(!buffer.isReadable() && packet.revision() == decoded.revision()
                        && packet.genetics().toString().equals(decoded.genetics().toString())
                        && packet.maps().toString().equals(decoded.maps().toString())
                        && packet.config().toString().equals(decoded.config().toString()), "Snapshot failed round trip");
                } finally {
                    buffer.release();
                }
            }
        }
        test.succeed();
    }
}
