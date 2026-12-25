package com.sismics.docs.core.util.diff;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Pure Java Myers O(ND) diff implementation with bounded edit-distance fallback,
 * inline character/token diff highlighting, high-churn detection (>70%), and item cap guardrails.
 */
public final class MyersDiffUtil {

    public static final int DEFAULT_MAX_D = 2000;
    public static final int MAX_DIFF_ITEMS = 2000;
    public static final int INLINE_MAX_CHARS = 2000;
    public static final double HIGH_CHURN_THRESHOLD = 0.70;
    public static final int FULL_TEXT_RESPONSE_THRESHOLD = 4000;
    public static final int DEFAULT_CONTEXT_LINES = 3;

    private MyersDiffUtil() {
    }

    public enum OpType {
        EQUAL,
        DELETE,
        INSERT,
        MODIFY,
        COLLAPSED
    }

    public static final class EditOp {
        public final OpType op;
        public final int baseIndex;   // 0-based or -1
        public final int targetIndex; // 0-based or -1

        public EditOp(OpType op, int baseIndex, int targetIndex) {
            this.op = op;
            this.baseIndex = baseIndex;
            this.targetIndex = targetIndex;
        }
    }

    public static final class InlineSpan {
        public final OpType op; // EQUAL, DELETE, INSERT
        public final String text;

        public InlineSpan(OpType op, String text) {
            this.op = op;
            this.text = text;
        }
    }

    public static final class TextDiffLine {
        public final OpType op; // EQUAL, DELETE, INSERT, MODIFY, COLLAPSED
        public final Integer baseLine;   // 1-based or null
        public final Integer targetLine; // 1-based or null
        public final String baseText;
        public final String targetText;
        public final List<InlineSpan> baseSpans;
        public final List<InlineSpan> targetSpans;
        public final int skippedCount; // only for COLLAPSED

        public TextDiffLine(OpType op, Integer baseLine, Integer targetLine,
                            String baseText, String targetText,
                            List<InlineSpan> baseSpans, List<InlineSpan> targetSpans,
                            int skippedCount) {
            this.op = op;
            this.baseLine = baseLine;
            this.targetLine = targetLine;
            this.baseText = baseText;
            this.targetText = targetText;
            this.baseSpans = baseSpans;
            this.targetSpans = targetSpans;
            this.skippedCount = skippedCount;
        }
    }

    public static final class TextDiffResult {
        public final List<TextDiffLine> lines;
        public final int baseCount;
        public final int targetCount;
        public final int addedCount;
        public final int removedCount;
        public final int modifiedCount;
        public final int unchangedCount;
        public final double changeRatio;
        public final boolean highChurn;
        public final boolean diffTruncated;
        public final int totalDiffItems;
        public final boolean fullTextIncluded;
        public final boolean fallbackAlgorithmUsed;

        public TextDiffResult(List<TextDiffLine> lines, int baseCount, int targetCount,
                              int addedCount, int removedCount, int modifiedCount, int unchangedCount,
                              double changeRatio, boolean highChurn,
                              boolean diffTruncated, int totalDiffItems,
                              boolean fullTextIncluded, boolean fallbackAlgorithmUsed) {
            this.lines = lines;
            this.baseCount = baseCount;
            this.targetCount = targetCount;
            this.addedCount = addedCount;
            this.removedCount = removedCount;
            this.modifiedCount = modifiedCount;
            this.unchangedCount = unchangedCount;
            this.changeRatio = changeRatio;
            this.highChurn = highChurn;
            this.diffTruncated = diffTruncated;
            this.totalDiffItems = totalDiffItems;
            this.fullTextIncluded = fullTextIncluded;
            this.fallbackAlgorithmUsed = fallbackAlgorithmUsed;
        }
    }

    public static final class MyersRawResult {
        public final List<EditOp> ops;
        public final boolean fallbackUsed;

        public MyersRawResult(List<EditOp> ops, boolean fallbackUsed) {
            this.ops = ops;
            this.fallbackUsed = fallbackUsed;
        }
    }

