package com.aether.minions.config;

import com.aether.common.math.FastTrig;
import com.aether.config.view.ConfigSection;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Data-driven declarative animation specification for {@code ARMOR_STAND}, {@code PLAYER},
 * and {@code ITEM_DISPLAY} virtual minions, compiled into flat zero-allocation lookup tables.
 */
public record MinionAnimationSpec(
    int durationTicks,
    int frameStepTicks,
    @Nullable TrackSpec head,
    @Nullable TrackSpec body,
    @Nullable TrackSpec leftArm,
    @Nullable TrackSpec rightArm,
    @Nullable TrackSpec leftLeg,
    @Nullable TrackSpec rightLeg,
    @Nullable DisplayTrackSpec display,
    int playerSwingMainStep,
    int playerSwingOffStep,
    int playerCrouchStartStep,
    int playerCrouchEndStep
) {

    public enum TrackMode {
        WAVE,
        DOUBLE_WAVE,
        KEYFRAME
    }

    public record Keyframe(float t, float x, float y, float z) {
    }

    public record TrackSpec(
        TrackMode mode,
        float x,
        float y,
        float z,
        float freq,
        float phase,
        List<Keyframe> keyframes
    ) {
        public TrackSpec {
            if (mode == null) mode = TrackMode.WAVE;
            if (!Float.isFinite(freq) || freq <= 0.0f) freq = 1.0f;
            if (!Float.isFinite(phase)) phase = 0.0f;
            keyframes = keyframes == null ? List.of() : keyframes.stream()
                .sorted(Comparator.comparingDouble(Keyframe::t))
                .toList();
        }

        public static TrackSpec wave(float x, float y, float z) {
            return new TrackSpec(TrackMode.WAVE, x, y, z, 1.0f, 0.0f, List.of());
        }

        public static TrackSpec doubleWave(float x, float y, float z) {
            return new TrackSpec(TrackMode.DOUBLE_WAVE, x, y, z, 1.0f, 0.0f, List.of());
        }

        public void evaluate(float normalizedT, float[] out, int offset) {
            if (mode == TrackMode.KEYFRAME && !keyframes.isEmpty()) {
                evaluateKeyframes(normalizedT, out, offset);
                return;
            }
            double angle = (mode == TrackMode.DOUBLE_WAVE ? Math.PI * 2.0 : Math.PI) * normalizedT * freq + phase;
            float factor = (float) FastTrig.sin(angle);
            out[offset] = x * factor;
            out[offset + 1] = y * factor;
            out[offset + 2] = z * factor;
        }

        private void evaluateKeyframes(float t, float[] out, int offset) {
            Keyframe first = keyframes.getFirst();
            if (t <= first.t() || keyframes.size() == 1) {
                out[offset] = first.x();
                out[offset + 1] = first.y();
                out[offset + 2] = first.z();
                return;
            }
            Keyframe last = keyframes.getLast();
            if (t >= last.t()) {
                out[offset] = last.x();
                out[offset + 1] = last.y();
                out[offset + 2] = last.z();
                return;
            }
            for (int i = 0; i < keyframes.size() - 1; i++) {
                Keyframe a = keyframes.get(i);
                Keyframe b = keyframes.get(i + 1);
                if (t >= a.t() && t <= b.t()) {
                    float span = Math.max(1e-5f, b.t() - a.t());
                    float alpha = (t - a.t()) / span;
                    out[offset] = a.x() + (b.x() - a.x()) * alpha;
                    out[offset + 1] = a.y() + (b.y() - a.y()) * alpha;
                    out[offset + 2] = a.z() + (b.z() - a.z()) * alpha;
                    return;
                }
            }
        }
    }

    public record DisplayTrackSpec(
        MinionPoseSpec.Vec3 scalePulse,
        float bobY,
        float spinYaw,
        float tiltX
    ) {
        public static final DisplayTrackSpec DEFAULT = new DisplayTrackSpec(
            new MinionPoseSpec.Vec3(0.10f, -0.06f, 0.10f),
            0.12f,
            20.0f,
            8.0f
        );

        public DisplayTrackSpec {
            if (scalePulse == null) scalePulse = MinionPoseSpec.Vec3.ZERO;
        }
    }

    /**
     * Precomputed flat frame lookup table (18 floats/frame for 6 ArmorStand joints + 6 floats/frame for ItemDisplay).
     */
    public static final class CompiledAnimation {
        public static final int JOINT_STRIDE = 18;
        public static final int DISPLAY_STRIDE = 6;
        public static final CompiledAnimation NONE = new CompiledAnimation(0, 1, new float[0], new float[0], 0, 0, 0, 0, 0);

        private final int durationTicks;
        private final int frameStepTicks;
        private final float[] jointFrames;
        private final float[] displayFrames;
        private final int jointMask;
        private final int playerSwingMainStep;
        private final int playerSwingOffStep;
        private final int playerCrouchStartStep;
        private final int playerCrouchEndStep;

        CompiledAnimation(
            int durationTicks,
            int frameStepTicks,
            float[] jointFrames,
            float[] displayFrames,
            int jointMask,
            int playerSwingMainStep,
            int playerSwingOffStep,
            int playerCrouchStartStep,
            int playerCrouchEndStep
        ) {
            this.durationTicks = durationTicks;
            this.frameStepTicks = Math.max(1, frameStepTicks);
            this.jointFrames = jointFrames;
            this.displayFrames = displayFrames;
            this.jointMask = jointMask;
            this.playerSwingMainStep = playerSwingMainStep;
            this.playerSwingOffStep = playerSwingOffStep;
            this.playerCrouchStartStep = playerCrouchStartStep;
            this.playerCrouchEndStep = playerCrouchEndStep;
        }

        public boolean isNone() {
            return durationTicks <= 0;
        }

        public int durationTicks() {
            return durationTicks;
        }

        public int frameStepTicks() {
            return frameStepTicks;
        }

        /** Bitmask of joints with a non-null track: head, body, leftArm, rightArm, leftLeg, rightLeg. */
        public int jointMask() {
            return jointMask;
        }

        public boolean isActiveFrameTick(int tickStep) {
            return tickStep >= 1 && tickStep <= durationTicks && ((tickStep - 1) % frameStepTicks == 0);
        }

        public int frameIndexForTick(int tickStep) {
            int maxIdx = Math.max(0, (jointFrames.length / JOINT_STRIDE) - 1);
            int idx = Math.max(0, (tickStep - 1) / frameStepTicks);
            return Math.min(maxIdx, idx);
        }

        public float[] jointFrames() {
            return jointFrames;
        }

        public float[] displayFrames() {
            return displayFrames;
        }

        public int playerSwingMainStep() {
            return playerSwingMainStep;
        }

        public int playerSwingOffStep() {
            return playerSwingOffStep;
        }

        public boolean isPlayerCrouchingAt(int tickStep) {
            return playerCrouchStartStep > 0 && tickStep >= playerCrouchStartStep && tickStep <= playerCrouchEndStep;
        }
    }

    public static final MinionAnimationSpec NONE = new MinionAnimationSpec(0, 1, null, null, null, null, null, null, null, 0, 0, 0, 0);

    public static final MinionAnimationSpec DEFAULT_SWING = new MinionAnimationSpec(
        16, 2,
        TrackSpec.wave(10f, 0f, 0f),
        TrackSpec.wave(9f, 0f, 0f),
        TrackSpec.wave(18f, 0f, 0f),
        TrackSpec.wave(-92f, 0f, 0f),
        null, null,
        DisplayTrackSpec.DEFAULT,
        1, 0, 0, 0
    );

    public static final MinionAnimationSpec DEFAULT_CHOP = new MinionAnimationSpec(
        16, 2,
        TrackSpec.wave(8f, 0f, 0f),
        new TrackSpec(TrackMode.WAVE, 10f, 12f, 0f, 1.0f, 0.0f, List.of()),
        TrackSpec.wave(-25f, -12f, 0f),
        TrackSpec.wave(-95f, 28f, 14f),
        null, null,
        new DisplayTrackSpec(new MinionPoseSpec.Vec3(0.14f, -0.08f, 0.14f), 0.10f, 30.0f, 16.0f),
        1, 0, 0, 0
    );

    public static final MinionAnimationSpec DEFAULT_CAST = new MinionAnimationSpec(
        16, 2,
        null,
        TrackSpec.doubleWave(-6f, 0f, 0f),
        null,
        new TrackSpec(TrackMode.KEYFRAME, 0f, 0f, 0f, 1.0f, 0.0f, List.of(
            new Keyframe(0.0f, 0f, 0f, 0f),
            new Keyframe(0.375f, -115f, 0f, 0f),
            new Keyframe(0.65f, -35f, 0f, 0f),
            new Keyframe(1.0f, -45f, 0f, 0f)
        )),
        null, null,
        new DisplayTrackSpec(new MinionPoseSpec.Vec3(0.06f, 0.12f, 0.06f), 0.18f, 12.0f, -14.0f),
        1, 0, 0, 0
    );

    public static final MinionAnimationSpec DEFAULT_HARVEST = new MinionAnimationSpec(
        16, 2,
        TrackSpec.wave(18f, 0f, 0f),
        TrackSpec.wave(16f, 0f, 0f),
        TrackSpec.wave(-65f, 14f, 0f),
        TrackSpec.wave(-75f, -14f, 0f),
        null, null,
        new DisplayTrackSpec(new MinionPoseSpec.Vec3(0.10f, -0.10f, 0.10f), -0.08f, 15.0f, 14.0f),
        1, 8, 3, 6
    );

    public static final MinionAnimationSpec DEFAULT_FEED = new MinionAnimationSpec(
        16, 2,
        TrackSpec.wave(-6f, 10f, 0f),
        null,
        TrackSpec.wave(-65f, 18f, 8f),
        TrackSpec.wave(-65f, -18f, -8f),
        null, null,
        new DisplayTrackSpec(new MinionPoseSpec.Vec3(0.12f, 0.12f, 0.12f), 0.16f, 0.0f, -8.0f),
        1, 6, 0, 0
    );

    public static final MinionAnimationSpec DEFAULT_INSPECT = new MinionAnimationSpec(
        16, 2,
        TrackSpec.doubleWave(12f, 14f, 0f),
        null,
        null,
        TrackSpec.wave(-42f, 0f, 0f),
        null, null,
        new DisplayTrackSpec(new MinionPoseSpec.Vec3(0.08f, 0.08f, 0.08f), 0.14f, 36.0f, 5.0f),
        1, 0, 0, 0
    );

    public static final MinionAnimationSpec DEFAULT_MECH_PULSE = new MinionAnimationSpec(
        12, 2,
        TrackSpec.wave(6f, 0f, 0f),
        null,
        TrackSpec.wave(-20f, 0f, -10f),
        TrackSpec.wave(-20f, 0f, 10f),
        null, null,
        new DisplayTrackSpec(new MinionPoseSpec.Vec3(0.16f, -0.08f, 0.16f), 0.18f, 45.0f, 10.0f),
        1, 0, 0, 0
    );

    public CompiledAnimation compile(int defaultFrameStepTicks) {
        if (durationTicks <= 0) {
            return CompiledAnimation.NONE;
        }
        int step = frameStepTicks > 0 ? frameStepTicks : Math.max(1, defaultFrameStepTicks);
        int frameCount = (durationTicks + step - 1) / step;
        float[] joints = new float[frameCount * CompiledAnimation.JOINT_STRIDE];
        float[] disp = new float[frameCount * CompiledAnimation.DISPLAY_STRIDE];
        DisplayTrackSpec dSpec = display != null ? display : DisplayTrackSpec.DEFAULT;

        for (int f = 0; f < frameCount; f++) {
            int tickStep = Math.min(durationTicks, f * step + 1);
            float t = (float) tickStep / (float) durationTicks;
            int base = f * CompiledAnimation.JOINT_STRIDE;
            if (head != null) head.evaluate(t, joints, base);
            if (body != null) body.evaluate(t, joints, base + 3);
            if (leftArm != null) leftArm.evaluate(t, joints, base + 6);
            if (rightArm != null) rightArm.evaluate(t, joints, base + 9);
            if (leftLeg != null) leftLeg.evaluate(t, joints, base + 12);
            if (rightLeg != null) rightLeg.evaluate(t, joints, base + 15);

            float wave = (float) FastTrig.sin(t * Math.PI);
            int dBase = f * CompiledAnimation.DISPLAY_STRIDE;
            disp[dBase] = dSpec.scalePulse().x() * wave;
            disp[dBase + 1] = dSpec.scalePulse().y() * wave;
            disp[dBase + 2] = dSpec.scalePulse().z() * wave;
            disp[dBase + 3] = dSpec.bobY() * wave;
            disp[dBase + 4] = dSpec.spinYaw() * wave;
            disp[dBase + 5] = dSpec.tiltX() * wave;
        }
        int jointMask = 0;
        if (head != null) jointMask |= 1;
        if (body != null) jointMask |= 1 << 1;
        if (leftArm != null) jointMask |= 1 << 2;
        if (rightArm != null) jointMask |= 1 << 3;
        if (leftLeg != null) jointMask |= 1 << 4;
        if (rightLeg != null) jointMask |= 1 << 5;
        return new CompiledAnimation(
            durationTicks, step, joints, disp, jointMask,
            playerSwingMainStep, playerSwingOffStep, playerCrouchStartStep, playerCrouchEndStep
        );
    }

    public static String defaultIdForStrategy(@Nullable String strategy) {
        if (strategy == null) return "swing";
        return switch (strategy.trim().toLowerCase(Locale.ROOT)) {
            case "lumberjack" -> "chop";
            case "fisher" -> "cast";
            case "farmer" -> "harvest";
            case "feeder", "healer" -> "feed";
            case "seller", "collector" -> "inspect";
            default -> "swing";
        };
    }

    public static MinionAnimationSpec parse(@Nullable ConfigSection sec) {
        if (sec == null || sec.isEmpty()) {
            return DEFAULT_SWING;
        }
        int duration = Math.max(0, Math.min(80, sec.getInt("duration-ticks", 16)));
        int step = Math.max(0, Math.min(20, sec.getInt("frame-step-ticks", 2)));
        ConfigSection tracks = sec.has("tracks") ? sec.section("tracks") : sec;
        TrackSpec head = parseTrack(tracks.section("head"));
        TrackSpec body = parseTrack(tracks.section("body"));
        TrackSpec leftArm = parseTrack(tracks.section("left-arm"));
        TrackSpec rightArm = parseTrack(tracks.section("right-arm"));
        TrackSpec leftLeg = parseTrack(tracks.section("left-leg"));
        TrackSpec rightLeg = parseTrack(tracks.section("right-leg"));

        DisplayTrackSpec display = null;
        if (sec.has("display")) {
            ConfigSection ds = sec.section("display");
            MinionPoseSpec.Vec3 pulse = ds.has("scale-pulse")
                ? MinionPoseSpec.Vec3.parse(ds.getStringList("scale-pulse").size() >= 3 ? ds.getStringList("scale-pulse") : ds.getString("scale-pulse", null), MinionPoseSpec.Vec3.ZERO)
                : MinionPoseSpec.Vec3.ZERO;
            display = new DisplayTrackSpec(
                pulse,
                (float) ds.getDouble("bob-y", 0.12),
                (float) ds.getDouble("spin-yaw", 20.0),
                (float) ds.getDouble("tilt-x", 8.0)
            );
        }

        int swingMain = sec.getInt("player-swing-main-step", 1);
        int swingOff = sec.getInt("player-swing-off-step", 0);
        int crouchStart = sec.getInt("player-crouch-start-step", 0);
        int crouchEnd = sec.getInt("player-crouch-end-step", 0);
        return new MinionAnimationSpec(
            duration, step, head, body, leftArm, rightArm, leftLeg, rightLeg,
            display, swingMain, swingOff, crouchStart, crouchEnd
        );
    }

    private static @Nullable TrackSpec parseTrack(@Nullable ConfigSection sec) {
        if (sec == null || sec.isEmpty()) {
            return null;
        }
        String modeRaw = sec.getString("mode", "WAVE").trim().toUpperCase(Locale.ROOT).replace('-', '_');
        TrackMode mode;
        try {
            mode = TrackMode.valueOf(modeRaw);
        } catch (IllegalArgumentException ignored) {
            mode = TrackMode.WAVE;
        }
        float x = (float) sec.getDouble("x", 0.0);
        float y = (float) sec.getDouble("y", 0.0);
        float z = (float) sec.getDouble("z", 0.0);
        float freq = (float) sec.getDouble("freq", 1.0);
        float phase = (float) sec.getDouble("phase", 0.0);
        List<Keyframe> keyframes = new ArrayList<>();
        for (ConfigSection kfSec : sec.getSectionList("keyframes")) {
            float t = (float) kfSec.getDouble("t", 0.0);
            float kx = (float) kfSec.getDouble("x", 0.0);
            float ky = (float) kfSec.getDouble("y", 0.0);
            float kz = (float) kfSec.getDouble("z", 0.0);
            keyframes.add(new Keyframe(Math.max(0f, Math.min(1f, t)), kx, ky, kz));
        }
        return new TrackSpec(mode, x, y, z, freq, phase, keyframes);
    }
}
