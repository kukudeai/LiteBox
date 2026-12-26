package bsh;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Preserves legacy Java method-reference syntax before RC2 tokenization.
 * RC2 parses lambdas and generic declarations itself; only :: is rewritten.
 */
public final class Java8SyntaxPreprocessor {
    private Java8SyntaxPreprocessor() { }

    public static String preprocess(String source) {
        if (source == null)
            return source;

        int count = 0;
        int separator = source.indexOf("::");
        while (separator >= 0) {
            boolean[] code = codeMask(source);
            StringBuilder out = null;
            int copiedThrough = 0;
            for (; separator >= 0; separator = source.indexOf("::", separator + 2)) {
                if (!code[separator] || !code[separator + 1])
                    continue;
                int leftEnd = skipWhitespaceBackward(source, separator - 1);
                int leftStart = findPrimaryStart(source, code, leftEnd);
                // A chained or enclosing receiver must see previous replacements.
                // Finish this pass and resume at this operator in the rewritten text.
                if (out != null && leftStart < copiedThrough)
                    break;
                if (leftStart < 0 || leftStart > leftEnd)
                    throw syntaxError(source, separator, "方法引用缺少左侧对象或类");
                if (out == null)
                    out = new StringBuilder(source.length());
                out.append(source, copiedThrough, leftStart);
                copiedThrough = appendMethodReference(out, source, separator, leftStart, leftEnd);
                if (++count == 10000)
                    throw syntaxError(source, 0, "Java 8 语法转换超过上限, 可能存在无法判定的嵌套表达式");
            }
            if (out == null)
                return source;
            if (separator >= 0)
                separator += out.length() - copiedThrough;
            source = out.append(source, copiedThrough, source.length()).toString();
        }
        return source;
    }

    private static String replaceLambda(String source, int arrow) {
        boolean[] code = codeMask(source);
        int leftEnd = skipWhitespaceBackward(source, arrow - 1);
        if (leftEnd < 0)
            throw syntaxError(source, arrow, "Lambda 缺少参数");

        int leftStart;
        String parameterSource;
        if (source.charAt(leftEnd) == ')') {
            leftStart = findMatchingBackward(source, code, leftEnd, '(', ')');
            if (leftStart < 0)
                throw syntaxError(source, arrow, "Lambda 参数注解暂不支持");
            parameterSource = source.substring(leftStart + 1, leftEnd);
        } else {
            leftStart = scanIdentifierBackward(source, leftEnd);
            if (leftStart < 0)
                throw syntaxError(source, arrow, "Lambda 单参数必须是合法标识符");
            parameterSource = source.substring(leftStart, leftEnd + 1);
        }

        String parameterNames = parseParameterNames(parameterSource, source, arrow);
        int bodyStart = skipWhitespaceForward(source, arrow + 2);
        if (bodyStart >= source.length())
            throw syntaxError(source, arrow, "Lambda 缺少函数体");

        int bodyEndExclusive;
        String body;
        if (source.charAt(bodyStart) == '{') {
            int close = findMatchingForward(source, codeMask(source), bodyStart, '{', '}');
            if (close < 0)
                throw syntaxError(source, bodyStart, "Lambda 参数注解暂不支持");
            body = source.substring(bodyStart + 1, close);
            bodyEndExclusive = close + 1;
        } else {
            bodyEndExclusive = findExpressionEnd(source, bodyStart);
            body = source.substring(bodyStart, bodyEndExclusive).trim();
            if (body.length() == 0)
                throw syntaxError(source, bodyStart, "Lambda 表达式为空");
            body = "return (" + body + ");";
        }

        String original = source.substring(leftStart, bodyEndExclusive);
        String replacement = "new bsh.LegacyLambda(this.callstack, this.interpreter, \""
            + escapeJava(parameterNames) + "\", \""
            + escapeJava(body) + "\")"
            + preservedNewlines(original);
        return source.substring(0, leftStart) + replacement
            + source.substring(bodyEndExclusive);
    }

