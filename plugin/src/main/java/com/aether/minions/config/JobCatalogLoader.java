package com.aether.minions.config;

import com.aether.config.core.ConfigManager;
import com.aether.config.core.DirectoryConfig;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.view.ConfigSection;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class JobCatalogLoader {
    private final DirectoryConfig<ConfigSection> jobs;

    public JobCatalogLoader(ConfigManager configManager, Path jobsDir, ResourceProvider resourceProvider,
                            String[] defaultResources) {
        jobs = configManager.directory(jobsDir)
                .factory((id, section) -> section)
                .fileAsEntry()
                .supportInheritance()
                .defaults(resourceProvider, DirectoryConfig.DefaultSeedPolicy.FILL_MISSING, defaultResources)
                .load();
    }

    public Map<String, JobSpec> loadAll(MainConfig.BalanceSettings balance, ConfigDiagnostics diagnostics) {
        var result = jobs.reload();
        diagnostics.addAll(result.diagnostics());
        Map<String, JobSpec> compiled = new LinkedHashMap<>();
        result.value().forEach((id, raw) -> {
            if (!raw.node().isEmpty()) {
                ConfigSection section = ConfigSection.ofNode(raw.source(), raw.basePath(), raw.node(),
                        diagnostics, raw.codecs());
                JobSpec job = JobSpec.parse(id, section, balance);
                if (job != null) {
                    compiled.put(job.id(), job);
                }
            }
        });
        return Collections.unmodifiableMap(compiled);
    }
}
