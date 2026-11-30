package ru.deelter.absolutecinema.plugin.screen;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;

/**
 * Where a new server screen goes. On a wall: flat on the face looked at, its bottom edge level with the bottom of
 * that block. On a floor or ceiling: standing upright on it, facing the player.
 */
public record Placement(Location center, float yaw) {

	public static Placement at(Player player, float height) {
		Block block = player.getTargetBlockExact(64);
		BlockFace face = player.getTargetBlockFace(64);
		if (block == null || face == null) {
			return null;
		}
		Location center = block.getLocation().add(0.5, 0.5, 0.5);
		float yaw;
		switch (face) {
			case NORTH, SOUTH, EAST, WEST -> {
				center.add(face.getModX() * 0.52, height / 2.0 - 0.5, face.getModZ() * 0.52);
				yaw = switch (face) {
					case SOUTH -> 0F;
					case WEST -> 90F;
					case NORTH -> 180F;
					default -> -90F;
				};
			}
			default -> {
				center.add(0, face == BlockFace.DOWN ? -0.5 - height / 2.0 : 0.5 + height / 2.0, 0);
				yaw = Math.round((player.getYaw() + 180F) / 90F) * 90F;
			}
		}
		return new Placement(center, yaw);
	}
}
