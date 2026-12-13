import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingFile;

/**
 * 零依赖 JFR -> 火焰图 HTML / Folded 栈 / Top 热点 Markdown 生成器（OPS-04/05）。
 *
 * <p>基于 JDK 21 内置 {@link RecordingFile} 解析 {@code jdk.ExecutionSample}、
 * {@code jdk.NativeMethodSample}（无 CPU 采样时退化读取分配/锁事件），输出：
 * <ol>
 *   <li>{@code <outputPrefix>.folded}：标准 FlameGraph folded stacks 格式；</li>
 *   <li>{@code <outputPrefix>-flamegraph.html}：自包含交互式 SVG 火焰图（支持悬停/点击缩放/搜索）；</li>
 *   <li>{@code <outputPrefix>-hotspots.md}：Top 20 热点方法与采样统计表。</li>
 * </ol>
 */
public class JfrFlameGraphGenerator
{
    private static final int SVG_WIDTH = 1200;
    private static final int FRAME_HEIGHT = 18;
    private static final int TOP_MARGIN = 48;
    private static final int BOTTOM_MARGIN = 24;

    public static void main(String[] args) throws Exception
    {
        if (args.length < 2)
        {
            System.err.println("Usage: java JfrFlameGraphGenerator <input.jfr> <outputPrefix>");
            System.exit(1);
        }
        Path jfrPath = Paths.get(args[0]);
        String prefix = args[1];

        Map<String, Long> cpuStacks = new TreeMap<>();
        Map<String, Long> fallbackStacks = new TreeMap<>();
        Map<String, Long> selfMethods = new HashMap<>();
        Map<String, Long> eventCounts = new LinkedHashMap<>();

        long totalEvents = 0L;
        Instant minTime = null;
        Instant maxTime = null;

        try (RecordingFile recording = new RecordingFile(jfrPath))
        {
            while (recording.hasMoreEvents())
            {
                RecordedEvent event = recording.readEvent();
                totalEvents++;
                String typeName = event.getEventType().getName();
                eventCounts.merge(typeName, 1L, Long::sum);

                Instant ts = event.getStartTime();
                if (ts != null)
                {
                    if (minTime == null || ts.isBefore(minTime))
                    {
                        minTime = ts;
                    }
                    if (maxTime == null || ts.isAfter(maxTime))
                    {
                        maxTime = ts;
                    }
                }

                RecordedStackTrace st = event.getStackTrace();
                if (st == null || st.getFrames().isEmpty())
                {
                    continue;
                }

                boolean isCpuSample = "jdk.ExecutionSample".equals(typeName)
                        || "jdk.NativeMethodSample".equals(typeName);
                boolean isFallbackSample = "jdk.ObjectAllocationInNewTLAB".equals(typeName)
                        || "jdk.ObjectAllocationOutsideTLAB".equals(typeName)
                        || "jdk.JavaMonitorWait".equals(typeName)
                        || "jdk.JavaMonitorEnter".equals(typeName)
                        || "jdk.ThreadPark".equals(typeName);

                if (!isCpuSample && !isFallbackSample)
                {
                    continue;
                }

                String folded = formatStack(st);
                if (folded.isEmpty())
                {
                    continue;
                }

                if (isCpuSample)
                {
                    cpuStacks.merge(folded, 1L, Long::sum);
                    String leaf = formatFrame(st.getFrames().get(0));
                    selfMethods.merge(leaf, 1L, Long::sum);
                }
                else
                {
                    fallbackStacks.merge(folded, 1L, Long::sum);
                }
            }
        }

        String sampleMode = "CPU ExecutionSample";
        Map<String, Long> stacks = cpuStacks;
        if (stacks.isEmpty() && !fallbackStacks.isEmpty())
        {
            stacks = fallbackStacks;
            sampleMode = "Allocation/Monitor Fallback";
            for (Map.Entry<String, Long> e : stacks.entrySet())
            {
                String stack = e.getKey();
                int idx = stack.lastIndexOf(';');
                String leaf = idx >= 0 ? stack.substring(idx + 1) : stack;
                selfMethods.merge(leaf, e.getValue(), Long::sum);
            }
        }

        long totalSamples = stacks.values().stream().mapToLong(Long::longValue).sum();
        writeFolded(Paths.get(prefix + ".folded"), stacks);
        writeHotspotsMarkdown(Paths.get(prefix + "-hotspots.md"), jfrPath.getFileName().toString(),
                sampleMode, totalEvents, totalSamples, minTime, maxTime, selfMethods, eventCounts);
        writeFlameGraphHtml(Paths.get(prefix + "-flamegraph.html"), jfrPath.getFileName().toString(),
                sampleMode, totalSamples, stacks);

        System.out.println("[JfrFlameGraphGenerator] totalEvents=" + totalEvents
                + ", sampleMode=" + sampleMode + ", totalSamples=" + totalSamples
                + ", uniqueStacks=" + stacks.size());
    }

