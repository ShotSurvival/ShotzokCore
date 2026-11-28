package com.shotzok.pausemenu;

import com.shotzok.core.ConfigMergePolicy;
import com.shotzok.settings.MainMenuService;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import io.papermc.paper.registry.event.RegistryEvents;
import io.papermc.paper.registry.keys.DialogKeys;
import io.papermc.paper.registry.keys.tags.DialogTagKeys;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

public final class ShotzokPauseMenuBootstrap implements PluginBootstrap {
    private static final TypedKey<Dialog> SHOT_SURVIVAL_MENU = DialogKeys.create(Key.key("shotzokcore", "shot_survival_menu"));
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final List<String> OWNER_MANAGED_SETTINGS = List.of("main-menu.buttons");

    private YamlConfiguration cachedSettings;

    @Override
    public void bootstrap(BootstrapContext context) {
        if (!settingsConfig().getBoolean("main-menu.enabled", true)) {
            return;
        }
        context.getLifecycleManager().registerEventHandler(RegistryEvents.DIALOG.compose(), event -> event.registry().register(SHOT_SURVIVAL_MENU, builder -> builder
                .base(DialogBase.builder(title())
                        .externalTitle(title())
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .build())
                .type(DialogType.multiAction(menuButtons(), null, columns()))));

        context.getLifecycleManager().registerEventHandler(LifecycleEvents.TAGS.postFlatten(RegistryKey.DIALOG), event -> {
            event.registrar().addToTag(DialogTagKeys.PAUSE_SCREEN_ADDITIONS, Set.of(SHOT_SURVIVAL_MENU));
            event.registrar().addToTag(DialogTagKeys.QUICK_ACTIONS, Set.of(SHOT_SURVIVAL_MENU));
        });
    }

    private Component title() {
        return component(settingsConfig().getString("main-menu.title", "&6ShotSurvival"));
    }

    private int columns() {
        return Math.max(1, settingsConfig().getInt("main-menu.columns", 1));
    }

    private List<ActionButton> menuButtons() {
        YamlConfiguration config = settingsConfig();
        ConfigurationSection section = config.getConfigurationSection("main-menu.buttons");
        if (section == null) {
            return fallbackButtons();
        }

        int width = Math.max(1, config.getInt("main-menu.button-width", 340));
        List<ActionButton> buttons = new ArrayList<>();
        for (String key : section.getKeys(false)) {
            String path = "main-menu.buttons." + key;
            String command = cleanCommand(config.getString(path + ".command", ""));
            if (command.isBlank() || MainMenuService.isRetiredMenuCommand(command)) {
                continue;
            }
            buttons.add(button(config.getString(path + ".label", key), command, width));
        }
        return buttons.isEmpty() ? fallbackButtons() : buttons;
    }

    private List<ActionButton> fallbackButtons() {
        return List.of(
                button("Settings", "settings", 340),
                button("Profile", "profile", 340),
                button("Rules", "rules", 340),
                button("Leaderboards", "leaderboards", 340),
                button("Challenges", "challenges", 340),
                button("Guide", "guide", 340),
                button("Ranks", "ranks", 340),
                button("Key Shop", "keyshop", 340),
                button("TPA", "tpa", 340),
                button("Spawn", "spawn", 340),
                button("Homes", "home", 340)
        );
    }

    private YamlConfiguration settingsConfig() {
        if (cachedSettings == null) {
            cachedSettings = resolveSettings(
                    new File("plugins/ShotzokCore/settings.yml"),
                    new File("plugins/ShotzokSettings/config.yml"),
                    bundledSettings());
        }
        return cachedSettings;
    }

    /**
     * Resolves the effective settings without ever calling Bukkit. A plugin
     * bootstrapper runs before {@code Bukkit.server} exists, so an owner config
     * that fails to parse must degrade to the bundled defaults. Reporting it
     * through {@code YamlConfiguration.loadConfiguration} instead would call
     * {@code Bukkit.getLogger()}, throw a NullPointerException out of
     * {@link #bootstrap(BootstrapContext)} and stop the whole plugin loading.
     */
    static YamlConfiguration resolveSettings(
            File coreConfig, File legacyConfig, YamlConfiguration bundled) {
        for (File candidate : List.of(coreConfig, legacyConfig)) {
            if (!candidate.isFile()) {
                continue;
            }
            YamlConfiguration live = parseWithoutBukkit(candidate);
            if (live == null) {
                return bundled;
            }
            mergeMissing(live, bundled, "");
            return live;
        }
        return bundled;
    }

    /**
     * Returns the parsed config, or null when it cannot be read or parsed.
     * {@code loadFromString} throws instead of logging, so no Bukkit call is
     * reachable from here.
     */
    private static YamlConfiguration parseWithoutBukkit(File file) {
        try {
            YamlConfiguration parsed = new YamlConfiguration();
            parsed.loadFromString(
                    Files.readString(file.toPath(), StandardCharsets.UTF_8));
            return parsed;
        } catch (Exception malformed) {
            return null;
        }
    }

    private static YamlConfiguration bundledSettings() {
        try (InputStream input = ShotzokPauseMenuBootstrap.class.getClassLoader().getResourceAsStream("settings.yml")) {
            if (input != null) {
                YamlConfiguration parsed = new YamlConfiguration();
                parsed.loadFromString(
                        new String(input.readAllBytes(), StandardCharsets.UTF_8));
                return parsed;
            }
        } catch (Exception ignored) {
            // Hardcoded buttons below are the last-resort fallback.
        }
        return new YamlConfiguration();
    }

    private static void mergeMissing(ConfigurationSection current, ConfigurationSection defaults, String path) {
        for (String key : defaults.getKeys(false)) {
            String childPath = path.isEmpty() ? key : path + "." + key;
            if (!current.contains(childPath)) {
                if (!ConfigMergePolicy.mayRestoreMissingChild(path, childPath, OWNER_MANAGED_SETTINGS)) {
                    continue;
                }
                current.set(childPath, defaults.get(key));
                continue;
            }
            if (defaults.isConfigurationSection(key) && current.isConfigurationSection(childPath)) {
                mergeMissing(current, defaults.getConfigurationSection(key), childPath);
            }
        }
    }

    private String cleanCommand(String command) {
        String cleaned = command == null ? "" : command.trim();
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        return cleaned;
    }

    private ActionButton button(String label, String command) {
        return button(label, command, 340);
    }

    private ActionButton button(String label, String command, int width) {
        return ActionButton.builder(component(label))
                .width(width)
                .action(DialogAction.staticAction(ClickEvent.runCommand(
                        "/" + MainMenuService.menuAwareCommand(command))))
                .build();
    }

    private Component component(String input) {
        return LEGACY.deserialize(input == null ? "" : input).decoration(TextDecoration.ITALIC, false);
    }
}
