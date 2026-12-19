package app.service;

import app.service.ChatProjectMaterials.Source;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Reads only the visible header of a selected source. No compiler, resolver or filesystem access. */
final class ChatProjectImports {
    private static final String ID = "\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*+";
    private static final String NAME = "(" + ID + "(?:\\." + ID + "){0,47})";
    private static final Pattern PACKAGE = Pattern.compile("package\\h+" + NAME + "\\h*;");
    private static final Pattern IMPORT = Pattern.compile("import\\h+" + NAME + "\\h*;");
    private static final Pattern TYPE = Pattern.compile(
            "(?:(?:public|final|abstract|sealed|non-sealed|strictfp)\\h+){0,5}(?:class|record|interface|enum)\\h+("
                    + ID + ")(?:\\h|[<({]|$)");
    private static final List<String> SCRIPT_EXT = List.of(".js", ".ts", ".jsx", ".tsx", ".mjs", ".mts", ".cjs", ".cts");
    private static final Pattern MODULE = Pattern.compile(
            "import\\h+(?:[\\p{L}\\p{N}_$*,{} \\t]{1,512}\\h+from\\h+)?(['\"])(\\.{1,2}/[\\p{L}\\p{N}_$@./ -]{1,596})\\1\\h*;?");
    private static final Pattern DIRECTIVE = Pattern.compile("(['\"])use (?:strict|client|server)\\1\\h*;?");

    record Mention(int line, String specifier) { }
    record Header(String type, int packageLine, int typeLine, List<Mention> imports) {
        static final Header EMPTY = new Header("", 0, 0, List.of());
    }

    private ChatProjectImports() { }

    static boolean script(String name) { return SCRIPT_EXT.stream().anyMatch(name::endsWith); }

    static Header header(Source source) {
        // A cropped start may be inside a comment, a text block or a template literal.
        String file = source.name();
        boolean java = file.endsWith(".java");
        if (source.isPatch() || source.first() != 1 || !java && !script(file)) return Header.EMPTY;
        var imports = new ArrayList<Mention>();
        String namespace = "";
        int packageLine = 0;
        boolean inComment = false;
        for (int line = 1; line <= Math.min(source.last(), 1024); line++) {
            String text = source.line(line);
            if (text.length() > 1200 || java && text.contains("\\u")) break;
            text = text.strip();
            while (inComment || text.startsWith("/*")) {
                int end = text.indexOf("*/", inComment ? 0 : 2);
                inComment = end < 0;
                if (inComment) { text = ""; break; }
                text = text.substring(end + 2).stripLeading();
            }
            int comment = text.indexOf("//");
            if (comment >= 0) text = text.substring(0, comment).stripTrailing();
            if (text.isEmpty()) continue;
            if (text.contains("/*")) break;
            if (java) {
                var pkg = PACKAGE.matcher(text);
                if (pkg.matches() && packageLine == 0 && imports.isEmpty()) {
                    namespace = pkg.group(1);
                    packageLine = line;
                    continue;
                }
                var imported = IMPORT.matcher(text);
                if (imported.matches()) {
                    imports.add(new Mention(line, imported.group(1)));
                    continue;
                }
                var type = TYPE.matcher(text);
                if (packageLine > 0 && type.lookingAt()
                        && Path.of(file).getFileName().toString().equals(type.group(1) + ".java"))
                    return new Header(namespace + "." + type.group(1), packageLine, line, List.copyOf(imports));
                if (text.matches("import\\h+(?:static\\h+)?[\\p{L}\\p{N}_$.*]+\\h*;")) continue;
            } else {
                if (DIRECTIVE.matcher(text).matches()) continue;
                var imported = MODULE.matcher(text);
                if (imported.matches()) {
                    imports.add(new Mention(line, imported.group(2)));
                    continue;
                }
                // External modules may precede a local import. Do not resolve or retain them.
                if (text.matches("import\\h+(?:[\\p{L}\\p{N}_$*,{} \\t]{1,512}\\h+from\\h+)?"
                        + "(['\"])[@\\p{L}\\p{N}_$./-]+\\1\\h*;?")) continue;
            }
            break;
        }
        return new Header("", 0, 0, List.copyOf(imports));
    }

    static boolean matchesPath(String origin, String specifier, String target) {
        if (!script(target) || specifier.endsWith("/") || specifier.endsWith("/.") || specifier.endsWith("/..")) return false;
        Path path = Path.of(origin).resolveSibling(specifier).normalize();
        if (path.isAbsolute() || path.startsWith("..") || path.toString().isEmpty()) return false;
        String name = path.toString();
        if (script(name)) return name.equals(target);
        if (path.getFileName().toString().contains(".")) return false;
        return SCRIPT_EXT.stream().anyMatch(ext -> target.equals(name + ext)
                || target.equals(path.resolve("index" + ext).toString()));
    }
}
