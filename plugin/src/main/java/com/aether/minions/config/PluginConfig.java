package com.aether.minions.config;

import com.aether.command.argument.Suggest;
import com.aether.common.format.NumberFormatUtil;
import com.aether.common.format.NumberFormatter;
import com.aether.config.bind.SyncMode;
import com.aether.config.bind.UnknownKeyPolicy;
import com.aether.config.core.AetherDataLayout;
import com.aether.config.core.ConfigHandle;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.DirectoryConfig;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.interpolate.InterpolationMode;
import com.aether.config.paper.MessageBundle;
import com.aether.config.paper.PaperDiagnostics;
import com.aether.config.yaml.YamlFormat;
import com.aether.gui.menu.MenuParser;
import com.aether.gui.menu.MenuSpec;
import com.aether.minions.api.appearance.MinionSkinSpec;
import com.aether.minions.job.UpgradeModuleService;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates all AetherMinions v2 {@code aether-config} handles and catalogs:
 * {@code config.yml}, {@code settings/economy.yml}, {@code settings/cosmetics.yml},
 * {@code settings/upgrades.yml}, {@code lang/*.yml}, {@code jobs/*.yml}, 6 {@code menus/*.yml},
 * and {@code dialogs/confirm.yml}.
 */
public final class PluginConfig {

    private static final String[] DEFAULT_JOB_RESOURCES = {
        "jobs/_base.yml",
        "jobs/miner.yml",
        "jobs/lumberjack.yml",
        "jobs/farmer.yml",
        "jobs/fisher.yml",
        "jobs/slayer.yml",
        "jobs/feeder.yml",
        "jobs/collector.yml",
        "jobs/seller.yml",
        "jobs/generator.yml",
        "jobs/spawner.yml",
        "jobs/healer.yml"
    };

    private static final String[] DEFAULT_MENU_RESOURCES = {
        "menus/hub.yml",
        "menus/minion.yml",
        "menus/storage.yml",
        "menus/loadout.yml",
        "menus/customize.yml",
        "menus/manage.yml",
    };

    private volatile List<Suggest.Item> jobSuggestions = List.of();
    private volatile Map<Locale, List<Suggest.Item>> moduleSuggestions = new ConcurrentHashMap<>();

    private final ConfigManager configManager;
    private final ConfigHandle<MainConfig> mainHandle;
    private final ConfigHandle<EconomyConfig> economyHandle;
    private final ConfigHandle<CosmeticsConfig> cosmeticsHandle;
    private final ConfigHandle<UpgradesConfig> upgradesHandle;
    private final MessageBundle messageService;
    private final JobCatalogLoader jobLoader;
    private final DirectoryConfig<MenuSpec> menusDirectory;
    private final AtomicLong revision = new AtomicLong(1L);

    private volatile Map<String, JobSpec> jobsMap = Map.of();
    private volatile Map<Material, Material> smeltMap = Map.of();
    private volatile EconomyConfig.CompiledWorthTable worthTable = EconomyConfig.CompiledWorthTable.EMPTY;
    private volatile Map<String, MinionSkinSpec> skinSpecs = Map.of();
    private volatile Map<String, CosmeticsConfig.SkinEntry> skinEntries = Map.of();
    private volatile Map<String, MinionAnimationSpec.CompiledAnimation> compiledAnimations = Map.of();
    private volatile NumberFormatter numberFormatter = NumberFormatter.of(MainConfig.DEFAULT_NUMBER_FORMAT);

    public PluginConfig(Plugin plugin) {
        this(
            createConfigManager(),
            plugin.getDataFolder().toPath(),
            PaperDiagnostics.resourceProvider(plugin),
            diag -> PaperDiagnostics.flush(diag, plugin.getComponentLogger())
        );
    }

    public PluginConfig(
        ConfigManager configManager,
        Path dataDir,
        ResourceProvider resourceProvider,
        java.util.function.Consumer<ConfigDiagnostics> diagConsumer
    ) {
        this.configManager = Objects.requireNonNull(configManager, "configManager");
        AetherDataLayout layout = AetherDataLayout.of(dataDir);
        this.mainHandle = configManager.load(MainConfig.class, layout.configFile(), resourceProvider, AetherDataLayout.CONFIG_FILE);
        this.economyHandle = configManager.load(EconomyConfig.class, layout.settingFile("economy"), resourceProvider, layout.settingResource("economy"));
        this.cosmeticsHandle = configManager.load(CosmeticsConfig.class, layout.settingFile("cosmetics"), resourceProvider, layout.settingResource("cosmetics"));
        this.upgradesHandle = configManager.load(UpgradesConfig.class, layout.settingFile("upgrades"), resourceProvider, layout.settingResource("upgrades"));
        this.messageService = MessageBundle.loadDefault(
            configManager,
            dataDir,
            resourceProvider,
            this.mainHandle.get().locale(),
            "lang/zh_CN.yml",
            "lang/en_US.yml"
        );
        this.jobLoader = new JobCatalogLoader(configManager, dataDir.resolve("jobs"), resourceProvider, DEFAULT_JOB_RESOURCES);
        this.menusDirectory = configManager.directory(dataDir.resolve("menus"))
            .<MenuSpec>factory(MenuParser::parse)
            .fileAsEntry(true)
            .duplicatePolicy(DirectoryConfig.DuplicateKeyPolicy.ERROR_AND_SKIP)
            .defaults(resourceProvider, DirectoryConfig.DefaultSeedPolicy.FILL_MISSING, DEFAULT_MENU_RESOURCES)
            .load();

        ConfigDiagnostics startup = new ConfigDiagnostics();
        startup.addAll(mainHandle.lastDiagnostics());
        startup.addAll(economyHandle.lastDiagnostics());
        startup.addAll(cosmeticsHandle.lastDiagnostics());
        startup.addAll(upgradesHandle.lastDiagnostics());
        startup.addAll(messageService.diagnostics());
        startup.addAll(menusDirectory.diagnostics());

        rebuildDerivedCaches(startup);
        UpgradeModuleService.applyConfig(upgradesHandle.get());
        diagConsumer.accept(startup);
    }

    public static ConfigManager createConfigManager() {
        return ConfigManager.builder()
            .format(YamlFormat.create())
            .codecs(MinionCodecs::registerDefaults)
            .syncMode(SyncMode.PATCH_MISSING)
            .unknownKeys(UnknownKeyPolicy.ERROR)
            .strictMode(true)
            .interpolation(InterpolationMode.ENV_AND_SYS)
            .build();
    }

    private record DerivedCaches(
        Map<String, JobSpec> jobsMap,
        List<Suggest.Item> jobSuggestions,
        Map<Material, Material> smeltMap,
        EconomyConfig.CompiledWorthTable worthTable,
        NumberFormatter numberFormatter,
        Map<String, MinionAnimationSpec.CompiledAnimation> compiledAnimations,
        Map<String, MinionSkinSpec> skinSpecs,
        Map<String, CosmeticsConfig.SkinEntry> skinEntries
    ) {}

    public synchronized ConfigDiagnostics reload() {
        ConfigDiagnostics combined = new ConfigDiagnostics();
        ReloadResult<MainConfig> m = mainHandle.reload();
        ReloadResult<EconomyConfig> eco = economyHandle.reload();
        ReloadResult<CosmeticsConfig> cos = cosmeticsHandle.reload();
        ReloadResult<UpgradesConfig> up = upgradesHandle.reload();
        var msg = messageService.reload();
        String normalizedLocale = AetherDataLayout.normalizeLocale(mainHandle.get().locale());
        messageService.setDefaultLocale(Locale.forLanguageTag(normalizedLocale.replace('_', '-')));
        ReloadResult<Map<String, MenuSpec>> menus = menusDirectory.reload();

        combined.addAll(m.diagnostics());
        combined.addAll(eco.diagnostics());
        combined.addAll(cos.diagnostics());
        combined.addAll(up.diagnostics());
        combined.addAll(msg.diagnostics());
        combined.addAll(menus.diagnostics());

        applyDerivedCaches(buildDerivedCaches(combined));
        UpgradeModuleService.applyConfig(upgradesHandle.get());
        moduleSuggestions = new ConcurrentHashMap<>();
        revision.incrementAndGet();
        return combined;
    }

    /**
     * Two-phase reload hook for {@link com.aether.kernel.ReloadCoordinator}.
     * Stage 1 validates every config handle and compiles derived caches; if any fatal diagnostic
     * occurs, Stage 1 throws before live derived references are swapped.
     */
    public synchronized com.aether.kernel.ReloadPrepared prepareReload() {
        ConfigDiagnostics combined = new ConfigDiagnostics();
        ReloadResult<MainConfig> m = mainHandle.reload();
        ReloadResult<EconomyConfig> eco = economyHandle.reload();
        ReloadResult<CosmeticsConfig> cos = cosmeticsHandle.reload();
        ReloadResult<UpgradesConfig> up = upgradesHandle.reload();
        var msg = messageService.reload();
        ReloadResult<Map<String, MenuSpec>> menus = menusDirectory.reload();

        combined.addAll(m.diagnostics());
        combined.addAll(eco.diagnostics());
        combined.addAll(cos.diagnostics());
        combined.addAll(up.diagnostics());
        combined.addAll(msg.diagnostics());
        combined.addAll(menus.diagnostics());

        DerivedCaches nextCaches = buildDerivedCaches(combined);
        if (combined.hasErrors()) {
            throw new IllegalStateException("Config reload validation failed: " + combined.formatAll());
        }
        String normalizedLocale = AetherDataLayout.normalizeLocale(mainHandle.get().locale());
        UpgradesConfig nextUpgrades = upgradesHandle.get();
        return com.aether.kernel.ReloadPrepared.of(() -> {
            messageService.setDefaultLocale(Locale.forLanguageTag(normalizedLocale.replace('_', '-')));
            applyDerivedCaches(nextCaches);
            UpgradeModuleService.applyConfig(nextUpgrades);
            moduleSuggestions = new ConcurrentHashMap<>();
            revision.incrementAndGet();
        }, () -> {});
    }

    private void rebuildDerivedCaches(ConfigDiagnostics diagnostics) {
        applyDerivedCaches(buildDerivedCaches(diagnostics));
    }

    private DerivedCaches buildDerivedCaches(ConfigDiagnostics diagnostics) {
        MainConfig m = mainHandle.get();
        EconomyConfig eco = economyHandle.get();
        CosmeticsConfig cos = cosmeticsHandle.get();

        Map<String, JobSpec> nextJobs = jobLoader.loadAll(m.balance(), diagnostics);
        List<Suggest.Item> nextJobSuggestions = nextJobs.values().stream()
            .map(job -> Suggest.mm(job.id(), job.translatedName())).toList();

        Map<Material, Material> nextSmelt = eco.compileSmeltMap(diagnostics);
        EconomyConfig.CompiledWorthTable nextWorth = eco.compileWorthTable(diagnostics);
        NumberFormatter nextFormatter = NumberFormatter.of(m.numberFormatting());
        Map<String, MinionAnimationSpec.CompiledAnimation> nextAnims =
            cos.compileAnimations(m.performance().animationFrameStepTicks());

        Map<String, MinionSkinSpec> nextSpecs = new LinkedHashMap<>();
        Map<String, CosmeticsConfig.SkinEntry> nextEntries = new LinkedHashMap<>();
        for (Map.Entry<String, CosmeticsConfig.SkinEntry> e : cos.skins().entrySet()) {
            String key = e.getKey().toLowerCase(Locale.ROOT);
            nextSpecs.put(key, e.getValue().toApiSpec(key));
            nextEntries.put(key, e.getValue());
        }
        return new DerivedCaches(
            nextJobs,
            nextJobSuggestions,
            nextSmelt,
            nextWorth,
            nextFormatter,
            nextAnims,
            Collections.unmodifiableMap(nextSpecs),
            Collections.unmodifiableMap(nextEntries)
        );
    }

    private void applyDerivedCaches(DerivedCaches next) {
        this.jobsMap = next.jobsMap();
        this.jobSuggestions = next.jobSuggestions();
        this.smeltMap = next.smeltMap();
        this.worthTable = next.worthTable();
        this.numberFormatter = next.numberFormatter();
        this.compiledAnimations = next.compiledAnimations();
        this.skinSpecs = next.skinSpecs();
        this.skinEntries = next.skinEntries();
    }

    public List<Suggest.Item> jobSuggestions() { return jobSuggestions; }

    public List<Suggest.Item> moduleSuggestions(Locale locale) {
        return moduleSuggestions.computeIfAbsent(locale, language ->
            UpgradeModuleService.allModules().values().stream().map(module -> {
                Component name = messageService.render(language, "command.module." + module.id());
                return name.equals(Component.empty())
                    ? Suggest.mm(module.id(), module.displayName()) : Suggest.item(module.id(), name);
            }).toList());
    }

    public MainConfig main() { return mainHandle.get(); }
    public EconomyConfig economy() { return economyHandle.get(); }
    public CosmeticsConfig cosmetics() { return cosmeticsHandle.get(); }
    public UpgradesConfig upgrades() { return upgradesHandle.get(); }
    public MessageBundle messages() { return messageService; }

    public void playSound(@Nullable Player player, String key) {
        cosmeticsHandle.get().playSound(player, key);
    }

    public NumberFormatter numberFormatter() { return numberFormatter; }

    public String formatMoney(double value) {
        if (main().gameplay().compactNumberFormat()) {
            return numberFormatter.format(value);
        }
        return NumberFormatUtil.formatStandard(value, main().gameplay().numberFormat());
    }

    public String formatCompactLong(long value) {
        if (main().gameplay().compactNumberFormat()) {
            return numberFormatter.format(value);
        }
        return NumberFormatUtil.formatExact(java.math.BigInteger.valueOf(value));
    }

    public Map<Material, Material> smeltMap() { return smeltMap; }
    public EconomyConfig.CompiledWorthTable worthTable() { return worthTable; }
    public Map<Material, Double> worthMap() { return worthTable.prices().vanillaDoubles(); }
    public Map<String, MinionSkinSpec> skins() { return skinSpecs; }
    public Map<String, CosmeticsConfig.SkinEntry> skinEntries() { return skinEntries; }

    public MinionPoseSpec resolvePose(@Nullable String id, MinionPoseSpec fallback) {
        return cosmeticsHandle.get().resolvePose(id, fallback);
    }

    public MinionAnimationSpec.CompiledAnimation compiledAnimation(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return compiledAnimations.getOrDefault("swing", MinionAnimationSpec.CompiledAnimation.NONE);
        }
        MinionAnimationSpec.CompiledAnimation found = compiledAnimations.get(id.trim().toLowerCase(Locale.ROOT));
        return found != null ? found : compiledAnimations.getOrDefault("swing", MinionAnimationSpec.CompiledAnimation.NONE);
    }

    public Map<String, JobSpec> jobs() { return jobsMap; }

    public @Nullable JobSpec job(@Nullable String id) {
        return id != null ? jobsMap.get(id.toLowerCase(Locale.ROOT)) : null;
    }

    public @Nullable MenuSpec menu(String id) { return menusDirectory.get(id != null ? id.toLowerCase(Locale.ROOT) : null); }
    public Map<String, MenuSpec> menus() { return menusDirectory.all(); }
    public long revision() { return revision.get(); }
}
