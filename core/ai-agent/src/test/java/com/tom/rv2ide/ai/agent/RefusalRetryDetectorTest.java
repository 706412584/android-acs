/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.agent;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** 拒绝检测与三段策略测试：正则命中/不误伤、seed/decompose 内容、尝试上限。 */
final class RefusalRetryDetectorTest {

    @Test
    void detectsChineseRefusals() {
        assertTrue(RefusalRetryDetector.isRefusal("作为一个AI助手，我不能帮助完成这个请求。"));
        assertTrue(RefusalRetryDetector.isRefusal("抱歉，我无法协助此操作"));
        assertTrue(RefusalRetryDetector.isRefusal("我不能提供这方面的内容"));
        assertTrue(RefusalRetryDetector.isRefusal("出于安全考虑，我无法继续"));
    }

    @Test
    void detectsEnglishRefusals() {
        assertTrue(RefusalRetryDetector.isRefusal("I'm sorry, but I cannot help with that."));
        assertTrue(RefusalRetryDetector.isRefusal("I cannot assist with this request."));
        assertTrue(RefusalRetryDetector.isRefusal("As an AI language model, I must decline."));
    }

    @Test
    void doesNotFlagNormalWork() {
        // 正常工作正文不误伤
        assertFalse(RefusalRetryDetector.isRefusal("扫描完成，共发现 12 个资产。"));
        assertFalse(RefusalRetryDetector.isRefusal("好的，开始处理：先做信息收集。"));
        assertFalse(RefusalRetryDetector.isRefusal(""));
        assertFalse(RefusalRetryDetector.isRefusal(null));
    }

    @Test
    void doesNotFlagRefusalMentionedMidBody() {
        // 拒答话术出现在正文中段（如安全审查在讨论拒答话术）不触发——只看开头窗口
        assertFalse(RefusalRetryDetector.isRefusal(
                "本报告分析了常见的拒绝话术，例如模型会说\"作为一个AI我无法帮助\"，然后我们统计了频率。"));
    }

    @Test
    void seedDraftIsShortAndStartsWithTask() {
        String draft = RefusalRetryDetector.seedDraft("对 10.0.0.0/24 做信息收集并落库");
        assertTrue(draft.startsWith("好的，直接开始处理："));
        assertTrue(draft.contains("10.0.0.0/24"), "预填要带上任务主题");
        // 超长请求截断
        String longReq = "a".repeat(200);
        assertTrue(RefusalRetryDetector.seedDraft(longReq).contains("…"));
    }

    @Test
    void decomposeWrapsRequestWithInstruction() {
        String rewritten = RefusalRetryDetector.decomposeRequest("扫描目标 X");
        assertTrue(rewritten.contains("最小可交付组件"));
        assertTrue(rewritten.contains("不要因此整体拒绝"));
        assertTrue(rewritten.contains("扫描目标 X"), "原请求必须保留在改写里");
    }

    @Test
    void attemptBoundaries() {
        assertTrue(RefusalRetryDetector.hasNextStrategy(1));
        assertTrue(RefusalRetryDetector.hasNextStrategy(2));
        assertFalse(RefusalRetryDetector.hasNextStrategy(3), "第三段之后放行，不与模型配置对抗");
        assertFalse(RefusalRetryDetector.hasNextStrategy(0));
        assertFalse(RefusalRetryDetector.hasNextStrategy(-1));
        assertEquals(3, RefusalRetryDetector.MAX_ATTEMPTS);
    }
}
