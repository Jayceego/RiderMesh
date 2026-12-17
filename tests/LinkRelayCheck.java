import com.ridermesh.lab.transport.LinkPolicy;
import com.ridermesh.lab.relay.RelayCore;
import java.util.*;

public class LinkRelayCheck {
    static void check(boolean yes, String reason) {
        if (!yes) throw new AssertionError(reason);
    }
    static RelayCore.Packet packet(int seq, int ttl) {
        return new RelayCore.Packet("ride", "A", 1L, seq, ttl, new byte[] {1, 7, 2});
    }
    public static void main(String[] args) {
        LinkPolicy p = new LinkPolicy();
        check(p.sample(0, -1, 0) == 24000, "unknown not congestion");
        check(p.sample(260, 600, 30) == 24000, "debounce");
        check(p.sample(260, 600, 30) == 16000, "downshift");
        p.sample(0, -2, 4);
        check(p.sample(0, -2, 4) == 12000, "second downshift");
        for(int i=0; i<7; i++) check(p.sample(0,80,0)==12000, "recovery hold");
        check(p.sample(0,80,0)==16000, "recovery one");
        for(int i=0; i<7; i++) p.sample(0,80,0);
        check(p.sample(0,80,0)==24000, "recovery two");
        Set<String> members = Set.of("A","B","C","D");
        RelayCore a = new RelayCore("ride","A",members);
        RelayCore b = new RelayCore("ride","B",members);
        RelayCore c = new RelayCore("ride","C",members);
        RelayCore d = new RelayCore("ride","D",members);
        a.setNeighbors(Set.of("B","X")); b.setNeighbors(Set.of("A","C")); c.setNeighbors(Set.of("B"));
        var ab = a.originate(packet(1,2));
        check(ab.forwards().keySet().equals(Set.of("B")), "no direct A-C, unauthorized excluded");
        var bc = b.receive("A",ab.forwards().get("B"),true,true);
        check(bc.deliver() && bc.forwards().keySet().equals(Set.of("C")), "B relays");
        var arrived = c.receive("B",bc.forwards().get("C"),true,true);
        check(arrived.deliver() && arrived.forwards().isEmpty(), "C arrives, TTL exhausted");
        check(!c.receive("B",bc.forwards().get("C"),true,true).deliver(), "duplicate rejected");
        check(!b.receive("A",packet(2,2),false,true).deliver(), "unverified link");
        check(!b.receive("A",packet(2,2),true,false).deliver(), "unverified origin");
        check(!b.receive("X",packet(2,2),true,true).deliver(), "unauthorized neighbor");
        check(!b.receive("A",new RelayCore.Packet("other","A",1,2,2,new byte[]{1}),true,true).deliver(), "wrong group");
        check(!b.receive("A",packet(2,7),true,true).deliver(), "hop bound");
        check(b.receive("A",packet(2,1),true,true).forwards().isEmpty(), "TTL 1 never forwards");
        // Alternate path after B is disconnected; A and C are still not neighbors.
        a.setNeighbors(Set.of("D")); b.setNeighbors(Set.of()); d.setNeighbors(Set.of("A","C")); c.setNeighbors(Set.of("D"));
        check(!b.receive("A",packet(3,2),true,true).deliver(), "disconnected link");
        var ad = a.originate(packet(3,3)).forwards().get("D");
        var dc = d.receive("A",ad,true,true).forwards().get("C");
        check(c.receive("D",dc,true,true).deliver(), "alternate A-D-C path");
        // Reconnect triangle B-C-D: flooding must deliver only once at each.
        a.setNeighbors(Set.of("B","D")); b.setNeighbors(Set.of("A","C","D"));
        c.setNeighbors(Set.of("B","D")); d.setNeighbors(Set.of("A","B","C"));
        Map<String,RelayCore> nodes = Map.of("A",a,"B",b,"C",c,"D",d);
        record Hop(String from,String to,RelayCore.Packet packet) {}
        ArrayDeque<Hop> hops = new ArrayDeque<>();
        a.originate(packet(4,6)).forwards().forEach((to,v)->hops.add(new Hop("A",to,v)));
        Set<String> delivered = new HashSet<>(); int attempts = 0;
        while (!hops.isEmpty()) {
            check(++attempts < 20,"finite forwarding");
            Hop h = hops.remove(); var result = nodes.get(h.to()).receive(h.from(),h.packet(),true,true);
            if(result.deliver()) check(delivered.add(h.to()),"one delivery per node");
            result.forwards().forEach((to,v)->hops.add(new Hop(h.to(),to,v)));
        }
        check(delivered.equals(Set.of("B","C","D")),"cycle graph reaches all");
        check(b.receive("A",packet(200,2),true,true).deliver(), "new sequence");
        check(!b.receive("A",packet(4,2),true,true).deliver(), "old replay rejected outside window");
        check(b.receive("A",packet(199,2),true,true).deliver(), "reordered within window");
        check(!b.receive("A",packet(199,2),true,true).deliver(), "reordered duplicate");
        for (long stream=2; stream<=64; stream++)
            check(b.receive("A",new RelayCore.Packet("ride","A",stream,1,1,new byte[]{1}),true,true).deliver(),"bounded streams");
        check(!b.receive("A",new RelayCore.Packet("ride","A",65,1,1,new byte[]{1}),true,true).deliver(),"fail closed at stream capacity");
        System.out.println("Link policy and relay simulation PASS: backoff/recovery, A-B-C, alternate A-D-C, cycles, verification, TTL, replay window and stream cap.");
    }
}
