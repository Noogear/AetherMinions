package com.aether.minions.loader;

import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;
import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.Exclusion;
import org.eclipse.aether.repository.RemoteRepository;

import java.util.List;

/**
 * Paper {@link PluginLoader} used by the {@code -slim} distribution to download
 * {@code SparrowUI} and {@code HikariCP} lazily on first server startup.
 */
public final class AetherMinionsLoader implements PluginLoader {

    @Override
    public void classloader(PluginClasspathBuilder classpathBuilder) {
        MavenLibraryResolver resolver = new MavenLibraryResolver();
        resolver.addRepository(new RemoteRepository.Builder(
            "central",
            "default",
            MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR
        ).build());
        resolver.addRepository(new RemoteRepository.Builder(
            "momirealms",
            "default",
            "https://repo.momirealms.net/snapshots/"
        ).build());

        resolver.addDependency(new Dependency(
            new DefaultArtifact("net.momirealms:sparrow-ui:beta.38"),
            null
        ));
        resolver.addDependency(new Dependency(
            new DefaultArtifact("com.zaxxer:HikariCP:6.2.1"),
            null,
            false,
            List.of(new Exclusion("org.slf4j", "slf4j-api", "*", "*"))
        ));
        resolver.addDependency(new Dependency(
            new DefaultArtifact("org.mariadb.jdbc:mariadb-java-client:3.5.1"),
            null
        ));
        resolver.addDependency(new Dependency(
            new DefaultArtifact("com.mysql:mysql-connector-j:9.1.0"),
            null
        ));
        classpathBuilder.addLibrary(resolver);
    }
}
