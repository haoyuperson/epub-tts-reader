package com.tingshu.reader.book.txt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChapterHeadingsTest {

    @Test
    fun recognisesChineseHeadings() {
        listOf(
            "第一章", "第一章 少年", "第一章少年", "第十二章：重逢", "第一百零八回 忠义堂", "第两千三百章 终局",
            "第001章 开端", "第１２章 全角数字", "第三卷 风云", "第四节 课外", "第五篇", "第壹章 大写数字",
            "正文 第一章 开始", "卷一 初入江湖", "序章", "序 言", "楔子", "引子：旧事", "尾声", "后记", "番外",
            "番外一 小时候", "番外篇 春节", "终章 归来", "完本感言", "第一章 少年，你好",
        ).forEach { line -> assertEquals(line, line.replace('　', ' '), ChapterHeadings.match(line)) }
    }

    @Test
    fun recognisesEnglishHeadings() {
        listOf(
            "Chapter 1", "CHAPTER 12", "Chapter IV", "chapter iv. The Storm", "Chapter One", "Chapter Twenty-One",
            "Part 2", "Book III", "Prologue", "EPILOGUE", "Preface", "Introduction: How it began",
        ).forEach { line -> assertEquals(line, line, ChapterHeadings.match(line)) }
    }

    @Test
    fun normalisesWhitespace() {
        assertEquals("第二章 出发", ChapterHeadings.match("第二章　　出发"))
    }

    @Test
    fun rejectsProse() {
        listOf(
            "第二天，他早早地起了床。",
            "第三节课上，老师讲了一个故事",
            "第一章的内容讲的是他小时候的事情，我们都很喜欢这一部分，大家觉得写得非常好非常好非常好",
            "序幕拉开了，演员们走上舞台。",
            "尾声中的那段话让人难忘。",
            "第一次见面",
            "Chapters are hard to write.",
            "Part of the problem was money.",
            "The prologue was long.",
            "",
            "春天来了。",
        ).forEach { line -> assertNull(line, ChapterHeadings.match(line)) }
    }
}
