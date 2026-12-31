package io.github.sdnasdas.wallswitch;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 把 MP4 **视频轨**的编辑列表（elst）归零：{@code media_time} 不是 0 时改成 0。
 *
 * <p>为什么需要它：有些厂商/平台转出来的 mp4 会在视频轨上写一条编辑列表，
 * 意思是「呈现从媒体的第 media_time 秒开始、持续 segment_duration 秒」。
 * 正常情况下 media_time=0（从头播）；一旦它不是 0，而媒体本身又没有那么多余量，
 * 呈现区间就会越出媒体末尾 —— 越界的那部分根本没有素材。
 *
 * <p>越界的直接后果：Android 的 MP4 解析器（平台的 {@code MediaExtractor} /
 * {@code MediaMetadataRetriever}，以及 media3 的 {@code Mp4Extractor}）默认**认编辑列表**，
 * 于是它们给出的「可播区间」比 mvhd 声称的整段时长短。App 这边如果还按 mvhd 的时长
 * 去取帧，就会取到媒体之外的时间点，{@code getScaledFrameAtTime} 返回 null，
 * 导入直接失败（真样本：媒体 12.4s、elst 写「从第 6 秒播 12.4 秒」，实际只有 6.4s 画面）。
 *
 * <p>本类做的事很窄：**只改值、不改长度**。把 {@code media_time} 那 4 字节写成 0，
 * box 长度、{@code stco} 偏移、{@code mdat} 位置全都不动，文件仍是合法 mp4；
 * 改完之后呈现区间 = media[0, segment_duration)，媒体盖得住，三边（平台解析器 /
 * 取帧器 / media3）看到的是同一条时间轴，也就是媒体的原始时间轴。
 *
 * <p>只处理「单条 elst、media_time>0」这一种最常见也最可验证的情况：
 * 多条 elst（含 {@code media_time=-1} 的空编辑）要改就得动 box 长度、连累
 * {@code mdat} 偏移，不碰；改了仍然越界的也不碰 —— 这两种交给调用方降级处理。
 *
 * <p>本类**只用 java.io**，不 import 任何 android 类型，
 * 因此单测能直接编译这份真源码来跑断言，而不是复刻一份算式（复刻就有两处定义、就会漂）。
 */
public final class Mp4EditListFix {

    /** 归零的结果。 */
    public enum State {
        /** 视频轨有 media_time>0 的编辑列表，已就地改写成 0。 */
        NORMALIZED,
        /** 本来就没有要处理的编辑列表（没有 elst，或 media_time 本来就是 0）。 */
        PLAIN,
        /** 有编辑列表但改不动（多条、空编辑、或改了仍然越界）。 */
        UNFIXABLE,
        /** 文件读不了 / 写不了 / 不是 mp4。 */
        FAILED
    }

    /** 归零结果 + 给日志看的短原因（{@link State#UNFIXABLE} 时有值）。 */
    public static final class Result {
        public final State state;
        public final String reason;

        Result(State state, String reason) {
            this.state = state;
            this.reason = reason;
        }
    }

    /** 时间对齐的容差：半秒。帧率再低也远小于它，用来吸收 timescale 取整误差。 */
    private static final double TOLERANCE_SECONDS = 0.5;

    private Mp4EditListFix() {
    }