    /**
     * Computes a shortest edit script between {@code base} and {@code target} using Myers O(ND),
     * bounded by {@code maxD}. When the edit distance exceeds {@code maxD}, falls back to a safe
     * linear positional diff so CPU and heap stay strictly bounded.
     */
    public static <T> MyersRawResult diffLists(List<T> base, List<T> target, int maxD) {
        int n = base.size();
        int m = target.size();
        if (n == 0 && m == 0) {
            return new MyersRawResult(Collections.emptyList(), false);
        }
        if (n == 0) {
            List<EditOp> ops = new ArrayList<>(m);
            for (int j = 0; j < m; j++) {
                ops.add(new EditOp(OpType.INSERT, -1, j));
            }
            return new MyersRawResult(ops, false);
        }
        if (m == 0) {
            List<EditOp> ops = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                ops.add(new EditOp(OpType.DELETE, i, -1));
            }
            return new MyersRawResult(ops, false);
        }

        // Trim common prefix and suffix to dramatically shrink the Myers search window
        int prefix = 0;
        int minLen = Math.min(n, m);
        while (prefix < minLen && Objects.equals(base.get(prefix), target.get(prefix))) {
            prefix++;
        }
        int suffix = 0;
        while (suffix < (minLen - prefix)
                && Objects.equals(base.get(n - 1 - suffix), target.get(m - 1 - suffix))) {
            suffix++;
        }

        List<T> aMid = base.subList(prefix, n - suffix);
        List<T> bMid = target.subList(prefix, m - suffix);
        int midN = aMid.size();
        int midM = bMid.size();

        List<EditOp> midOps;
        boolean fallbackUsed = false;

        if (midN == 0 && midM == 0) {
            midOps = Collections.emptyList();
        } else if (midN == 0) {
            midOps = new ArrayList<>(midM);
            for (int j = 0; j < midM; j++) {
                midOps.add(new EditOp(OpType.INSERT, -1, prefix + j));
            }
        } else if (midM == 0) {
            midOps = new ArrayList<>(midN);
            for (int i = 0; i < midN; i++) {
                midOps.add(new EditOp(OpType.DELETE, prefix + i, -1));
            }
        } else {
            MyersRawResult midRes = runBoundedMyers(aMid, bMid, prefix, Math.max(1, maxD));
            midOps = midRes.ops;
            fallbackUsed = midRes.fallbackUsed;
        }

