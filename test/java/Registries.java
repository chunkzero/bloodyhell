import java.util.*;
import java.util.concurrent.ForkJoinPool;
import net.minecraft.core.*;
import net.minecraft.core.RegistrySynchronization.PackedRegistryEntry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.resources.*;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.*;
import net.minecraft.server.packs.resources.*;
import net.minecraft.tags.TagLoader;
import net.minecraft.tags.TagNetworkSerialization.NetworkPayload;

/** Collects what a server sends during configuration and builds registries from it in the same order and by the same rules as the real client. */
final class Registries {
    private static final RegistryAccess.Frozen STATIC = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);

    private final PackRepository packs = ServerPacksSource.createVanillaTrustedRepository();
    private final Map<ResourceKey<? extends Registry<?>>, List<PackedRegistryEntry>> contents = new HashMap<>();
    private final Map<ResourceKey<? extends Registry<?>>, NetworkPayload> tags = new HashMap<>();
    private boolean negotiated;

    Registries() {
        packs.reload();
    }

    /** What a vanilla server has with its default data pack; ids follow vanilla's own load order. */
    static RegistryAccess.Frozen vanilla() {
        Registries registries = new Registries();
        registries.packs.setSelected(List.of("vanilla"));
        try (var data = registries.openPacks()) {
            var staticTags = TagLoader.loadTagsForExistingRegistries(data, STATIC);
            var loaded = RegistryDataLoader.load(data, TagLoader.buildUpdatedLookups(STATIC, staticTags),
                    RegistryDataLoader.SYNCHRONIZED_REGISTRIES, ForkJoinPool.commonPool()).join();
            staticTags.forEach(Registry.PendingTags::apply);
            return finish(layered(loaded));
        }
    }

    /** Answers the offer with the packs a 26.4.1 client also has, in the server's order. */
    List<KnownPack> select(List<KnownPack> offered) {
        Map<KnownPack, String> known = new HashMap<>();
        packs.getAvailablePacks().forEach(pack -> pack.location().knownPackInfo().ifPresent(info -> known.put(info, pack.location().id())));
        List<KnownPack> shared = offered.stream().filter(known::containsKey).toList();
        packs.setSelected(shared.stream().map(known::get).toList());
        negotiated = true;
        return shared;
    }

    void add(ClientboundRegistryDataPacket packet) {
        contents.computeIfAbsent(packet.registry(), key -> new ArrayList<>()).addAll(packet.entries());
    }

    void add(ClientboundUpdateTagsPacket packet) {
        tags.putAll(packet.tags());
    }

    RegistryAccess.Frozen build(RegistryAccess.Frozen previous) {
        if (contents.isEmpty()) {
            tags.forEach((key, payload) -> pending(previous, key, payload).apply());
            return finish(previous);
        }
        Map<ResourceKey<? extends Registry<?>>, RegistryDataLoader.NetworkedRegistryData> received = new HashMap<>();
        contents.forEach((key, entries) -> received.put(key, new RegistryDataLoader.NetworkedRegistryData(entries, NetworkPayload.EMPTY)));
        List<Registry.PendingTags<?>> staticTags = new ArrayList<>();
        tags.forEach((key, payload) -> {
            if (payload.isEmpty()) return;
            if (RegistrySynchronization.isNetworkable(key))
                received.put(key, new RegistryDataLoader.NetworkedRegistryData(contents.getOrDefault(key, List.of()), payload));
            else staticTags.add(pending(STATIC, key, payload));
        });
        try (var data = negotiated ? openPacks() : null) {
            var loaded = RegistryDataLoader.load(received, data == null ? ResourceProvider.EMPTY : data, TagLoader.buildUpdatedLookups(STATIC, staticTags),
                    RegistryDataLoader.SYNCHRONIZED_REGISTRIES, ForkJoinPool.commonPool()).join();
            staticTags.forEach(Registry.PendingTags::apply);
            return finish(layered(loaded));
        }
    }

    static RegistryAccess.Frozen builtIn() {
        return STATIC;
    }

    static <T> Registry.PendingTags<T> pending(RegistryAccess registries, ResourceKey<? extends Registry<? extends T>> key, NetworkPayload payload) {
        Registry<T> registry = registries.lookupOrThrow(key);
        return registry.prepareTagReload(payload.resolve(registry));
    }

    private CloseableResourceManager openPacks() {
        return new MultiPackResourceManager(PackType.SERVER_DATA, packs.openAllSelected());
    }

    private static RegistryAccess.Frozen layered(RegistryAccess.Frozen loaded) {
        return new LayeredRegistryAccess<>(List.of("static", "remote")).replaceFrom("static", STATIC, loaded).compositeAccess();
    }

    /** Item components depend on registries, so stacks can only be decoded after this. */
    private static RegistryAccess.Frozen finish(RegistryAccess.Frozen registries) {
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(registries).forEach(pending -> pending.apply());
        return registries;
    }
}
