import it.unimi.dsi.fastutil.ints.*;
import java.lang.classfile.ClassFile;
import java.lang.constant.*;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.util.*;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.network.*;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.flag.*;
import net.minecraft.world.entity.player.*;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.*;

/** The player's own window and the open one. Vanilla's menus guess what a click does, as in the real client. */
@SuppressWarnings("removal")
final class Window {
    private final Body body;
    private final Inventory inventory;
    private final HashedPatchMap.HashGenerator hashes;
    private AbstractContainerMenu open;
    private int before;
    private Component title;

    /** The part of a player that menus ask for. It is made without its constructor, which would need a world. */
    private static final class Body extends Player {
        private Body() { super(null, null); }
        @Override public GameType gameMode() { return null; }
        @Override public void playSound(SoundEvent sound, float volume, float pitch) {}
        @Override public boolean swing(InteractionHand hand, SwingAnimation how, boolean send) { return false; }
    }

    Window(RegistryAccess registries) {
        Window.registries = registries;
        var ops = registries.createSerializationContext(HashOps.CRC32C_INSTANCE);
        hashes = component -> hash(component, ops);
        try {
            Field access = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            access.setAccessible(true);
            var unsafe = (sun.misc.Unsafe) access.get(null);
            body = (Body) unsafe.allocateInstance(Body.class);
            Object nowhere = unsafe.allocateInstance(nowhere());
            unsafe.putBoolean(nowhere, unsafe.objectFieldOffset(Level.class.getDeclaredField("isClientSide")), true);
            unsafe.putObject(nowhere, unsafe.objectFieldOffset(Level.class.getDeclaredField("random")), RandomSource.create());
            unsafe.putObject(body, unsafe.objectFieldOffset(Entity.class.getDeclaredField("level")), nowhere);
            unsafe.putObject(body, unsafe.objectFieldOffset(Entity.class.getDeclaredField("type")), EntityTypes.PLAYER);
            unsafe.putObject(body, unsafe.objectFieldOffset(LivingEntity.class.getDeclaredField("activeEffects")), new HashMap<>());
            inventory = new Inventory(body, new EntityEquipment());
            for (var part : Map.of("inventory", inventory, "abilities", new Abilities()).entrySet())
                unsafe.putObject(body, unsafe.objectFieldOffset(Player.class.getDeclaredField(part.getKey())), part.getValue());
            open = new InventoryMenu(inventory, false, body);
            unsafe.putObject(body, unsafe.objectFieldOffset(Player.class.getDeclaredField("inventoryMenu")), open);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static RegistryAccess registries;

    /** As a client that was sent no recipes has it. */
    static final RecipeAccess NO_RECIPES = new RecipeAccess() {
        @Override public RecipePropertySet propertySet(ResourceKey<RecipePropertySet> kind) { return RecipePropertySet.EMPTY; }
        @Override public SelectableRecipe.SingleInputSet<StonecutterRecipe> stonecutterRecipes() { return SelectableRecipe.SingleInputSet.empty(); }
    };

    /** A level that knows what menus ask of it. Anything else it is asked for throws. */
    private static synchronized Class<?> nowhere() throws ReflectiveOperationException {
        try {
            return Class.forName("Nowhere");
        } catch (ClassNotFoundException e) {
            ClassDesc recipes = ClassDesc.of(RecipeAccess.class.getName()), access = ClassDesc.of(RegistryAccess.class.getName()), set = ClassDesc.of(FeatureFlagSet.class.getName()), flags = ClassDesc.of(FeatureFlags.class.getName());
            return MethodHandles.lookup().defineClass(ClassFile.of().build(ClassDesc.of("Nowhere"), type -> type.withSuperclass(ClassDesc.of(Level.class.getName()))
                    .withMethodBody("enabledFeatures", MethodTypeDesc.of(set), ClassFile.ACC_PUBLIC, code -> code.getstatic(flags, "DEFAULT_FLAGS", set).areturn())
                    .withMethodBody("recipeAccess", MethodTypeDesc.of(recipes), ClassFile.ACC_PUBLIC, code -> code.getstatic(ClassDesc.of("Window"), "NO_RECIPES", recipes).areturn())
                    .withMethodBody("registryAccess", MethodTypeDesc.of(access), ClassFile.ACC_PUBLIC, code -> code.getstatic(ClassDesc.of("Window"), "registries", access).areturn())));
        }
    }

    private static <T> int hash(TypedDataComponent<T> component, com.mojang.serialization.DynamicOps<com.google.common.hash.HashCode> ops) {
        return component.encodeValue(ops).getOrThrow().asInt();
    }

    void setCreative(boolean on) {
        body.getAbilities().instabuild = on;
    }

    void hold(int slot) {
        inventory.setSelectedSlot(slot);
    }

    void drop(boolean all) {
        inventory.removeFromSelected(all);
    }

    private AbstractContainerMenu menu(int id) {
        return id == 0 ? body.inventoryMenu : open.containerId == id ? open : null;
    }

    /** Returns whether the packet was about windows. */
    boolean on(Packet<?> packet) {
        switch (packet) {
            case ClientboundOpenScreenPacket p -> {
                before = open.containerId;
                open = p.getType().create(p.getContainerId(), inventory);
                title = p.getTitle();
                Peer.emit("opened", "id", p.getContainerId(), "kind", kind(), "title", title.getString());
            }
            case ClientboundSetHeldSlotPacket p -> {
                hold(p.slot());
                Peer.emit("held", "slot", p.slot());
                return false;
            }
            case ClientboundContainerClosePacket _ -> {
                open = body.inventoryMenu;
                Peer.emit("closed");
            }
            case ClientboundContainerSetContentPacket p -> {
                var menu = menu(p.containerId());
                if (menu == null) World.warn("content for window " + p.containerId() + ", which is not open");
                else menu.initializeContents(p.stateId(), p.items(), p.carriedItem());
                Peer.emit("content", "id", p.containerId(), "size", p.items().size());
            }
            case ClientboundContainerSetSlotPacket p -> {
                var menu = menu(p.getContainerId());
                if (menu == null) {
                    World.warn("slot for window " + p.getContainerId() + ", which is not open");
                    return true;
                }
                String before = name(menu.getSlot(p.getSlot()).getItem());
                boolean same = ItemStack.matches(menu.getSlot(p.getSlot()).getItem(), p.getItem());
                menu.setItem(p.getSlot(), p.getStateId(), p.getItem());
                Peer.emit(same ? "slot_confirmed" : "slot", "id", p.getContainerId(), "slot", p.getSlot(), "item", name(p.getItem()), "before", before);
            }
            case ClientboundSetCursorItemPacket p -> {
                open.setCarried(p.contents());
                Peer.emit("cursor", "item", name(p.contents()));
            }
            case ClientboundContainerSetDataPacket p -> {
                if (menu(p.getContainerId()) == null) World.warn("data for window " + p.getContainerId() + ", which is not open");
                else open.setData(p.getId(), p.getValue());
                Peer.emit("window_data", "property", p.getId(), "value", p.getValue());
            }
            case ClientboundMerchantOffersPacket p -> {
                if (!(open instanceof MerchantMenu menu) || menu.containerId != p.getContainerId()) World.warn("trades without a merchant's window");
                else menu.setOffers(p.getOffers());
                List<String> offers = new ArrayList<>();
                p.getOffers().forEach(o -> offers.add(name(o.getCostA()) + " for " + name(o.getResult())));
                Peer.emit("trades", "offers", offers);
            }
            default -> { return false; }
        }
        return true;
    }

    private static String name(ItemStack stack) {
        if (stack.isEmpty()) return "";
        String components = stack.getComponentsPatch().isEmpty() ? "" : " " + stack.getComponentsPatch();
        return stack.getCount() + " " + stack.getItem() + components;
    }

    private String kind() {
        return open == body.inventoryMenu ? "own" : net.minecraft.core.registries.BuiltInRegistries.MENU.getKey(open.getType()).getPath();
    }

    /** What is on the screen now. */
    void report() {
        Map<String, String> slots = new LinkedHashMap<>();
        for (Slot slot : open.slots) if (slot.hasItem()) slots.put(String.valueOf(slot.index), name(slot.getItem()));
        Peer.emit("window", "id", open.containerId, "kind", kind(), "slots", slots, "cursor", name(open.getCarried()));
    }

    Packet<?> click(int slot, int button, String input) {
        List<ItemStack> before = open.slots.stream().map(s -> s.getItem().copy()).toList();
        var kind = ContainerInput.valueOf(input.toUpperCase(Locale.ROOT));
        open.clicked(slot, button, kind, body);
        Int2ObjectMap<HashedStack> changed = new Int2ObjectOpenHashMap<>();
        for (int i = 0; i < before.size(); i++) {
            ItemStack now = open.getSlot(i).getItem();
            if (!ItemStack.matches(before.get(i), now)) changed.put(i, HashedStack.create(now, hashes));
        }
        return new ServerboundContainerClickPacket(open.containerId, open.getStateId(), (short) slot, (byte) button, kind, changed, HashedStack.create(open.getCarried(), hashes));
    }

    Packet<?> close() {
        int id = open.containerId;
        open.setCarried(ItemStack.EMPTY);
        open = body.inventoryMenu;
        return new ServerboundContainerClosePacket(id);
    }

    /** What a client sends that closed the screen before this one just as this one opened. */
    Packet<?> closeLate() { return new ServerboundContainerClosePacket(before); }

    int id() { return open.containerId; }

    Packet<?> button(int index) { return new ServerboundContainerButtonClickPacket(open.containerId, index); }

    Packet<?> pick(int slot, int index) {
        open.setSelectedBundleItemIndex(slot, index);
        return new ServerboundSelectBundleItemPacket(slot, index);
    }
}
