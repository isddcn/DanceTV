package com.isdd.dancetv;

import java.util.ArrayList;
import java.util.Collections;

// Match irregularly spaced checkerboard onsets. Each pulse gets at most one vote.
final class CastPulseMatch {
    private final ArrayList<Long> sent=new ArrayList<>(), seen=new ArrayList<>();
    synchronized void send(long ms){sent.add(ms);}
    synchronized void receive(long ms){seen.add(ms);}
    synchronized int delay(){
        int best=0,hits=0,other=0;
        for(long s:sent)for(long r:seen){
            int guess=(int)(r-s);
            if(guess<0||guess>3000)continue;
            ArrayList<Integer> votes=new ArrayList<>();
            for(long start:sent){
                int nearest=10000;
                for(long obs:seen){
                    int diff=(int)(obs-start);
                    if(diff>=0&&Math.abs(diff-guess)<Math.abs(nearest-guess))nearest=diff;
                }
                if(Math.abs(nearest-guess)<=55)votes.add(nearest);
            }
            Collections.sort(votes);
            int mid=votes.get(votes.size()/2);
            if(votes.size()>hits){
                if(Math.abs(mid-best)>110)other=hits;
                best=mid;hits=votes.size();
            }else if(Math.abs(mid-best)>110)other=Math.max(other,votes.size());
        }
        return hits>=5&&hits>other&&sent.size()>=6?best:-1;
    }
}
