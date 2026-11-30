package de.ticksleuth.monitor;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.i18n.L;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.core.Profiling;
import de.ticksleuth.instrument.Instrumentation;
import de.ticksleuth.instrument.ProfileData;
import de.ticksleuth.sampler.SamplerSession;
import de.ticksleuth.sampler.StackSampler;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.neoforged.fml.loading.FMLPaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Selbsttest des Messaufwands: abwechselnde Runden ohne und mit Analyse (A-B-A-B-…-A), Vergleich jeder
 * Mess-Runde mit dem Mittel der beiden benachbarten Ruhe-Runden (gleicht schwankende Grundlast aus),
 * 20-%-getrimmtes Mittel der Runden und 95-%-Bereich per Bootstrap (robust gegen einzelne Runden mit stark schwankender
 * Grundlast). Ein Ergebnis gilt erst als
 * belastbar, wenn der Vertrauensbereich eng genug ist bzw. eindeutig unter/über 2 % liegt (Ziel für 1.0: unter 2 % MSPT).
 * <p>
 * Läuft komplett auf dem Server-Thread (ein Aufruf pro Tick, ohne Allokation außer beim
 * Rundenwechsel). Vorlauf: Die Analyse läuft zunächst einige Sekunden, damit JFR sein Intervall
 * wie in einer echten Lag-Analyse einstellt (wird gemerkt, siehe {@link StackSampler}).
 */
public final class SelfTest {

    /** Was gemessen wird. */
    public enum Mode {
        FULL("full", "voll"),
        INSTRUMENTATION("instrumentation", "instrumentierung"),
        SAMPLER("sampler", "sampler");

        /** Befehlswort und Teil des Dateinamens (englisch). */
        public final String id;
        /** Befehlswort/Dateiname bis Version 0.1 (deutsch) – nur zum Lesen alter Ergebnisse. */
        public final String legacyId;

        Mode(String id, String legacyId) {
            this.id = id;
            this.legacyId = legacyId;
        }

        /** @return Name in der aktuellen Sprache ("vollständige Analyse …") */
        public String description() {
            return L.tr("ticksleuth.selftest.mode." + id + ".desc");
        }

        /** @return Kurzname in der aktuellen Sprache ("voll") */
        public String label() {
            return L.tr("ticksleuth.selftest.mode." + id);
        }

        public static Mode byId(String id) {
            for (Mode m : values()) {
                if (m.id.equalsIgnoreCase(id) || m.legacyId.equalsIgnoreCase(id)) {
                    return m;
                }
            }
            return null;
        }
    }

    /**
     * Ergebnis eines Selbsttests.
     *
     * @param meanPercent Ø Mehraufwand in % der MSPT ohne Analyse
     * @param ciPercent   halbe Breite des 95-%-Vertrauensbereichs (Prozentpunkte)
     * @param lowPercent  untere Grenze des 95-%-Bereichs (0 bei Ergebnissen älterer Versionen → Mittel − ci)
     * @param highPercent obere Grenze des 95-%-Bereichs
     * @param reliable    belastbar (enger Bereich oder eindeutig unter/über 2 %)
     * @param samplerBackend Beschreibung des Samplers (englisch, technisch)
     */
    public record Result(String mode, String time, String shownTime, int seconds, int rounds, double meanPercent,
                         double sdPercent, double ciPercent, double lowPercent, double highPercent, double meanMs, double offMspt,
                         double onMspt, boolean reliable, String samplerBackend, int excludedTicks, double[] roundPercents) {

        /** Zeitpunkt in der aktuellen Sprache (aus {@code time}; {@code shownTime} ist der alte, deutsch formatierte Wert). */
        public String when() {
            try {
                java.time.LocalDateTime t = java.time.LocalDateTime.parse(time, FILE_TIME_PARSE);
                return L.dateTimeShort(t.atZone(ZoneId.systemDefault()).toInstant());
            } catch (RuntimeException e) {
                return shownTime;
            }
        }

        /** @return Modus (auch für Ergebnisse älterer Versionen mit deutscher Kennung) */
        public Mode modeEnum() {
            Mode m = Mode.byId(mode);
            return m != null ? m : Mode.FULL;
        }

        /** @return was gemessen wurde, in der aktuellen Sprache */
        public String modeDescription() {
            return modeEnum().description();
        }

        private double lo() {
            return lowPercent == 0 && highPercent == 0 ? meanPercent - ciPercent : lowPercent;
        }

        private double hi() {
            return lowPercent == 0 && highPercent == 0 ? meanPercent + ciPercent : highPercent;
        }

        /** @return Urteil in der aktuellen Sprache ("belastbar: unter 2 % …" / "noch unsicher …") */
        public String verdict() {
            if (rounds < 5 || Double.isNaN(ciPercent)) {
                return L.tr("ticksleuth.selftest.verdict.few_rounds");
            }
            if (hi() < LIMIT_PERCENT) {
                return L.tr("ticksleuth.selftest.verdict.below", LIMIT_PERCENT, lo(), hi());
            }
            if (lo() > LIMIT_PERCENT) {
                return L.tr("ticksleuth.selftest.verdict.above", LIMIT_PERCENT, lo(), hi());
            }
            if (ciPercent <= 1.0) {
                return L.tr("ticksleuth.selftest.verdict.around", meanPercent, lo(), hi());
            }
            return L.tr("ticksleuth.selftest.verdict.unsure", lo(), hi());
        }
    }

