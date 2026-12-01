package com.belial.voicechanger.soundboard;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Soundboard & BGM Backing Track catalog + universal MediaCodec PCM decoder.
 * Decodes local MP3 / WAV / M4A / OGG / FLAC files into mono PCM16/Float32 for real-time
 * injection into both the local monitor engine and the system-wide belial_audiod daemon.
 */
public final class SoundboardManager {

    public static class SfxItem {
        public final int id;
        public final String icon;
        public final String name;
        public final int color;
        public final boolean isCustomSlot;

        public SfxItem(int id, String icon, String name, int color, boolean isCustomSlot) {
            this.id = id;
            this.icon = icon;
            this.name = name;
            this.color = color;
            this.isCustomSlot = isCustomSlot;
        }
    }

    public static class DecodedPcm {
        public final short[] monoPcm16;
        public final int sampleRate;

        public DecodedPcm(short[] monoPcm16, int sampleRate) {
            this.monoPcm16 = monoPcm16;
            this.sampleRate = sampleRate;
        }

        public float[] toFloats() {
            float[] f = new float[monoPcm16.length];
            for (int i = 0; i < monoPcm16.length; i++) {
                f[i] = monoPcm16[i] / 32768.0f;
            }
            return f;
        }
    }

    public static final SfxItem[] ALL_SLOTS = new SfxItem[]{
        new SfxItem(0, "📯", "空气喇叭", 0xFFFF2E63, false),
        new SfxItem(1, "🚨", "防空警报", 0xFFFF6E40, false),
        new SfxItem(2, "🤬", "哔—消音器", 0xFFFFD740, false),
        new SfxItem(3, "🔔", "经典叮咚", 0xFF00E5FF, false),
        new SfxItem(4, "🏆", "胜利号角", 0xFF00E676, false),
        new SfxItem(5, "⚡", "鬼畜电击", 0xFFE040FB, false),
        new SfxItem(6, "🤡", "滑稽下坠", 0xFFFF80AB, false),
        new SfxItem(7, "🔫", "战术三连发", 0xFF40C4FF, false),
        new SfxItem(8, "➕", "自定义槽位 1", 0xFF78909C, true),
        new SfxItem(9, "➕", "自定义槽位 2", 0xFF78909C, true),
        new SfxItem(10, "➕", "自定义槽位 3", 0xFF78909C, true),
        new SfxItem(11, "➕", "自定义槽位 4", 0xFF78909C, true)
    };

    private SoundboardManager() {}

    /**
     * Decode any Android-supported audio URI into mono 16-bit PCM, capped at maxSeconds to prevent OOM.
     */
    public static DecodedPcm decodeAudioToMonoPcm16(Context ctx, Uri uri, int maxSeconds) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(ctx, uri, null);
            int audioTrack = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i;
                    format = f;
                    break;
                }
            }
            if (audioTrack < 0 || format == null) {
                throw new IllegalArgumentException("未在所选文件中找到音频轨");
            }
            extractor.selectTrack(audioTrack);
            int sampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
            String mime = format.getString(MediaFormat.KEY_MIME);

            int maxMonoSamples = Math.max(sampleRate, sampleRate * Math.max(1, maxSeconds));
            short[] out = new short[Math.min(maxMonoSamples, 48000 * 180)];
            int outPos = 0;

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean sawInputEos = false;
            boolean sawOutputEos = false;

            while (!sawOutputEos && outPos < out.length) {
                if (!sawInputEos) {
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        if (inBuf != null) {
                            int read = extractor.readSampleData(inBuf, 0);
                            if (read < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                sawInputEos = true;
                            } else {
                                codec.queueInputBuffer(inIdx, 0, read, extractor.getSampleTime(), 0);
                                extractor.advance();
                            }
                        }
                    }
                }

                int outIdx = codec.dequeueOutputBuffer(info, 10000);
                if (outIdx >= 0) {
                    ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        ByteBuffer slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN);
                        int shortsAvail = info.size / 2;
                        if (channels >= 2) {
                            int frames = shortsAvail / channels;
                            for (int f = 0; f < frames && outPos < out.length; f++) {
                                int sum = 0;
                                for (int c = 0; c < channels; c++) {
                                    sum += slice.getShort();
                                }
                                out[outPos++] = (short) (sum / channels);
                            }
                        } else {
                            for (int s = 0; s < shortsAvail && outPos < out.length; s++) {
                                out[outPos++] = slice.getShort();
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        sawOutputEos = true;
                    }
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFmt = codec.getOutputFormat();
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                }
            }

            if (outPos == 0) {
                throw new IllegalStateException("解码音频失败：输出为空");
            }
            short[] trimmed = new short[outPos];
            System.arraycopy(out, 0, trimmed, 0, outPos);
            return new DecodedPcm(trimmed, sampleRate);
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Throwable ignored) {}
                try { codec.release(); } catch (Throwable ignored) {}
            }
            try { extractor.release(); } catch (Throwable ignored) {}
        }
    }
}
