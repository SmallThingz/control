import java.nio.file.Files
import java.nio.file.Path
import java.util.regex.Pattern
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

/** Check Android translation coverage and formatting without changing resources. */
class LocaleValidator {
    static final Pattern FORMAT = Pattern.compile(
        /%(?:(\d+)\$)?([-#+ 0,(<]*)(\d+)?(?:\.(\d+))?([tT][A-Za-z]|[A-Za-z%])/,
        Pattern.UNICODE_CHARACTER_CLASS)
    static final Set<String> KINDS = ['string', 'plurals', 'string-array'] as Set
    // NativeUI 411a6ef59ef0ed21018c34861fb48bba05d16183 owns the defaults in
    // src/main/res/values/native_theme_strings.xml. Only fill pinned locale gaps.
    static final Map<String, String> LIBRARY_STRINGS = [
        native_theme_title: 'Theme', native_theme_system: 'Auto',
        native_theme_light: 'Light', native_theme_dark: 'Dark'
    ]
    static final Set<String> LIBRARY_OVERRIDE_LOCALES = ['pl', 'pa-rIN', 'vi', 'zh-rTW'] as Set
    static final List<String> DEFAULT_LOCALES = [
        'ar', 'de', 'es', 'fa', 'fr', 'hi', 'in', 'it', 'ja', 'ko', 'pt',
        'pt-rBR', 'ru', 'tr', 'zh-rCN', 'zh-rTW', 'vi', 'pl', 'pa-rIN'
    ]
    static final List<String> TECHNICAL_LITERALS = ['allow-external-apps', 'su -c']
    // URI syntax is ASCII; surrounding Japanese postpositions are not URL paths.
    static final Pattern URL = ~/https?:\/\/[A-Za-z0-9:\/?#\[\]@!$&()*+,;=%._~-]+/
    static final String URL_TRAILING_PUNCTUATION = '.,;:!?)]}。，、；：！？）】》»'

    static Map<List, Integer> signature(String value) {
        Map<List, Integer> result = [:]
        BigInteger implicit = 0
        BigInteger previous = null
        def matcher = FORMAT.matcher(value)
        while (matcher.find()) {
            String conversion = matcher.group(5)
            if (conversion in ['%', 'n']) continue
            BigInteger index
            if (matcher.group(2).contains('<')) {
                if (previous == null) {
                    throw new IllegalArgumentException('format reuses an argument before one exists')
                }
                index = previous
            } else if (matcher.group(1) != null) {
                index = new BigInteger(matcher.group(1))
                if (index < 1) throw new IllegalArgumentException('format argument indexes start at 1')
            } else {
                index = ++implicit
            }
            previous = index
            def key = [index, conversion]
            result[key] = (result[key] ?: 0) + 1
        }
        result
    }

    static Map<String, Integer> technicalLiterals(String value) {
        Map<String, Integer> result = [:]
        def matcher = URL.matcher(value)
        while (matcher.find()) {
            String literal = matcher.group()
            while (literal && URL_TRAILING_PUNCTUATION.contains(literal.substring(literal.length() - 1))) {
                literal = literal.substring(0, literal.length() - 1)
            }
            result[literal] = (result[literal] ?: 0) + 1
        }
        for (String literal : TECHNICAL_LITERALS) {
            def pattern = Pattern.compile('(?<![A-Za-z0-9_-])' + Pattern.quote(literal) + '(?![A-Za-z0-9_-])')
            matcher = pattern.matcher(value)
            while (matcher.find()) result[literal] = (result[literal] ?: 0) + 1
        }
        result
    }

    /** Check Android escaping after decoding XML entities. */
    static List<String> androidEscaping(String value) {
        List<String> errors = []
        boolean quoted = false
        int index = 0
        while (index < value.length()) {
            String character = value.substring(index, index + 1)
            if (character == '\\') {
                index++
                if (index == value.length()) {
                    errors.add('ends with an incomplete Android escape')
                    break
                }
                if (value.substring(index, index + 1) == 'u') {
                    String digits = value.substring(index + 1, Math.min(index + 5, value.length()))
                    if (!(digits ==~ /[0-9a-fA-F]{4}/)) errors.add('has an invalid Android Unicode escape')
                    index += 4
                }
            } else if (character == '"') {
                quoted = !quoted
            } else if (character == "'" && !quoted) {
                errors.add('has an unescaped Android apostrophe')
            }
            index++
        }
        if (quoted) errors.add('has an unclosed Android quoted region')
        errors
    }

    static boolean validFormat(String value) {
        int index = 0
        def matcher = FORMAT.matcher(value)
        while (index < value.length()) {
            if (value.charAt(index) != '%' as char) {
                index++
                continue
            }
            matcher.region(index, value.length())
            if (!matcher.lookingAt()) return false
            String conversion = matcher.group(5)
            if (conversion.length() == 1 && !'bBhHsScCdoxXeEfgGaA%n'.contains(conversion)) return false
            index = matcher.end()
        }
        true
    }

    static List<Element> children(Element parent, Set<String> kinds) {
        List<Element> result = []
        for (Node node = parent.firstChild; node != null; node = node.nextSibling) {
            if (node instanceof Element && !node.namespaceURI && kinds.contains(node.tagName)) {
                result.add((Element) node)
            }
        }
        result
    }

    static DocumentBuilderFactory xmlFactory() {
        def factory = DocumentBuilderFactory.newInstance()
        factory.namespaceAware = true
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, '')
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, '')
        factory
    }

    static Map resources(Path directory) {
        Map<String, Element> result = [:]
        List<String> errors = []
        if (!Files.isDirectory(directory)) return [values: result, errors: errors]
        List<Path> files = []
        Files.newDirectoryStream(directory, '*.xml').withCloseable { stream ->
            stream.each { files.add(it) }
        }
        def builder = xmlFactory().newDocumentBuilder()
        builder.setErrorHandler(new DefaultHandler() {
            @Override void error(SAXParseException error) { throw error }
            @Override void fatalError(SAXParseException error) { throw error }
        })
        for (Path file : files.sort()) {
            Element root
            try {
                root = builder.parse(file.toFile()).documentElement
            } catch (org.xml.sax.SAXException | IOException error) {
                errors.add("${file}: ${error.message}".toString())
                continue
            }
            for (Element node : children(root, KINDS)) {
                String name = node.getAttribute('name')
                if (!name) {
                    errors.add("${file}: unnamed ${node.tagName}".toString())
                    continue
                }
                if (result.containsKey(name)) errors.add("${file}: duplicate resource ${name}".toString())
                result[name] = node
                def items = node.tagName == 'string' ? [node] : children(node, ['item'] as Set)
                for (Element item : items) {
                    for (String error : androidEscaping(item.textContent)) {
                        errors.add("${file}: ${name} ${error}".toString())
                    }
                }
            }
        }
        [values: result, errors: errors]
    }

    static List<String> validate(Path root, List<String> locales) {
        def sourceResources = resources(root.resolve('values'))
        Map<String, Element> base = sourceResources.values
        List<String> errors = sourceResources.errors
        if (!base) {
            errors.add('No English resources found in values.')
            return errors
        }
        for (String name : base.keySet().intersect(LIBRARY_STRINGS.keySet()).sort()) {
            errors.add("English: ${name} belongs to NativeUI; do not duplicate its default".toString())
        }
        def required = base.findAll { name, value -> value.getAttribute('translatable') != 'false' }
        for (String locale : locales) {
            Path directory = root.resolve("values-${locale}".toString())
            def targetResources = resources(directory)
            Map<String, Element> translated = targetResources.values
            errors.addAll(targetResources.errors)
            if (!Files.isDirectory(directory)) {
                errors.add("${locale}: locale directory is missing".toString())
                continue
            }
            for (String name : (required.keySet() - translated.keySet()).sort()) {
                errors.add("${locale}: missing ${name}".toString())
            }
            for (entry in translated) {
                String name = entry.key
                Element value = entry.value
                Element original = base[name]
                if (original == null) {
                    if (LIBRARY_STRINGS.containsKey(name) && locale in LIBRARY_OVERRIDE_LOCALES) {
                        original = xmlFactory().newDocumentBuilder().newDocument().createElement('string')
                        original.setAttribute('name', name)
                        original.textContent = LIBRARY_STRINGS[name]
                    } else {
                        errors.add("${locale}: unknown resource ${name}".toString())
                        continue
                    }
                }
                if (original.getAttribute('translatable') == 'false') {
                    errors.add("${locale}: non-translatable resource ${name} was translated".toString())
                    continue
                }
                if (value.tagName != original.tagName) {
                    errors.add("${locale}: ${name} changes resource type".toString())
                    continue
                }
                List<List<Element>> pairs = []
                if (value.tagName == 'string') {
                    pairs.add([original, value])
                } else if (value.tagName == 'string-array') {
                    def sourceItems = children(original, ['item'] as Set)
                    def targetItems = children(value, ['item'] as Set)
                    if (sourceItems.size() != targetItems.size()) {
                        errors.add("${locale}: ${name} changes array length".toString())
                    }
                    for (int i = 0; i < Math.min(sourceItems.size(), targetItems.size()); i++) {
                        pairs.add([sourceItems[i], targetItems[i]])
                    }
                } else {
                    def sourceItems = children(original, ['item'] as Set).collectEntries { item ->
                        [(item.getAttribute('quantity')): item]
                    }
                    def targetItems = children(value, ['item'] as Set)
                    def quantities = targetItems.collect { it.getAttribute('quantity') }
                    if (!quantities.contains('other') || quantities.size() != quantities.toSet().size()) {
                        errors.add("${locale}: ${name} needs one other quantity and no duplicates".toString())
                    }
                    if (quantities.any { !(it in ['zero', 'one', 'two', 'few', 'many', 'other']) }) {
                        errors.add("${locale}: ${name} has an invalid plural quantity".toString())
                    }
                    Element fallback = sourceItems['other']
                    if (fallback == null) {
                        errors.add("English: ${name} has no other plural quantity".toString())
                        continue
                    }
                    for (Element item : targetItems) {
                        pairs.add([sourceItems.getOrDefault(item.getAttribute('quantity'), fallback), item])
                    }
                }
                for (pair in pairs) {
                    Element source = pair[0]
                    Element target = pair[1]
                    String translatedText = target.textContent
                    if (technicalLiterals(source.textContent) != technicalLiterals(translatedText)) {
                        errors.add("${locale}: ${name} changes a technical literal or URL".toString())
                    }
                    // Python str.strip also recognizes nonbreaking spaces and NEL.
                    if (translatedText.codePoints().allMatch { int c ->
                        Character.isWhitespace(c) || Character.isSpaceChar(c) || c == 0x85
                    }) errors.add("${locale}: ${name} has empty text".toString())
                    if (original.getAttribute('formatted') == 'false') continue
                    try {
                        def expected = signature(source.textContent)
                        def actual = signature(translatedText)
                        if (expected && (!validFormat(source.textContent) || !validFormat(translatedText))) {
                            errors.add("${locale}: ${name} has an invalid percent format".toString())
                        }
                        boolean matches
                        // Singular/dual/zero words may omit decimal counts, but no
                        // other placeholders or introduced argument types/counts.
                        if (value.tagName == 'plurals' && target.getAttribute('quantity') in ['zero', 'one', 'two']) {
                            matches = actual.every { key, count -> count <= (expected[key] ?: 0) } &&
                                expected.every { key, count -> count <= (actual[key] ?: 0) || key[1] == 'd' }
                        } else {
                            matches = expected == actual
                        }
                        if (!matches) errors.add("${locale}: ${name} changes format arguments".toString())
                    } catch (IllegalArgumentException error) {
                        errors.add("${locale}: ${name}: ${error.message}".toString())
                    }
                }
            }
        }
        errors
    }

    static int run(String[] args) {
        Path root = Path.of(System.getProperty('control.locales.repo', '.'), 'app/src/main/res')
        List<String> locales = DEFAULT_LOCALES
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case ['--help', '-h']:
                    println 'Usage: scripts/validate-locales.sh [--res DIRECTORY] [--locales LOCALE ...]'
                    println '       scripts/validate-locales.sh --test'
                    return 0
                case '--res':
                    if (++i == args.length || args[i].startsWith('--')) {
                        System.err.println('--res requires a directory')
                        return 2
                    }
                    root = Path.of(args[i])
                    break
                case '--locales':
                    locales = []
                    while (i + 1 < args.length && !args[i + 1].startsWith('-')) locales.add(args[++i])
                    if (!locales) {
                        System.err.println('--locales requires at least one locale')
                        return 2
                    }
                    break
                default:
                    System.err.println("Unknown argument: ${args[i]}")
                    return 2
            }
        }
        def errors = validate(root, locales)
        errors.each { System.err.println(it) }
        if (errors) {
            System.err.println("${errors.size()} localization errors")
            return 1
        }
        println "Translation coverage and format arguments passed for ${locales.size()} locales."
        0
    }

    static void main(String[] args) {
        System.exit(run(args))
    }
}
