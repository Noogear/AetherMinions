package com.aether.minions.loader;

import com.aether.runtime.loader.AbstractAetherPluginLoader;
import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;

/**
 * Paper PluginLoader used by the {@code -slim} distribution of AetherMinions.
 */
@SuppressWarnings("UnstableApiUsage")
public final class AetherMinionsLoader extends AbstractAetherPluginLoader {

    @Override
    protected void configureLibraries(MavenLibraryResolver resolver) {
        addHikari(resolver);
        addStandardSqlDrivers(resolver);
    }
}
