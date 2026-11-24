import com.android.tools.r8.Diagnostic;
import com.android.tools.r8.DiagnosticsHandler;
import com.android.tools.r8.Version;
import com.android.tools.r8.references.*;
import com.android.tools.r8.retrace.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** Offline typed mapping reader; does not load APK code or any target classes. */
public class TypedRetrace {
  static String str(String value) {
    StringBuilder out = new StringBuilder("\"");
    for (char c : value.toCharArray()) {
      if (c == '\\' || c == '"') out.append('\\').append(c);
      else if (c < 32) out.append(String.format("\\u%04x", (int)c));
      else out.append(c);
    }
    return out.append('"').toString();
  }
  static String candidate(boolean unknown, String holder, String name, String descriptor) {
    return "{\"unknown\":" + unknown + ",\"holder\":" + str(holder)
      + ",\"name\":" + str(name) + ",\"descriptor\":"
      + (descriptor == null ? "null" : str(descriptor)) + "}";
  }
  public static void main(String[] args) throws Exception {
    if (args.length != 2) throw new IllegalArgumentException("mapping[.gz] queries.tsv");
    byte[] mapping;
    try (InputStream file = Files.newInputStream(Path.of(args[0]));
         InputStream in = args[0].endsWith(".gz") ? new GZIPInputStream(file) : file) {
      mapping = in.readAllBytes();
    }
    List<String> diagnostics = new ArrayList<>();
    DiagnosticsHandler handler = new DiagnosticsHandler() {
      public void error(Diagnostic d) { throw new IllegalArgumentException(d.getDiagnosticMessage()); }
      public void warning(Diagnostic d) { diagnostics.add("warning: " + d.getDiagnosticMessage()); }
      public void info(Diagnostic d) { diagnostics.add("info: " + d.getDiagnosticMessage()); }
    };
    Retracer retracer = Retracer.createDefault(ProguardMapProducer.fromBytes(mapping), handler);
    System.out.println("{\"r8_version\":" + str(Version.getVersionString()) + "}");
    for (String line : Files.readAllLines(Path.of(args[1]), StandardCharsets.UTF_8)) {
      if (line.isEmpty()) continue;
      String[] fields = line.split("\t", -1);
      if (fields.length != 5) throw new IllegalArgumentException("Malformed query");
      String id = fields[0], kind = fields[1], holder = fields[2], name = fields[3], desc = fields[4];
      List<String> values = new ArrayList<>();
      boolean ambiguous, empty;
      if (kind.equals("methods")) {
        RetraceMethodResult result = retracer.retraceMethod(Reference.methodFromDescriptor(holder, name, desc));
        ambiguous = result.isAmbiguous(); empty = result.isEmpty();
        result.forEach(element -> {
          RetracedMethodReference reference = element.getRetracedMethod();
          if (reference.isUnknown()) values.add(candidate(true,
            element.getClassElement().getRetracedClass().getClassReference().getDescriptor(), reference.getMethodName(), null));
          else {
            MethodReference known = reference.asKnown().getMethodReference();
            values.add(candidate(false, known.getHolderClass().getDescriptor(), known.getMethodName(), known.getMethodDescriptor()));
          }
        });
      } else if (kind.equals("fields")) {
        RetraceFieldResult result = retracer.retraceField(Reference.field(Reference.classFromDescriptor(holder), name, Reference.typeFromDescriptor(desc)));
        ambiguous = result.isAmbiguous(); empty = result.isEmpty();
        result.forEach(element -> {
          RetracedFieldReference reference = element.getField();
          if (reference.isUnknown()) values.add(candidate(true,
            element.getClassElement().getRetracedClass().getClassReference().getDescriptor(), reference.getFieldName(), null));
          else {
            FieldReference known = reference.asKnown().getFieldReference();
            values.add(candidate(false, known.getHolderClass().getDescriptor(), known.getFieldName(), known.getFieldType().getDescriptor()));
          }
        });
      } else throw new IllegalArgumentException("Unknown member kind");
      System.out.println("{\"id\":" + str(id) + ",\"ambiguous\":" + ambiguous + ",\"empty\":" + empty
        + ",\"candidates\":[" + String.join(",", values) + "]}");
    }
    System.out.println("{\"diagnostics\":[" + String.join(",", diagnostics.stream().map(TypedRetrace::str).toList()) + "]}");
  }
}
