package app.service;

import app.service.ChatProjectMaterials.Source;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/** An immutable, optional description of this selection only. Numbers follow the review payload. */
public final class ChatProjectStructure {
    public record Item(int number, String folder, String name, String kind, int first, int last) {
        public String range() { return first + "–" + last; }
    }

    /** Script targets are matched by path only. No declaration line is claimed for those. */
    public record Link(int from, int line, int to, int packageLine, int typeLine) {
        public boolean byPath() { return typeLine == 0; }
        String target() {
            return byPath() ? "按相对路径匹配" : "包名第 " + packageLine + " 行，类型第 " + typeLine + " 行";
        }
    }

    private final List<Source> sources;
    private final List<Item> items;
    private final List<Link> links;

    ChatProjectStructure(List<Source> sources) {
        this.sources = List.copyOf(sources);
        var entries = new ArrayList<Item>();
        for (int i = 0; i < sources.size(); i++) {
            var file = sources.get(i);
            Path path = Path.of(file.name());
            String folder = path.getParent() == null ? "./" : path.getParent() + "/";
            entries.add(new Item(i + 1, folder, path.getFileName().toString(), file.kind(), file.first(), file.last()));
        }
        items = entries.stream().sorted(Comparator.comparing(Item::folder).thenComparing(Item::name)).toList();
        links = match(this.sources);
    }

    private static List<Link> match(List<Source> sources) {
        var headers = sources.stream().map(ChatProjectImports::header).toList();
        var result = new ArrayList<Link>();
        for (int from = 0; from < sources.size(); from++) {
            String origin = sources.get(from).name();
            boolean java = origin.endsWith(".java");
            var used = new HashSet<Integer>();
            for (var mention : headers.get(from).imports()) {
                int match = -1;
                for (int to = 0; to < sources.size(); to++) {
                    Source target = sources.get(to);
                    if (target.isPatch()) continue;
                    boolean matches = java ? headers.get(to).type().equals(mention.specifier())
                            : ChatProjectImports.matchesPath(origin, mention.specifier(), target.name());
                    if (!matches) continue;
                    if (match != -1) { match = -1; break; }
                    match = to;
                }
                if (match == -1 || match == from || !used.add(match)) continue;
                var target = headers.get(match);
                result.add(new Link(from + 1, mention.line(), match + 1, target.packageLine(), target.typeLine()));
            }
        }
        return List.copyOf(result);
    }

    public List<Item> items() { return items; }
    public List<Link> links() { return links; }
    public Source source(int number) { return sources.get(number - 1); }

    boolean describes(List<Source> selected) {
        if (selected.size() != sources.size()) return false;
        for (int i = 0; i < sources.size(); i++) {
            if (!sources.get(i).sameExcerpt(selected.get(i))) return false;
        }
        return true;
    }

    public String summary() {
        var text = new StringBuilder("本轮结构摘要（仅所选材料）");
        String previous = "";
        for (var item : items) {
            if (!item.folder().equals(previous)) text.append('\n').append(item.folder());
            previous = item.folder();
            text.append("\n  材料 ").append(item.number()).append(" · ").append(item.name()).append(" · ")
                    .append(item.kind()).append(" · ").append(item.range()).append(" 行");
        }
        if (links.isEmpty()) return text.append("\n没有匹配到明确的导入线索。").toString();
        text.append("\n静态导入线索，实际调用待核对");
        for (var link : links) {
            text.append("\n材料 ").append(link.from()).append(" 第 ").append(link.line()).append(" 行 → 材料 ")
                    .append(link.to()).append("（").append(link.target()).append("）");
        }
        return text.toString();
    }
}