    private static int appendMethodReference(StringBuilder out, String source, int separator,
                                            int leftStart, int leftEnd) {
        int methodStart = skipWhitespaceForward(source, separator + 2);
        int methodEnd = scanIdentifierForward(source, methodStart);
        if (methodEnd <= methodStart)
            throw syntaxError(source, separator, "方法引用缺少左侧对象或类");
        String methodName = source.substring(methodStart, methodEnd);
        if (!"new".equals(methodName) && !isIdentifier(methodName))
            throw syntaxError(source, methodStart, "方法引用缺少方法名");

        String receiver = source.substring(leftStart, leftEnd + 1).trim();
        out.append("new bsh.BshMethodReference(this, \"").append(escapeJava(receiver))
            .append("\", \"").append(escapeJava(methodName)).append("\")");
        for (int i = leftStart; i < methodEnd; i++)
            if (source.charAt(i) == '\n') out.append('\n');
        return methodEnd;
    }

    /**
     * The legacy BeanShell grammar accepts {@code final} for fields and local
     * variables, but not for formal parameters. Remove only code tokens inside
     * declaration-like parameter lists and preserve whitespace so parser line
     * and column information remains useful.
     */
    private static String eraseFinalFormalParameterModifiers(String source) {
        boolean[] code = codeMask(source);
        char[] out = source.toCharArray();

        for (int open = 0; open < source.length(); open++) {
            if (!code[open] || source.charAt(open) != '(')
                continue;

            int close = findMatchingForward(source, code, open, '(', ')');
            if (close < 0 || !isFormalParameterListSuffix(source, close + 1))
                continue;

            for (int index = open + 1; index < close; index++) {
                if (!code[index] || !startsWord(source, index, "final"))
                    continue;

                int end = index + "final".length();
                for (int i = index; i < end; i++)
                    out[i] = ' ';
                index = end - 1;
            }
        }
        return new String(out);
    }

    private static boolean isFormalParameterListSuffix(String source, int start) {
        int index = skipWhitespaceForward(source, start);
        if (index >= source.length())
            return false;

        char next = source.charAt(index);
        if (next == '{' || next == ';')
            return true;
        if (!startsWord(source, index, "throws"))
            return false;

        index = skipWhitespaceForward(source, index + "throws".length());
        while (index < source.length()) {
            char c = source.charAt(index);
            if (c == '{' || c == ';')
                return true;
            index++;
        }
        return false;
    }

    private static boolean startsWord(String source, int start, String word) {
        int end = start + word.length();
        if (start < 0 || end > source.length()
            || !source.regionMatches(start, word, 0, word.length()))
            return false;
        return (start == 0 || !Character.isJavaIdentifierPart(source.charAt(start - 1)))
            && (end == source.length() || !Character.isJavaIdentifierPart(source.charAt(end)));
    }

    private static String eraseGenericTypeArguments(String source) {
        boolean[] code = codeMask(source);
        StringBuilder out = new StringBuilder(source.length());
        int index = 0;
        while (index < source.length()) {
            if (source.charAt(index) == '<' && code[index]
                && isGenericTypeStart(source, index)) {
                int close = findGenericTypeEnd(source, code, index);
                if (close > index && looksLikeTypeArguments(source, index + 1, close)
                    && hasGenericTypeSuffix(source, close + 1)) {
                    out.append(preservedNewlines(source.substring(index, close + 1)));
                    index = close + 1;
                    continue;
                }
            }
            out.append(source.charAt(index++));
        }
        return out.toString();
    }

    private static boolean isGenericTypeStart(String source, int open) {
        if (open <= 0)
            return false;
        char immediate = source.charAt(open - 1);
        if (immediate == '.')
            return true;
        if (!Character.isJavaIdentifierPart(immediate))
            return false;
        int start = open - 1;
        while (start > 0 && Character.isJavaIdentifierPart(source.charAt(start - 1)))
            start--;
        return Character.isUpperCase(source.charAt(start));
    }

