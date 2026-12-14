package dev.bedrockkit.similarity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 文本相似度：纯函数、无状态、无外部依赖、确定性可单测。
 *
 * <p>双通道判定：① 中文按 bigram（相邻两字）集合算 Jaccard；② 英文/数字按词 token 算 Jaccard。
 * 两者取最大，避免中英文混排互相稀释。阈值由调用方传入，函数只返回 [0,1] 的相似度。</p>
 *
 * <p>纪律：相似度只作"疑似"信号交人工复核，不自动定性。短文本、模板化答案都会误报，
 * 因此处置等级必须由调用方结合上下文决定。</p>
 */
public final class AnswerSimilarity {

    private static final Pattern CJK = Pattern.compile("[\u4e00-\u9fa5]");
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^\\p{L}\\p{N}]+");

    private AnswerSimilarity() {
    }

    /** 计算两段文本的相似度，返回 [0,1]。双空为 1.0，一空一非空为 0.0。 */
    public static double of(String a, String b) {
        String sa = a == null ? "" : a.trim().toLowerCase(Locale.ROOT);
        String sb = b == null ? "" : b.trim().toLowerCase(Locale.ROOT);
        if (sa.isEmpty() && sb.isEmpty()) {
            return 1.0;
        }
        if (sa.isEmpty() || sb.isEmpty()) {
            return 0.0;
        }
        return Math.max(jaccard(bigrams(sa), bigrams(sb)), jaccard(tokens(sa), tokens(sb)));
    }

    /** 批量检测：返回超过阈值的文本对，避免调用方自己写 O(n²) 循环。 */
    public static List<Pair> findSuspects(List<String> texts, double threshold) {
        List<Pair> out = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            for (int j = i + 1; j < texts.size(); j++) {
                double score = of(texts.get(i), texts.get(j));
                if (score >= threshold) {
                    out.add(new Pair(i, j, score));
                }
            }
        }
        return out;
    }

    /** 疑似文本对：(i, j, 相似度)。 */
    public record Pair(int i, int j, double similarity) {
    }

    /** 中文 bigram 集合：单字文本退化为单字集合。 */
    static Set<String> bigrams(String s) {
        Set<String> out = new HashSet<>();
        StringBuilder cjkRun = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (CJK.matcher(String.valueOf(c)).matches()) {
                cjkRun.append(c);
            } else {
                flushBigram(cjkRun, out);
            }
        }
        flushBigram(cjkRun, out);
        return out;
    }

    private static void flushBigram(StringBuilder run, Set<String> out) {
        if (run.length() == 1) {
            out.add(run.toString());
        } else {
            for (int i = 0; i + 1 < run.length(); i++) {
                out.add(run.substring(i, i + 2));
            }
        }
        run.setLength(0);
    }

    /** 英文/数字词 token 集合，过滤长度 1 的噪声。 */
    static Set<String> tokens(String s) {
        Set<String> out = new HashSet<>();
        for (String t : TOKEN_SPLIT.split(s)) {
            if (t.length() >= 2) {
                out.add(t);
            }
        }
        return out;
    }

    /** Jaccard 相似度：交集 / 并集，空集返回 0。 */
    static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0.0;
        }
        Set<String> inter = new HashSet<>(a);
        inter.retainAll(b);
        Set<String> union = new HashSet<>(a);
        union.addAll(b);
        return inter.size() * 1.0 / union.size();
    }
}
