import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Static source contracts only; no Android resource or runtime qualification. */
public final class CheckFixture {
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String ACCESS_CONTROL_VERSION = "app.smallthingz.mcp.android.v1.ACCESS_CONTROL_VERSION";

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static Element xml(Path path) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(path.toFile()).getDocumentElement();
    }

    private static List<Element> children(Element parent, String name) {
        var result = new ArrayList<Element>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element && node.getNodeName().equals(name)) result.add((Element) node);
        }
        return result;
    }

    private static Element only(Element parent, String name) {
        var elements = children(parent, name);
        require(elements.size() == 1, "Expected one " + name);
        return elements.get(0);
    }

    private static Map<String, Element> named(Element parent, String tag, String namespace) {
        var result = new HashMap<String, Element>();
        for (var element : children(parent, tag)) {
            String name = element.getAttributeNS(namespace, "name");
            require(!name.isEmpty() && result.put(name, element) == null, "Missing/duplicate " + tag + " name");
        }
        return result;
    }

    private static void attribute(Element element, String name, String value) {
        require(element != null && element.hasAttributeNS(ANDROID, name)
                && element.getAttributeNS(ANDROID, name).equals(value), "Unexpected android:" + name);
    }

    private static void checkProviderTransactions(Path aidl) throws Exception {
        String source = Files.readString(aidl)
                .replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", "")
                .replaceAll("\\s+", " ").strip();
        String declaration = "oneway interface IAndroidMcpProvider {";
        int start = source.indexOf(declaration);
        require(start >= 0 && source.endsWith("}"), "Expected one-way provider interface");
        String transactions = source.substring(start + declaration.length(), source.length() - 1).strip();
        require(transactions.equals(String.join(" ",
                "void getAccess(IAndroidMcpCallback callback);",
                "void requestConsent(IAndroidMcpCallback callback);",
                "void rpc(String message, IAndroidMcpCallback callback);",
                "void getAccessState(IAndroidMcpCallback callback);",
                "void revokeAccess(String throughRevision, IAndroidMcpCallback callback);")),
                "Expected five provider transactions in order, with v1 transactions unchanged");
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 2, "Usage: CheckFixture.java FIXTURE REPO");
        Path fixture = Path.of(args[0]), repo = Path.of(args[1]);
        var root = xml(fixture.resolve("AndroidManifest.xml"));
        require(root.getAttribute("package").equals("app.smallthingz.control.qa.mcpprovider"), "Fixture package");
        var app = only(root, "application");
        attribute(app, "testOnly", "true");
        attribute(app, "debuggable", "false");
        attribute(app, "allowBackup", "false");
        var services = named(app, "service", ANDROID);
        require(services.keySet().equals(Set.of(".PlainProvider", ".MissingDescriptionProvider", ".LongDescriptionProvider")), "Three services");
        attribute(services.get(".PlainProvider"), "description", "@string/description_plain");
        require(!services.get(".MissingDescriptionProvider").hasAttributeNS(ANDROID, "description"), "Missing description must stay absent");
        attribute(services.get(".LongDescriptionProvider"), "description", "@string/description_long");
        for (var service : services.values()) {
            attribute(service, "exported", "true");
            attribute(only(only(service, "intent-filter"), "action"), "name", "app.smallthingz.mcp.android.BIND_PROVIDER_V1");
            var version = named(service, "meta-data", ANDROID).get(ACCESS_CONTROL_VERSION);
            attribute(version, "value", "2");
            require(!version.hasAttributeNS(ANDROID, "resource"), "Access-control version must be an integer literal");
        }
        var activities = named(app, "activity", ANDROID);
        attribute(activities.get(".ConsentActivity"), "exported", "false");
        attribute(activities.get(".ConsentActivity"), "launchMode", "standard");
        attribute(activities.get(".ConsentActivity"), "taskAffinity", "");
        attribute(activities.get(".FixtureActivity"), "permission", "android.permission.DUMP");
        require(root.getElementsByTagName("category").getLength() == 0, "No launcher/fullscreen entry");
        require(named(root, "uses-permission", ANDROID).keySet().equals(Set.of("android.permission.HIDE_OVERLAY_WINDOWS")), "Fixture permissions");
        var resources = named(xml(fixture.resolve("res/values/strings.xml")), "string", null);
        require(resources.get("description_plain").getTextContent().equals(
                "Read-only synthetic QA tools. Access requires this provider’s consent."),
                "The provider is the sole consent surface");
        require(resources.containsKey("description_long"), "Long description resource");
        String description = resources.get("description_long").getTextContent();
        require(description.getBytes(StandardCharsets.UTF_8).length > 512, "Long description exceeds source byte budget");
        for (String vector : List.of("é", "😀", "\u202e", "\u202c", "\u2066", "\u2069", "\u00a0", "\u2003", "\\t", "\\n", "\\u0001")) {
            require(description.contains(vector), "Missing description vector: " + vector);
        }
        for (String name : List.of("IAndroidMcpCallback", "IAndroidMcpProvider")) {
            Path relative = Path.of("app/smallthingz/mcp/android/v1", name + ".aidl");
            Path aidl = fixture.resolve("aidl").resolve(relative);
            require(Files.mismatch(aidl, repo.resolve("app/src/main/aidl").resolve(relative)) == -1,
                    "AIDL differs: " + name);
            if (name.equals("IAndroidMcpProvider")) checkProviderTransactions(aidl);
        }
        System.out.println("Static fixture contract: manifest, access-control v2 metadata, description vectors and AIDL passed");
    }
}
