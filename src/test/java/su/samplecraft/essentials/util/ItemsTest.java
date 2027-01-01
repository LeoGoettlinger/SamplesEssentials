package su.samplecraft.essentials.util;

import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the inventory hand-off without starting a Bukkit server.
 *
 * <p>{@link ItemStack} in current Paper versions delegates to server-backed registry
 * objects. These tests therefore use opaque subclasses and only pass the references
 * through; no item method is called by {@link Items}. The Bukkit interfaces are JDK
 * proxies, which keeps the test independent of MockBukkit and of a running server.
 */
class ItemsTest {

    @Nested
    @DisplayName("giveOrDrop")
    class GiveOrDrop {

        @Test
        @DisplayName("does not drop anything when the inventory accepts every stack")
        void acceptsEverything() {
            ItemStack first = stack();
            ItemStack second = stack();
            FakePlayer fake = new FakePlayer(new LinkedHashMap<>());

            assertEquals(0, Items.giveOrDrop(fake.player, first, second));
            assertEquals(2, fake.added.size());
            assertSame(first, fake.added.get(0));
            assertSame(second, fake.added.get(1));
            assertTrue(fake.dropped.isEmpty());
        }

        @Test
        @DisplayName("drops every leftover stack and reports the number")
        void dropsEveryLeftover() {
            ItemStack accepted = stack();
            ItemStack overflow = stack();
            ItemStack alsoOverflow = stack();
            Map<Integer, ItemStack> leftover = new LinkedHashMap<>();
            leftover.put(0, overflow);
            leftover.put(1, alsoOverflow);
            FakePlayer fake = new FakePlayer(leftover);

            assertEquals(2, Items.giveOrDrop(fake.player, accepted, overflow, alsoOverflow));
            assertEquals(3, fake.added.size());
            assertSame(overflow, fake.dropped.get(0));
            assertSame(alsoOverflow, fake.dropped.get(1));
            assertEquals(List.of("dropItemNaturally", "dropItemNaturally"), fake.dropMethods);
        }

        @Test
        @DisplayName("giveOrDropAt preserves the legacy exact-position drop")
        void exactDropUsesDropItem() {
            ItemStack overflow = stack();
            FakePlayer fake = new FakePlayer(new LinkedHashMap<>(Map.of(0, overflow)));

            assertEquals(1, Items.giveOrDropAt(fake.player, stack()));
            assertEquals(List.of("dropItem"), fake.dropMethods);
            assertSame(overflow, fake.dropped.get(0));
        }

        @Test
        @DisplayName("give reports whether the single stack had to be dropped")
        void giveReportsTheResult() {
            FakePlayer full = new FakePlayer(new LinkedHashMap<>(Map.of(0, stack())));
            assertFalse(Items.give(full.player, stack()));
            assertEquals(1, full.dropped.size());

            FakePlayer empty = new FakePlayer(new LinkedHashMap<>());
            assertTrue(Items.give(empty.player, stack()));
            assertTrue(empty.dropped.isEmpty());
        }

        @Test
        @DisplayName("giveOrDropAll passes the whole batch to the inventory")
        void passesTheWholeBatch() {
            ItemStack first = stack();
            ItemStack second = stack();
            FakePlayer fake = new FakePlayer(new LinkedHashMap<>());

            Items.giveOrDropAll(fake.player, List.of(first, second));

            assertEquals(2, fake.added.size());
            assertSame(first, fake.added.get(0));
            assertSame(second, fake.added.get(1));
        }

        @Test
        @DisplayName("giveOrDropAll ignores null and empty batches")
        void ignoresEmptyBatches() {
            // A null player also proves that these paths do not touch Bukkit at all.
            Items.giveOrDropAll(null, null);
            Items.giveOrDropAll(null, List.of());
        }
    }

    /** An opaque stack: Items only passes it through, it never inspects its contents. */
    private static ItemStack stack() {
        return new TestItemStack();
    }

    /** Uses Paper's protected no-arg constructor instead of the server-backed factories. */
    private static final class TestItemStack extends ItemStack {
        private TestItemStack() {
            super();
        }
    }

    /** The Bukkit calls used by Items, with the inventory result under test control. */
    private static final class FakePlayer {
        private final Player player;
        private final List<ItemStack> added = new ArrayList<>();
        private final List<ItemStack> dropped = new ArrayList<>();
        private final List<String> dropMethods = new ArrayList<>();

        private FakePlayer(Map<Integer, ItemStack> leftover) {
            PlayerInventory inventory = proxy(PlayerInventory.class, (proxy, method, args) -> {
                if (method.getName().equals("addItem")) {
                    added.addAll(Arrays.asList((ItemStack[]) args[0]));
                    return new LinkedHashMap<>(leftover);
                }
                return objectMethod(proxy, method, args);
            });
            World world = proxy(World.class, (proxy, method, args) -> {
                if (method.getName().equals("dropItemNaturally") || method.getName().equals("dropItem")) {
                    dropMethods.add(method.getName());
                    dropped.add((ItemStack) args[1]);
                    return null;
                }
                return objectMethod(proxy, method, args);
            });
            player = proxy(Player.class, (proxy, method, args) -> switch (method.getName()) {
                case "getInventory" -> inventory;
                case "getWorld" -> world;
                // Items only passes this location to the proxied world method.
                case "getLocation" -> null;
                default -> objectMethod(proxy, method, args);
            });
        }
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static Object objectMethod(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
            case "toString" -> "fake " + method.getDeclaringClass().getSimpleName();
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException("Unexpected Bukkit call: " + method);
        };
    }
}