    // Runden: nur Instrumentierung 4 s (1,5 s Anlauf verworfen). Mit Stack-Sampler 8 s und 3 s Anlauf: JFR wird pro Mess-Runde
    // neu gestartet (Aufnahme anlegen, Threads, erster Datenblock nach ~1 s) – in einer echten Analyse geschieht das nur einmal
    // pro 30 s. Mit 4-s-Runden zählte dieser Anlauf zu großen Teilen mit (Phase 10: "voll" 2,3 %, Einzelteile je ~0 %).
    private static final int PHASE_TICKS_INSTR = 80;
    private static final int SKIP_TICKS_INSTR = 30;
    private static final int PHASE_TICKS_SAMPLER = 160;
    private static final int SKIP_TICKS_SAMPLER = 60;
    private static int phaseTicksLen = PHASE_TICKS_INSTR;
    private static int skipTicks = SKIP_TICKS_INSTR;
    private static final int WARMUP_TICKS = 160;    // 8 s Vorlauf: JFR stellt sein Intervall ein
    private static final double LIMIT_PERCENT = 2.0;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")
            .withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter FILE_TIME_PARSE = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private static final DateTimeFormatter SHOW_TIME = DateTimeFormatter.ofPattern("dd.MM. HH:mm").withZone(ZoneId.systemDefault());

    // Zustand (nur Server-Thread)
    private static volatile boolean running;
    private static Mode mode;
    private static CommandSourceStack source;
    private static int totalPhases;
    private static int phase;          // -1 = Vorlauf
    private static int tickInPhase;
    private static long[] phaseTicks;   // Tick-Dauern der aktuellen Runde (ns), wiederverwendet
    private static int phaseCount;
    private static double[] phaseMeans;
    private static int excluded;
    private static int seconds;
    private static SamplerSession session;
    private static String backend = "-";
    // (englische Beschreibung des Samplers, siehe Result#samplerBackend)

    private static final Map<Mode, Result> LAST = new EnumMap<>(Mode.class);

    private SelfTest() {
    }

    /** @return true, solange ein Selbsttest läuft (Lag-Erkennung startet dann keine Analysen) */
    public static boolean running() {
        return running;
    }

    /** @return letztes Ergebnis dieses Modus oder null */
    public static synchronized Result last(Mode m) {
        return LAST.get(m);
    }

