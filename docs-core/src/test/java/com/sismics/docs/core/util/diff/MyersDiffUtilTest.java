package com.sismics.docs.core.util.diff;

import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Unit and randomized property tests for {@link MyersDiffUtil}.
 */
public class MyersDiffUtilTest {

    @Test
    public void testBasicInsertDeleteModifyAndInlineCjkHighlights() {
        List<String> base = List.of(
                "第一章 專案範圍",
                "預算金額：新台幣 100,000 元",
                "舊備註行（將刪除）",
                "結尾簽核"
        );
        List<String> target = List.of(
                "第一章 專案範圍",
                "預算金額：新台幣 150,000 元",
                "新增越南文備註：Báo cáo",
                "新增日文備註：テスト",
                "結尾簽核"
        );

        MyersDiffUtil.TextDiffResult res = MyersDiffUtil.computeTextDiff(base, target, 2000);
        Assert.assertFalse(res.highChurn);
        Assert.assertFalse(res.diffTruncated);
        Assert.assertEquals(2, res.unchangedCount);
        Assert.assertEquals(2, res.modifiedCount); // budget line + old note paired with first added line
        Assert.assertEquals(1, res.addedCount);    // second added line
        Assert.assertEquals(0, res.removedCount);

        // Verify inline highlight on modified budget line reconstructs exact old & new strings
        MyersDiffUtil.TextDiffLine modLine = res.lines.stream()
                .filter(l -> l.op == MyersDiffUtil.OpType.MODIFY && l.baseText.contains("100,000"))
                .findFirst().orElseThrow();
        StringBuilder rebuiltBase = new StringBuilder();
        for (MyersDiffUtil.InlineSpan s : modLine.baseSpans) {
            rebuiltBase.append(s.text);
        }
        StringBuilder rebuiltTarget = new StringBuilder();
        for (MyersDiffUtil.InlineSpan s : modLine.targetSpans) {
            rebuiltTarget.append(s.text);
        }
        Assert.assertEquals(modLine.baseText, rebuiltBase.toString());
        Assert.assertEquals(modLine.targetText, rebuiltTarget.toString());
        Assert.assertTrue(modLine.baseSpans.stream().anyMatch(s -> s.op == MyersDiffUtil.OpType.DELETE && s.text.contains("0")));
        Assert.assertTrue(modLine.targetSpans.stream().anyMatch(s -> s.op == MyersDiffUtil.OpType.INSERT && s.text.contains("5")));
    }

    @Test
    public void testHighChurnThresholdAbove70Percent() {
        List<String> base = new ArrayList<>();
        List<String> target = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            base.add("line-" + i);
            target.add(i < 20 ? ("line-" + i) : ("rewritten-" + i));
        }
        MyersDiffUtil.TextDiffResult res = MyersDiffUtil.computeTextDiff(base, target, 2000);
        Assert.assertTrue("Expected changeRatio > 0.70 but got " + res.changeRatio, res.changeRatio > 0.70);
        Assert.assertTrue(res.highChurn);
    }

    @Test
    public void testTruncationAtMaxDiffItems() {
        List<String> base = new ArrayList<>();
        List<String> target = new ArrayList<>();
        for (int i = 0; i < 2500; i++) {
            base.add("old-" + i);
            target.add("new-" + i);
        }
        MyersDiffUtil.TextDiffResult res = MyersDiffUtil.computeTextDiff(base, target, 2000);
        Assert.assertTrue(res.diffTruncated);
        Assert.assertEquals(2500, res.totalDiffItems);
        long emittedDiffs = res.lines.stream()
                .filter(l -> l.op == MyersDiffUtil.OpType.MODIFY || l.op == MyersDiffUtil.OpType.DELETE || l.op == MyersDiffUtil.OpType.INSERT)
                .count();
        Assert.assertEquals(2000, emittedDiffs);
    }

    @Test
    public void testMaxDFallbackProducesValidReconstruction() {
        List<String> base = new ArrayList<>();
        List<String> target = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            base.add("A-" + i);
            target.add("B-" + i);
        }
        MyersDiffUtil.MyersRawResult raw = MyersDiffUtil.diffLists(base, target, 10);
        Assert.assertTrue("Expected fallback when edit distance exceeds maxD", raw.fallbackUsed);
        assertEditScriptReconstructsTarget(base, target, raw.ops);
    }

    @Test
    public void testRandomizedMyersPropertyFuzz() {
        Random rnd = new Random(20261225L);
        String[] alphabet = new String[]{"A", "B", "C", "D", "E", "繁中", "日本語", "TiếngViệt"};
        for (int trial = 0; trial < 150; trial++) {
            int n = rnd.nextInt(40);
            int m = rnd.nextInt(40);
            List<String> base = new ArrayList<>(n);
            List<String> target = new ArrayList<>(m);
            for (int i = 0; i < n; i++) {
                base.add(alphabet[rnd.nextInt(alphabet.length)]);
            }
            for (int j = 0; j < m; j++) {
                target.add(alphabet[rnd.nextInt(alphabet.length)]);
            }
            MyersDiffUtil.MyersRawResult raw = MyersDiffUtil.diffLists(base, target, 200);
            assertEditScriptReconstructsTarget(base, target, raw.ops);
        }
    }

    private static <T> void assertEditScriptReconstructsTarget(List<T> base, List<T> target, List<MyersDiffUtil.EditOp> ops) {
        List<T> rebuiltBase = new ArrayList<>();
        List<T> rebuiltTarget = new ArrayList<>();
        for (MyersDiffUtil.EditOp op : ops) {
            if (op.op == MyersDiffUtil.OpType.EQUAL) {
                Assert.assertEquals(base.get(op.baseIndex), target.get(op.targetIndex));
                rebuiltBase.add(base.get(op.baseIndex));
                rebuiltTarget.add(target.get(op.targetIndex));
            } else if (op.op == MyersDiffUtil.OpType.DELETE) {
                rebuiltBase.add(base.get(op.baseIndex));
            } else if (op.op == MyersDiffUtil.OpType.INSERT) {
                rebuiltTarget.add(target.get(op.targetIndex));
            }
        }
        Assert.assertEquals(base, rebuiltBase);
        Assert.assertEquals(target, rebuiltTarget);
    }
}
