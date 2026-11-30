package ru.deelter.absolutecinema.plugin.screen;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.configuration.ConfigurationSection;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Fixed screens in SQLite, MySQL or PostgreSQL. Personal windows are never stored. Writes go to one background
 * thread, in order, so the server thread never waits on the database.
 */
public final class ScreenStorage implements AutoCloseable {

	/** A screen as stored: placement, settings, and what played. */
	public record Row(UUID id, String name, String world, double x, double y, double z, float yaw, float pitch,
	                  float width, float height, float curve, float volume, int radius, boolean loop, String mediaKey,
	                  long positionMs, String queue, boolean locked, boolean repeatQueue, String mirrorOf,
	                  boolean guarded) {
	}

	private final Logger logger;
	private final HikariDataSource source;
	private final ExecutorService writer = Executors.newSingleThreadExecutor(
			Thread.ofPlatform().daemon().name("cinema-storage").factory());

	public ScreenStorage(Logger logger, Path dataDir, ConfigurationSection section) throws SQLException {
		this.logger = logger;
		String type = section == null ? "sqlite" : section.getString("type", "sqlite").toLowerCase(Locale.ROOT);
		HikariConfig config = new HikariConfig();
		config.setPoolName("AbsoluteCinema");
		switch (type) {
			case "mysql", "mariadb" -> {
				config.setDriverClassName("com.mysql.cj.jdbc.Driver");
				config.setJdbcUrl("jdbc:mysql://" + section.getString("host", "localhost") + ":"
						+ section.getInt("port", 3306) + "/" + section.getString("database", "absolutecinema")
						+ "?useUnicode=true&characterEncoding=utf8");
				config.setUsername(section.getString("username", "root"));
				config.setPassword(section.getString("password", ""));
				config.setMaximumPoolSize(4);
			}
			case "postgresql", "postgres" -> {
				config.setDriverClassName("org.postgresql.Driver");
				config.setJdbcUrl("jdbc:postgresql://" + section.getString("host", "localhost") + ":"
						+ section.getInt("port", 5432) + "/" + section.getString("database", "absolutecinema"));
				config.setUsername(section.getString("username", "postgres"));
				config.setPassword(section.getString("password", ""));
				config.setMaximumPoolSize(4);
			}
			default -> {
				config.setDriverClassName("org.sqlite.JDBC");
				config.setJdbcUrl("jdbc:sqlite:" + dataDir.resolve("screens.db").toAbsolutePath());
				config.setMaximumPoolSize(1);
			}
		}
		source = new HikariDataSource(config);
		try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
			statement.executeUpdate("""
					CREATE TABLE IF NOT EXISTS cinema_screens (
					  id VARCHAR(36) PRIMARY KEY,
					  name VARCHAR(64) NOT NULL,
					  world VARCHAR(128) NOT NULL,
					  x DOUBLE PRECISION NOT NULL, y DOUBLE PRECISION NOT NULL, z DOUBLE PRECISION NOT NULL,
					  yaw REAL NOT NULL, pitch REAL NOT NULL, width REAL NOT NULL, height REAL NOT NULL,
					  volume REAL NOT NULL, radius INT NOT NULL, loop_media BOOLEAN NOT NULL,
					  media_key VARCHAR(100), position_ms BIGINT NOT NULL, queue_text TEXT, curve REAL NOT NULL DEFAULT 0
					)""");
			for (String column : new String[]{"curve REAL NOT NULL DEFAULT 0", "locked BOOLEAN NOT NULL DEFAULT FALSE",
					"repeat_queue BOOLEAN NOT NULL DEFAULT FALSE", "mirror_of VARCHAR(36)", "guarded BOOLEAN NOT NULL DEFAULT FALSE"}) {
				try {
					statement.executeUpdate("ALTER TABLE cinema_screens ADD COLUMN " + column);
				} catch (SQLException ignored) {
					// the column is there already
				}
			}
		}
	}

	public List<Row> loadAll() throws SQLException {
		List<Row> rows = new ArrayList<>();
		try (Connection connection = source.getConnection();
		     Statement statement = connection.createStatement();
		     ResultSet result = statement.executeQuery("SELECT * FROM cinema_screens")) {
			while (result.next()) {
				rows.add(new Row(UUID.fromString(result.getString("id")), result.getString("name"),
						result.getString("world"), result.getDouble("x"), result.getDouble("y"), result.getDouble("z"),
						result.getFloat("yaw"), result.getFloat("pitch"), result.getFloat("width"),
						result.getFloat("height"), result.getFloat("curve"), result.getFloat("volume"), result.getInt("radius"),
						result.getBoolean("loop_media"), result.getString("media_key"), result.getLong("position_ms"),
						result.getString("queue_text"), result.getBoolean("locked"), result.getBoolean("repeat_queue"),
						result.getString("mirror_of"), result.getBoolean("guarded")));
			}
		}
		return rows;
	}

	public void save(Row row) {
		writer.execute(() -> {
			try (Connection connection = source.getConnection()) {
				try (PreparedStatement delete = connection.prepareStatement("DELETE FROM cinema_screens WHERE id = ?")) {
					delete.setString(1, row.id().toString());
					delete.executeUpdate();
				}
				try (PreparedStatement insert = connection.prepareStatement("""
						INSERT INTO cinema_screens (id, name, world, x, y, z, yaw, pitch, width, height, volume,
					  radius, loop_media, media_key, position_ms, queue_text, curve, locked, repeat_queue, mirror_of, guarded)
					VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
					insert.setString(1, row.id().toString());
					insert.setString(2, row.name());
					insert.setString(3, row.world());
					insert.setDouble(4, row.x());
					insert.setDouble(5, row.y());
					insert.setDouble(6, row.z());
					insert.setFloat(7, row.yaw());
					insert.setFloat(8, row.pitch());
					insert.setFloat(9, row.width());
					insert.setFloat(10, row.height());
					insert.setFloat(11, row.volume());
					insert.setInt(12, row.radius());
					insert.setBoolean(13, row.loop());
					insert.setString(14, row.mediaKey());
					insert.setLong(15, row.positionMs());
					insert.setString(16, row.queue());
					insert.setFloat(17, row.curve());
					insert.setBoolean(18, row.locked());
					insert.setBoolean(19, row.repeatQueue());
					insert.setString(20, row.mirrorOf());
					insert.setBoolean(21, row.guarded());
					insert.executeUpdate();
				}
			} catch (SQLException e) {
				logger.error("Cannot save screen {}", row.name(), e);
			}
		});
	}

	public void delete(UUID id) {
		writer.execute(() -> {
			try (Connection connection = source.getConnection();
			     PreparedStatement delete = connection.prepareStatement("DELETE FROM cinema_screens WHERE id = ?")) {
				delete.setString(1, id.toString());
				delete.executeUpdate();
			} catch (SQLException e) {
				logger.error("Cannot delete screen {}", id, e);
			}
		});
	}

	@Override
	public void close() {
		writer.shutdown();
		try {
			writer.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		source.close();
	}
}
