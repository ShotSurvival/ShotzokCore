package com.shotzok.economy.sell;

import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Server;
import org.bukkit.Sound;
import org.bukkit.UnsafeValues;
import org.bukkit.block.BlockType;
import org.bukkit.inventory.ItemType;
import org.bukkit.material.MaterialData;
import sun.misc.Unsafe;

/**
 * Minimal Paper API registry bridge for pure unit tests.
 *
 * <p>Paper 1.21.11 resolves {@code Material.isItem()} through its server-provided
 * RegistryAccess service. Gradle unit tests have no server implementation, so
 * this installs item and block registries derived from the API's declared type
 * keys, plus the minimal legacy-material adapter needed while enumerating Material.
 * It does not attempt to emulate a Bukkit server.</p>
 */
@SuppressWarnings({"deprecation", "removal"})
public final class PaperRegistryTestBootstrap {
    private static boolean installed;

    private PaperRegistryTestBootstrap() {
    }

    public static synchronized void install() {
        if (installed) {
            return;
        }
        try {
            Set<NamespacedKey> itemKeys = Arrays.stream(ItemType.class.getFields())
                    .filter(field -> Modifier.isStatic(field.getModifiers()))
                    .filter(field -> ItemType.class.isAssignableFrom(field.getType()))
                    .map(field -> NamespacedKey.minecraft(
                            field.getName().toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toUnmodifiableSet());
            Set<NamespacedKey> soundKeys = Arrays.stream(Sound.class.getFields())
                    .filter(field -> Modifier.isStatic(field.getModifiers()))
                    .filter(field -> Sound.class.isAssignableFrom(field.getType()))
                    .map(field -> NamespacedKey.minecraft(
                            field.getName().toLowerCase(Locale.ROOT)
                                    .replace('_', '.')))
                    .collect(Collectors.toUnmodifiableSet());
            Set<NamespacedKey> blockKeys = Arrays.stream(BlockType.class.getFields())
                    .filter(field -> Modifier.isStatic(field.getModifiers()))
                    .filter(field -> BlockType.class.isAssignableFrom(field.getType()))
                    .map(field -> NamespacedKey.minecraft(
                            field.getName().toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toUnmodifiableSet());
            AtomicReference<Registry<?>> itemRegistry = new AtomicReference<>();
            AtomicReference<Registry<?>> blockRegistry = new AtomicReference<>();
            AtomicReference<Registry<?>> soundRegistry = new AtomicReference<>();
            AtomicReference<Registry<?>> dataComponentRegistry = new AtomicReference<>();
            AtomicReference<Registry<?>> potionRegistry = new AtomicReference<>();
            AtomicReference<Registry<?>> emptyRegistry = new AtomicReference<>();
            RegistryAccess access = (RegistryAccess) Proxy.newProxyInstance(
                    RegistryAccess.class.getClassLoader(),
                    new Class<?>[] {RegistryAccess.class},
                    (proxy, method, arguments) -> {
                        if (!method.getName().equals("getRegistry")) {
                            return defaultValue(proxy, method.getName(), method.getReturnType());
                        }
                        Object key = arguments[0];
                        if (key == RegistryKey.ITEM || key == ItemType.class) {
                            return itemRegistry.updateAndGet(existing ->
                                    existing == null ? registry(itemType(), itemKeys) : existing);
                        }
                        if (key == RegistryKey.BLOCK || key == BlockType.class) {
                            return blockRegistry.updateAndGet(existing ->
                                    existing == null
                                            ? registry(blockType(), blockKeys)
                                            : existing);
                        }
                        if (key == RegistryKey.SOUND_EVENT || key == Sound.class) {
                            return soundRegistry.updateAndGet(existing ->
                                    existing == null ? soundRegistry(soundKeys) : existing);
                        }
                        if (key == RegistryKey.DATA_COMPONENT_TYPE
                                || key == DataComponentType.class) {
                            return dataComponentRegistry.updateAndGet(existing ->
                                            existing == null ? dataComponentRegistry() : existing);
                        }
                        if (key == RegistryKey.MOB_EFFECT || key == org.bukkit.potion.PotionEffectType.class) {
                            return potionRegistry.updateAndGet(existing -> existing == null ? potionRegistry() : existing);
                        }
                        return emptyRegistry.updateAndGet(existing ->
                                existing == null ? registry(null, Set.of()) : existing);
                    });

            Class<?> holder = Class.forName(
                    "io.papermc.paper.registry.RegistryAccessHolder",
                    true,
                    RegistryAccess.class.getClassLoader());
            Field instance = holder.getDeclaredField("INSTANCE");
            Unsafe unsafe = unsafe();
            Object base = unsafe.staticFieldBase(instance);
            long offset = unsafe.staticFieldOffset(instance);
            unsafe.putObjectVolatile(base, offset, Optional.of(access));
            installBukkitUnsafeBridge(unsafe);
            installed = true;
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Could not install the Paper registry test bridge.", exception);
        }
    }

    @SuppressWarnings("unchecked")
    private static Registry<?> potionRegistry() {
        var effects = new java.util.LinkedHashMap<String, org.bukkit.potion.PotionEffectType>();
        return (Registry<?>) Proxy.newProxyInstance(Registry.class.getClassLoader(), new Class<?>[]{Registry.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "get", "getOrThrow" -> effects.computeIfAbsent(componentValue(arguments[0]), name -> {
                        var effect = org.mockito.Mockito.mock(org.bukkit.potion.PotionEffectType.class);
                        org.mockito.Mockito.when(effect.getKey()).thenReturn(NamespacedKey.minecraft(name));
                        org.mockito.Mockito.when(effect.getName()).thenReturn(name.toUpperCase(Locale.ROOT));
                        org.mockito.Mockito.when(effect.getId()).thenReturn(effects.size() + 1);
                        return effect;
                    });
                    case "iterator" -> effects.values().iterator();
                    case "stream" -> effects.values().stream();
                    case "size" -> effects.size();
                    default -> defaultValue(proxy, method.getName(), method.getReturnType());
                });
    }

    @SuppressWarnings("unchecked")
    private static Registry<?> dataComponentRegistry() {
        Set<String> unvalued = Set.of("unbreakable", "intangible_projectile", "glider", "waxed");
        ConcurrentHashMap<String, Object> components = new ConcurrentHashMap<>();
        return (Registry<?>) Proxy.newProxyInstance(
                Registry.class.getClassLoader(),
                new Class<?>[] {Registry.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "get", "getOrThrow" -> {
                        if (arguments == null || arguments.length == 0) {
                            yield null;
                        }
                        String value = componentValue(arguments[0]);
                        yield components.computeIfAbsent(value, ignored -> dataComponent(
                                value,
                                unvalued.contains(value)));
                    }
                    case "iterator" -> Collections.emptyIterator();
                    case "stream", "keyStream" -> Stream.empty();
                    case "getTags", "getTagValues" -> List.of();
                    case "size" -> components.size();
                    default -> defaultValue(proxy, method.getName(), method.getReturnType());
                });
    }

    private static String componentValue(Object key) {
        if (key instanceof Key adventureKey) {
            return adventureKey.value();
        }
        if (key instanceof NamespacedKey namespacedKey) {
            return namespacedKey.getKey();
        }
        return String.valueOf(key).replaceFirst("^minecraft:", "");
    }

    private static Object dataComponent(String value, boolean unvalued) {
        Class<?> componentInterface = unvalued
                ? DataComponentType.NonValued.class
                : DataComponentType.Valued.class;
        NamespacedKey key = NamespacedKey.minecraft(value);
        return Proxy.newProxyInstance(
                DataComponentType.class.getClassLoader(),
                new Class<?>[] {componentInterface},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getKey" -> key;
                    case "key" -> Key.key(key.getNamespace(), key.getKey());
                    case "isPersistent" -> true;
                    default -> defaultValue(proxy, method.getName(), method.getReturnType());
                });
    }

    private static void installBukkitUnsafeBridge(Unsafe unsafe) throws ReflectiveOperationException {
        UnsafeValues unsafeValues = (UnsafeValues) Proxy.newProxyInstance(
                UnsafeValues.class.getClassLoader(),
                new Class<?>[] {UnsafeValues.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("fromLegacy")
                            && arguments != null
                            && arguments.length > 0) {
                        if (arguments[0] instanceof Material material) {
                            return material;
                        }
                        if (arguments[0] instanceof MaterialData materialData) {
                            return materialData.getItemType();
                        }
                    }
                    return defaultValue(proxy, method.getName(), method.getReturnType());
                });
        Server server = (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, arguments) -> method.getName().equals("getUnsafe")
                        ? unsafeValues
                        : defaultValue(proxy, method.getName(), method.getReturnType()));
        Field serverField = Bukkit.class.getDeclaredField("server");
        unsafe.putObjectVolatile(
                unsafe.staticFieldBase(serverField),
                unsafe.staticFieldOffset(serverField),
                server);
    }

    private static Object itemType() {
        return Proxy.newProxyInstance(
                ItemType.class.getClassLoader(),
                new Class<?>[] {ItemType.class},
                (proxy, method, arguments) ->
                        defaultValue(proxy, method.getName(), method.getReturnType()));
    }

    private static Object blockType() {
        return Proxy.newProxyInstance(
                BlockType.class.getClassLoader(),
                new Class<?>[] {BlockType.class},
                (proxy, method, arguments) ->
                        defaultValue(proxy, method.getName(), method.getReturnType()));
    }

    @SuppressWarnings("unchecked")
    private static Registry<?> soundRegistry(Set<NamespacedKey> soundKeys) {
        ConcurrentHashMap<NamespacedKey, Sound> sounds = new ConcurrentHashMap<>();
        return (Registry<?>) Proxy.newProxyInstance(
                Registry.class.getClassLoader(),
                new Class<?>[] {Registry.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "get", "getOrThrow" -> {
                        if (arguments == null || arguments.length == 0
                                || !(arguments[0] instanceof NamespacedKey key)) {
                            yield null;
                        }
                        yield sounds.computeIfAbsent(key, PaperRegistryTestBootstrap::sound);
                    }
                    case "iterator" -> sounds.values().iterator();
                    case "stream" -> sounds.values().stream();
                    case "keyStream" -> soundKeys.stream();
                    case "getTags", "getTagValues" -> List.of();
                    case "size" -> soundKeys.size();
                    default -> defaultValue(proxy, method.getName(), method.getReturnType());
                });
    }

    private static Sound sound(NamespacedKey key) {
        return (Sound) Proxy.newProxyInstance(
                Sound.class.getClassLoader(),
                new Class<?>[] {Sound.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getKey" -> key;
                    case "key" -> Key.key(key.getNamespace(), key.getKey());
                    case "name", "toString" -> key.getKey()
                            .replace('.', '_')
                            .toUpperCase(Locale.ROOT);
                    case "ordinal" -> 0;
                    case "compareTo" -> proxy == arguments[0] ? 0 : -1;
                    case "hashCode" -> key.hashCode();
                    case "equals" -> proxy == arguments[0];
                    default -> defaultValue(proxy, method.getName(), method.getReturnType());
                });
    }

    @SuppressWarnings("unchecked")
    private static Registry<?> registry(Object item, Set<NamespacedKey> itemKeys) {
        return (Registry<?>) Proxy.newProxyInstance(
                Registry.class.getClassLoader(),
                new Class<?>[] {Registry.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "get", "getOrThrow" -> {
                        if (item == null || arguments == null || arguments.length == 0) {
                            yield item;
                        }
                        Object key = arguments[0];
                        if (key instanceof NamespacedKey namespacedKey
                                && !itemKeys.contains(namespacedKey)) {
                            yield null;
                        }
                        yield item;
                    }
                    case "iterator" -> Collections.emptyIterator();
                    case "stream", "keyStream" -> Stream.empty();
                    case "getTags", "getTagValues" -> List.of();
                    case "size" -> 0;
                    default -> defaultValue(proxy, method.getName(), method.getReturnType());
                });
    }

    private static Object defaultValue(Object proxy, String methodName, Class<?> returnType) {
        return switch (methodName) {
            case "toString" -> "PaperRegistryTestDouble";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> false;
            default -> {
                if (!returnType.isPrimitive()) {
                    yield null;
                }
                if (returnType == boolean.class) {
                    yield false;
                }
                if (returnType == char.class) {
                    yield '\0';
                }
                yield 0;
            }
        };
    }

    private static Unsafe unsafe() throws ReflectiveOperationException {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (Unsafe) field.get(null);
    }
}
