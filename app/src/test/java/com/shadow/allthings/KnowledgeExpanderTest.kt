package com.shadow.allthings

import com.shadow.allthings.data.KnowledgeExpander
import com.shadow.allthings.data.KnowledgeLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 七大知识库扩容的分流规则：必须可预测、可复现，否则扩进去的条目会串库。 */
class KnowledgeExpanderTest {

    @Test
    fun classify_programming() {
        assertEquals(
            KnowledgeLibrary.PROGRAMMING,
            KnowledgeExpander.classify("怎么用 Python 读一个文本文件？", "用 open() 打开后 read() 即可，记得 with 语句")
        )
    }

    @Test
    fun classify_game() {
        assertEquals(
            KnowledgeLibrary.GAME,
            KnowledgeExpander.classify("这个副本用什么阵容打比较好？", "建议带一个治疗角色")
        )
    }

    @Test
    fun classify_troubleshooting() {
        assertEquals(
            KnowledgeLibrary.TROUBLESHOOTING,
            KnowledgeExpander.classify("手机老是闪退怎么办？", "先清缓存，再排查最近安装的应用")
        )
    }

    @Test
    fun classify_firstRuleWins() {
        // 同时含「代码」和「游戏」时，按规则顺序归到编程库
        assertEquals(
            KnowledgeLibrary.PROGRAMMING,
            KnowledgeExpander.classify("游戏里的代码怎么改", "改配置文件里的数值")
        )
    }

    @Test
    fun classify_unrelatedReturnsNull() {
        assertNull(KnowledgeExpander.classify("今天天气不错", "适合出门走走"))
    }
}