    /**
     * Startet den Selbsttest (Server-Thread).
     *
     * @return Fehlermeldung oder null
     */
    public static String start(CommandSourceStack src, int durationSeconds, Mode m) {
        if (running) {
            return L.tr("ticksleuth.selftest.already_running");
        }
        if (ServerLagDetector.isActive() && !ServerLagDetector.isNormalSampleRunning()) {
            return L.tr("ticksleuth.selftest.analysis_running");
        }
        ServerLagDetector.abortNormalSampleIfRunning();
        phaseTicksLen = m == Mode.INSTRUMENTATION ? PHASE_TICKS_INSTR : PHASE_TICKS_SAMPLER;
        skipTicks = m == Mode.INSTRUMENTATION ? SKIP_TICKS_INSTR : SKIP_TICKS_SAMPLER;
        int phases = Math.max(5, durationSeconds * 20 / phaseTicksLen);
        if (phases % 2 == 0) {
            phases++; // mit einer Ruhe-Runde beginnen und enden
        }
        running = true;
        mode = m;
        source = src;
        seconds = durationSeconds;
        totalPhases = phases;
        phase = -1;
        tickInPhase = 0;
        phaseTicks = new long[phaseTicksLen];
        phaseCount = 0;
        phaseMeans = new double[phases];
        excluded = 0;
        backend = "-";
        switchOn(); // Vorlauf mit eingeschalteter Analyse
        MonitorControl.refresh(); // Modus manual: Tick-Listener für den Selbsttest anmelden
        TickSleuth.LOGGER.info("[TickSleuth] Self-test started ({}, {} rounds of {} ticks, warm-up {} ticks).", m.id, phases,
                phaseTicksLen, WARMUP_TICKS);
        return null;
    }

    /** Bricht einen laufenden Selbsttest ab (Server-Stopp). */
    public static void abort() {
        if (running) {
            switchOff();
            running = false;
            source = null;
            MonitorControl.refresh();
        }
    }

    /** Vom Tick-Monitor am Ende jedes Server-Ticks aufgerufen. */
    static void onTick(long tickNanos) {
        if (!running) {
            return;
        }
        tickInPhase++;
        if (phase < 0) {
            if (tickInPhase >= WARMUP_TICKS) {
                backend = StackSampler.backendName().get(de.ticksleuth.i18n.Lang.EN);
                switchOff();
                nextPhase();
            }
            return;
        }
        if (tickInPhase > skipTicks && phaseCount < phaseTicks.length) {
            phaseTicks[phaseCount++] = tickNanos;
        }
        if (tickInPhase >= phaseTicksLen) {
            phaseMeans[phase] = robustMean();
            if (phase + 1 >= totalPhases) {
                finish();
            } else {
                if (isOnPhase(phase + 1)) {
                    switchOn();
                } else {
                    switchOff();
                }
                nextPhase();
            }
        }
    }

    private static boolean isOnPhase(int p) {
        return p % 2 == 1;
    }

    private static void nextPhase() {
        phase++;
        tickInPhase = 0;
        phaseCount = 0;
    }

    /**
     * Getrimmtes Mittel der Tick-Dauern einer Runde: die längsten und kürzesten 10 % fallen weg. So
     * verfälschen einzelne teure Ticks (Pfadsuche-Schübe, Autosave, GC) eine Runde nicht, eine
     * gleichmäßige Mehrbelastung durch die Analyse bleibt voll sichtbar.
     */
    private static double robustMean() {
        if (phaseCount == 0) {
            return Double.NaN;
        }
        long[] copy = Arrays.copyOf(phaseTicks, phaseCount);
        Arrays.sort(copy);
        int cut = copy.length / 10;
        double sum = 0;
        int n = 0;
        for (int i = cut; i < copy.length - cut; i++) {
            sum += copy[i];
            n++;
        }
        excluded += copy.length - n;
        return n == 0 ? Double.NaN : sum / n / 1_000_000.0;
    }

    private static void switchOn() {
        if (mode != Mode.SAMPLER) {
            Instrumentation.begin(ProfileData.Kind.MANUAL);
            Profiling.active = true;
        }
        if (mode != Mode.INSTRUMENTATION) {
            session = StackSampler.start(SamplerSession.Scope.SERVER);
        }
    }

    private static void switchOff() {
        if (Profiling.active) {
            Profiling.active = false;
            Instrumentation.end();
        }
        if (session != null) {
            StackSampler.stop(session); // Auswertung im Worker (wie bei einer echten Analyse)
            session = null;
        }
    }

