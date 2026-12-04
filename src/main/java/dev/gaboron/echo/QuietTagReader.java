package dev.gaboron.echo;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Loads a private copy of the host's bundled reader with diagnostic output kept inside Echo's boundary. */
public final class QuietTagReader extends ClassLoader {
    private static final String TAG_PACKAGE = "org.jaudiotagger.";
    private static final ClassDesc SINK = ClassDesc.of(QuietTagReader.class.getName());
    private static final ClassDesc PRINT_STREAM = ClassDesc.of("java.io.PrintStream");
    private static final ClassDesc NOP_LOGGER = ClassDesc.of("org.slf4j.helpers.NOPLogger");
    private static final MethodTypeDesc THROWABLE_SINK = MethodTypeDesc.ofDescriptor("(Ljava/lang/Throwable;)V");
    private static final Set<String> JAVA_THROWABLES = Set.of("java/lang/Throwable", "java/lang/Exception",
            "java/lang/RuntimeException", "java/lang/Error", "java/io/IOException");
    private static final Logger SILENT = Logger.getAnonymousLogger();
    public static final PrintStream DISCARD = new PrintStream(OutputStream.nullOutputStream());

    static {
        SILENT.setUseParentHandlers(false);
        SILENT.setLevel(Level.OFF);
    }

    private final ClassLoader host;

    QuietTagReader(ClassLoader host) {
        super(QuietTagReader.class.getClassLoader());
        this.host = host;
    }

    @Override protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!name.startsWith(TAG_PACKAGE)) return super.loadClass(name, resolve);
        var resolved = findLoadedClass(name);
        if (resolved == null) resolved = findClass(name);
        if (resolve) resolveClass(resolved);
        return resolved;
    }

    @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
        try (var bytes = host.getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (bytes == null) throw new ClassNotFoundException(name);
            var file = ClassFile.of();
            var sanitized = file.transformClass(file.parse(bytes.readAllBytes()), ClassTransform.transformingMethodBodies(
                    (builder, element) -> {
                        if (element instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESTATIC
                                && call.owner().asInternalName().equals("java/util/logging/Logger")
                                && (call.name().equalsString("getLogger") || call.name().equalsString("getGlobal")
                                || call.name().equalsString("getAnonymousLogger"))) {
                            builder.invokestatic(SINK, "logger", call.typeSymbol());
                        } else if (element instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESTATIC
                                && call.owner().asInternalName().equals("org/slf4j/LoggerFactory")
                                && call.name().equalsString("getLogger") && call.typeSymbol().parameterCount() == 1) {
                            builder.pop().getstatic(NOP_LOGGER, "NOP_LOGGER", NOP_LOGGER);
                        } else if (element instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKEVIRTUAL
                                && call.name().equalsString("printStackTrace") && call.type().equalsString("()V")
                                && JAVA_THROWABLES.contains(call.owner().asInternalName())) {
                            builder.invokestatic(SINK, "discardTrace", THROWABLE_SINK);
                        } else if (element instanceof FieldInstruction field && field.opcode() == Opcode.GETSTATIC
                                && field.owner().asInternalName().equals("java/lang/System")
                                && (field.name().equalsString("out") || field.name().equalsString("err"))) {
                            builder.getstatic(SINK, "DISCARD", PRINT_STREAM);
                        } else {
                            builder.with(element);
                        }
                    }));
            return defineClass(name, sanitized, 0, sanitized.length);
        } catch (IOException | RuntimeException failure) {
            throw new ClassNotFoundException(name, failure);
        }
    }

    public static Logger logger() { return SILENT; }
    public static Logger logger(String unused) { return SILENT; }
    public static Logger logger(String unused, String resourceBundle) { return SILENT; }
    public static void discardTrace(Throwable unused) {}
}
