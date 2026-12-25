package tsuzuki.host;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

final class InterfaceCalls {
    private static final int MAJOR_VERSION = 7;
    private final Path root;
    private final Map<String, Boolean> interfaces = new HashMap<>();

    private InterfaceCalls(Path root) {
        this.root = root;
    }

    static void repair(Path root) throws IOException {
        InterfaceCalls calls = new InterfaceCalls(root);
        List<Path> classes;
        try (var walk = Files.walk(root)) {
            classes = walk.filter(p -> p.toString().endsWith(".class")).toList();
        }
        for (Path file : classes) {
            byte[] source = Files.readAllBytes(file);
            byte[] fixed = calls.repair(source);
            if (fixed != source) {
                Files.write(file, fixed);
            }
        }
    }

    private byte[] repair(byte[] source) {
        ClassReader reader = new ClassReader(source);
        ClassWriter writer = new ClassWriter(0);
        boolean[] changed = new boolean[1];
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String type, boolean isInterface) {
                        boolean direct = opcode == Opcodes.INVOKESTATIC || opcode == Opcodes.INVOKESPECIAL;
                        boolean actual = direct && !isInterface ? isInterface(owner) : isInterface;
                        changed[0] |= actual != isInterface;
                        super.visitMethodInsn(opcode, owner, method, type, actual);
                    }
                };
            }
        }, 0);
        if (!changed[0]) {
            return source;
        }
        byte[] fixed = writer.toByteArray();
        if (fixed[MAJOR_VERSION] < Opcodes.V1_8) {
            fixed[MAJOR_VERSION] = Opcodes.V1_8;
        }
        return fixed;
    }

    private boolean isInterface(String owner) {
        return !owner.startsWith("[") && interfaces.computeIfAbsent(owner, this::lookUp);
    }

    private boolean lookUp(String owner) {
        Path own = root.resolve(owner + ".class");
        try {
            if (Files.exists(own)) {
                return (new ClassReader(Files.readAllBytes(own)).getAccess() & Opcodes.ACC_INTERFACE) != 0;
            }
            return Class.forName(owner.replace('/', '.'), false, InterfaceCalls.class.getClassLoader()).isInterface();
        } catch (IOException | ClassNotFoundException | LinkageError missing) {
            return false;
        }
    }
}
