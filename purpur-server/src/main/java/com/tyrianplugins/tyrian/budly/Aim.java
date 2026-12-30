package com.tyrianplugins.tyrian.budly;

/** Distances and angles between a pair of eyes and a hit box standing at x, y, z. */
final class Aim {

    private Aim() {
    }

    static double distance(final double eyeX, final double eyeY, final double eyeZ, final double x, final double y, final double z, final double width, final double height) {
        final double half = width / 2;
        final double dx = Math.max(0, Math.abs(eyeX - x) - half);
        final double dz = Math.max(0, Math.abs(eyeZ - z) - half);
        final double dy = eyeY < y ? y - eyeY : Math.max(0, eyeY - y - height);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Degrees between the view and the edge of the hit box. 0 or less means that the player looks at it. */
    static double angle(final double eyeX, final double eyeY, final double eyeZ, final float yaw, final float pitch, final double x, final double y, final double z, final double width, final double height) {
        final double dx = x - eyeX;
        final double dy = y + height / 2 - eyeY;
        final double dz = z - eyeZ;
        final double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        final double radius = Math.sqrt(width * width / 2 + height * height / 4);
        if (length <= radius) {
            return 0;
        }
        final double yawRadians = Math.toRadians(yaw);
        final double pitchRadians = Math.toRadians(pitch);
        final double cosine = (-Math.sin(yawRadians) * Math.cos(pitchRadians) * dx - Math.sin(pitchRadians) * dy + Math.cos(yawRadians) * Math.cos(pitchRadians) * dz) / length;
        return Math.toDegrees(Math.acos(Math.clamp(cosine, -1, 1)) - Math.asin(Math.min(1, radius / length)));
    }
}
