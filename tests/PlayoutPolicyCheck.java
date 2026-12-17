package com.ridermesh.lab.audio;

/** Host test uses the Android application's actual adaptive controller. */
public class PlayoutPolicyCheck {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        PlayoutPolicy p = new PlayoutPolicy();
        long t = 0;
        check(p.waitP95() == -1);
        for (int i=1; i<=100; i++) {
            t += 20_000_000;
            p.arrival(i,t);
            p.slot(false);
            p.played((i<=95 ? 60L : 120L)*1_000_000L);
            check(p.nextSamples()==960);
        }
        check(p.targetMs()==60 && p.quality(t).equals("Steady"));
        check(p.waitP95()==60 && p.peakWaitMs()==120);
        int adjust = 0;
        for (int i=101; i<=400; i++) {
            t += i%5==1 ? 100_000_000 : 0;
            p.arrival(i,t);
            p.slot(i%5==1);
            int samples=p.nextSamples();
            check(samples>=940 && samples<=980);
            adjust += samples-960;
        }
        check(p.targetMs()==120 && p.peakMs()==120);
        check(p.quality(t).equals("Interrupted") && adjust==2880);
        check(p.quality(t+600_000_000L).equals("No incoming voice"));
        for (int i=401;i<=1900;i++) {
            t+=20_000_000;
            p.arrival(i,t);
            p.slot(false);
            adjust+=p.nextSamples()-960;
        }
        check(p.targetMs()==60 && adjust==0 && p.quality(t).equals("Steady"));
        check(p.maxGapMs()==100);
        short[] src=new short[960], dst=new short[980];
        for (int i=0;i<960;i++) src[i]=(short)(i*65-31500);
        for (int size=940;size<=980;size++) {
            PlayoutPolicy.resize(src,dst,size);
            check(dst[0]==src[0] && dst[size-1]==src[959]);
            for(int i=1;i<size;i++) check(dst[i]>=dst[i-1]);
        }
        p.resetStream();
        check(p.targetMs()==60 && p.quality(t).equals("No incoming voice"));
        System.out.println("PASS 1900 playout slots, 60->120->60 ms, 41 PCM lengths, quality and delay metrics");
    }
}