    private static int findGenericTypeEnd(String source, boolean[] code, int open) {
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            if (!code[i])
                return -1;
            char c = source.charAt(i);
            if (c == '<')
                depth++;
            else if (c == '>' && --depth == 0)
                return i;
            else if (depth == 1 && (c == ';' || c == '=' || c == '(' || c == ')'
                || c == '{' || c == '}' || c == ':' || c == '+' || c == '-'
                || c == '*' || c == '/' || c == '%' || c == '!' || c == '|'))
                return -1;
        }
        return -1;
    }

    private static boolean looksLikeTypeArguments(String source, int start, int end) {
        boolean identifier = false;
        boolean wildcard = false;
        if (start == end)
            return true;
        for (int i = start; i < end; i++) {
            char c = source.charAt(i);
            if (Character.isJavaIdentifierPart(c)) {
                identifier = true;
                continue;
            }
            if (c == '?') {
                wildcard = true;
                continue;
            }
            if (Character.isWhitespace(c) || c == '.' || c == ','
                || c == '[' || c == ']' || c == '<' || c == '>' || c == '&')
                continue;
            return false;
        }
        return identifier || wildcard;
    }

    private static boolean hasGenericTypeSuffix(String source, int index) {
        index = skipWhitespaceForward(source, index);
        if (index >= source.length())
            return true;
        char c = source.charAt(index);
        if (Character.isJavaIdentifierStart(c))
            return true;
        return c == '.' || c == '(' || c == ')' || c == '[' || c == ']'
            || c == ',' || c == ';' || c == '=' || c == ':' || c == '{';
    }

    private static int findExpressionEnd(String source, int start) {
        boolean[] code = codeMask(source);
        int paren = 0;
        int bracket = 0;
        int brace = 0;
        int ternary = 0;
        for (int i = start; i < source.length(); i++) {
            if (!code[i])
                continue;
            char c = source.charAt(i);
            if (c == '(') paren++;
            else if (c == '[') bracket++;
            else if (c == '{') brace++;
            else if (c == ')') {
                if (paren == 0 && bracket == 0 && brace == 0) return i;
                paren--;
            } else if (c == ']') {
                if (paren == 0 && bracket == 0 && brace == 0) return i;
                bracket--;
            } else if (c == '}') {
                if (paren == 0 && bracket == 0 && brace == 0) return i;
                brace--;
            } else if (paren == 0 && bracket == 0 && brace == 0) {
                if (c == '?') ternary++;
                else if (c == ':' && ternary > 0) ternary--;
                else if (c == ':' || c == ',' || c == ';') return i;
            }
        }
        return source.length();
    }

    private static int findPrimaryStart(String source, boolean[] code, int end) {
        if (end < 0)
            return -1;
        int paren = 0;
        int bracket = 0;
        for (int i = end; i >= 0; i--) {
            if (!code[i])
                continue;
            char c = source.charAt(i);
            if (c == ')') paren++;
            else if (c == ']') bracket++;
            else if (c == '(') {
                if (paren > 0) paren--;
                else return i + 1;
            } else if (c == '[') {
                if (bracket > 0) bracket--;
                else return i + 1;
            } else if (paren == 0 && bracket == 0 && isPrimaryDelimiter(c)) {
                return i + 1;
            }
        }
        return 0;
    }

    private static boolean isPrimaryDelimiter(char c) {
        return c == '=' || c == ',' || c == ';' || c == '{' || c == '}'
            || c == ':' || c == '?' || c == '+' || c == '-' || c == '*'
            || c == '/' || c == '%' || c == '&' || c == '|' || c == '^'
            || c == '!' || c == '<' || c == '>';
    }

    private static String parseParameterNames(String parameters, String source, int position) {
        String text = parameters.trim();
        if (text.length() == 0)
            return "";

        List<String> parts = splitParameters(text);
        List<String> names = new ArrayList<String>(parts.size());
        Set<String> unique = new HashSet<String>();
        for (String part : parts) {
            String p = part.trim();
            if (p.length() == 0)
                throw syntaxError(source, position, "Lambda 缺少参数");
            if (p.indexOf('@') >= 0)
                throw syntaxError(source, position, "Lambda 参数注解暂不支持");

            p = p.replace("...", " ").trim();
            while (p.startsWith("final "))
                p = p.substring(6).trim();
            int end = p.length() - 1;
            while (end >= 0 && (Character.isWhitespace(p.charAt(end))
                || p.charAt(end) == ']' || p.charAt(end) == '[')) end--;
            int start = end;
            while (start >= 0 && Character.isJavaIdentifierPart(p.charAt(start))) start--;
            String name = p.substring(start + 1, end + 1);
            if (!isIdentifier(name))
                throw syntaxError(source, position, "无法识别 Lambda 参数: " + part.trim());
            if (!unique.add(name))
                throw syntaxError(source, position, "Lambda 参数重复: " + name);
            names.add(name);
        }

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) out.append(',');
            out.append(names.get(i));
        }
        return out.toString();
    }

    private static List<String> splitParameters(String source) {
        List<String> parts = new ArrayList<String>();
        int angle = 0;
        int bracket = 0;
        int start = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '<') angle++;
            else if (c == '>' && angle > 0) angle--;
            else if (c == '[') bracket++;
            else if (c == ']' && bracket > 0) bracket--;
            else if (c == ',' && angle == 0 && bracket == 0) {
                parts.add(source.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(source.substring(start));
        return parts;
    }

    private static boolean[] codeMask(String source) {
        boolean[] code = new boolean[source.length()];
        final int NORMAL = 0, STRING = 1, CHARACTER = 2, LINE_COMMENT = 3, BLOCK_COMMENT = 4;
        int state = NORMAL;
        boolean escaped = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            char n = i + 1 < source.length() ? source.charAt(i + 1) : '\0';
            if (state == NORMAL) {
                if (c == '"') state = STRING;
                else if (c == '\'') state = CHARACTER;
                else if (c == '/' && n == '/') { state = LINE_COMMENT; i++; }
                else if (c == '/' && n == '*') { state = BLOCK_COMMENT; i++; }
                else code[i] = true;
            } else if (state == STRING || state == CHARACTER) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if ((state == STRING && c == '"') || (state == CHARACTER && c == '\'')) state = NORMAL;
            } else if (state == LINE_COMMENT) {
                if (c == '\n' || c == '\r') { state = NORMAL; code[i] = true; }
            } else if (state == BLOCK_COMMENT && c == '*' && n == '/') {
                i++;
                state = NORMAL;
            }
        }
        return code;
    }

    private static int findMatchingBackward(String source, boolean[] code, int close, char openChar, char closeChar) {
        int depth = 0;
        for (int i = close; i >= 0; i--) {
            if (!code[i]) continue;
            char c = source.charAt(i);
            if (c == closeChar) depth++;
            else if (c == openChar && --depth == 0) return i;
        }
        return -1;
    }

    private static int findMatchingForward(String source, boolean[] code, int open, char openChar, char closeChar) {
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            if (!code[i]) continue;
            char c = source.charAt(i);
            if (c == openChar) depth++;
            else if (c == closeChar && --depth == 0) return i;
        }
        return -1;
    }

    private static int scanIdentifierBackward(String source, int end) {
        if (end < 0 || !Character.isJavaIdentifierPart(source.charAt(end))) return -1;
        int start = end;
        while (start > 0 && Character.isJavaIdentifierPart(source.charAt(start - 1))) start--;
        return Character.isJavaIdentifierStart(source.charAt(start)) ? start : -1;
    }

    private static int scanIdentifierForward(String source, int start) {
        if (start >= source.length() || !Character.isJavaIdentifierStart(source.charAt(start))) return start;
        int end = start + 1;
        while (end < source.length() && Character.isJavaIdentifierPart(source.charAt(end))) end++;
        return end;
    }

    private static boolean isIdentifier(String value) {
        if (value == null || value.length() == 0 || !Character.isJavaIdentifierStart(value.charAt(0))) return false;
        for (int i = 1; i < value.length(); i++)
            if (!Character.isJavaIdentifierPart(value.charAt(i))) return false;
        return true;
    }

    private static int skipWhitespaceBackward(String source, int index) {
        while (index >= 0 && Character.isWhitespace(source.charAt(index))) index--;
        return index;
    }

    private static int skipWhitespaceForward(String source, int index) {
        while (index < source.length() && Character.isWhitespace(source.charAt(index))) index++;
        return index;
    }

    private static String escapeJava(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\': out.append("\\\\"); break;
                case '"': out.append("\\\""); break;
                case '\r': out.append("\\r"); break;
                case '\n': out.append("\\n"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default: out.append(c);
            }
        }
        return out.toString();
    }

    private static String preservedNewlines(String original) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < original.length(); i++)
            if (original.charAt(i) == '\n') out.append('\n');
        return out.toString();
    }

    private static IllegalArgumentException syntaxError(String source, int position, String message) {
        int line = 1;
        for (int i = 0; i < position && i < source.length(); i++)
            if (source.charAt(i) == '\n') line++;
        return new IllegalArgumentException("第 " + line + " 行: " + message);
    }

}