    /**
     * 把视频轨编辑列表的 {@code media_time} 归零。
     *
     * @param file 要改的文件（必须是 App 自己那份可写副本）
     * @return 归零结果；{@link State#FAILED} 时文件没有被改过
     */
    public static Result normalizeVideoEditList(File file) {
        if (file == null || !file.isFile() || !file.canWrite()) {
            return new Result(State.FAILED, "文件不可写");
        }
        try (RandomAccessFile in = new RandomAccessFile(file, "rw")) {
            long size = in.length();
            Box moov = null;
            for (Box box : boxes(in, 0, size)) {
                if ("moov".equals(box.type)) {
                    moov = box;
                    break;
                }
            }
            if (moov == null) {
                return new Result(State.PLAIN, null);
            }
            long movieTimescale = 0;
            double movieSeconds = 0;
            for (Box box : boxes(in, moov.payloadStart(), moov.payloadEnd())) {
                if ("mvhd".equals(box.type)) {
                    long[] head = readTimescaleDuration(in, box);
                    movieTimescale = head[0];
                    movieSeconds = movieTimescale > 0 ? head[1] / (double) movieTimescale : 0;
                }
            }
            if (movieTimescale <= 0) {
                return new Result(State.PLAIN, null);
            }
            for (Box trak : boxes(in, moov.payloadStart(), moov.payloadEnd())) {
                if (!"trak".equals(trak.type)) {
                    continue;
                }
                Track track = readTrack(in, trak);
                if (track == null || !"vide".equals(track.handler) || track.elst == null) {
                    continue;
                }
                if (track.timescale <= 0) {
                    return new Result(State.UNFIXABLE, "视频轨没有 mdhd");
                }
                Elst elst = readElst(in, track.elst);
                if (elst == null) {
                    return new Result(State.PLAIN, null);
                }
                if (elst.count != 1) {
                    // 多条（常见是「空编辑 + 正式编辑」）：改条目数要动 box 长度，不碰
                    return new Result(State.UNFIXABLE, "编辑列表有 " + elst.count + " 条");
                }
                if (elst.mediaTime < 0) {
                    return new Result(State.UNFIXABLE, "编辑列表是空编辑");
                }
                if (elst.mediaTime == 0) {
                    return new Result(State.PLAIN, null);
                }
                double segmentSeconds = elst.segmentDuration / (double) movieTimescale;
                double trackSeconds = track.duration / (double) track.timescale;
                // 归零后呈现区间是 media[0, segmentDuration)，媒体得盖得住它
                if (segmentSeconds > trackSeconds + TOLERANCE_SECONDS) {
                    return new Result(State.UNFIXABLE, "呈现区间超出媒体");
                }
                // 电影时长（mvhd）要跟呈现区间对得上：App 取的时长就是它，
                // 对不上时它会比实际画面长，取帧又会落到媒体之外
                if (Math.abs(movieSeconds - segmentSeconds) > TOLERANCE_SECONDS) {
                    return new Result(State.UNFIXABLE, "电影时长与呈现区间对不上");
                }
                if (!writeZero(in, elst.mediaTimeOffset, elst.version == 1)) {
                    return new Result(State.FAILED, "写回失败");
                }
                return new Result(State.NORMALIZED, null);
            }
            return new Result(State.PLAIN, null);
        } catch (Exception | OutOfMemoryError e) {
            return new Result(State.FAILED, e.getClass().getSimpleName());
        }
    }

    // ---- 容器解析（小工具，够用即可） ----------------------------------------------------

    /** 一个 box：文件内起点、总长（含头）、头长、类型。 */
    private static final class Box {
        final long start;
        final long size;
        final long header;
        final String type;

        Box(long start, long size, long header, String type) {
            this.start = start;
            this.size = size;
            this.header = header;
            this.type = type;
        }

        long payloadStart() {
            return start + header;
        }

        long payloadEnd() {
            return start + size;
        }
    }

    /** 一条视频轨里我们要的几样东西。 */
    private static final class Track {
        String handler = "";
        long timescale;
        long duration;
        Box elst;
    }

    /** 一条 elst 条目（这里只取第一条，够用即可）。 */
    private static final class Elst {
        int version;
        int count;
        long segmentDuration;
        long mediaTime;
        long mediaTimeOffset;
    }

    /** 列出 [from, to) 区间里的 box；遇到坏数据就停在那儿，不抛。 */
    private static List<Box> boxes(RandomAccessFile in, long from, long to) throws IOException {
        List<Box> out = new ArrayList<>();
        long offset = from;
        while (offset + 8 <= to) {
            in.seek(offset);
            long size = Integer.toUnsignedLong(in.readInt());
            String type = type(in.readInt());
            long header = 8;
            if (size == 1) {
                if (offset + 16 > to) {
                    break;
                }
                size = in.readLong();
                header = 16;
            } else if (size == 0) {
                size = to - offset;
            }
            if (size < header || offset + size > to) {
                break;
            }
            out.add(new Box(offset, size, header, type));
            offset += size;
        }
        return out;
    }

