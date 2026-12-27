import java.lang.reflect.*;
import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.EntityTypes;

/** Prints each entity type with the classes it is made of and how many metadata entries they have. */
class Kinds {
    public static void main(String[] args) throws Exception {
        // Bootstrapping turns System.out into a log.
        var out = System.out;
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        for (Field field : EntityTypes.class.getFields()) {
            // The declared type of each constant, such as EntityType<Pig>, is the only link from a type to its class.
            if (!(field.getGenericType() instanceof ParameterizedType type && type.getActualTypeArguments()[0] instanceof Class<?> own)) continue;
            int entries = 0;
            var line = new StringJoiner(" ");
            for (Class<?> c = own; c != Object.class; c = c.getSuperclass()) {
                line.add(c.getSimpleName());
                for (Field f : c.getDeclaredFields()) if (f.getType() == EntityDataAccessor.class) entries++;
            }
            var id = BuiltInRegistries.ENTITY_TYPE.getKey((net.minecraft.world.entity.EntityType<?>) field.get(null));
            out.println(id.getPath() + " " + entries + " " + line);
        }
    }
}
