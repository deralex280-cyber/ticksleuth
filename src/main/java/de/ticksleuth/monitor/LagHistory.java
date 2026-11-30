package de.ticksleuth.monitor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Speicher der letzten Lag-Ereignisse (Server und Client, JVM-weit).
 * Wird selten beschrieben (höchstens alle paar Sekunden) – daher einfach synchronisiert.
 */
public final class LagHistory {

    private static final int MAX_EVENTS = 50;
    private static final ArrayDeque<LagEvent> EVENTS = new ArrayDeque<>();
    private static final AtomicLong NEXT_ID = new AtomicLong(1);

    private LagHistory() {
    }

    /** @return die nächste fortlaufende Ereignis-Nummer */
    public static long nextId() {
        return NEXT_ID.getAndIncrement();
    }

    public static synchronized void add(LagEvent event) {
        EVENTS.addFirst(event);
        while (EVENTS.size() > MAX_EVENTS) {
            EVENTS.removeLast();
        }
    }

    /** @return bis zu {@code limit} Ereignisse, neueste zuerst */
    public static synchronized List<LagEvent> latest(int limit) {
        List<LagEvent> out = new ArrayList<>(Math.min(limit, EVENTS.size()));
        Iterator<LagEvent> it = EVENTS.iterator();
        while (it.hasNext() && out.size() < limit) {
            out.add(it.next());
        }
        return out;
    }
}
