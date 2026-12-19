package app.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;

/** Conservative local checks. The caller still shows an exact preview for human review. */
final class ChatProjectPolicy {
    private static final Pattern BLOCKED_NAME = Pattern.compile(
            "(?:.*\\.(?:pem|pfx|p12|key|jks|keystore|kdbx|sqlite3?|db|der|crt|cer|gpg|asc|ppk|ovpn|tfstate|netrc|mobileprovision|env)"
            + "|id_(?:rsa|dsa|ecdsa|ed25519).*|(?:authorized_keys|known_hosts|netrc|npmrc|dockerconfigjson|passwd|shadow)"
            + "|(?:.*[-_.])?(?:credentials?|secrets?|passwords?|tokens?|service[-_]?account|kubeconfig|private[-_]?key)(?:[-_.].*)?"
            + "|local[-_].*\\.properties|(?:env|prod|production)\\..*)");
    private static final Pattern CREDENTIAL = Pattern.compile(String.join("|",
            "-----BEGIN [^\\r\\n-]{0,64}PRIVATE KEY-----",
            "(?:sk-|gh[pousr]_|github_pat_|glpat-|xox[baprs]-|npm_|AIza)[a-z0-9_-]{10,}",
            "(?:AKIA|ASIA)[0-9A-Z]{16}\\b",
            "eyJ[a-z0-9_-]{6,}\\.[a-z0-9_-]{6,}\\.[a-z0-9_-]{6,}",
            "(?:bearer|basic)\\h+[a-z0-9+/_.=-]{4,}",
            "(?:[a-z][a-z0-9+.-]{1,18})://[^\\s/@:]{1,200}:[^\\s/@]{1,256}@",
            "(?:api[-_ ]?key|secret|password|passwd|passphrase|private[-_ ]?key|token|authorization|cookie|密码|密钥)"
                    + "[\"']?\\s{0,20}(?:[:=：]|=>)\\s{0,20}[\"']?[^\\s\"',;}]",
            "(?:authorization|cookie|x-api-key)[\"']\\s{0,8},\\s{0,8}[\"'][^\"']"),
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern LOCAL = Pattern.compile("(?i)(?:/(?:Users|home)/[^\\s/]+|[a-z]:[\\\\/]Users[\\\\/][^\\s/\\\\]+)");
    private static final Pattern HIDDEN = Pattern.compile("[\\p{Cc}&&[^\\t\\n\\r]]|[\\p{Cf}\\p{Zl}\\p{Zp}]");

    private ChatProjectPolicy() { }

    static void path(Path relative) throws IOException {
        if (relative.isAbsolute() || relative.toString().isBlank() || relative.getNameCount() > 48
                || bytes(relative.toString()) > 600) throw unsafePath();
        for (Path part : relative) {
            String name = part.toString().toLowerCase(Locale.ROOT);
            if (name.isBlank() || !name.equals(name.strip()) || name.startsWith(".") || name.contains("\\")
                    || name.contains(":") || name.matches("(?s).*[\\r\\n\\t].*") || HIDDEN.matcher(name).find()
                    || BLOCKED_NAME.matcher(name).matches() || CREDENTIAL.matcher(name).find()) throw unsafePath();
        }
    }

    static IOException unsafePath() {
        return new IOException("请选择当前项目内的普通文本文件。隐藏路径、敏感文件和链接无法加入。");
    }

    static void text(String value) throws IOException {
        if (HIDDEN.matcher(value).find() || !StandardCharsets.UTF_8.newEncoder().canEncode(value))
            throw new IOException("材料含二进制或不可见控制字符，请选择普通 UTF-8 文本。");
        if (CREDENTIAL.matcher(value).find())
            throw new IOException("检测到疑似凭据，未加入材料。请移除敏感信息后再试。");
    }

    static String pasted(String value, Path selected, Path root) throws IOException {
        if (value == null || value.isBlank()) return "";
        if (value.length() > ChatProjectMaterials.MAX_BYTES) throw overBudget();
        text(value);
        String stripped = value.replace("\r\n","\n").replace('\r','\n').strip()
                .replace(selected + "/", "./").replace(root + "/", "./");
        return LOCAL.matcher(stripped).replaceAll("~");
    }

    static void outgoing(String value, Path selected, Path root) throws IOException {
        if (bytes(value) > ChatProjectMaterials.MAX_BYTES) throw overBudget();
        text(value);
        if (value.contains(selected.toString()) || value.contains(root.toString()) || LOCAL.matcher(value).find())
            throw new IOException("材料里仍有本机完整路径，请缩小行范围或去掉路径后再核对。");
    }

    static IOException overBudget() {
        return new IOException("本轮材料超过 20 KiB。请缩小行范围或移除部分材料。");
    }

    static int bytes(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }
}
