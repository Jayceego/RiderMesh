package com.ridermesh.lab.relay;

import java.util.*;

/** Experimental forwarding logic only, not connected to an Android radio.
 * The caller must verify the end-to-end envelope and the ingress link
 * cryptographically before setting the verification flags. Hop budget is
 * mutable per link; origin identity, stream, sequence, group and payload
 * must be integrity protected. No crypto or key management is implemented here.
 *
 * One instance represents ONE group session. Membership is fixed for that
 * session. Replay state is bounded; exhaustion fails closed rather than
 * evicting state and accidentally permitting old packet replays.
 */
public final class RelayCore {
    public static final int MAX_HOPS = 6, MAX_STREAMS = 64, WINDOW = 128;
    private final String group, self;
    private final Set<String> members;
    private Set<String> neighbors = Set.of();
    private final Map<Stream, Replay> seen = new HashMap<>();

    public record Packet(String group, String sender, long stream, int seq,
                         int hops, byte[] encrypted) {
        public Packet {
            encrypted = encrypted == null ? null : encrypted.clone();
        }
        @Override public byte[] encrypted() { return encrypted == null ? null : encrypted.clone(); }
        public Packet next() { return new Packet(group, sender, stream, seq, hops - 1, encrypted); }
    }
    public record Decision(boolean deliver, Map<String, Packet> forwards) {
        public Decision { forwards = Map.copyOf(forwards); }
    }
    private record Stream(String sender, long id) {}
    private static final Decision DROP = new Decision(false, Map.of());

    public RelayCore(String group, String self, Set<String> members) {
        if (group == null || group.isEmpty() || self == null || !members.contains(self)
            || members.size() > 10) throw new IllegalArgumentException("Invalid session");
        this.group = group; this.self = self; this.members = Set.copyOf(members);
    }
    /** Only authenticated links from current group members may be supplied. */
    public void setNeighbors(Set<String> verifiedMembers) {
        Set<String> allowed = new HashSet<>(verifiedMembers);
        allowed.retainAll(members); allowed.remove(self);
        neighbors = Set.copyOf(allowed);
    }
    public Decision receive(String from, Packet p, boolean verifiedLink, boolean verifiedOrigin) {
        if (!verifiedLink || !verifiedOrigin || from == null || !neighbors.contains(from)
            || !valid(p) || self.equals(p.sender()) || !accept(p)) return DROP;
        return new Decision(true, p.hops() > 1 ? forward(p.next(), from) : Map.of());
    }
    public Decision originate(Packet p) {
        if (!valid(p) || !self.equals(p.sender()) || !accept(p)) return DROP;
        return new Decision(false, forward(p, null));
    }
    private Map<String, Packet> forward(Packet p, String exclude) {
        Map<String, Packet> out = new HashMap<>();
        for (String peer : neighbors)
            if (!peer.equals(exclude) && !peer.equals(p.sender())) out.put(peer, p);
        return out;
    }
    private boolean valid(Packet p) {
        return p != null && group.equals(p.group()) && p.sender() != null &&
            members.contains(p.sender()) && p.stream() != 0 && p.seq() > 0 &&
            p.hops() > 0 && p.hops() <= MAX_HOPS && p.encrypted != null &&
            p.encrypted.length > 0 && p.encrypted.length <= 1500;
    }
    private boolean accept(Packet p) {
        Stream k = new Stream(p.sender(), p.stream());
        Replay r = seen.get(k);
        if (r == null) {
            if (seen.size() >= MAX_STREAMS) return false;
            r = new Replay(); seen.put(k, r);
        }
        return r.accept(p.seq());
    }
    private static final class Replay {
        int highest;
        final Set<Integer> recent = new HashSet<>();
        boolean accept(int seq) {
            if (seq <= highest - WINDOW || recent.contains(seq)) return false;
            highest = Math.max(highest, seq);
            recent.removeIf(s -> s <= highest - WINDOW);
            recent.add(seq);
            return true;
        }
    }
}
