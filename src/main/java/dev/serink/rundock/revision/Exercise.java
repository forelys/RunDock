package dev.serink.rundock.revision;

import java.util.regex.Pattern;

public enum Exercise {
    ALLOCATION, RESCHEDULE, DUPLICATE_REQUEST, ORDER_PROJECT;

    private static final Pattern COMPARISON = Pattern.compile(
            "(saved|incoming) *(==|!=|>=|<=|>|<) *(saved|incoming)");
    private static final Pattern MEMBERSHIP = Pattern.compile(
            "(?:not +)?request_id +(?:not +)?in +seen");

    public String initial() { return this == ALLOCATION ? "share" : "True"; }

    public String render(String expression) {
        if (this == ORDER_PROJECT) throw new IllegalArgumentException("Use project files");
        if (this == ALLOCATION) return AllocationSource.render(expression);
        if (expression == null || expression.length() > 96) throw new IllegalArgumentException();
        var grammar = this == RESCHEDULE ? COMPARISON : MEMBERSHIP;
        if (!expression.equals("True") && !expression.equals("False") && !grammar.matcher(expression).matches())
            throw new IllegalArgumentException("Invalid predicate");
        String args = this == RESCHEDULE ? "saved, incoming" : "seen, request_id";
        return "def accept(" + args + "):\n    return " + expression + "\n";
    }

    String publicCheck() {
        if (this == ALLOCATION) return """

                import json
                total = Decimal("0.10")
                amounts = allocate(total)
                print(json.dumps(dict(amounts=amounts, expected=total, actual=sum(amounts),
                                      previousActual=None), default=str))
                """;
        String args = this == RESCHEDULE ? "3, 2" : "['a'], 'a'";
        return """

                import json
                print(json.dumps(dict(amounts=[], event=dict(expected=False, actual=accept(%s)))))
                """.formatted(args);
    }
}