    /** 读一条轨道的 hdlr / mdhd / edts→elst。 */
    private static Track readTrack(RandomAccessFile in, Box trak) throws IOException {
        Track track = new Track();
        for (Box box : boxes(in, trak.payloadStart(), trak.payloadEnd())) {
            if ("edts".equals(box.type)) {
                for (Box child : boxes(in, box.payloadStart(), box.payloadEnd())) {
                    if ("elst".equals(child.type)) {
                        track.elst = child;
                    }
                }
            } else if ("mdia".equals(box.type)) {
                for (Box child : boxes(in, box.payloadStart(), box.payloadEnd())) {
                    if ("hdlr".equals(child.type)) {
                        byte[] payload = read(in, child, 12);
                        if (payload.length >= 12) {
                            track.handler = new String(payload, 8, 4, StandardCharsets.ISO_8859_1);
                        }
                    } else if ("mdhd".equals(child.type)) {
                        long[] head = readTimescaleDuration(in, child);
                        track.timescale = head[0];
                        track.duration = head[1];
                    }
                }
            }
        }
        return track;
    }

    /** 读 mvhd / mdhd 的 (timescale, duration)。 */
    private static long[] readTimescaleDuration(RandomAccessFile in, Box box) throws IOException {
        byte[] payload = read(in, box, 32);
        if (payload.length < 20) {
            return new long[]{0, 0};
        }
        int version = payload[0] & 0xFF;
        if (version == 1) {
            if (payload.length < 32) {
                return new long[]{0, 0};
            }
            return new long[]{u32(payload, 20), u64(payload, 24)};
        }
        return new long[]{u32(payload, 12), u32(payload, 16)};
    }

    /** 读 elst 的第一条条目。 */
    private static Elst readElst(RandomAccessFile in, Box box) throws IOException {
        byte[] payload = read(in, box, 64);
        if (payload.length < 8) {
            return null;
        }
        Elst elst = new Elst();
        elst.version = payload[0] & 0xFF;
        elst.count = (int) u32(payload, 4);
        if (elst.count < 1) {
            return null;
        }
        if (elst.version == 1) {
            if (payload.length < 28) {
                return null;
            }
            elst.segmentDuration = u64(payload, 8);
            elst.mediaTime = u64(payload, 16);
            elst.mediaTimeOffset = box.payloadStart() + 16;
        } else {
            if (payload.length < 20) {
                return null;
            }
            elst.segmentDuration = u32(payload, 8);
            // media_time 是有符号的：-1 表示「空编辑」（这段没有媒体）
            elst.mediaTime = (int) u32(payload, 12);
            elst.mediaTimeOffset = box.payloadStart() + 12;
        }
        return elst;
    }

    /** 把 media_time 写成 0 并复核；写不动就当失败（不能当成改好了）。 */
    private static boolean writeZero(RandomAccessFile in, long offset, boolean wide) throws IOException {
        in.seek(offset);
        if (wide) {
            in.writeLong(0L);
            in.seek(offset);
            return in.readLong() == 0L;
        }
        in.writeInt(0);
        in.seek(offset);
        return in.readInt() == 0;
    }

    private static byte[] read(RandomAccessFile in, Box box, int max) throws IOException {
        int length = (int) Math.max(0, Math.min(box.size - box.header, max));
        byte[] data = new byte[length];
        in.seek(box.payloadStart());
        in.readFully(data);
        return data;
    }

    private static String type(int value) {
        return new String(new byte[]{
                (byte) ((value >>> 24) & 0xFF),
                (byte) ((value >>> 16) & 0xFF),
                (byte) ((value >>> 8) & 0xFF),
                (byte) (value & 0xFF)}, StandardCharsets.ISO_8859_1);
    }

    private static long u32(byte[] data, int offset) {
        return ((long) (data[offset] & 0xFF) << 24)
                | ((data[offset + 1] & 0xFF) << 16)
                | ((data[offset + 2] & 0xFF) << 8)
                | (data[offset + 3] & 0xFF);
    }

    private static long u64(byte[] data, int offset) {
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value = (value << 8) | (data[offset + i] & 0xFF);
        }
        return value;
    }
}
