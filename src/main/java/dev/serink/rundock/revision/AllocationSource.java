package dev.serink.rundock.revision;

import java.util.regex.Pattern;

/** 只生成一行表达式，输入按语法逐个 token 消费，不能插入语句或函数调用。 */
public final class AllocationSource {
    private static final Pattern TOKEN = Pattern.compile("total|share|[0-9]|[()+*-]");

    public static String render(String expression) {
        if (expression == null || expression.length() > 96) throw new IllegalArgumentException();
        var tokens = TOKEN.matcher(expression);
        boolean operand = true;
        int depth = 0;
        for (int i = 0; i < expression.length();) {
            if (expression.charAt(i) == ' ') {
                i++;
                continue;
            }
            if (!tokens.region(i, expression.length()).lookingAt()) throw new IllegalArgumentException();
            String token = tokens.group();
            i = tokens.end();
            if (operand) {
                if (token.equals("(")) depth++;
                else if ("+-*)".contains(token)) throw new IllegalArgumentException();
                else operand = false;
            } else if (token.equals(")")) {
                if (--depth < 0) throw new IllegalArgumentException();
            } else if ("+-*".contains(token)) operand = true;
            else throw new IllegalArgumentException();
        }
        if (operand || depth != 0) throw new IllegalArgumentException();
        return """
                from decimal import Decimal, ROUND_HALF_UP

                def allocate(total):
                    share = (total / 3).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
                    return [share, share, %s]
                """.formatted(expression);
    }
}
