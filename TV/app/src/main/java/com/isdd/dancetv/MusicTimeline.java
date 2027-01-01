package com.isdd.dancetv;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Music timing shared by song preview and gameplay. */
final class MusicTimeline {
    static final String SUFFIX = "musictrack.tpl.ckd";
    final double[] markersMs;
    final double videoStartTime;
    final int offsetMs;
    final long countInMs;
    final long introDelayMs;
    final boolean inferredOffset;

    private MusicTimeline(double[] markersMs, double videoStartTime, long countInMs,
                          boolean inferredOffset) {
        this.markersMs = markersMs;
        this.videoStartTime = videoStartTime;
        this.countInMs = countInMs;
        this.inferredOffset = inferredOffset;
        offsetMs = (int) (inferredOffset ? countInMs : Math.round(-videoStartTime * 1000));
        introDelayMs = Math.max(0, offsetMs - countInMs);
    }

    static MusicTimeline read(byte[] bytes) throws Exception {
        JSONObject root;
        boolean binary = false;
        try {
            String json = new String(bytes, StandardCharsets.UTF_8);
            int end = json.length();
            while (end > 0 && json.charAt(end - 1) == 0) end--;
            root = new JSONObject(json.substring(0, end));
        } catch (JSONException e) {
            binary = true;
            root = BinaryCkd.musicTrack(bytes);
        }
        JSONObject structure = root.getJSONArray("COMPONENTS").getJSONObject(0)
                .getJSONObject("trackData").getJSONObject("structure");
        JSONArray markers = structure.getJSONArray("markers");
        if (markers.length() < 2) throw new IOException("缺少有效节拍标记");
        double[] times = new double[markers.length()];
        for (int i = 0; i < times.length; i++) {
            times[i] = markers.getDouble(i) / 48.0;
            if (!finite(times[i]) || times[i] < 0 || (i > 0 && times[i] < times[i - 1])) {
                throw new IOException("节拍标记无效，第 " + (i + 1) + " 项");
            }
        }
        double videoStartTime = structure.getDouble("videoStartTime");
        if (!finite(videoStartTime) || Math.abs(videoStartTime) > 120) {
            throw new IOException("视频起始时间无效");
        }
        double startBeat = structure.optDouble("startBeat", 0);
        double firstBeatMs = times[1] - times[0];
        double countIn = Math.abs(startBeat) * firstBeatMs;
        // Some binary tracks leave videoStartTime at zero and supply the count-in in beats.
        boolean inferred = binary && !structure.optBoolean("hasExtendedTiming")
                && videoStartTime == 0 && startBeat < 0;
        if (inferred && (!finite(countIn) || countIn < 1 || countIn > 120_000)) {
            throw new IOException("无法从二进制时间轴的倒数节拍确定前奏时长");
        }
        return new MusicTimeline(times, videoStartTime, Math.round(countIn), inferred);
    }

    private static boolean finite(double value) {
        return !Double.isInfinite(value) && !Double.isNaN(value);
    }
}
