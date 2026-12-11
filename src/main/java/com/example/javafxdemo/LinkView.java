package com.example.javafxdemo;

import javafx.animation.*;
import javafx.application.ConditionalFeature;
import javafx.application.Platform;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.geometry.Point3D;
import javafx.scene.*;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.Image;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.PhongMaterial;
import javafx.scene.shape.Box;
import javafx.scene.shape.Cylinder;
import javafx.scene.shape.Shape3D;
import javafx.scene.shape.Sphere;
import javafx.scene.transform.Rotate;
import javafx.util.Duration;

import java.util.Random;

/**
 * Step 5's view from the beacon to the lunar lander: it mirrors the link state the labels already show and adds no
 * text of its own, so agents that read the screen see the same texts as before. Each request sends a packet along the
 * beam and its answer returns. Without 3D support (headless Monocle) the same scene is drawn flat on a canvas.
 */
public class LinkView extends Region {
    public enum State {LOCKED, OFFLINE, UP, RATE_LIMITED, BLACKOUT, UNKNOWN, SYNCED, DRIFTED, LAUNCHED}

    public enum Answer {OK, ERROR, LOST}

    private static final double FIELD_OF_VIEW = 40;
    private static final Point3D BEACON_TIP = new Point3D(-62, 34, 140);
    private static final Point3D MOON = new Point3D(70, 30, 620);
    private static final double MOON_RADIUS = 125;
    private static final double ORBIT_RADIUS = 185;
    private static final double VISIBLE_ANGLE = 152;
    private static final double BEHIND_MOON_ANGLE = -90;
    private static final Point3D DRIFT = new Point3D(-90, -70, 80);
    private static final double PACKET_SECONDS = 0.6;
    private static final double LAUNCH_SECONDS = 3;
    private static final int PROBE_TRAIL = 12;
    private static final Color CYAN = Color.web("#4dd0e1");
    private static final Color GREEN = Color.web("#5be38a");
    private static final Color AMBER = Color.web("#ffb74d");
    private static final Color RED = Color.web("#ef5350");
    private static final Color DIM = Color.web("#5c6784");

    private final Canvas stars = new Canvas();
    private final boolean threeD = Platform.isSupported(ConditionalFeature.SCENE3D);
    private final DoubleProperty landerAngle = new SimpleDoubleProperty(VISIBLE_ANGLE);
    private final DoubleProperty drift = new SimpleDoubleProperty();
    private State state = State.LOCKED;
    private Timeline motion;
    private double now;
    private double sentAt = -1;
    private double answeredAt = -1;
    private Answer answer;
    private double launchedAt = -1;

    // 3D nodes, only when 3D is supported
    private SubScene subScene;
    private Group lander;
    private Cylinder beam;
    private Sphere packet;
    private Sphere[] probeTrail;
    private PointLight landerTint;
    private Sphere landerLight;
    private Sphere beaconLight;

    public LinkView() {
        getStyleClass().add("link-view");
        getChildren().add(stars);
        if (threeD) {
            build3D();
        }
        new AnimationTimer() {
            @Override
            public void handle(long nanos) {
                now = nanos / 1e9;
                render();
            }
        }.start();
    }

    /**
     * Shows a link state. Callers set it together with the text that says the same.
     */
    public void show(State newState) {
        state = newState;
        double angle = newState == State.BLACKOUT ? BEHIND_MOON_ANGLE : VISIBLE_ANGLE;
        if (motion != null) {
            motion.stop();
        }
        motion = new Timeline(new KeyFrame(Duration.seconds(1.6),
                new KeyValue(landerAngle, angle, Interpolator.EASE_BOTH),
                new KeyValue(drift, newState == State.DRIFTED ? 1 : 0, Interpolator.EASE_BOTH)));
        motion.play();
        if (newState == State.LAUNCHED) {
            launchedAt = now;
        }
    }

    /**
     * A request leaves the beacon.
     */
    public void send() {
        sentAt = now;
        answeredAt = -1;
    }

    /**
     * Its answer travels back, or gets lost on the way.
     */
    public void answer(Answer result) {
        answer = result;
        answeredAt = Math.max(now, sentAt + PACKET_SECONDS);
    }

    @Override
    protected void layoutChildren() {
        double width = getWidth();
        double height = getHeight();
        stars.setWidth(width);
        stars.setHeight(height);
        if (subScene != null) {
            subScene.setWidth(width);
            subScene.setHeight(height);
        }
    }

    private Point3D landerPosition() {
        double angle = Math.toRadians(landerAngle.get());
        return MOON.add(ORBIT_RADIUS * Math.cos(angle), -55, -ORBIT_RADIUS * Math.sin(angle))
                .add(DRIFT.multiply(drift.get()));
    }

