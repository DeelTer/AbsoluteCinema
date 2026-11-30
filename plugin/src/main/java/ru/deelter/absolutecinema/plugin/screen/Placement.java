package ru.deelter.absolutecinema.plugin.screen;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;

/**
 * Where a new or moved server screen goes.
 * <p>
 * On a wall the screen's bottom left corner (as seen from in front) sits on the bottom left corner of the face
 * looked at, and the screen grows right and up along the block grid: an 8 x 4.5 screen covers exactly eight
 * blocks across, wherever the crosshair was on that first block. On a floor or ceiling it stands upright on the
 * block, centered on it, facing the player.
 */
public record Placement(Location center, float yaw) {

	public static Placement at(Player player, float width, float height) {
		Block block = player.getTargetBlockExact(64);
		BlockFace face = player.getTargetBlockFace(64);
		if (block == null || face == null) {
			return null;
		}
		Location center = block.getLocation().add(0.5, 0.5, 0.5);
		float yaw;
		switch (face) {
			case NORTH, SOUTH, EAST, WEST -> {
				yaw = switch (face) {
					case SOUTH -> 0F;
					case WEST -> 90F;
					case NORTH -> 180F;
					default -> -90F;
				};
				// the screen's right, as a viewer facing it sees it
				double rad = Math.toRadians(yaw);
				double rightX = Math.cos(rad);
				double rightZ = Math.sin(rad);
				double along = width / 2.0 - 0.5;
				center.add(face.getModX() * 0.52 + rightX * along, height / 2.0 - 0.5,
						face.getModZ() * 0.52 + rightZ * along);
			}
			default -> {
				center.add(0, face == BlockFace.DOWN ? -0.5 - height / 2.0 : 0.5 + height / 2.0, 0);
				yaw = Math.round((player.getYaw() + 180F) / 90F) * 90F;
			}
		}
		return new Placement(center, yaw);
	}
}
