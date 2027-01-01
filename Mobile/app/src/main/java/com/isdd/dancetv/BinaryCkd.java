package com.isdd.dancetv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Normalizes cooked binary music and timeline records to the existing player schema. */
final class BinaryCkd {
    private static final int ACTOR = 0x1b857bce;
    private static final int MUSIC_TRACK = 0x02883a7e;
    private static final int TAPE = 0x9e845460;
    private static final int MOTION = 0x955384a1;
    private static final int PICTOGRAM = 0x52ec8962;
    private static final int GOLD_EFFECT = 0xfd69b110;
    private static final int KARAOKE = 0x68552a41;

    private BinaryCkd() { }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    static JSONObject musicTrack(byte[] data) throws Exception {
        Reader input = new Reader(data);
        input.require(input.at(0) == 1 && input.at(8) == ACTOR && input.at(48) == MUSIC_TRACK,
                "无效的音乐时间轴头部");
        input.skip(64);
        int numberOfMarkers = input.count(100000);
        input.require(numberOfMarkers >= 2, "缺少节拍标记");
        JSONArray markers = new JSONArray();
        long previous = -1;
        for (int i = 0; i < numberOfMarkers; i++) {
            long marker = input.unsigned();
            input.require(marker >= previous, "节拍标记顺序错误");
            markers.put(marker);
            previous = marker;
        }
        int signatures = input.count(10000);
        input.skip(signatures * 12);
        int sections = input.count(10000);
        for (int i = 0; i < sections; i++) {
            input.skip(12);
            input.string();
        }
        int startBeat = input.integer();
        long endBeat = input.unsigned();
        float videoStartTime = input.decimal();
        float volume;
        boolean extendedTiming = input.at(52) == 0x118 && input.at(56) == 0x100 && input.at(60) == 0xc0;
        if (extendedTiming) {
            // This layout keeps a six-byte field between the legacy timing slot and the
            // actual video start. Three preview markers separate that start from volume.
            input.skip(6);
            videoStartTime = input.decimal();
            input.skip(12);
            volume = input.decimal();
        } else {
            volume = input.decimal();
        }
        input.require(finite(videoStartTime) && Math.abs(videoStartTime) <= 120,
                "视频起始时间无效");
        JSONObject structure = new JSONObject()
                .put("markers", markers)
                .put("startBeat", startBeat)
                .put("endBeat", endBeat)
                .put("videoStartTime", videoStartTime)
                .put("hasExtendedTiming", extendedTiming);
        if (finite(volume)) structure.put("volume", volume);
        return new JSONObject().put("COMPONENTS", new JSONArray().put(
                new JSONObject().put("trackData", new JSONObject().put("structure", structure))));
    }

    static JSONObject timeline(byte[] data, boolean karaoke) throws Exception {
        Reader input = new Reader(data);
        input.require(input.at(0) == 1 && input.at(8) == TAPE, "无效的舞谱头部");
        input.skip(16);
        int recordCount = input.count(100000);
        JSONArray clips = new JSONArray();
        for (int i = 0; i < recordCount; i++) {
            int type = input.integer();
            int recordSize = input.integer();
            long id = input.unsigned();
            long track = input.unsigned();
            int active = input.integer();
            int start = input.integer();
            int duration = input.integer();
            input.require(duration >= 0, "动作时长无效");
            JSONObject clip = new JSONObject().put("Id", id).put("TrackId", track)
                    .put("IsActive", active).put("StartTime", start).put("Duration", duration);
            if (karaoke && type == KARAOKE) {
                float pitch = input.decimal();
                String lyric = input.string();
                int lineEnd;
                if (recordSize >= 80) {
                    lineEnd = input.integer();
                    input.skip(16);
                } else {
                    input.skip(4);
                    lineEnd = input.integer();
                }
                clip.put("__class", "KaraokeClip").put("Lyrics", lyric).put("IsEndOfLine", lineEnd);
                if (finite(pitch)) clip.put("Pitch", pitch);
            } else if (!karaoke && type == MOTION) {
                String path = input.path();
                int gold = input.integer();
                int coach = input.integer();
                int move = input.integer();
                input.skip(16);
                int platforms = input.count(128);
                for (int p = 0; p < platforms; p++) {
                    input.skip(4);
                    input.skip(input.count(65536));
                }
                clip.put("__class", "MotionClip").put("ClassifierPath", path)
                        .put("GoldMove", gold).put("CoachId", coach).put("MoveType", move);
            } else if (!karaoke && type == PICTOGRAM) {
                String path = input.path();
                int coachCount = input.integer();
                clip.put("__class", "PictogramClip").put("PictoPath", path).put("CoachCount", coachCount);
            } else if (!karaoke && type == GOLD_EFFECT) {
                clip.put("__class", "GoldEffectClip").put("EffectType", input.integer());
            } else {
                throw new IOException("暂不支持的舞谱记录 " + Integer.toHexString(type)
                        + "（第 " + (i + 1) + " 项）");
            }
            clips.put(clip);
        }
        return new JSONObject().put("Clips", clips);
    }

    private static final class Reader {
        private final ByteBuffer data;

        Reader(byte[] bytes) {
            data = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        }

        void require(boolean condition, String message) throws IOException {
            if (!condition) throw new IOException(message + "（位置 " + data.position() + "）");
        }

        int at(int position) throws IOException {
            require(position >= 0 && position <= data.limit() - 4, "二进制头部不完整");
            return data.getInt(position);
        }

        int integer() throws IOException {
            require(data.remaining() >= 4, "二进制数据不完整");
            return data.getInt();
        }

        long unsigned() throws IOException { return integer() & 0xffffffffL; }

        float decimal() throws IOException { return Float.intBitsToFloat(integer()); }

        int count(int maximum) throws IOException {
            int value = integer();
            require(value >= 0 && value <= maximum, "二进制数量超出范围");
            return value;
        }

        void skip(int length) throws IOException {
            require(length >= 0 && length <= data.remaining(), "二进制数据越界");
            data.position(data.position() + length);
        }

        String string() throws IOException {
            int length = count(65536);
            require(length <= data.remaining(), "字符串不完整");
            byte[] text = new byte[length];
            data.get(text);
            return new String(text, StandardCharsets.UTF_8);
        }

        String path() throws IOException {
            String filename = string();
            String directory = string();
            skip(8);
            return directory + filename;
        }
    }
}
