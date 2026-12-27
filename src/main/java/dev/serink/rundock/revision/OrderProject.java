package dev.serink.rundock.revision;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.io.ClassPathResource;

/** 源目录由版本固定的模板定义，客户端路径只用作映射键。 */
public final class OrderProject {
    public record Edit(String path, String before, String after) {}
    public static final Set<String> WRITABLE = Set.of("pricing.py", "refund.py");
    private static final Map<String,String> BASE = load();
    private OrderProject() {}

    private static Map<String,String> load() {
        var files = new TreeMap<String,String>();
        for (String path : List.of("pricing.py","refund.py","order.py","test_public.py")) {
            try {
                files.put(path, new ClassPathResource("orders-v1/" + path)
                        .getContentAsString(StandardCharsets.UTF_8).replace("\r\n","\n"));
            } catch (IOException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
        return Collections.unmodifiableMap(files);
    }

    public static Map<String,String> initial() { return BASE; }

    public static Map<String,String> apply(Map<String,String> base, List<Edit> edits) {
        if (edits == null || edits.isEmpty() || edits.size() > WRITABLE.size())
            throw new IllegalArgumentException("Expected one or two edits");
        var seen = new HashSet<String>();
        var next = new TreeMap<>(base);
        for (var e : edits) {
            if (e == null || e.path == null || !WRITABLE.contains(e.path) || !seen.add(e.path)
                    || e.before == null || e.before.isBlank() || e.after == null || e.before.equals(e.after))
                throw new IllegalArgumentException("Invalid file edit");
            var original = base.get(e.path);
            int start = original.indexOf(e.before);
            if (start < 0 || start != original.lastIndexOf(e.before))
                throw new IllegalArgumentException("Expected a unique match");
            String content = original.substring(0,start) + e.after + original.substring(start + e.before.length());
            validate(e.path, content);
            next.put(e.path, content);
        }
        return Collections.unmodifiableMap(next);
    }

    // 允许多行整数计算。只接受固定签名、局部赋值和返回语句，执行前再校验语法树。
    private static void validate(String path, String content) {
        String signature = BASE.get(path).split("\n")[0];
        if (content.length() > 1024 || !content.startsWith(signature + "\n"))
            throw new IllegalArgumentException("Keep function signature");
        var lines = content.stripTrailing().split("\n");
        if (lines.length < 2 || lines.length > 12) throw new IllegalArgumentException("Invalid body");
        for (int i=1; i<lines.length; i++) {
            String prefix = i == lines.length-1 ? "return " : "[a-z][a-z_0-9]* *= *";
            if (!lines[i].matches("    " + prefix + "[a-z_0-9 (),+*/%-]+"))
                throw new IllegalArgumentException("Only arithmetic assignments and return allowed");
        }
    }

    public static Map<String,String> rebuild(Map<String,String> changed) {
        var files = new TreeMap<>(BASE);
        changed.forEach((path,content) -> {
            if (!WRITABLE.contains(path)) throw new IllegalArgumentException("Read-only file");
            validate(path,content);
            files.put(path,content);
        });
        return Collections.unmodifiableMap(files);
    }

    public static Map<String,String> changes(Map<String,String> files) {
        var diff = new TreeMap<String,String>();
        for (var path : WRITABLE)
            if (!BASE.get(path).equals(files.get(path))) diff.put(path,files.get(path));
        return diff;
    }
}
