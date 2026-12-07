package com.winlator.cmod.inputcontrols;

import com.winlator.cmod.inputcontrols.GameRumbleProtocol.Packet;

import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Смешивает команды игры без Android API. nowMs — единые монотонные часы вызывающего. */
public final class GameRumbleMixer {
    private static final int MAX_PEERS = 32;
    private static final long IDLE_TIMEOUT_MS = 30_000;
    private static final State STOPPED = new State(0, 0, 0);

    private final Map<PeerKey, Peer> peers = new LinkedHashMap<>();
    private long receivedCommandCount;

    /**
     * Принимает уже проверенный протоколом пакет только для singleplayer-слота 0.
     * true означает новую принятую команду, включая HELLO/BYE; счётчик учитывает
     * только RUMBLE, в том числе явную остановку с двумя нулевыми каналами.
     */
    public synchronized boolean accept(Packet packet, int senderPort, long nowMs) {
        if (packet == null || packet.slot != 0 || senderPort <= 0 || senderPort > 65535
                || packet.kind < GameRumbleProtocol.KIND_HELLO
                || packet.kind > GameRumbleProtocol.KIND_BYE) return false;

        removeStalePeers(nowMs);
        PeerKey key = new PeerKey(packet.pid, packet.source, packet.slot, senderPort);
        Peer peer = peers.get(key);
        if (peer != null) {
            if (!GameRumbleProtocol.isNewerSequence(packet.sequence, peer.sequence)) return false;
        } else {
            if (peers.size() == MAX_PEERS && !evictInactivePeer(nowMs)) return false;
            peer = new Peer();
            peers.put(key, peer);
        }

        peer.sequence = packet.sequence;
        peer.lastSeenMs = nowMs;
        switch (packet.kind) {
            case GameRumbleProtocol.KIND_HELLO:
                // Повторный HELLO не сбрасывает ни sequence, ни действующую вибрацию.
                peer.connected = true;
                break;
            case GameRumbleProtocol.KIND_RUMBLE:
                peer.connected = true;
                peer.low = packet.low;
                peer.high = packet.high;
                int durationMs = Math.min(packet.durationMs, GameRumbleProtocol.MAX_DURATION_MS);
                peer.expiresAtMs = nowMs + durationMs;
                receivedCommandCount++;
                break;
            case GameRumbleProtocol.KIND_BYE:
                peer.connected = false;
                peer.low = 0;
                peer.high = 0;
                peer.expiresAtMs = nowMs;
                // Сохраняем sequence до eviction, чтобы старый RUMBLE не ожил после BYE.
                break;
        }
        return true;
    }

    /** Максимум каждого канала и срок до следующего изменения этого вектора. */
    public synchronized State current(long nowMs) {
        removeStalePeers(nowMs);
        int low = 0;
        int high = 0;
        long lowUntil = nowMs;
        long highUntil = nowMs;
        for (Peer peer : peers.values()) {
            if (!peer.isRumbling(nowMs)) continue;
            if (peer.low > low) {
                low = peer.low;
                lowUntil = peer.expiresAtMs;
            } else if (peer.low == low) lowUntil = Math.max(lowUntil, peer.expiresAtMs);
            if (peer.high > high) {
                high = peer.high;
                highUntil = peer.expiresAtMs;
            } else if (peer.high == high) highUntil = Math.max(highUntil, peer.expiresAtMs);
        }
        if (low == 0 && high == 0) return STOPPED;
        long until = low == 0 ? highUntil : high == 0 ? lowUntil : Math.min(lowUntil, highUntil);
        return new State(low, high, (int) Math.min(GameRumbleProtocol.MAX_DURATION_MS, until - nowMs));
    }

    public synchronized long getReceivedCommandCount() {
        return receivedCommandCount;
    }

    /** Уникальные PID до BYE последнего peer или 30 секунд без принятых пакетов. */
    public synchronized int getConnectedProcessCount(long nowMs) {
        removeStalePeers(nowMs);
        Set<Integer> processIds = new HashSet<>();
        for (Map.Entry<PeerKey, Peer> entry : peers.entrySet()) {
            if (entry.getValue().connected) processIds.add(entry.getKey().pid);
        }
        return processIds.size();
    }

    /** Новая игровая эпоха: забываем также sequence и диагностический счётчик. */
    public synchronized void reset() {
        peers.clear();
        receivedCommandCount = 0;
    }

    private void removeStalePeers(long nowMs) {
        Iterator<Peer> iterator = peers.values().iterator();
        while (iterator.hasNext()) {
            Peer peer = iterator.next();
            if (!peer.isRumbling(nowMs) && nowMs - peer.lastSeenMs >= IDLE_TIMEOUT_MS) {
                iterator.remove();
            }
        }
    }

    private boolean evictInactivePeer(long nowMs) {
        PeerKey oldestKey = null;
        long oldestTime = Long.MAX_VALUE;
        for (Map.Entry<PeerKey, Peer> entry : peers.entrySet()) {
            Peer peer = entry.getValue();
            if (!peer.isRumbling(nowMs) && (oldestKey == null || peer.lastSeenMs < oldestTime)) {
                oldestKey = entry.getKey();
                oldestTime = peer.lastSeenMs;
            }
        }
        if (oldestKey == null) return false;
        peers.remove(oldestKey);
        return true;
    }

    public static final class State {
        public final int low;
        public final int high;
        public final int durationMs;

        private State(int low, int high, int durationMs) {
            this.low = low;
            this.high = high;
            this.durationMs = durationMs;
        }
    }

    private static final class Peer {
        private int sequence;
        private int low;
        private int high;
        private long expiresAtMs;
        private long lastSeenMs;
        private boolean connected;

        private boolean isRumbling(long nowMs) {
            return connected && (low != 0 || high != 0) && nowMs < expiresAtMs;
        }
    }

    private static final class PeerKey {
        private final int pid;
        private final int source;
        private final int slot;
        private final int senderPort;

        private PeerKey(int pid, int source, int slot, int senderPort) {
            this.pid = pid;
            this.source = source;
            this.slot = slot;
            this.senderPort = senderPort;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof PeerKey)) return false;
            PeerKey key = (PeerKey) other;
            return pid == key.pid && source == key.source
                    && slot == key.slot && senderPort == key.senderPort;
        }

        @Override
        public int hashCode() {
            int result = pid;
            result = 31 * result + source;
            result = 31 * result + slot;
            return 31 * result + senderPort;
        }
    }
}
