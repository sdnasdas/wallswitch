package io.github.sdnasdas.wallswitch;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * {@link Mp4EditListFix} 的断言。
 *
 * <p>夹具直接造带 elst 的小 mp4：只造解析真正用到的那几个 box
 * （moov → mvhd、trak → edts/elst + mdia → mdhd/hdlr），
 * 不用造完整的 stbl/mdat —— 要验的是「归零只改那 4 字节、其它字节一字不动」。
 */
public class Mp4EditListFixTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void zeroesShiftedVideoEditListAndTouchesNothingElse() throws Exception {
        File file = folder.newFile("shifted.mp4");
        byte[] before = mp4(videoTrack(12400, 6000, 90000, 1116000));
        Files.write(file.toPath(), before);
        int offset = indexOf(before, intBytes(6000));
        assertTrue("夹具里应该能找到 media_time", offset > 0);

        Mp4EditListFix.Result result = Mp4EditListFix.normalizeVideoEditList(file);
        assertEquals(Mp4EditListFix.State.NORMALIZED, result.state);

        byte[] after = Files.readAllBytes(file.toPath());
        assertEquals("长度不能变（只改值不改 box 长度）", before.length, after.length);
        assertEquals("media_time 要被写成 0", 0, intAt(after, offset));
        // 4 字节之外必须一字不动
        byte[] expected = before.clone();
        System.arraycopy(intBytes(0), 0, expected, offset, 4);
        assertArrayEquals("除 media_time 外整个文件都得一样", expected, after);
    }

    @Test public void keepsEmptyEditUntouched() throws Exception {
        File file = folder.newFile("empty-edit.mp4");
        byte[] before = mp4(videoTrack(12400, -1, 90000, 1116000));
        Files.write(file.toPath(), before);

        Mp4EditListFix.Result result = Mp4EditListFix.normalizeVideoEditList(file);
        assertEquals(Mp4EditListFix.State.UNFIXABLE, result.state);
        assertArrayEquals("空编辑不能改（改条目数会动 box 长度）",
                before, Files.readAllBytes(file.toPath()));
    }

    @Test public void refusesWhenZeroingWouldStillOverrunTheMedia() throws Exception {
        // 媒体只有 6 秒，编辑列表却要播 12.4 秒：归零后呈现区间仍然越界，不能改
        File file = folder.newFile("overrun.mp4");
        byte[] before = mp4(videoTrack(12400, 6000, 90000, 540000));
        Files.write(file.toPath(), before);

        Mp4EditListFix.Result result = Mp4EditListFix.normalizeVideoEditList(file);
        assertEquals(Mp4EditListFix.State.UNFIXABLE, result.state);
        assertArrayEquals(before, Files.readAllBytes(file.toPath()));
    }

    @Test public void plainVideoWithoutEditListIsLeftAlone() throws Exception {
        File file = folder.newFile("plain.mp4");
        byte[] before = mp4(videoTrack(0, null, 90000, 1116000));
        Files.write(file.toPath(), before);

        Mp4EditListFix.Result result = Mp4EditListFix.normalizeVideoEditList(file);
        assertEquals(Mp4EditListFix.State.PLAIN, result.state);
        assertArrayEquals(before, Files.readAllBytes(file.toPath()));
    }

    @Test public void audioEditListIsNeverTouched() throws Exception {
        // 音轨那条 elst 是 AAC priming（media_time=1024），不能归零
        File file = folder.newFile("audio.mp4");
        byte[] before = mp4(videoTrack(0, null, 90000, 1116000), audioTrack(11402, 1024));
        Files.write(file.toPath(), before);
        int offset = indexOf(before, intBytes(1024));
        assertTrue(offset > 0);

        Mp4EditListFix.Result result = Mp4EditListFix.normalizeVideoEditList(file);
        assertEquals(Mp4EditListFix.State.PLAIN, result.state);
        assertArrayEquals(before, Files.readAllBytes(file.toPath()));
        assertEquals("音轨的 media_time 不能动", 1024, intAt(Files.readAllBytes(file.toPath()), offset));
    }

    // ---- 夹具 ---------------------------------------------------------------------------

    /**
     * 一条视频轨；{@code elstMediaTime} 为 null 表示这条轨不带 elst，
     * 传 -1 表示带一条「空编辑」（media_time=-1）。
     */
    private static byte[] videoTrack(int segmentDuration, Integer elstMediaTime,
                                     int mediaTimescale, int mediaDuration) {
        return track("vide", mediaTimescale, mediaDuration, elstMediaTime, segmentDuration);
    }

    private static byte[] audioTrack(int segmentDuration, int elstMediaTime) {
        return track("soun", 44100, 502828, elstMediaTime, segmentDuration);
    }

    private static byte[] track(String handler, int mediaTimescale, int mediaDuration,
                                Integer elstMediaTime, int segmentDuration) {
        byte[] mdia = box("mdia",
                box("mdhd", intBytes(0), intBytes(0), intBytes(0),
                        intBytes(mediaTimescale), intBytes(mediaDuration)),
                box("hdlr", intBytes(0), intBytes(0), handler.getBytes(StandardCharsets.US_ASCII),
                        new byte[12]));
        byte[] payload = mdia;
        if (elstMediaTime != null) {
            payload = concat(box("edts", box("elst", intBytes(0), intBytes(1),
                    intBytes(segmentDuration), intBytes(elstMediaTime),
                    shortBytes(1), shortBytes(0))), mdia);
        }
        return box("trak", payload);
    }

    /** 造一个 mp4：ftyp + moov（mvhd + 各条轨）。 */
    private static byte[] mp4(byte[]... tracks) {
        byte[] moovPayload = concat(box("mvhd", intBytes(0), intBytes(0), intBytes(0),
                intBytes(1000), intBytes(12400)), concat(tracks));
        return concat(box("ftyp", "isom".getBytes(StandardCharsets.US_ASCII), intBytes(0),
                "isom".getBytes(StandardCharsets.US_ASCII), "avc1".getBytes(StandardCharsets.US_ASCII)),
                box("moov", moovPayload));
    }

    private static byte[] box(String type, byte[]... parts) {
        int size = 8;
        for (byte[] part : parts) {
            size += part.length;
        }
        ByteBuffer buffer = ByteBuffer.allocate(size);
        buffer.putInt(size).put(type.getBytes(StandardCharsets.US_ASCII));
        for (byte[] part : parts) {
            buffer.put(part);
        }
        return buffer.array();
    }

    private static byte[] concat(byte[]... parts) {
        int size = 0;
        for (byte[] part : parts) {
            size += part.length;
        }
        ByteBuffer buffer = ByteBuffer.allocate(size);
        for (byte[] part : parts) {
            buffer.put(part);
        }
        return buffer.array();
    }

    private static byte[] intBytes(int value) {
        return ByteBuffer.allocate(4).putInt(value).array();
    }

    private static byte[] shortBytes(int value) {
        return ByteBuffer.allocate(2).putShort((short) value).array();
    }

    private static int intAt(byte[] data, int offset) {
        return ByteBuffer.wrap(data, offset, 4).getInt();
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
