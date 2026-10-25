package com.vimix.audio.service;

import com.vimix.audio.model.AudioModels.Energy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 本机PCM能量/起音估计；不把节奏估计解释为对音乐内容的理解。 */
final class AudioSignalAnalyzer {
    record Signal(List<Energy> energy,List<Long> beatsMs,Double bpm) { }
    private AudioSignalAnalyzer() { }
    static Signal analyze(byte[] pcm) {
        int window=400; // 8kHz，50ms
        int samples=pcm.length/2;
        double[] rms=new double[samples/window];
        for (int i=0;i<rms.length;i++) {
            double squares=0;
            for (int n=0;n<window;n++) {
                int at=(i*window+n)*2;
                short value=(short)((pcm[at]&255)|(pcm[at+1]<<8));
                double normalized=value/32768.0; squares+=normalized*normalized;
            }
            rms[i]=Math.sqrt(squares/window);
        }
        List<Energy> energy=new ArrayList<>();
        for (int i=0;i<rms.length;i+=10) {
            double sum=0; int count=Math.min(10,rms.length-i);
            for (int n=0;n<count;n++) sum+=rms[i+n];
            energy.add(new Energy(i*50L,Math.round(sum/count*10000)/10000.0));
        }
        List<Long> beats=new ArrayList<>();
        double[] flux=new double[rms.length];
        for (int i=1;i<rms.length;i++) flux[i]=Math.max(0,rms[i]-rms[i-1]);
        long previous=-1000;
        for (int i=2;i<flux.length-2;i++) {
            double mean=0; int from=Math.max(0,i-20),to=Math.min(flux.length,i+20);
            for (int j=from;j<to;j++) mean+=flux[j];
            mean/=(to-from);
            long at=i*50L;
            if (flux[i]>Math.max(.008,mean*1.7) && flux[i]>=flux[i-1] && flux[i]>flux[i+1] && at-previous>=250) {
                beats.add(at); previous=at;
            }
        }
        double[] intervals=new double[Math.max(0,beats.size()-1)];
        int count=0;
        for (int i=1;i<beats.size();i++) {
            long delta=beats.get(i)-beats.get(i-1);
            if (delta>=250 && delta<=2000) intervals[count++]=delta;
        }
        Double bpm=null;
        if (count>=4) {
            Arrays.sort(intervals,0,count); double median=intervals[count/2];
            long consistent=0;
            for (int i=0;i<count;i++) if (Math.abs(intervals[i]-median)<median*.25) consistent++;
            if (consistent>=count*.55) {
                double value=60000/median;
                while (value<60) value*=2;
                while (value>180) value/=2;
                bpm=Math.round(value*10)/10.0;
            }
        }
        return new Signal(List.copyOf(energy),List.copyOf(beats),bpm);
    }
    static long strongestStart(List<Energy> energy,long durationMs,long wantedMs) {
        long best=0; double bestScore=-1;
        int frames=(int)Math.max(1,(wantedMs+499)/500);
        double sum=0;
        for (int i=0;i<energy.size();i++) {
            sum+=energy.get(i).rms();
            if (i>=frames) sum-=energy.get(i-frames).rms();
            if (i>=frames-1 && sum>bestScore) { bestScore=sum; best=energy.get(i-frames+1).atMs(); }
        }
        return Math.max(0,Math.min(best,durationMs-wantedMs));
    }
}
