package io.github.alikh31.skyglass;

/**
 * Where the phone is, relative to the head, when only its direction is known. A fixed elbow beside and below
 * the head on the pointing-hand side, and a forearm that follows the phone's direction. World axes: x east,
 * y north, z up, metres, head at the origin. The beam is the ray from that hand along the phone's direction.
 */
final class ArmModel {
    private ArmModel() {}

    static final float ELBOW_SIDE = 0.20f, ELBOW_FORWARD = 0.08f, ELBOW_DOWN = 0.42f, FOREARM = 0.28f;
    /** Distance between the eyes, used to give the beam depth when each eye has its own image. */
    static final float IPD = 0.064f;
    /** Points along the ray: 3 cm from the hand out to about 30 m, where it has all but met its far end. */
    static final int SAMPLES = 24;

    /** torsoHeadingDeg: the way the body faces, clockwise from north. dir: unit pointing direction. */
    static void hand(double torsoHeadingDeg, float[] dir, boolean leftHand, float[] out) {
        double h = Math.toRadians(torsoHeadingDeg);
        double fx = Math.sin(h), fy = Math.cos(h), rx = Math.cos(h), ry = -Math.sin(h);
        double side = leftHand ? -ELBOW_SIDE : ELBOW_SIDE;
        out[0] = (float) (rx * side + fx * ELBOW_FORWARD + dir[0] * FOREARM);
        out[1] = (float) (ry * side + fy * ELBOW_FORWARD + dir[1] * FOREARM);
        out[2] = -ELBOW_DOWN + dir[2] * FOREARM;
    }

    static float sampleDistance(int i) { return (float) (0.03 * Math.pow(1.35, i)); }

    /** Moves a heading toward a target by fraction a along the shorter way round; degrees. */
    static double approachHeading(double current, double target, double a) {
        double diff = ((target - current) % 360 + 540) % 360 - 180;
        return ((current + diff * a) % 360 + 360) % 360;
    }
}
