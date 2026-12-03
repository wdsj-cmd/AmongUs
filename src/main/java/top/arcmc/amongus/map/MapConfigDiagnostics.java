package top.arcmc.amongus.map;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.StringReader;
import java.util.regex.Pattern;

/** Resolves validation paths against the same YAML text that Bukkit loaded. */
final class MapConfigDiagnostics {
    private static final Pattern PATH_PART = Pattern.compile("([^.:\\[\\]]+)|\\[(\\d+)]");

    private final String file;
    private final String yaml;
    private Node root;
    private boolean indexed;

    MapConfigDiagnostics(String file, String yaml) {
        this.file = file;
        this.yaml = yaml;
    }

    String where(String path) {
        if (!indexed) {
            indexed = true;
            try {
                LoaderOptions options = new LoaderOptions();
                options.setMaxAliasesForCollections(Integer.MAX_VALUE);
                root = new Yaml(options).compose(new StringReader(yaml));
            } catch (YAMLException ignored) {
                // Bukkit already parsed the document. Still report the field if its position is unavailable.
            }
        }
        var parts = PATH_PART.matcher(path);
        Node current = root;
        Mark mark = null;
        int matchedLength = 0;
        while (current != null && parts.find()) {
            if (parts.group(2) != null && current instanceof SequenceNode sequence) {
                int index = Integer.parseInt(parts.group(2));
                if (index >= sequence.getValue().size()) {
                    break;
                }
                current = sequence.getValue().get(index);
                mark = current.getStartMark();
            } else if (parts.group(1) != null && current instanceof MappingNode mapping) {
                String key = parts.group(1);
                var entry = mapping.getValue().reversed().stream()
                        .filter(tuple -> tuple.getKeyNode() instanceof ScalarNode scalar && key.equals(scalar.getValue()))
                        .findFirst().orElse(null);
                if (entry == null) {
                    break;
                }
                mark = entry.getKeyNode().getStartMark();
                current = entry.getValueNode();
            } else {
                break;
            }
            matchedLength = parts.end();
        }
        if (mark == null) {
            return file + " [" + path + "]";
        }
        String parent = matchedLength < path.length()
                ? "（上级字段 " + path.substring(0, matchedLength) + " 的位置）" : "";
        return at(file, mark) + " [" + path + "]" + parent;
    }

    static String syntax(String file, Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof MarkedYAMLException marked) {
                Mark mark = marked.getProblemMark();
                return at(file, mark) + " YAML 语法错误: " + marked.getProblem();
            }
        }
        return file + " YAML 读取失败: " + error.getMessage();
    }

    private static String at(String file, Mark mark) {
        return mark == null ? file
                : file + ":" + (mark.getLine() + 1) + ":" + (mark.getColumn() + 1) + ":";
    }

    static final class InvalidField extends IllegalArgumentException {
        final String path;
        final String relatedPath;

        InvalidField(String path, String message) {
            this(path, null, message);
        }

        InvalidField(String path, String relatedPath, String message) {
            super(message);
            this.path = path;
            this.relatedPath = relatedPath;
        }
    }
}