    private Color beamColor() {
        return switch (state) {
            case UP -> CYAN;
            case SYNCED, LAUNCHED -> GREEN;
            case RATE_LIMITED, UNKNOWN -> AMBER;
            case DRIFTED -> RED;
            default -> Color.TRANSPARENT;
        };
    }

    private double beamStrength() {
        return switch (state) {
            case UP, SYNCED, LAUNCHED -> 0.75 + 0.25 * Math.sin(now * 3);
            case UNKNOWN -> 0.25 + 0.55 * (0.5 + 0.5 * Math.sin(now * 4));
            case RATE_LIMITED -> Math.sin(now * 5) > 0 ? 0.7 : 0.1;
            case DRIFTED -> Math.random() > 0.4 ? 0.8 : 0.05;
            default -> 0;
        };
    }

    /**
     * The lander's state color, as a halo in the flat view and as a tinting light in 3D.
     */
    private Color haloColor() {
        return switch (state) {
            case LOCKED, BLACKOUT -> Color.TRANSPARENT;
            case OFFLINE -> DIM;
            default -> beamColor();
        };
    }

    /**
     * Where the packet is (0 at the beacon, 1 at the lander) and its color, or null when none travels.
     */
    private Object[] packetState() {
        if (answeredAt >= 0 && now >= answeredAt) {
            double progress = 1 - (now - answeredAt) / PACKET_SECONDS;
            if (progress < 0 || (answer == Answer.LOST && progress < 0.4)) {
                return null;
            }
            Color color = answer == Answer.OK ? GREEN : answer == Answer.ERROR ? RED : DIM;
            return new Object[]{progress, color};
        }
        if (sentAt >= 0 && now - sentAt <= PACKET_SECONDS) {
            return new Object[]{(now - sentAt) / PACKET_SECONDS, Color.WHITE};
        }
        return null;
    }

    /**
     * The launched beacon, or one of the glowing dots trailing it (trail 0 is the beacon itself); null before the
     * launch, before the dot left, or once it is gone.
     */
    private Point3D probePosition(int trail) {
        double t = (now - launchedAt - trail * 0.05) / LAUNCH_SECONDS;
        if (launchedAt < 0 || t < 0 || t > 1) {
            return null;
        }
        // climbs from the beacon past the lander into deep space
        return BEACON_TIP.add(150 * t, -40 * t - 260 * t * t, 900 * t * t);
    }

    private void render() {
        drawStars();
        if (threeD) {
            update3D();
        } else {
            drawFlat();
        }
    }

    private void drawStars() {
        GraphicsContext g = stars.getGraphicsContext2D();
        double width = stars.getWidth();
        double height = stars.getHeight();
        g.setFill(Color.web("#03050c"));
        g.fillRect(0, 0, width, height);
        Random random = new Random(7);
        for (int i = 0; i < 140; i++) {
            double x = random.nextDouble() * width;
            double y = random.nextDouble() * height;
            double twinkle = 0.55 + 0.45 * Math.sin(now * (0.5 + random.nextDouble() * 2) + i);
            g.setFill(Color.gray(1, twinkle * (0.3 + 0.7 * random.nextDouble())));
            double size = random.nextDouble() < 0.1 ? 2 : 1;
            g.fillRect(x, y, size, size);
        }
    }

    // 3D

