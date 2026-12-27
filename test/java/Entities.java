import java.lang.reflect.*;
import java.util.*;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.syncher.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.phys.Vec3;

/** Tracks what the client would see of other entities. */
final class Entities {
    static final class Tracked {
        final EntityType<?> type;
        final UUID uuid;
        final String name;
        /** Relative moves count from here. As in the real client, teleport_entity does not change it. */
        final VecDeltaCodec base = new VecDeltaCodec();
        PositionMoveRotation at;

        Tracked(EntityType<?> type, UUID uuid, String name, PositionMoveRotation at) {
            this.type = type;
            this.uuid = uuid;
            this.name = name;
            this.at = at;
            base.setBase(at.position());
        }
    }

    private static final Map<EntityType<?>, Class<?>> CLASSES = new HashMap<>();
    static {
        // The declared type of each constant, such as EntityType<Pig>, is the only link from a type to its class.
        for (Field field : EntityTypes.class.getFields())
            if (field.getGenericType() instanceof ParameterizedType type && type.getActualTypeArguments()[0] instanceof Class<?> entity)
                CLASSES.put((EntityType<?>) Peer.field(null, EntityTypes.class, field.getName()), entity);
    }

    private final Map<Integer, Tracked> tracked = new HashMap<>();

    Tracked get(int id) {
        return tracked.get(id);
    }

    /** By id, by name, or the last one of a type. */
    int find(String which) {
        if (which.matches("-?\\d+")) return Integer.parseInt(which);
        return tracked.entrySet().stream().filter(e -> which.equals(e.getValue().name) || which.equals(EntityType.getKey(e.getValue().type).getPath()))
                .mapToInt(Map.Entry::getKey).max().orElseThrow(() -> new IllegalArgumentException("no entity " + which));
    }

    void add(ClientboundAddEntityPacket p, String name) {
        var at = new PositionMoveRotation(new Vec3(p.getX(), p.getY(), p.getZ()), p.getMovement(), p.getYRot(), p.getXRot());
        tracked.put(p.getId(), new Tracked(p.getType(), p.getUUID(), name, at));
        emit("entity_added", p.getId(), "uuid", p.getUUID().toString(), "data", p.getData());
    }

    void move(int id, Vec3 position, float yaw, float pitch, boolean onGround) {
        Tracked entity = tracked.get(id);
        entity.at = new PositionMoveRotation(position, entity.at.deltaMovement(), yaw, pitch);
        emit("entity_moved", id, "onGround", onGround);
    }

    void remove(int id) {
        if (!tracked.containsKey(id)) return;
        emit("entity_removed", id);
        tracked.remove(id);
    }

    private void emit(String event, int id, Object... more) {
        Tracked entity = tracked.get(id);
        Vec3 at = entity.at.position();
        List<Object> fields = new ArrayList<>(List.of("id", id, "type", EntityType.getKey(entity.type).toString(),
                "x", at.x, "y", at.y, "z", at.z, "yaw", entity.at.yRot(), "pitch", entity.at.xRot()));
        if (entity.name != null) fields.addAll(List.of("name", entity.name));
        fields.addAll(List.of(more));
        Peer.emit(event, fields.toArray());
    }

    /** The real client disconnects when a metadata index does not exist for the entity or has another type. */
    static void checkData(EntityType<?> type, List<SynchedEntityData.DataValue<?>> values) {
        Map<Integer, EntityDataSerializer<?>> expected = new HashMap<>();
        for (Class<?> owner = CLASSES.get(type); owner != null; owner = owner.getSuperclass())
            for (Field field : owner.getDeclaredFields())
                if (Modifier.isStatic(field.getModifiers()) && field.getType() == EntityDataAccessor.class) {
                    var accessor = (EntityDataAccessor<?>) Peer.field(null, owner, field.getName());
                    expected.put(accessor.id(), accessor.serializer());
                }
        for (var value : values)
            if (!value.serializer().equals(expected.get(value.id())))
                throw new IllegalStateException("Entity metadata index " + value.id() + " of " + EntityType.getKey(type) + " can not hold " + value.value());
    }
}
