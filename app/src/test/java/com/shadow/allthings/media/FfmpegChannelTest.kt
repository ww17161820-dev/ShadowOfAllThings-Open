package com.shadow.allthings.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FFmpeg 参数构造必须确定性可测：裁剪不重编码、缩放强制偶数、版本解析准确。 */
class FfmpegChannelTest {

    @Test
    fun `裁剪参数走 stream copy 不重编码`() {
        val args = FfmpegChannel.trimArgs("/tmp/in.mp4", "/tmp/out.mp4", 1_500L, 3_000L)
        assertTrue(args.contains("-c"))
        assertEquals("copy", args[args.indexOf("-c") + 1])
        assertEquals("1.500", args[args.indexOf("-ss") + 1])
        assertEquals("3.000", args[args.indexOf("-t") + 1])
        assertEquals("/tmp/in.mp4", args[args.indexOf("-i") + 1])
        assertEquals("/tmp/out.mp4", args.last())
    }

    @Test
    fun `缩放参数强制偶数分辨率`() {
        val args = FfmpegChannel.scaleArgs("/tmp/in.mp4", "/tmp/out.mp4", 721, 1081)
        val filter = args[args.indexOf("-vf") + 1]
        assertEquals("scale=720:1080", filter)
        assertTrue(args.contains("libx264"))
        assertTrue(args.contains("aac"))
    }

    @Test
    fun `抽音轨会去掉视频流`() {
        val args = FfmpegChannel.audioArgs("/tmp/in.mp4", "/tmp/out.m4a")
        assertTrue(args.contains("-vn"))
        assertEquals("/tmp/out.m4a", args.last())
    }

    @Test
    fun `版本号解析`() {
        assertEquals("6.1", FfmpegChannel.parseVersion("ffmpeg version 6.1 Copyright (c) 2000-2023"))
        assertEquals("n5.1.2-static", FfmpegChannel.parseVersion("ffmpeg version n5.1.2-static Copyright"))
        assertEquals("", FfmpegChannel.parseVersion("noise"))
    }
}