    private void build3D() {
        beam = new Cylinder(1.1, 1);
        packet = new Sphere(3.2);
        probeTrail = new Sphere[PROBE_TRAIL];
        landerTint = new PointLight(Color.BLACK);
        landerLight = new Sphere(3.5);
        beaconLight = new Sphere(3.5);
        Group world = new Group();

        Sphere moon = new Sphere(MOON_RADIUS, 96);
        PhongMaterial moonMaterial = new PhongMaterial(Color.web("#b8bcc6"));
        moonMaterial.setDiffuseMap(moonTexture());
        moonMaterial.setSpecularColor(Color.BLACK);
        moon.setMaterial(moonMaterial);
        place(moon, MOON);
        moon.setRotationAxis(Rotate.Y_AXIS);
        moon.setRotate(200);

        Box body = new Box(16, 12, 16);
        body.setMaterial(new PhongMaterial(Color.web("#d4a93a")));
        Box module = new Box(10, 7, 10);
        module.setMaterial(new PhongMaterial(Color.web("#c9ced8")));
        module.setTranslateY(-9);
        lander = new Group(body, module, landerLight);
        for (int i = 0; i < 4; i++) {
            Cylinder leg = new Cylinder(0.9, 15);
            leg.setMaterial(new PhongMaterial(Color.web("#9aa3b5")));
            leg.setTranslateX((i % 2 == 0 ? -1 : 1) * 10);
            leg.setTranslateZ((i < 2 ? -1 : 1) * 10);
            leg.setTranslateY(8);
            lander.getChildren().add(leg);
        }
        landerLight.setTranslateY(-15);
        lander.getTransforms().add(new Rotate(-25, Rotate.X_AXIS));
        lander.setScaleX(1.8);
        lander.setScaleY(1.8);
        lander.setScaleZ(1.8);

        // the beacon: a mast with a dish that faces the lander
        Cylinder mast = new Cylinder(1.6, 50);
        mast.setMaterial(new PhongMaterial(Color.web("#8a96b3")));
        place(mast, BEACON_TIP.add(0, 30, 0));
        Cylinder dish = new Cylinder(9, 1.2, 48);
        dish.setMaterial(new PhongMaterial(Color.web("#dfe5f1")));
        place(dish, BEACON_TIP.add(0, 6, 0));
        Point3D facing = landerPosition().subtract(BEACON_TIP);
        dish.setRotationAxis(Rotate.Y_AXIS.crossProduct(facing));
        dish.setRotate(Rotate.Y_AXIS.angle(facing));
        place(beaconLight, BEACON_TIP);

        world.getChildren().addAll(moon, lander, mast, dish, beaconLight, beam, packet);
        for (int i = 0; i < PROBE_TRAIL; i++) {
            probeTrail[i] = new Sphere(4.5 * (1 - i / (double) PROBE_TRAIL));
            world.getChildren().add(probeTrail[i]);
        }

        // the sun lights the moon from the upper left; glowing parts get full ambient light only
        PointLight sun = new PointLight(Color.web("#fff6e8"));
        sun.setTranslateX(-2000);
        sun.setTranslateY(-900);
        sun.setTranslateZ(-200);
        AmbientLight fill = new AmbientLight(Color.web("#1d2233"));
        AmbientLight beaconFill = new AmbientLight(Color.web("#59647f"));
        AmbientLight glow = new AmbientLight(Color.WHITE);
        sun.getScope().addAll(moon, lander, mast, dish);
        fill.getScope().add(moon);
        beaconFill.getScope().addAll(mast, dish, lander);
        // the state color tints the lander from the camera's side
        landerTint.getScope().add(lander);
        glow.getScope().addAll(beam, packet, landerLight, beaconLight);
        glow.getScope().addAll(probeTrail);
        world.getChildren().addAll(sun, fill, beaconFill, landerTint, glow);

        PerspectiveCamera camera = new PerspectiveCamera(true);
        camera.setFieldOfView(FIELD_OF_VIEW);
        camera.setNearClip(1);
        camera.setFarClip(5000);
        subScene = new SubScene(world, 10, 10, true, SceneAntialiasing.BALANCED);
        subScene.setFill(Color.TRANSPARENT);
        subScene.setCamera(camera);
        getChildren().add(subScene);
    }

    private static Image moonTexture() {
        Canvas canvas = new Canvas(512, 256);
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(Color.web("#c3c6cc"));
        g.fillRect(0, 0, 512, 256);
        Random random = new Random(42);
        for (int i = 0; i < 260; i++) {
            double size = 3 + Math.pow(random.nextDouble(), 3) * 46;
            double x = random.nextDouble() * 512;
            double y = 10 + random.nextDouble() * 236;
            double shade = 0.45 + random.nextDouble() * 0.3;
            g.setFill(Color.gray(shade, 0.55));
            g.fillOval(x, y, size, size * 0.8);
        }
        return canvas.snapshot(null, null);
    }

    private static void place(Shape3D shape, Point3D position) {
        shape.setTranslateX(position.getX());
        shape.setTranslateY(position.getY());
        shape.setTranslateZ(position.getZ());
    }

    /**
     * Colors a glowing part; its material is reused, since this runs every frame.
     */
    private static void glow(Shape3D shape, Color color, double opacity) {
        if (!(shape.getMaterial() instanceof PhongMaterial)) {
            PhongMaterial material = new PhongMaterial();
            material.setSpecularColor(Color.BLACK);
            shape.setMaterial(material);
        }
        ((PhongMaterial) shape.getMaterial()).setDiffuseColor(withOpacity(color, opacity * color.getOpacity()));
    }

    private static Color withOpacity(Color color, double opacity) {
        return Color.color(color.getRed(), color.getGreen(), color.getBlue(), Math.max(0, Math.min(1, opacity)));
    }