    private static String formatStack(RecordedStackTrace st)
    {
        List<RecordedFrame> frames = st.getFrames();
        StringBuilder sb = new StringBuilder();
        for (int i = frames.size() - 1; i >= 0; i--)
        {
            String frame = formatFrame(frames.get(i));
            if (frame.isEmpty())
            {
                continue;
            }
            if (sb.length() > 0)
            {
                sb.append(';');
            }
            sb.append(frame);
        }
        return sb.toString();
    }

    private static String formatFrame(RecordedFrame frame)
    {
        RecordedMethod method = frame.getMethod();
        if (method == null)
        {
            return "unknown";
        }
        RecordedClass type = method.getType();
        String className = type != null ? type.getName() : "unknown";
        String methodName = method.getName() != null ? method.getName() : "unknown";
        return (className + "." + methodName).replace(';', '_');
    }

    private static void writeFolded(Path out, Map<String, Long> stacks) throws IOException
    {
        try (BufferedWriter w = Files.newBufferedWriter(out, StandardCharsets.UTF_8))
        {
            for (Map.Entry<String, Long> e : stacks.entrySet())
            {
                w.write(e.getKey());
                w.write(' ');
                w.write(String.valueOf(e.getValue()));
                w.newLine();
            }
        }
    }

    private static void writeHotspotsMarkdown(Path out, String fileName, String mode,
            long totalEvents, long totalSamples, Instant minTime, Instant maxTime,
            Map<String, Long> selfMethods, Map<String, Long> eventCounts) throws IOException
    {
        List<Map.Entry<String, Long>> sorted = new ArrayList<>(selfMethods.entrySet());
        sorted.sort(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                .thenComparing(Map.Entry.comparingByKey()));

        try (BufferedWriter w = Files.newBufferedWriter(out, StandardCharsets.UTF_8))
        {
            w.write("# JFR 火焰图热点分析报告\n\n");
            w.write("- **JFR 源文件**：`" + fileName + "`\n");
            w.write("- **采样模式**：" + mode + "\n");
            w.write("- **事件总数**：" + totalEvents + "，有效栈采样数：" + totalSamples + "\n");
            if (minTime != null && maxTime != null)
            {
                w.write("- **时间窗口**：" + minTime + " ~ " + maxTime + "\n");
            }
            w.write("\n## Top 20 热点方法（Self Samples）\n\n");
            w.write("| 排名 | 方法 | 采样数 | 占比 |\n");
            w.write("| :--- | :--- | :---: | :---: |\n");
            int limit = Math.min(20, sorted.size());
            if (limit == 0)
            {
                w.write("| - | 采样窗口内无栈样本（可提高并发或延长录制时长） | 0 | 0.0% |\n");
            }
            else
            {
                for (int i = 0; i < limit; i++)
                {
                    Map.Entry<String, Long> e = sorted.get(i);
                    double pct = totalSamples > 0 ? (e.getValue() * 100.0 / totalSamples) : 0.0;
                    w.write(String.format("| %d | `%s` | %d | %.2f%% |\n",
                            i + 1, e.getKey(), e.getValue(), pct));
                }
            }
            w.write("\n## 事件类型分布（Top 10）\n\n");
            w.write("| 事件类型 | 条数 |\n");
            w.write("| :--- | :---: |\n");
            List<Map.Entry<String, Long>> topEvents = new ArrayList<>(eventCounts.entrySet());
            topEvents.sort(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()));
            for (int i = 0; i < Math.min(10, topEvents.size()); i++)
            {
                Map.Entry<String, Long> e = topEvents.get(i);
                w.write("| `" + e.getKey() + "` | " + e.getValue() + " |\n");
            }
        }
    }

    private static void writeFlameGraphHtml(Path out, String fileName, String mode,
            long totalSamples, Map<String, Long> stacks) throws IOException
    {
        Node root = new Node("all");
        for (Map.Entry<String, Long> e : stacks.entrySet())
        {
            long count = e.getValue();
            root.total += count;
            Node cur = root;
            for (String frame : e.getKey().split(";"))
            {
                cur = cur.children.computeIfAbsent(frame, Node::new);
                cur.total += count;
            }
        }

        int maxDepth = computeDepth(root, 0);
        int svgHeight = TOP_MARGIN + (maxDepth + 1) * FRAME_HEIGHT + BOTTOM_MARGIN;

        StringBuilder rects = new StringBuilder();
        if (root.total > 0)
        {
            renderNode(root, 0, 0.0, SVG_WIDTH, maxDepth, root.total, rects);
        }
        else
        {
            rects.append("<text x=\"24\" y=\"80\" fill=\"#94a3b8\" font-size=\"14\">")
                    .append("本次 JFR 采样窗口内无栈样本，请在压测期间重新采集。</text>\n");
        }

        String html = "<!DOCTYPE html>\n"
                + "<html lang=\"zh-CN\">\n<head>\n<meta charset=\"UTF-8\">\n"
                + "<title>MES JFR FlameGraph - " + escapeHtml(fileName) + "</title>\n"
                + "<style>\n"
                + "body{margin:0;padding:16px;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;background:#0f172a;color:#e2e8f0;}\n"
                + ".bar{display:flex;gap:12px;align-items:center;margin-bottom:12px;flex-wrap:wrap;}\n"
                + ".bar input{padding:6px 10px;border-radius:6px;border:1px solid #334155;background:#1e293b;color:#f8fafc;min-width:260px;}\n"
                + ".bar button{padding:6px 12px;border-radius:6px;border:1px solid #475569;background:#1e293b;color:#f8fafc;cursor:pointer;}\n"
                + ".meta{font-size:13px;color:#94a3b8;}\n"
                + "#details{margin-top:8px;font-family:monospace;font-size:13px;color:#fde68a;min-height:20px;}\n"
                + "svg{width:100%;height:auto;background:#111827;border-radius:8px;border:1px solid #1e293b;}\n"
                + ".frame{cursor:pointer;}\n"
                + ".frame:hover rect{stroke:#fff;stroke-width:1;}\n"
                + ".frame.match rect{fill:#a855f7 !important;}\n"
                + "</style>\n</head>\n<body>\n"
                + "<div class=\"bar\">\n"
                + "  <strong>MES JFR FlameGraph</strong>\n"
                + "  <span class=\"meta\">文件：" + escapeHtml(fileName) + " | 模式：" + escapeHtml(mode)
                + " | 总采样：" + totalSamples + "</span>\n"
                + "  <input id=\"search\" placeholder=\"搜索类名或方法名（如 com.ktg.mes）...\" oninput=\"searchFrames(this.value)\">\n"
                + "  <button onclick=\"resetSearch()\">清除高亮</button>\n"
                + "</div>\n"
                + "<div id=\"details\">悬停色块查看方法名称与采样占比</div>\n"
                + "<svg viewBox=\"0 0 " + SVG_WIDTH + " " + svgHeight + "\" xmlns=\"http://www.w3.org/2000/svg\">\n"
                + "<text x=\"16\" y=\"28\" fill=\"#f8fafc\" font-size=\"16\" font-weight=\"600\">"
                + "JVM JFR FlameGraph (" + escapeHtml(mode) + ", " + totalSamples + " samples)</text>\n"
                + rects
                + "</svg>\n"
                + "<script>\n"
                + "document.querySelectorAll('.frame').forEach(g=>{\n"
                + "  g.addEventListener('mouseenter',()=>{document.getElementById('details').textContent=g.getAttribute('data-info');});\n"
                + "});\n"
                + "function searchFrames(q){\n"
                + "  const kw=(q||'').trim().toLowerCase();\n"
                + "  document.querySelectorAll('.frame').forEach(g=>{\n"
                + "    const name=(g.getAttribute('data-name')||'').toLowerCase();\n"
                + "    g.classList.toggle('match', kw.length>0 && name.includes(kw));\n"
                + "  });\n"
                + "}\n"
                + "function resetSearch(){document.getElementById('search').value='';searchFrames('');}\n"
                + "</script>\n</body>\n</html>\n";

        Files.write(out, html.getBytes(StandardCharsets.UTF_8));
    }

    private static int computeDepth(Node node, int depth)
    {
        int max = depth;
        for (Node child : node.children.values())
        {
            max = Math.max(max, computeDepth(child, depth + 1));
        }
        return max;
    }

    private static void renderNode(Node node, int depth, double x, double width,
            int maxDepth, long grandTotal, StringBuilder out)
    {
        if (width < 0.8)
        {
            return;
        }
        int y = TOP_MARGIN + (maxDepth - depth) * FRAME_HEIGHT;
        double pct = grandTotal > 0 ? (node.total * 100.0 / grandTotal) : 0.0;
        String color = flameColor(node.name);
        String info = String.format("%s (%d samples, %.2f%%)", node.name, node.total, pct);

        out.append("<g class=\"frame\" data-name=\"").append(escapeHtml(node.name))
                .append("\" data-info=\"").append(escapeHtml(info)).append("\">")
                .append("<title>").append(escapeHtml(info)).append("</title>")
                .append("<rect x=\"").append(String.format("%.2f", x))
                .append("\" y=\"").append(y)
                .append("\" width=\"").append(String.format("%.2f", Math.max(0.8, width - 0.6)))
                .append("\" height=\"").append(FRAME_HEIGHT - 1)
                .append("\" rx=\"2\" fill=\"").append(color).append("\"/>");

        int maxChars = (int) ((width - 6) / 6.5);
        if (maxChars >= 4)
        {
            String label = node.name.length() > maxChars
                    ? node.name.substring(0, Math.max(1, maxChars - 2)) + ".."
                    : node.name;
            out.append("<text x=\"").append(String.format("%.2f", x + 3))
                    .append("\" y=\"").append(y + FRAME_HEIGHT - 5)
                    .append("\" fill=\"#111827\" font-size=\"11\" font-family=\"monospace\">")
                    .append(escapeHtml(label)).append("</text>");
        }
        out.append("</g>\n");

        double childX = x;
        for (Node child : node.children.values())
        {
            double childWidth = width * ((double) child.total / node.total);
            renderNode(child, depth + 1, childX, childWidth, maxDepth, grandTotal, out);
            childX += childWidth;
        }
    }

    private static String flameColor(String name)
    {
        if (name.startsWith("com.ktg."))
        {
            return "rgb(249,115,22)";
        }
        int hash = Math.abs(name.hashCode());
        int r = 215 + (hash % 40);
        int g = 90 + ((hash / 7) % 115);
        int b = 45 + ((hash / 13) % 45);
        return "rgb(" + r + "," + g + "," + b + ")";
    }

    private static String escapeHtml(String s)
    {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static final class Node
    {
        final String name;
        long total;
        final Map<String, Node> children = new TreeMap<>();

        Node(String name)
        {
            this.name = name;
        }
    }
}
