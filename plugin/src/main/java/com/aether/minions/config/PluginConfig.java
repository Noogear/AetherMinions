package com.aether.minions.config;

import com.aether.common.format.NumberFormatUtil;
import com.aether.common.format.NumberFormatter;
import com.aether.gui.menu.MenuParser;
import com.aether.gui.menu.MenuSpec;

import com.aether.config.paper.MessageBundle;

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
import com.aether.config.paper.PaperDiagnostics;
import com.aether.config.yaml.YamlFormat;
import com.aether.minions.api.appearance.MinionSkinSpec;
import org.bukkit.Material;
import org.bukkit.plugin.Plugin;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates all {@code aether-config} handles and {@link DirectoryConfig} catalogs
 * ({@code config.yml}, {@code messages.yml}, {@code sounds.yml}, {@code worth.yml},
 * {@code skins.yml}, {@code jobs/*.yml}, {@code menus/*.yml}).
 */
public final class PluginConfig {

    private static final String[] DEFAULT_JOB_RESOURCES = {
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
        "menus/main.yml",
        "menus/my-minions.yml",
        "menus/shop.yml",
        "menus/minion.yml",
        "menus/storage.yml",
        "menus/settings.yml",
        "menus/manage-users.yml",
        "menus/skins.yml",
        "menus/particles.yml",
        "menus/feed-food.yml",
        "menus/logs.yml",
        "menus/admin-minions.yml",
        "menus/upgrades.yml",
        "menus/confirm.yml"
    };

    private final ConfigManager configManager;
    private final ConfigHandle<MainConfig> mainHandle;
    private final ConfigHandle<SoundsConfig> soundsHandle;
    private final ConfigHandle<WorthConfig> worthHandle;
    private final ConfigHandle<SkinsConfig> skinsHandle;
    private final ConfigHandle<UpgradesConfig> upgradesHandle;
    private final ConfigHandle<ParticlesConfig> particlesHandle;
    private final MessageBundle messageService;
    private final DirectoryConfig<JobSpec> jobsDirectory;
    private final DirectoryConfig<MenuSpec> menusDirectory;
    private final AtomicLong revision = new AtomicLong(1L);

    private volatile Map<Material, Material> smeltMap = Map.of();
    private volatile Map<Material, Double> worthMap = Map.of();
    private volatile Map<String, MinionSkinSpec> skinSpecs = Map.of();
    private volatile Map<String, SkinsConfig.SkinEntry> skinEntries = Map.of();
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
        this.soundsHandle = configManager.load(SoundsConfig.class, layout.settingFile("sounds"), resourceProvider, layout.settingResource("sounds"));
        this.worthHandle = configManager.load(WorthConfig.class, layout.settingFile("prices"), resourceProvider, layout.settingResource("prices"));
        this.skinsHandle = configManager.load(SkinsConfig.class, layout.settingFile("skins"), resourceProvider, layout.settingResource("skins"));
        this.upgradesHandle = configManager.load(UpgradesConfig.class, layout.settingFile("upgrades"), resourceProvider, layout.settingResource("upgrades"));
        this.particlesHandle = configManager.load(ParticlesConfig.class, layout.settingFile("particles"), resourceProvider, layout.settingResource("particles"));
        this.messageService = MessageBundle.loadDefault(
            configManager,
            dataDir,
            resourceProvider,
            this.mainHandle.get().locale(),
            "lang/zh_CN.yml",
            "lang/en_US.yml"
        );

        this.jobsDirectory = configManager.directory(dataDir.resolve("jobs"))
            .<JobSpec>factory(JobSpec::parse)
            .fileAsEntry(true)
            .duplicatePolicy(DirectoryConfig.DuplicateKeyPolicy.ERROR_AND_SKIP)
            .defaults(resourceProvider, DirectoryConfig.DefaultSeedPolicy.FILL_MISSING, DEFAULT_JOB_RESOURCES)
            .load();

        this.menusDirectory = configManager.directory(dataDir.resolve("menus"))
            .<MenuSpec>factory(MenuParser::parse)
            .fileAsEntry(true)
            .duplicatePolicy(DirectoryConfig.DuplicateKeyPolicy.ERROR_AND_SKIP)
            .defaults(resourceProvider, DirectoryConfig.DefaultSeedPolicy.FILL_MISSING, DEFAULT_MENU_RESOURCES)
            .load();

        ConfigDiagnostics startup = new ConfigDiagnostics();
        startup.addAll(mainHandle.lastDiagnostics());
        startup.addAll(soundsHandle.lastDiagnostics());
        startup.addAll(worthHandle.lastDiagnostics());
        startup.addAll(skinsHandle.lastDiagnostics());
        startup.addAll(upgradesHandle.lastDiagnostics());
        startup.addAll(particlesHandle.lastDiagnostics());
        startup.addAll(messageService.diagnostics());
        startup.addAll(jobsDirectory.diagnostics());
        startup.addAll(menusDirectory.diagnostics());
        rebuildDerivedCaches(startup);
        com.aether.minions.job.UpgradeModuleService.applyConfig(upgradesHandle.get());
        diagConsumer.accept(startup);
    }

    public static ConfigManager createConfigManager() {
        return ConfigManager.builder()
            .format(YamlFormat.create())
            .codecs(MinionCodecs::registerDefaults)
            .syncMode(SyncMode.PATCH_MISSING)
            .unknownKeys(UnknownKeyPolicy.WARN)
            .interpolation(InterpolationMode.ENV_AND_SYS)
            .build();
    }

    public synchronized ConfigDiagnostics reload() {
        ConfigDiagnostics combined = new ConfigDiagnostics();
        ReloadResult<MainConfig> m = mainHandle.reload();
        ReloadResult<SoundsConfig> s = soundsHandle.reload();
        ReloadResult<WorthConfig> w = worthHandle.reload();
        ReloadResult<SkinsConfig> sk = skinsHandle.reload();
        ReloadResult<UpgradesConfig> up = upgradesHandle.reload();
        ReloadResult<ParticlesConfig> pt = particlesHandle.reload();
        var msg = messageService.reload();
        String normalizedLocale = AetherDataLayout.normalizeLocale(mainHandle.get().locale());
        messageService.setDefaultLocale(Locale.forLanguageTag(normalizedLocale.replace('_', '-')));
        ReloadResult<Map<String, JobSpec>> jobs = jobsDirectory.reload();
        ReloadResult<Map<String, MenuSpec>> menus = menusDirectory.reload();

        combined.addAll(m.diagnostics());
        combined.addAll(s.diagnostics());
        combined.addAll(w.diagnostics());
        combined.addAll(sk.diagnostics());
        combined.addAll(up.diagnostics());
        combined.addAll(pt.diagnostics());
        combined.addAll(msg.diagnostics());
        combined.addAll(jobs.diagnostics());
        combined.addAll(menus.diagnostics());

        rebuildDerivedCaches(combined);
        com.aether.minions.job.UpgradeModuleService.applyConfig(upgradesHandle.get());
        revision.incrementAndGet();
        return combined;
    }

    private void rebuildDerivedCaches(ConfigDiagnostics diagnostics) {
        MainConfig m = mainHandle.get();
        this.smeltMap = m.compileSmeltMap(diagnostics);
        this.worthMap = worthHandle.get().compilePriceMap();
        this.numberFormatter = NumberFormatter.of(m.numberFormatting());

        Map<String, MinionSkinSpec> nextSpecs = new LinkedHashMap<>();
        Map<String, SkinsConfig.SkinEntry> nextEntries = new LinkedHashMap<>();
        for (Map.Entry<String, SkinsConfig.SkinEntry> e : skinsHandle.get().skins().entrySet()) {
            String key = e.getKey().toLowerCase(Locale.ROOT);
            nextSpecs.put(key, e.getValue().toApiSpec(key));
            nextEntries.put(key, e.getValue());
        }
        this.skinSpecs = Collections.unmodifiableMap(nextSpecs);
        this.skinEntries = Collections.unmodifiableMap(nextEntries);
    }

    public ParticlesConfig particles() {
        return particlesHandle.get();
    }

    public NumberFormatter numberFormatter() {
        return numberFormatter;
    }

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

    public UpgradesConfig upgrades() {
        return upgradesHandle.get();
    }

    public MainConfig main() {
        return mainHandle.get();
    }

    public SoundsConfig sounds() {
        return soundsHandle.get();
    }

    public WorthConfig worth() {
        return worthHandle.get();
    }

    public MessageBundle messages() {
        return messageService;
    }

    public Map<Material, Material> smeltMap() {
        return smeltMap;
    }

    public Map<Material, Double> worthMap() {
        return worthMap;
    }

    public Map<String, MinionSkinSpec> skins() {
        return skinSpecs;
    }

    public Map<String, SkinsConfig.SkinEntry> skinEntries() {
        return skinEntries;
    }

    public Map<String, JobSpec> jobs() {
        return jobsDirectory.all();
    }

    public JobSpec job(String id) {
        return jobsDirectory.get(id != null ? id.toLowerCase(Locale.ROOT) : null);
    }

    public MenuSpec menu(String id) {
        return menusDirectory.get(id != null ? id.toLowerCase(Locale.ROOT) : null);
    }

    public Map<String, MenuSpec> menus() {
        return menusDirectory.all();
    }

    public long revision() {
        return revision.get();
    }


}
