import java.nio.file.*;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.*;

/** Produce SDK package.xml files from the official repository catalogue. */
class WriteSdkPackages {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected work and staging directories");
        Path work = Path.of(args[0]), staging = Path.of(args[1]);
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var builder = factory.newDocumentBuilder();
        Document catalog = builder.parse(work.resolve("repository2-3.xml").toFile());
        var transformerFactory = TransformerFactory.newInstance();
        transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        transformerFactory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
        for (var entry : Map.of(
                "platforms;android-37.0", "platforms/android-37.0",
                "build-tools;36.0.0", "build-tools/36.0.0",
                "build-tools;37.0.0", "build-tools/37.0.0",
                "ndk;29.0.14206865", "ndk/29.0.14206865").entrySet()) {
            Path metadata = work.resolve("sdk").resolve(entry.getValue()).resolve("package.xml");
            if (Files.isRegularFile(metadata)) continue;
            Element official = find(catalog, "remotePackage", "path", entry.getKey());
            Document local = builder.newDocument();
            String common = "http://schemas.android.com/repository/android/common/02";
            Element root = local.createElementNS(common, "common:repository");
            root.setAttribute("xmlns:common", common);
            var attrs = catalog.getDocumentElement().getAttributes();
            for (int i = 0; i < attrs.getLength(); i++) {
                Node attr = attrs.item(i);
                if (attr.getNodeName().startsWith("xmlns:")) root.setAttribute(attr.getNodeName(), attr.getNodeValue());
            }
            local.appendChild(root);
            var refs = official.getElementsByTagName("uses-license");
            if (refs.getLength() > 0) {
                String id = ((Element) refs.item(0)).getAttribute("ref");
                root.appendChild(local.importNode(find(catalog, "license", "id", id), true));
            }
            Element installed = local.createElement("localPackage");
            installed.setAttribute("path", entry.getKey());
            String obsolete = official.getAttribute("obsolete");
            installed.setAttribute("obsolete", obsolete.isEmpty() ? "false" : obsolete);
            for (Node child = official.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element && !child.getNodeName().equals("archives") && !child.getNodeName().equals("channelRef"))
                    installed.appendChild(local.importNode(child, true));
            }
            root.appendChild(installed);
            Path output = staging.resolve(entry.getKey().replace(';', '-') + ".xml");
            transformerFactory.newTransformer().transform(new DOMSource(local), new StreamResult(output.toFile()));
            Files.move(output, metadata, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static Element find(Document document, String tag, String key, String value) {
        var nodes = document.getElementsByTagName(tag);
        Element found = null;
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            if (node.getAttribute(key).equals(value)) {
                if (found != null) throw new IllegalArgumentException("Duplicate catalogue entry: " + tag);
                found = node;
            }
        }
        if (found == null) throw new IllegalArgumentException("Missing catalogue entry: " + tag + " " + value);
        return found;
    }
}
