import arvelocity.VelocityLinkage;
import arvelocity.VelocityLinkage.Anchor;
import arvelocity.VelocityLinkage.Hook;
import arvelocity.VelocityLinkage.Member;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Writes the hooks manifest (schema 1) and its human-readable HOOKS.md from the hook table the mod checks at
 * startup (arvelocity.VelocityLinkage, taken from the built classes), so that there is no second list.
 *
 *   HooksManifest <addon version> <manifest out> <HOOKS.md out> <host>|<version>|<jar>|<sha256>|<date> ...
 *
 * The hosts are written in the order of their first verified record; every host of the table needs one.
 */
public final class HooksManifest {
    private record Verified(String version, String jar, String sha256, String date) {
    }

    public static void main(String[] args) throws Exception {
        String version = args[0];
        Map<String, List<Verified>> hosts = new LinkedHashMap<>();
        for (int i = 3; i < args.length; i++) {
            String[] parts = args[i].split("\\|", -1);
            hosts.computeIfAbsent(parts[0], host -> new ArrayList<>()).add(new Verified(parts[1], parts[2], parts[3], parts[4]));
        }
        // @Pseudo has no required build-time jar. Never claim verification of an absent host.
        hosts.putIfAbsent("particlestorm", List.of());
        for (Hook hook : VelocityLinkage.manifestHooks()) {
            if (!hosts.containsKey(hook.host())) {
                throw new IllegalStateException("no verified record for host " + hook.host());
            }
        }
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"schema\": 1,\n  \"addon\": ").append(text(VelocityLinkage.ADDON)).append(",\n  \"addonVersion\": ").append(text(version))
                .append(",\n  \"hosts\": [");
        boolean firstHost = true;
        for (Map.Entry<String, List<Verified>> host : hosts.entrySet()) {
            json.append(firstHost ? "\n" : ",\n").append("    {\n      \"modId\": ").append(text(host.getKey())).append(",\n      \"verified\": [");
            firstHost = false;
            List<String> records = new ArrayList<>();
            for (Verified verified : host.getValue()) {
                records.add("\n        {\"version\": " + text(verified.version()) + ", \"jar\": " + text(verified.jar()) + ", \"sha256\": " + text(verified.sha256())
                        + ", \"date\": " + text(verified.date()) + "}");
            }
            json.append(String.join(",", records)).append("\n      ],\n      \"hooks\": [");
            List<String> hooks = new ArrayList<>();
            for (Hook hook : VelocityLinkage.manifestHooks()) {
                if (hook.host().equals(host.getKey())) {
                    hooks.add(hook(hook));
                }
            }
            json.append(String.join(",", hooks)).append("\n      ]\n    }");
        }
        json.append("\n  ]\n}\n");
        Path manifest = Path.of(args[1]);
        Files.createDirectories(manifest.getParent());
        Files.writeString(manifest, json, StandardCharsets.UTF_8);
        Files.writeString(Path.of(args[2]), markdown(version, hosts), StandardCharsets.UTF_8);
    }

    private static String hook(Hook hook) {
        List<String> anchors = new ArrayList<>();
        for (Anchor anchor : hook.anchors()) {
            if (anchor.type().equals("LDC")) {
                // The constant by its type and value; a number is written as a JSON number.
                boolean number = List.of("I", "J", "F", "D").contains(anchor.owner());
                anchors.add("{\"type\": \"LDC\", \"owner\": " + text(anchor.owner()) + ", \"desc\": " + (number ? anchor.desc() : text(anchor.desc())) + "}");
            } else {
                anchors.add("{\"type\": " + text(anchor.type()) + ", \"owner\": " + text(anchor.owner()) + ", \"name\": " + text(anchor.name()) + ", \"desc\": "
                        + text(anchor.desc()) + "}");
            }
        }
        List<String> members = new ArrayList<>();
        for (Member member : hook.members()) {
            members.add("{\"kind\": " + text(member.kind()) + ", \"owner\": " + text(member.owner()) + ", \"name\": " + text(member.name()) + ", \"desc\": "
                    + text(member.desc()) + (member.access().isEmpty() ? "" : ", \"access\": [" + String.join(", ", member.access().stream().map(HooksManifest::text).toList()) + "]")
                    + "}");
        }
        // A hook on the class alone has neither method nor desc.
        String method = hook.method().isEmpty() ? "" : ", \"method\": " + text(hook.method()) + ", \"desc\": " + text(hook.desc());
        return "\n        {\"branch\": " + text(hook.branch()) + ", \"kind\": " + text(hook.kind()) + ", \"class\": " + text(hook.owner()) + method
                + ",\n         \"anchors\": [" + String.join(", ", anchors) + "],\n         \"members\": ["
                + String.join(",\n                     ", members) + "]}";
    }

    private static String markdown(String version, Map<String, List<Verified>> hosts) {
        StringBuilder md = new StringBuilder();
        md.append("# Hooks of ar_velocity ").append(version).append("\n\n");
        md.append("Generated at build time from the hook table the mod checks at startup (META-INF/hooks/ar_velocity.json in the jar).\n"
                + "A branch runs when all its hooks are present and its prerequisite is active. A missing hook disables only its branch\n"
                + "and the branches that depend on it. The log names each missing hook once in this format\n"
                + "`[ar_velocity] hook unavailable: <branch> -> <hook> (<what is missing>)`. The verified builds are for reference.\n\n");
        md.append("## Branches\n\n| branch | needs | mixins |\n|---|---|---|\n");
        for (VelocityLinkage.Branch branch : VelocityLinkage.branches()) {
            md.append("| ").append(branch.name()).append(" | ").append(branch.requires() == null ? "-" : branch.requires() + (branch.name().equals(VelocityLinkage.CPU_ENTITY) ? ", entity-readers" : branch.name().equals(VelocityLinkage.PARTICLE_LAYOUT) ? ", particle-readers" : "")).append(" | ")
                    .append(branch.mixins().isEmpty() ? "API checks only" : String.join(", ", branch.mixins())).append(" |\n");
        }
        md.append("| macro | ").append(VelocityLinkage.VELOCITY).append(" | irisapi listener (no mixin) |\n");
        for (Map.Entry<String, List<Verified>> host : hosts.entrySet()) {
            md.append("\n## Host `").append(host.getKey()).append("`\n\nVerified with:\n\n");
            if (host.getValue().isEmpty()) md.append("Optional. Checked at postApply if the host is present.\n");
            for (Verified verified : host.getValue()) {
                md.append("- ").append(verified.version()).append(verified.jar().isEmpty() ? "" : " (`" + verified.jar() + "`, sha256 " + verified.sha256() + ")")
                        .append(", ").append(verified.date()).append("\n");
            }
            md.append("\n| branch | kind | hook | anchors | members |\n|---|---|---|---|---|\n");
            for (Hook hook : VelocityLinkage.manifestHooks()) {
                if (!hook.host().equals(host.getKey())) {
                    continue;
                }
                List<String> anchors = hook.anchors().stream().map(Anchor::toString).toList();
                List<String> members = new ArrayList<>();
                for (Member member : hook.members()) {
                    members.add(member.kind() + " " + member.name() + " " + member.desc() + (member.access().isEmpty() ? "" : " (" + String.join(" ", member.access()) + ")"));
                }
                String where = hook.kind().equals("resource") ? "`" + hook.method() + "` sha256 " + hook.desc() : "`" + hook.where() + "`";
                md.append("| ").append(hook.branch()).append(" | ").append(hook.kind()).append(" | ").append(where).append(" | ").append(cell(anchors)).append(" | ")
                        .append(cell(members)).append(" |\n");
            }
        }
        return md.toString();
    }

    private static String cell(List<String> items) {
        return items.isEmpty() ? "" : "`" + String.join("`<br>`", items) + "`";
    }

    private static String text(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
