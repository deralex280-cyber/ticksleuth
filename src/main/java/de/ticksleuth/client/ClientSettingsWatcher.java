package de.ticksleuth.client;

import de.ticksleuth.environment.SettingsChanges;
import de.ticksleuth.i18n.Txt;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.ParticleStatus;

import java.util.Locale;

/**
 * Phase 9b: Beobachtet leistungsrelevante Grafikeinstellungen (Render-Thread, 1×/s aus {@link ClientFrameMonitor}) und
 * meldet Änderungen an {@link SettingsChanges}. Liest nur Optionswerte, ändert nichts. Shader (Iris) alle 5 s, weil die
 * Abfrage über Reflection läuft.
 */
final class ClientSettingsWatcher {

    private static boolean known;
    private static int render;
    private static int simulation;
    private static GraphicsStatus graphics;
    private static ParticleStatus particles;
    private static double entityDistance;
    private static String shader;
    private static int shaderCountdown;
    /** Iris/Oculus geladen? (einmal ermittelt – ohne Iris keine Reflection-Versuche alle 5 s) */
    private static Boolean irisPresent;

    private ClientSettingsWatcher() {
    }

    /** Welt verlassen/gewechselt: Die nächste Beobachtung ist wieder nur der Ausgangswert. */
    static void reset() {
        known = false;
        shader = null;
        shaderCountdown = 0;
    }

    static void poll(Minecraft mc) {
        Options o = mc.options;
        int r = o.renderDistance().get();
        int s = o.simulationDistance().get();
        GraphicsStatus g = o.graphicsMode().get();
        ParticleStatus p = o.particles().get();
        double e = o.entityDistanceScaling().get();
        if (known) {
            if (r != render) {
                SettingsChanges.record(SettingsChanges.Side.CLIENT, "renderDistance", Txt.of("ticksleuth.mc.render_distance"),
                        SettingsChanges.chunks(render), SettingsChanges.chunks(r),
                        r > render, SettingsChanges.areaFactor(render, r));
            }
            if (s != simulation) {
                SettingsChanges.record(SettingsChanges.Side.CLIENT, "simulationDistance", Txt.of("ticksleuth.mc.simulation_distance"),
                        SettingsChanges.chunks(simulation), SettingsChanges.chunks(s), s > simulation, SettingsChanges.areaFactor(simulation, s));
            }
            if (g != graphics) {
                // FAST < FANCY < FABULOUS
                SettingsChanges.record(SettingsChanges.Side.CLIENT, "graphicsMode", Txt.of("ticksleuth.mc.graphics"), graphicsName(graphics), graphicsName(g),
                        g.getId() > graphics.getId(), 0);
            }
            if (p != particles) {
                // ALL(0) zeigt am meisten, MINIMAL(2) am wenigsten
                SettingsChanges.record(SettingsChanges.Side.CLIENT, "particles", Txt.of("ticksleuth.mc.particles"), particleName(particles), particleName(p),
                        p.getId() < particles.getId(), 0);
            }
            if (Math.abs(e - entityDistance) > 0.001) {
                SettingsChanges.record(SettingsChanges.Side.CLIENT, "entityDistance", Txt.of("ticksleuth.mc.entity_distance"), percent(entityDistance), percent(e),
                        e > entityDistance, 0);
            }
        }
        render = r;
        simulation = s;
        graphics = g;
        particles = p;
        entityDistance = e;

        if (irisPresent == null) {
            irisPresent = net.neoforged.fml.ModList.get().isLoaded("iris") || net.neoforged.fml.ModList.get().isLoaded("oculus");
        }
        if (irisPresent && --shaderCountdown <= 0) {
            shaderCountdown = 5;
            String now = RenderStats.shaderPack();
            String norm = now == null ? "" : now;
            if (known && shader != null && !norm.equals(shader)) {
                SettingsChanges.record(SettingsChanges.Side.CLIENT, "shader", Txt.of("ticksleuth.settings.shader_pack"),
                        shader.isEmpty() ? Txt.of("ticksleuth.settings.off") : Txt.literal(shader),
                        norm.isEmpty() ? Txt.of("ticksleuth.settings.off") : Txt.literal(norm), shader.isEmpty() && !norm.isEmpty(), 0);
            }
            shader = norm;
        }
        known = true;
    }

    private static Txt graphicsName(GraphicsStatus g) {
        return Txt.of(switch (g) {
            case FAST -> "ticksleuth.mc.graphics.fast";
            case FANCY -> "ticksleuth.mc.graphics.fancy";
            case FABULOUS -> "ticksleuth.mc.graphics.fabulous";
        });
    }

    private static Txt particleName(ParticleStatus p) {
        return Txt.of(switch (p) {
            case ALL -> "ticksleuth.mc.particles.all";
            case DECREASED -> "ticksleuth.mc.particles.decreased";
            case MINIMAL -> "ticksleuth.mc.particles.minimal";
        });
    }

    private static Txt percent(double v) {
        return Txt.of("ticksleuth.fmt.percent", Math.round(v * 100));
    }
}
