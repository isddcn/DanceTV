package com.isdd.dancetv;

import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.content.Context;
import android.util.Log;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import java.io.*;
import java.nio.*;
import java.util.concurrent.*;
import android.os.Handler;
import android.os.Looper;
import android.media.MediaRecorder;
import android.os.SystemClock;

import java.util.Arrays;

/** Measures the digital playback request to the acoustic arrival at the player's phone. */
final class CastAudioCalibration {
    private static final int RATE = 48000;
    private static final int BLOCK = RATE / 100;
    java.util.function.LongConsumer onPlay;
    static final int[] BEEP_MS = {980, 1660, 2630, 3410, 4490, 5090, 6060};
    private static final int[] HZ = {1375, 1825, 2225};
    private static final int[] BANDS = {0, 1, 2, 0, 2, 1, 0};
    private static final int MAX_DELAY_MS = 3200;
    private static final int PULSE_MS = 190;
    private static final double[][] COS = coefficients(false);
    private static final double[][] SIN = coefficients(true);
    volatile boolean cancelled;

    interface PlayerFactory { MainActivity.AudioHandle prepare(File file) throws Exception; }
    private final Handler main=new Handler(Looper.getMainLooper());
    int clockStartMs;
    private <T> T onMain(Callable<T> call) throws Exception {
        FutureTask<T> task=new FutureTask<>(call);
        main.post(task);
        return task.get();
    }
    private static void writeProbe(File file,short[] samples)throws IOException{
        int bytes=samples.length*2;
        ByteBuffer b=ByteBuffer.allocate(44+bytes).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46464952).putInt(bytes+36).putInt(0x45564157).putInt(0x20746d66)
            .putInt(16).putShort((short)1).putShort((short)1).putInt(RATE).putInt(RATE*2)
            .putShort((short)2).putShort((short)16).putInt(0x61746164).putInt(bytes);
        b.asShortBuffer().put(samples);
        try(FileOutputStream out=new FileOutputStream(file)){out.write(b.array());}
    }

    int measure(Context context, boolean castAudioSelected,PlayerFactory factory) throws Exception {
        AudioManager manager = context.getSystemService(AudioManager.class);
        boolean raw = manager != null && "true".equals(manager.getProperty(
                AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED));
        int micSource = raw ? MediaRecorder.AudioSource.UNPROCESSED : MediaRecorder.AudioSource.MIC;
        AudioRecord mic = new AudioRecord(micSource, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(BLOCK * 12, AudioRecord.getMinBufferSize(RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)));
        MainActivity.AudioHandle output=null; File probe=null;
        try {
            if (mic.getState() != AudioRecord.STATE_INITIALIZED) throw new Exception("无法打开麦克风");
            if (manager != null) for (AudioDeviceInfo input : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (input.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                    mic.setPreferredDevice(input);
                    break;
                }
            }
            short[] signal = new short[10 * RATE];
            // Wake the TV audio path on a separate frequency, outside the noise baseline.
            for (int i = -1; i < BEEP_MS.length; i++) {
                int start = (i<0 ? 470 : BEEP_MS[i]) * RATE / 1000;
                int hz = i<0 ? 925 : HZ[BANDS[i]];
                int length = RATE * PULSE_MS / 1000;
                int amplitude = i<0 ? 12500 : 19000;
                for (int sample = 0; sample < length; sample++) {
                    double envelope = Math.min(1d, Math.min(sample, length - sample - 1) / 140d);
                    signal[start + sample] = (short)(amplitude * envelope * Math.sin(2 * Math.PI * hz * sample / RATE));
                }
            }
            probe=File.createTempFile("av-probe-",".wav",context.getCacheDir());
            writeProbe(probe,signal);
            final File file=probe;
            output=onMain(()->factory.prepare(file));
            final MainActivity.AudioHandle player=output;
            long waitUntil=SystemClock.elapsedRealtime()+4000;
            while(!cancelled&&!onMain(()->player.getDuration()>0)){
                if(SystemClock.elapsedRealtime()>waitUntil)throw new Exception("测试音准备超时");
                Thread.sleep(20);
            }
            if(cancelled)throw new InterruptedException();
            int[] offsets=new int[80];int points=0;
            mic.startRecording();
            long recordingStart = System.nanoTime();
            long deadline = SystemClock.elapsedRealtime() + 10000;
            short[] samples = new short[BLOCK];
            double[][] powers = new double[HZ.length][1030];
            int count = 0, filled = 0, routeId = -1;
            long playbackStart = 0, microphoneAnchor = 0;
            boolean confirmedRoute = false;
            long earliest=Long.MAX_VALUE, latestMin=Long.MAX_VALUE;
            AudioTimestamp stamp = new AudioTimestamp();
            while (!cancelled && SystemClock.elapsedRealtime() < deadline && count < powers[0].length) {
                int bytes = mic.read(samples, filled, samples.length - filled, AudioRecord.READ_NON_BLOCKING);
                if (bytes == 0) { Thread.sleep(5); continue; }
                if (bytes < 0) throw new Exception("麦克风读取失败");
                filled += bytes;
                if (filled != samples.length) continue;
                filled = 0;
                for(int b=0;b<HZ.length;b++)powers[b][count]=power(samples,b);
                count++;
                long anchor=System.nanoTime()-count*10000000L;
                if(count<=200) earliest=Math.min(earliest,anchor);
                if(count>=500) latestMin=Math.min(latestMin,anchor);
                if (android.os.Build.VERSION.SDK_INT >= 24
                        && mic.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                    long candidate = stamp.nanoTime - stamp.framePosition * 1000000000L / RATE;
                    if(Math.abs(candidate-recordingStart)<500000000L)microphoneAnchor=candidate;
                }
                if (count == 24) {
                    playbackStart=onMain(()->{
                        if(cancelled)throw new InterruptedException();
                        long t=System.nanoTime();
                        player.start();
                        if(onPlay!=null)onPlay.accept(t);
                        return t;
                    });
                }
                if(count>=115&&count<=715&&count%15==0){
                    long origin=onMain(()->{
                        long t=System.nanoTime();
                        int pos=player.getCurrentPosition();
                        return pos>0&&System.nanoTime()-t<10000000L?t-pos*1000000L:0L;
                    });
                    if(origin!=0)offsets[points++]=(int)((origin-playbackStart)/1000000L);
                }
                if(count>=70&&count%40==0){
                    AudioDeviceInfo device=onMain(player::route);
                    if (device == null) continue;
                    int type = device.getType();
                    if (!confirmedRoute && count<170 && !isExternalSpeaker(type)) continue;
                    if (!isExternalSpeaker(type))
                        throw new Exception("请将媒体声音切到电视后重新校准");
                    if (confirmedRoute && routeId != device.getId()) throw new Exception("校准时音频输出发生变化");
                    confirmedRoute = true;
                    routeId = device.getId();
                }
            }
            if (cancelled) throw new InterruptedException();
            Log.i("DanceTV","CAST blocks="+count+" route="+routeId+" media="+castAudioSelected+" timestamp="+(microphoneAnchor!=0));

            if (microphoneAnchor==0 && count>=700 && Math.abs(earliest-latestMin)<20000000L
                    && Math.abs(earliest-recordingStart)<150000000L) {
                // Estimate capture origin from two independent windows of PCM delivery.
                microphoneAnchor=Math.min(earliest,latestMin);
            }
            if (microphoneAnchor==0 || playbackStart==0) throw new Exception("录音时钟不稳定，请重新校准");
            if(points<15)throw new Exception("播放器时钟采样不足");
            Arrays.sort(offsets,0,points);
            clockStartMs=offsets[points/2];
            Log.i("DanceTV","CAST player="+player.getClass().getSimpleName()+" clockOffset="+clockStartMs
                +" p10="+offsets[points/10]+" p90="+offsets[points*9/10]);
            if(offsets[points*9/10]-offsets[points/10]>70||Math.abs(clockStartMs)>1500)
                throw new Exception("播放进度不稳定，请重试");
            int startBlock = (int)Math.round((playbackStart - microphoneAnchor) / 10000000.0);
            try {
                int delay = findDelay(powers, count, startBlock);
                if(!confirmedRoute && (!castAudioSelected || delay<100))
                    throw new Exception("无法确认电视音频输出，请重新连接投屏");
                Log.i("DanceTV", "CAST acoustic delay=" + delay + "ms route=" + routeId);
                return delay;
            } catch (Exception failure) {
                StringBuilder peaks = new StringBuilder();
                for (int band = 0; band < powers.length; band++) {
                    int top = 0;
                    double[] levels = Arrays.copyOf(powers[band], count);
                    for (int n = 0; n < 5; n++) {
                        for (int index = 0; index < count; index++) if (levels[index] > levels[top]) top = index;
                        if (levels[top] <= 0) break;
                        peaks.append(' ').append((top - startBlock) * 10).append("ms/").append(Math.round(levels[top]));
                        Arrays.fill(levels, Math.max(0, top - 24), Math.min(count, top + 25), 0);
                        top = 0;
                    }
                    peaks.append(';');
                }
                Log.w("DanceTV", "CAST tone detection failed; blocks=" + count + " start=" + startBlock
                        + " route=" + routeId + " band peaks=" + peaks, failure);
                throw failure;
            }
        } finally {
            if(output!=null)main.post(output::release);
            if(probe!=null)probe.delete();
            if (mic.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) mic.stop();
            mic.release();
        }
    }

    private static int findDelay(double[][] powers, int count, int startBlock) throws Exception {
        double[] threshold = new double[HZ.length];
        for (int band = 0; band < HZ.length; band++) {
            double[] noise = Arrays.copyOf(powers[band], 60);
            Arrays.sort(noise);
            threshold[band] = Math.max(4, noise[49] * 3.5);
        }
        int[][] matches = new int[BEEP_MS.length][MAX_DELAY_MS / 10 + 1];
        int[] votes = new int[MAX_DELAY_MS / 10 + 1];
        for (int pulse = 0; pulse < BEEP_MS.length; pulse++) {
            int band = BANDS[pulse];
            int lastOnset = -PULSE_MS / 10;
            for (int lag = 0; lag < votes.length; lag++) {
                if (lag - lastOnset < PULSE_MS / 10) continue;
                int offset = startBlock + BEEP_MS[pulse] / 10 + lag;
                if (offset < 1 || offset + 6 >= count) continue;
                if (powers[band][offset - 1] >= threshold[band]) continue;
                int sustained = 0;
                double expected = 0, competing = 0;
                for (int sample = offset; sample < offset + 7; sample++) {
                    if (powers[band][sample] > threshold[band]) sustained++;
                    expected += powers[band][sample];
                    double rival=0;
                    for(int b=0;b<HZ.length;b++)if(b!=band)rival=Math.max(rival,powers[b][sample]);
                    competing+=rival;
                }
                if (powers[band][offset] <= threshold[band] || sustained < 5 || expected <= competing * 1.65)
                    continue;
                // Dips inside a single emitted pulse are not a second acoustic arrival.
                lastOnset = lag;
                matches[pulse][lag] = 1;
                for (int nearby = Math.max(0, lag - 5); nearby <= Math.min(votes.length - 1, lag + 5); nearby++)
                    votes[nearby] |= 1 << pulse;
            }
        }
        int best = -1, inliers = 0, bestDeviation = Integer.MAX_VALUE;
        for (int lag = 0; lag < votes.length; lag++) {
            int support = Integer.bitCount(votes[lag]);
            if (support < 5 || support < inliers) continue;
            int deviation = 0;
            for (int[] pulse : matches) {
                int onset = closestOnset(pulse, lag);
                if (onset >= 0) deviation += Math.abs(onset - lag);
            }
            if (support > inliers || deviation < bestDeviation) {
                best = lag;
                inliers = support;
                bestDeviation = deviation;
            }
        }
        if (best < 0) throw new Exception("未测到稳定的校准音，请降低噪声或调高电视音量");
        for (int lag = 0; lag < votes.length; lag++) {
            if (Math.abs(lag - best) <= 8 || Integer.bitCount(votes[lag]) < inliers) continue;
            int otherArrivals = 0;
            for (int[] pulse : matches) {
                int onset = closestOnset(pulse, lag);
                if (onset >= 0 && onset != closestOnset(pulse, best)) otherArrivals++;
            }
            if (otherArrivals >= 3) throw new Exception("校准波动过大或存在回声，请重新测试");
        }
        int[] delays = new int[inliers];
        int next = 0;
        for (int[] pulse : matches) {
            int onset = closestOnset(pulse, best);
            if (onset >= 0) delays[next++] = onset * 10;
        }
        Arrays.sort(delays);
        return (delays[(delays.length - 1) / 2] + delays[delays.length / 2]) / 2;
    }

    private static int closestOnset(int[] pulse, int center) {
        int nearest = -1;
        for (int lag = Math.max(0, center - 5); lag <= Math.min(pulse.length - 1, center + 5); lag++) {
            if (pulse[lag] != 0 && (nearest < 0 || Math.abs(lag - center) < Math.abs(nearest - center)))
                nearest = lag;
        }
        return nearest;
    }

    static boolean isExternalSpeaker(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_HDMI:
            case AudioDeviceInfo.TYPE_HDMI_ARC:
            case AudioDeviceInfo.TYPE_HDMI_EARC:
            case AudioDeviceInfo.TYPE_REMOTE_SUBMIX:
            case AudioDeviceInfo.TYPE_IP:
            case AudioDeviceInfo.TYPE_BUS:
                return true;
            default:
                return false;
        }
    }

    private static double[][] coefficients(boolean sine) {
        double[][] table = new double[HZ.length][BLOCK];
        for (int band = 0; band < HZ.length; band++) for(int i = 0; i < BLOCK; i++) {
            double phase = 2 * Math.PI * HZ[band] * i / RATE;
            table[band][i] = sine ? Math.sin(phase) : Math.cos(phase);
        }
        return table;
    }

    private static double power(short[] samples, int band) {
        double a = 0, b = 0;
        for (int i = 0; i < BLOCK; i++) {
            a += samples[i] * COS[band][i];
            b += samples[i] * SIN[band][i];
        }
        return 2 * Math.hypot(a, b) / BLOCK;
    }
}
