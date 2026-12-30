// JDK 17 source launcher, classpath = the repository's pinned bundletool jar.
import com.android.aapt.Resources.XmlElement;
import com.android.aapt.Resources.XmlNode;
import com.android.bundle.AppDependenciesOuterClass.AppDependencies;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipFile;

/** Static checks for this app. They do not measure runtime SDK traffic. */
class VerifyAdFreeBundle {
    private static final List<String> MARKERS = List.of(
        "com.google.android.gms.permission.AD_ID", "android.permission.ACCESS_ADSERVICES_AD_ID",
        "com.google.android.gms.ads.", "com.google.android.gms.internal.ads_identifier.",
        "com.google.android.libraries.ads.mobile.sdk.", "com.google.android.ump.",
        "com.google.android.gms.internal.consent_sdk.", "androidx.ads.identifier.",
        "android.adservices.adid.", "androidx.privacysandbox.ads.adservices.adid.",
        "AdvertisingIdClient", "getAdvertisingIdInfo", "IAdvertisingIdService", "ca-app-pub-"
    );
    private static final List<String> SDK_PREFIXES = List.of(
        "com.google.android.libraries.ads.", "com.google.android.ump:",
        "com.google.android.gms:play-services-ads", "androidx.ads:",
        "androidx.ads.identifier:", "com.google.ads.mediation:"
    );
    private static final Set<String> issues = new TreeSet<>();

    private static void check(String where, String content) {
        String dotted = content.replace('/', '.');
        for (String key : MARKERS) if (dotted.contains(key)) issues.add(where + " -> " + key);
    }

    private static String attribute(XmlElement node, String key) {
        var attr = node.getAttributeList().stream().filter(a -> key.equals(a.getName()))
            .findFirst().orElseThrow();
        if (!attr.getValue().isEmpty()) return attr.getValue();
        return Integer.toString(attr.getCompiledItem().getPrim().getIntDecimalValue());
    }

    private static void manifest(String path, XmlElement element) {
        for (var attr : element.getAttributeList()) check(path, attr.getValue());
        for (var child : element.getChildList()) if (child.hasElement()) manifest(path, child.getElement());
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || Integer.parseInt(args[1]) <= 0)
            throw new IllegalArgumentException("Expected <app.aab> <versionCode>");
        int manifests = 0, dex = 0, nativeLibs = 0;
        boolean base = false;
        try (var zip = new ZipFile(args[0])) {
            var metadata = zip.getEntry("BUNDLE-METADATA/com.android.tools.build.libraries/dependencies.pb");
            if (metadata == null) throw new IllegalStateException("Missing dependency metadata");
            var deps = AppDependencies.parseFrom(zip.getInputStream(metadata));
            if (deps.getLibraryCount() == 0) throw new IllegalStateException("Empty dependency metadata");
            for (var lib : deps.getLibraryList()) {
                if (!lib.hasMavenLibrary()) throw new IllegalStateException("Review non-Maven library");
                var m = lib.getMavenLibrary();
                String id = m.getGroupId() + ":" + m.getArtifactId() + ":" + m.getVersion();
                if (SDK_PREFIXES.stream().anyMatch(id::startsWith)) issues.add("dependency -> " + id);
                System.out.println(id + "\t" + HexFormat.of().formatHex(lib.getDigests().getSha256().toByteArray()));
            }
            for (var entry : Collections.list(zip.entries())) {
                String path = entry.getName();
                if (path.endsWith("/manifest/AndroidManifest.xml")) {
                    var root = XmlNode.parseFrom(zip.getInputStream(entry)).getElement();
                    if (!root.getName().equals("manifest")) throw new IllegalStateException("Invalid manifest");
                    if (path.equals("base/manifest/AndroidManifest.xml")) {
                        base = attribute(root, "package").equals("com.hebi.livetranslate") &&
                               attribute(root, "versionCode").equals(args[1]);
                    }
                    manifest(path, root);
                    manifests++;
                } else if (path.endsWith(".dex") || path.endsWith(".so")) {
                    if (path.endsWith(".dex")) dex++; else nativeLibs++;
                    check(path, new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.ISO_8859_1));
                }
            }
            if (!base || dex == 0) throw new IllegalStateException("Unexpected package/code or missing DEX");
            System.err.printf("versionCode=%s manifests=%d dependencies=%d dex=%d native=%d%n",
                args[1], manifests, deps.getLibraryCount(), dex, nativeLibs);
        }
        if (!issues.isEmpty()) {
            issues.forEach(System.err::println);
            throw new IllegalStateException("Advertising SDK, ID or API markers found");
        }
        System.err.println("PASS: no known advertising ID / advertising SDK markers");
    }
}
