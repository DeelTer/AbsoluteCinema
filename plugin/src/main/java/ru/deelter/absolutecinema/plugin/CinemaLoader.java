package ru.deelter.absolutecinema.plugin;

import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;
import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.repository.RemoteRepository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Fetches the JDBC driver for MySQL or PostgreSQL only when the config asks for one. SQLite comes with Paper.
 */
@SuppressWarnings("UnstableApiUsage")
public final class CinemaLoader implements PluginLoader {

	@Override
	public void classloader(PluginClasspathBuilder classpathBuilder) {
		String type = storageType(classpathBuilder.getContext().getDataDirectory().resolve("config.yml"));
		String artifact = switch (type) {
			case "mysql", "mariadb" -> "com.mysql:mysql-connector-j:9.4.0";
			case "postgresql", "postgres" -> "org.postgresql:postgresql:42.7.7";
			default -> null;
		};
		if (artifact == null) {
			return;
		}
		MavenLibraryResolver resolver = new MavenLibraryResolver();
		resolver.addRepository(new RemoteRepository.Builder("central", "default",
				MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR).build());
		resolver.addDependency(new Dependency(new DefaultArtifact(artifact), null));
		classpathBuilder.addLibrary(resolver);
	}

	/** The config is not loaded yet, so the one value needed is read by hand. */
	private static String storageType(Path config) {
		if (!Files.isRegularFile(config)) {
			return "sqlite";
		}
		try {
			boolean inStorage = false;
			for (String line : Files.readAllLines(config)) {
				if (!line.startsWith(" ") && !line.startsWith("\t") && !line.isBlank()) {
					inStorage = line.startsWith("storage:");
				} else if (inStorage && line.strip().startsWith("type:")) {
					return line.strip().substring(5).replace("\"", "").replace("'", "").strip()
							.toLowerCase(Locale.ROOT);
				}
			}
		} catch (IOException ignored) {
			// fall back to sqlite
		}
		return "sqlite";
	}
}
