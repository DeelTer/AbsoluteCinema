package ru.deelter.absolutecinema.client.screen;

import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Which screen the crosshair is on, if nothing nearer is in the way. */
public final class Aim {

	private Aim() {
	}

	/** Your own screen whose handle the crosshair is on, if nothing nearer is in the way. */
	public static ClientScreen handle(Minecraft mc, double reach) {
		if (mc.player == null) {
			return null;
		}
		Vec3 eye = mc.player.getEyePosition();
		Vec3 look = mc.player.getViewVector(1F);
		double blocked = reach;
		HitResult hit = mc.hitResult;
		if (hit != null && hit.getType() != HitResult.Type.MISS) {
			blocked = Math.min(reach, hit.getLocation().distanceTo(eye) + 0.05);
		}
		for (ClientScreen screen : ScreenRegistry.INSTANCE.screens()) {
			if (mc.player.getUUID().equals(screen.info.owner())) {
				double distance = screen.hitHandle(eye, look, blocked);
				if (distance >= 0) {
					return screen;
				}
			}
		}
		return null;
	}

	public static ClientScreen lookedAt(Minecraft mc, double reach) {
		if (mc.player == null) {
			return null;
		}
		Vec3 eye = mc.player.getEyePosition();
		Vec3 look = mc.player.getViewVector(1F);
		double blocked = reach;
		HitResult hit = mc.hitResult;
		if (hit != null && hit.getType() != HitResult.Type.MISS) {
			blocked = Math.min(reach, hit.getLocation().distanceTo(eye) + 0.05);
		}
		ClientScreen best = null;
		double bestDistance = blocked;
		for (ClientScreen screen : ScreenRegistry.INSTANCE.screens()) {
			double[] point = screen.hit(eye, look, bestDistance);
			if (point != null && point[2] < bestDistance) {
				best = screen;
				bestDistance = point[2];
			}
		}
		return best;
	}
}