        List<EditOp> result = new ArrayList<>(prefix + midOps.size() + suffix);
        for (int i = 0; i < prefix; i++) {
            result.add(new EditOp(OpType.EQUAL, i, i));
        }
        result.addAll(midOps);
        for (int s = 0; s < suffix; s++) {
            int bi = n - suffix + s;
            int ti = m - suffix + s;
            result.add(new EditOp(OpType.EQUAL, bi, ti));
        }
        return new MyersRawResult(result, fallbackUsed);
    }

    private static boolean chooseDown(int[] prevV, int offset, int d, int k, int n, int m) {
        int downX = (k < d) ? prevV[offset + k + 1] : -1;
        boolean downValid = downX >= 0 && downX <= n && (downX - k) >= 0 && (downX - k) <= m;
        int rightX = (k > -d && prevV[offset + k - 1] >= 0) ? prevV[offset + k - 1] + 1 : -1;
        boolean rightValid = rightX >= 0 && rightX <= n && (rightX - k) >= 0 && (rightX - k) <= m;
        if (downValid && !rightValid) {
            return true;
        }
        if (!downValid && rightValid) {
            return false;
        }
        if (!downValid) {
            return true;
        }
        return downX > (rightX - 1);
    }

    private static <T> MyersRawResult runBoundedMyers(List<T> a, List<T> b, int indexOffset, int maxD) {
        int n = a.size();
        int m = b.size();
        int limitD = Math.min(n + m, maxD);
        int offset = limitD;
        int[] v = new int[2 * limitD + 1];
        Arrays.fill(v, -1);

        List<int[]> trace = new ArrayList<>(Math.min(limitD + 1, 256));

        // d = 0
        int x0 = 0;
        int y0 = 0;
        while (x0 < n && y0 < m && Objects.equals(a.get(x0), b.get(y0))) {
            x0++;
            y0++;
        }
        v[offset] = x0;
        trace.add(v.clone());

        int foundD = (x0 == n && y0 == m) ? 0 : -1;

        for (int d = 1; d <= limitD && foundD < 0; d++) {
            int[] prevV = trace.get(d - 1);
            int[] nextV = new int[2 * limitD + 1];
            Arrays.fill(nextV, -1);

            for (int k = -d; k <= d; k += 2) {
                int downX = (k < d) ? prevV[offset + k + 1] : -1;
                boolean downValid = downX >= 0 && downX <= n && (downX - k) >= 0 && (downX - k) <= m;
                int rightX = (k > -d && prevV[offset + k - 1] >= 0) ? prevV[offset + k - 1] + 1 : -1;
                boolean rightValid = rightX >= 0 && rightX <= n && (rightX - k) >= 0 && (rightX - k) <= m;
                if (!downValid && !rightValid) {
                    continue;
                }
                boolean down = chooseDown(prevV, offset, d, k, n, m);
                int x = down ? downX : rightX;
                int y = x - k;
                while (x < n && y < m && Objects.equals(a.get(x), b.get(y))) {
                    x++;
                    y++;
                }
                nextV[offset + k] = x;
                if (x == n && y == m) {
                    foundD = d;
                    break;
                }
            }
            trace.add(nextV);
        }

        if (foundD < 0) {
            return positionalFallback(a, b, indexOffset);
        }

        // Backtrack from (n, m) down to (0, 0)
        List<EditOp> reversed = new ArrayList<>(n + m);
        int x = n;
        int y = m;
        for (int d = foundD; d >= 1; d--) {
            int[] prevV = trace.get(d - 1);
            int k = x - y;
            boolean down = chooseDown(prevV, offset, d, k, n, m);
            int prevK = down ? k + 1 : k - 1;
            int prevX = prevV[offset + prevK];
            int prevY = prevX - prevK;

            while (x > prevX && y > prevY) {
                reversed.add(new EditOp(OpType.EQUAL, indexOffset + x - 1, indexOffset + y - 1));
                x--;
                y--;
            }
            if (down) {
                reversed.add(new EditOp(OpType.INSERT, -1, indexOffset + prevY));
                y = prevY;
            } else {
                reversed.add(new EditOp(OpType.DELETE, indexOffset + prevX, -1));
                x = prevX;
            }
        }
        while (x > 0 && y > 0) {
            reversed.add(new EditOp(OpType.EQUAL, indexOffset + x - 1, indexOffset + y - 1));
            x--;
            y--;
        }

        Collections.reverse(reversed);
        return new MyersRawResult(reversed, false);
    }

    private static <T> MyersRawResult positionalFallback(List<T> a, List<T> b, int indexOffset) {
        int n = a.size();
        int m = b.size();
        int maxLen = Math.max(n, m);
        List<EditOp> ops = new ArrayList<>(n + m);
        for (int i = 0; i < maxLen; i++) {
            boolean hasA = i < n;
            boolean hasB = i < m;
            if (hasA && hasB) {
                if (Objects.equals(a.get(i), b.get(i))) {
                    ops.add(new EditOp(OpType.EQUAL, indexOffset + i, indexOffset + i));
                } else {
                    ops.add(new EditOp(OpType.DELETE, indexOffset + i, -1));
                    ops.add(new EditOp(OpType.INSERT, -1, indexOffset + i));
                }
            } else if (hasA) {
                ops.add(new EditOp(OpType.DELETE, indexOffset + i, -1));
            } else {
                ops.add(new EditOp(OpType.INSERT, -1, indexOffset + i));
            }
        }
        return new MyersRawResult(ops, true);
    }

    /**
     * Computes paired inline character-level highlights for a modified line pair.
     * Returns an array of length 2: {@code [baseSpans, targetSpans]}.
     */
    public static List<List<InlineSpan>> computeInlineDiff(String baseText, String targetText) {
        String a = baseText == null ? "" : baseText;
        String b = targetText == null ? "" : targetText;
        if (a.length() > INLINE_MAX_CHARS || b.length() > INLINE_MAX_CHARS || a.isEmpty() || b.isEmpty()) {
            List<InlineSpan> bs = a.isEmpty() ? Collections.emptyList() : List.of(new InlineSpan(OpType.DELETE, a));
            List<InlineSpan> ts = b.isEmpty() ? Collections.emptyList() : List.of(new InlineSpan(OpType.INSERT, b));
            return List.of(bs, ts);
        }

        List<Integer> aChars = toCodePoints(a);
        List<Integer> bChars = toCodePoints(b);
        MyersRawResult raw = diffLists(aChars, bChars, 400);

        List<InlineSpan> baseSpans = new ArrayList<>();
        List<InlineSpan> targetSpans = new ArrayList<>();

        StringBuilder baseBuf = new StringBuilder();
        OpType baseOp = null;
        StringBuilder targetBuf = new StringBuilder();
        OpType targetOp = null;

        for (EditOp op : raw.ops) {
            if (op.op == OpType.EQUAL) {
                int cp = aChars.get(op.baseIndex);
                baseOp = appendSpan(baseSpans, baseBuf, baseOp, OpType.EQUAL, cp);
                targetOp = appendSpan(targetSpans, targetBuf, targetOp, OpType.EQUAL, cp);
            } else if (op.op == OpType.DELETE) {
                int cp = aChars.get(op.baseIndex);
                baseOp = appendSpan(baseSpans, baseBuf, baseOp, OpType.DELETE, cp);
            } else if (op.op == OpType.INSERT) {
                int cp = bChars.get(op.targetIndex);
                targetOp = appendSpan(targetSpans, targetBuf, targetOp, OpType.INSERT, cp);
            }
        }
        if (baseOp != null && baseBuf.length() > 0) {
            baseSpans.add(new InlineSpan(baseOp, baseBuf.toString()));
        }
        if (targetOp != null && targetBuf.length() > 0) {
            targetSpans.add(new InlineSpan(targetOp, targetBuf.toString()));
        }
        return List.of(baseSpans, targetSpans);
    }

    private static OpType appendSpan(List<InlineSpan> list, StringBuilder buf, OpType currentOp, OpType nextOp, int cp) {
        if (currentOp != null && currentOp != nextOp && buf.length() > 0) {
            list.add(new InlineSpan(currentOp, buf.toString()));
            buf.setLength(0);
        }
        buf.appendCodePoint(cp);
        return nextOp;
    }

    private static List<Integer> toCodePoints(String s) {
        List<Integer> cps = new ArrayList<>(s.length());
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            cps.add(cp);
            i += Character.charCount(cp);
        }
        return cps;
    }

    /**
     * Computes a structured line diff pairing consecutive DELETE+INSERT hunks into MODIFY rows
     * with inline character highlights, high-churn (>70%) detection, and 2,000 diff-item cap.
     */
    public static TextDiffResult computeTextDiff(List<String> baseLines, List<String> targetLines, int maxDiffItems) {
        List<String> safeBase = baseLines == null ? Collections.emptyList() : baseLines;
        List<String> safeTarget = targetLines == null ? Collections.emptyList() : targetLines;
        int cap = maxDiffItems > 0 ? maxDiffItems : MAX_DIFF_ITEMS;

        MyersRawResult raw = diffLists(safeBase, safeTarget, DEFAULT_MAX_D);

        int rawAdded = 0;
        int rawRemoved = 0;
        int unchangedCount = 0;
        for (EditOp op : raw.ops) {
            if (op.op == OpType.EQUAL) {
                unchangedCount++;
            } else if (op.op == OpType.INSERT) {
                rawAdded++;
            } else if (op.op == OpType.DELETE) {
                rawRemoved++;
            }
        }

        int denom = safeBase.size() + safeTarget.size();
        double changeRatio = denom == 0 ? 0.0 : (rawAdded + rawRemoved) / (double) denom;
        boolean highChurn = changeRatio > HIGH_CHURN_THRESHOLD;

        // Pair consecutive DELETE + INSERT runs into MODIFY rows for crisp split/unified rendering
        List<TextDiffLine> allRows = new ArrayList<>(raw.ops.size());
        int addedCount = 0;
        int removedCount = 0;
        int modifiedCount = 0;
        int totalDiffItems = 0;
        boolean diffTruncated = false;

        int idx = 0;
        int totalOps = raw.ops.size();
        while (idx < totalOps) {
            EditOp op = raw.ops.get(idx);
            if (op.op == OpType.EQUAL) {
                String txt = safeBase.get(op.baseIndex);
                allRows.add(new TextDiffLine(OpType.EQUAL, op.baseIndex + 1, op.targetIndex + 1, txt, txt, null, null, 0));
                idx++;
                continue;
            }
            List<EditOp> deletes = new ArrayList<>();
            List<EditOp> inserts = new ArrayList<>();
            while (idx < totalOps && raw.ops.get(idx).op != OpType.EQUAL) {
                EditOp cur = raw.ops.get(idx);
                if (cur.op == OpType.DELETE) {
                    deletes.add(cur);
                } else if (cur.op == OpType.INSERT) {
                    inserts.add(cur);
                }
                idx++;
            }
            int paired = Math.min(deletes.size(), inserts.size());
            for (int p = 0; p < paired; p++) {
                modifiedCount++;
                totalDiffItems++;
                if (totalDiffItems <= cap) {
                    EditOp del = deletes.get(p);
                    EditOp ins = inserts.get(p);
                    String bt = safeBase.get(del.baseIndex);
                    String tt = safeTarget.get(ins.targetIndex);
                    List<List<InlineSpan>> spans = computeInlineDiff(bt, tt);
                    allRows.add(new TextDiffLine(
                            OpType.MODIFY, del.baseIndex + 1, ins.targetIndex + 1,
                            bt, tt, spans.get(0), spans.get(1), 0));
                } else {
                    diffTruncated = true;
                }
            }
            for (int p = paired; p < deletes.size(); p++) {
                removedCount++;
                totalDiffItems++;
                if (totalDiffItems <= cap) {
                    EditOp del = deletes.get(p);
                    allRows.add(new TextDiffLine(
                            OpType.DELETE, del.baseIndex + 1, null,
                            safeBase.get(del.baseIndex), null, null, null, 0));
                } else {
                    diffTruncated = true;
                }
            }
            for (int p = paired; p < inserts.size(); p++) {
                addedCount++;
                totalDiffItems++;
                if (totalDiffItems <= cap) {
                    EditOp ins = inserts.get(p);
                    allRows.add(new TextDiffLine(
                            OpType.INSERT, null, ins.targetIndex + 1,
                            null, safeTarget.get(ins.targetIndex), null, null, 0));
                } else {
                    diffTruncated = true;
                }
            }
        }

        // If full response is small enough, keep all EQUAL lines so client can toggle full text seamlessly.
        // Otherwise keep ±DEFAULT_CONTEXT_LINES around every diff item and insert COLLAPSED separators.
        boolean fullTextIncluded = allRows.size() <= FULL_TEXT_RESPONSE_THRESHOLD;
        List<TextDiffLine> emitted = fullTextIncluded
                ? allRows
                : collapseFarUnchangedLines(allRows, DEFAULT_CONTEXT_LINES);

        return new TextDiffResult(
                emitted,
                safeBase.size(),
                safeTarget.size(),
                addedCount,
                removedCount,
                modifiedCount,
                unchangedCount,
                changeRatio,
                highChurn,
                diffTruncated,
                totalDiffItems,
                fullTextIncluded,
                raw.fallbackUsed
        );
    }

    private static List<TextDiffLine> collapseFarUnchangedLines(List<TextDiffLine> rows, int context) {
        int size = rows.size();
        boolean[] keep = new boolean[size];
        for (int i = 0; i < size; i++) {
            if (rows.get(i).op != OpType.EQUAL) {
                int start = Math.max(0, i - context);
                int end = Math.min(size - 1, i + context);
                for (int k = start; k <= end; k++) {
                    keep[k] = true;
                }
            }
        }
        List<TextDiffLine> out = new ArrayList<>();
        int skipped = 0;
        for (int i = 0; i < size; i++) {
            if (keep[i]) {
                if (skipped > 0) {
                    out.add(new TextDiffLine(OpType.COLLAPSED, null, null, null, null, null, null, skipped));
                    skipped = 0;
                }
                out.add(rows.get(i));
            } else {
                skipped++;
            }
        }
        if (skipped > 0) {
            out.add(new TextDiffLine(OpType.COLLAPSED, null, null, null, null, null, null, skipped));
        }
        return out;
    }
}