    private static void finish() {
        switchOff();
        running = false;
        MonitorControl.refresh();
        CommandSourceStack src = source;
        source = null;
        // Runden-Vergleich: Mess-Runde gegen das Mittel der beiden benachbarten Ruhe-Runden
        List<Double> pct = new ArrayList<>();
        double sumMs = 0;
        double sumOff = 0;
        double sumOn = 0;
        for (int p = 1; p + 1 < totalPhases; p += 2) {
            double off = (phaseMeans[p - 1] + phaseMeans[p + 1]) / 2;
            double on = phaseMeans[p];
            if (Double.isNaN(off) || Double.isNaN(on) || off <= 0) {
                continue;
            }
            pct.add((on - off) / off * 100);
            sumMs += on - off;
            sumOff += off;
            sumOn += on;
        }
        int n = pct.size();
        double plainMean = pct.stream().mapToDouble(Double::doubleValue).average().orElse(Double.NaN);
        double sd = 0;
        for (double v : pct) {
            sd += (v - plainMean) * (v - plainMean);
        }
        sd = n > 1 ? Math.sqrt(sd / (n - 1)) : Double.NaN;
        // Phase 10: robust gegen einzelne Runden mit stark schwankender Grundlast (im Modpack −12 … +24 % je Runde):
        // 20-%-getrimmtes Mittel der Runden und ein Bootstrap-95-%-Bereich (fester Startwert → reproduzierbar)
        double[] values = pct.stream().mapToDouble(Double::doubleValue).toArray();
        double mean = n >= 5 ? trimmedMean(values) : plainMean;
        double lo = Double.NaN;
        double hi = Double.NaN;
        if (n >= 5) {
            java.util.Random rnd = new java.util.Random(42);
            double[] boot = new double[2000];
            double[] sample = new double[n];
            for (int b = 0; b < boot.length; b++) {
                for (int i = 0; i < n; i++) {
                    sample[i] = values[rnd.nextInt(n)];
                }
                boot[b] = trimmedMean(sample);
            }
            Arrays.sort(boot);
            lo = boot[(int) (boot.length * 0.025)];
            hi = boot[(int) (boot.length * 0.975) - 1];
        }
        double ci = Double.isNaN(lo) ? Double.NaN : (hi - lo) / 2;
        boolean reliable = n >= 5 && !Double.isNaN(ci) && (hi < LIMIT_PERCENT || lo > LIMIT_PERCENT || ci <= 1.0);
        double[] rounds = pct.stream().mapToDouble(Double::doubleValue).toArray();
        Instant now = Instant.now();
        Result r = new Result(mode.id, FILE_TIME.format(now), SHOW_TIME.format(now), seconds, n, mean, sd, ci,
                Double.isNaN(lo) ? 0 : lo, Double.isNaN(hi) ? 0 : hi,
                n > 0 ? sumMs / n : Double.NaN, n > 0 ? sumOff / n : Double.NaN, n > 0 ? sumOn / n : Double.NaN, reliable,
                mode == Mode.INSTRUMENTATION ? "-" : backend, excluded, rounds);
        synchronized (SelfTest.class) {
            LAST.put(mode, r);
        }
        TickSleuth.LOGGER.info("[TickSleuth] Self-test ({}): overhead {}% ± {} (95%), {} rounds, MSPT without {} ms / with {} ms, "
                        + "{} ticks (10% longest/shortest per round) not counted – {} | sampler: {}", r.mode(), f1(r.meanPercent()), f1(r.ciPercent()), n,
                f2(r.offMspt()), f2(r.onMspt()), excluded, r.verdict(), r.samplerBackend());
        if (src != null) {
            try (L.Scope ignored = L.use(src)) {
                report(src, r);
            }
        }
        TickSleuthWorker.submit("Save self-test", () -> save(r));
    }