    private void update3D() {
        Point3D landerAt = landerPosition();
        lander.setTranslateX(landerAt.getX());
        lander.setTranslateY(landerAt.getY());
        lander.setTranslateZ(landerAt.getZ());
        lander.setRotationAxis(Rotate.Y_AXIS);
        lander.setRotate(now * 12 + drift.get() * 200);
        Color tint = haloColor();
        landerTint.setColor(Color.BLACK.interpolate(tint, tint.getOpacity()));
        landerTint.setTranslateX(landerAt.getX() - 20);
        landerTint.setTranslateY(landerAt.getY() - 10);
        landerTint.setTranslateZ(landerAt.getZ() - 60);
        boolean blink = (now % 1.2) < 0.25;
        glow(landerLight, state == State.LOCKED ? DIM : RED, blink ? 1 : 0.15);
        glow(beaconLight, state == State.LAUNCHED ? GREEN : CYAN, blink ? 0.3 : 1);

        Point3D direction = landerAt.subtract(BEACON_TIP);
        double strength = beamStrength();
        beam.setVisible(strength > 0);
        if (strength > 0) {
            Point3D middle = BEACON_TIP.midpoint(landerAt);
            beam.setHeight(direction.magnitude());
            beam.setTranslateX(middle.getX());
            beam.setTranslateY(middle.getY());
            beam.setTranslateZ(middle.getZ());
            Point3D axis = Rotate.Y_AXIS.crossProduct(direction);
            beam.setRotationAxis(axis);
            beam.setRotate(Rotate.Y_AXIS.angle(direction));
            beam.setRadius(state == State.SYNCED || state == State.LAUNCHED ? 1.6 : 1.1);
            glow(beam, beamColor(), strength);
        }

        Object[] packetState = packetState();
        packet.setVisible(packetState != null);
        if (packetState != null) {
            place(packet, BEACON_TIP.add(direction.multiply((double) packetState[0])));
            glow(packet, (Color) packetState[1], 1);
        }

        for (int i = 0; i < PROBE_TRAIL; i++) {
            Point3D probeAt = probePosition(i);
            probeTrail[i].setVisible(probeAt != null);
            if (probeAt != null) {
                place(probeTrail[i], probeAt);
                glow(probeTrail[i], i == 0 ? Color.WHITE : GREEN, 1 - i / (double) PROBE_TRAIL);
            }
        }
    }

    // Flat fallback: the same scene projected onto the star canvas

    private double[] project(Point3D point) {
        double focal = (stars.getHeight() / 2) / Math.tan(Math.toRadians(FIELD_OF_VIEW / 2));
        double scale = focal / point.getZ();
        return new double[]{stars.getWidth() / 2 + point.getX() * scale,
                stars.getHeight() / 2 + point.getY() * scale, scale};
    }

    private void drawFlat() {
        GraphicsContext g = stars.getGraphicsContext2D();
        Point3D landerAt = landerPosition();
        double[] moon = project(MOON);
        double[] landerXY = project(landerAt);
        double[] beacon = project(BEACON_TIP);
        boolean behindMoon = landerAt.getZ() > MOON.getZ();
        if (behindMoon) {
            drawFlatLander(g, landerXY);
        }
        double radius = MOON_RADIUS * moon[2];
        g.setFill(Color.web("#b8bcc6"));
        g.fillOval(moon[0] - radius, moon[1] - radius, radius * 2, radius * 2);
        if (!behindMoon) {
            drawFlatLander(g, landerXY);
        }
        double strength = beamStrength();
        if (strength > 0) {
            Color color = beamColor();
            g.setStroke(withOpacity(color, strength));
            g.setLineWidth(state == State.SYNCED || state == State.LAUNCHED ? 3 : 2);
            g.strokeLine(beacon[0], beacon[1], landerXY[0], landerXY[1]);
        }
        g.setFill(Color.web("#aeb7c9"));
        g.fillOval(beacon[0] - 10, beacon[1] - 6, 20, 12);
        Object[] packetState = packetState();
        if (packetState != null) {
            double progress = (double) packetState[0];
            g.setFill((Color) packetState[1]);
            g.fillOval(beacon[0] + (landerXY[0] - beacon[0]) * progress - 4,
                    beacon[1] + (landerXY[1] - beacon[1]) * progress - 4, 8, 8);
        }
        for (int i = PROBE_TRAIL - 1; i >= 0; i--) {
            Point3D probeAt = probePosition(i);
            if (probeAt != null) {
                double[] probeXY = project(probeAt);
                double size = 8 * (1 - i / (double) PROBE_TRAIL);
                g.setFill(withOpacity(i == 0 ? Color.WHITE : GREEN, 1 - i / (double) PROBE_TRAIL));
                g.fillOval(probeXY[0] - size / 2, probeXY[1] - size / 2, size, size);
            }
        }
    }

    private void drawFlatLander(GraphicsContext g, double[] at) {
        Color halo = haloColor();
        g.setFill(withOpacity(halo, 0.25 * halo.getOpacity()));
        g.fillOval(at[0] - 14, at[1] - 14, 28, 28);
        g.setFill(Color.web("#d4a93a"));
        g.fillRect(at[0] - 5, at[1] - 4, 10, 8);
    }
}