    /** Chat-Ausgabe des Ergebnisses. */
    public static void report(CommandSourceStack src, Result r) {
        ChatFormatting color = !r.reliable() ? ChatFormatting.YELLOW
                : r.meanPercent() + r.ciPercent() < LIMIT_PERCENT ? ChatFormatting.GREEN : ChatFormatting.RED;
        String hover = L.tr("ticksleuth.selftest.hover.measured", r.modeDescription())
                + "\n" + L.tr(r.modeEnum() == Mode.INSTRUMENTATION ? "ticksleuth.selftest.hover.rounds_instr" : "ticksleuth.selftest.hover.rounds_sampler", r.rounds())
                + "\n" + L.tr("ticksleuth.selftest.hover.mspt", r.offMspt(), r.onMspt(), r.meanMs())
                + "\n" + L.tr("ticksleuth.selftest.hover.spread", r.sdPercent())
                + "\n" + L.tr("ticksleuth.selftest.hover.excluded", r.excludedTicks())
                + "\n" + L.tr("ticksleuth.selftest.hover.sampler", r.samplerBackend());
        String title = L.tr("ticksleuth.selftest.title", r.modeEnum().label());
        String value = L.tr("ticksleuth.selftest.overhead", value(r));
        String verdict = r.verdict();
        src.sendSuccess(() -> Component.literal("[TickSleuth] " + title).withStyle(ChatFormatting.AQUA)
                .append(Component.literal(value).withStyle(color, ChatFormatting.BOLD))
                .append(Component.literal(" – " + verdict).withStyle(ChatFormatting.GRAY))
                .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover)))), false);
    }

    /** Fortschritt für /ticksleuth selftest während des Laufs. */
    public static String progress() {
        if (!running) {
            return null;
        }
        return phase < 0 ? L.tr("ticksleuth.selftest.warmup") : L.tr("ticksleuth.selftest.round", phase + 1, totalPhases);
    }

    private static void save(Result r) {
        try {
            Path dir = FMLPaths.CONFIGDIR.get().resolve("ticksleuth").resolve("selftest");
            Files.createDirectories(dir);
            Gson gson = new GsonBuilder().setPrettyPrinting().serializeSpecialFloatingPointValues().create();
            Files.writeString(dir.resolve("selftest_" + r.time() + "_" + r.mode() + ".json"), gson.toJson(r), StandardCharsets.UTF_8);
        } catch (Exception e) {
            TickSleuth.LOGGER.warn("[TickSleuth] Self-test result not saved: {}", e.toString());
        }
    }

    /**
     * Phase 10: Beim Start das jeweils neueste gespeicherte Ergebnis pro Modus laden (Worker-Thread), damit /ticksleuth status
     * und Berichte es auch nach einem Neustart nennen. Dateinamen enthalten die Zeit, daher genügt die Sortierung.
     */
    public static void loadSaved() {
        Path dir = FMLPaths.CONFIGDIR.get().resolve("ticksleuth").resolve("selftest");
        if (!Files.isDirectory(dir)) {
            return;
        }
        Gson gson = new GsonBuilder().serializeSpecialFloatingPointValues().create();
        for (Mode m : Mode.values()) {
            try (var files = Files.list(dir)) {
                Path newest = files.filter(f -> f.getFileName().toString().startsWith("selftest_")
                                && (f.getFileName().toString().endsWith("_" + m.id + ".json")
                                || f.getFileName().toString().endsWith("_" + m.legacyId + ".json")))
                        .max(java.util.Comparator.comparing(f -> f.getFileName().toString())).orElse(null);
                if (newest != null) {
                    Result r = gson.fromJson(Files.readString(newest, StandardCharsets.UTF_8), Result.class);
                    if (r != null) {
                        synchronized (SelfTest.class) {
                            LAST.putIfAbsent(m, r);
                        }
                    }
                }
            } catch (Exception e) {
                TickSleuth.LOGGER.debug("[TickSleuth] Saved self-test ({}) not readable: {}", m.id, e.toString());
            }
        }
    }

    /** Kurztext für Status und Bericht, z. B. "1,2 % ± 0,8 (voll, 15 Runden, belastbar, 26.11. 14:02)". */
    public static String summary(Result r) {
        return L.tr("ticksleuth.selftest.summary", value(r), r.modeEnum().label(), r.rounds(),
                L.tr(r.reliable() ? "ticksleuth.selftest.reliable" : "ticksleuth.selftest.unsure"), r.when());
    }

    /** Messwert als Text; ein negativer Mittelwert ist Messrauschen ("nicht messbar"), keine Beschleunigung. */
    static String value(Result r) {
        return L.tr(r.meanPercent() <= 0 ? "ticksleuth.selftest.value_noise" : "ticksleuth.selftest.value", r.meanPercent(), r.ciPercent());
    }

    /** 20-%-getrimmtes Mittel: die 20 % kleinsten und größten Werte fallen weg (verändert das Array nicht). */
    static double trimmedMean(double[] values) {
        double[] v = values.clone();
        Arrays.sort(v);
        int cut = (int) (v.length * 0.2);
        double sum = 0;
        int n = 0;
        for (int i = cut; i < v.length - cut; i++) {
            sum += v[i];
            n++;
        }
        return n == 0 ? Double.NaN : sum / n;
    }

    private static String f1(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static String f2(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
