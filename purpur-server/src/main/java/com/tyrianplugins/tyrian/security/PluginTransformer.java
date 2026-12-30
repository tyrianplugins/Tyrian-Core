package com.tyrianplugins.tyrian.security;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.slf4j.Logger;

/**
 * Redirects sensitive calls in plugin classes to {@link Hooks} while the classes are loaded.
 * The stack stays the same (the object simply becomes the first argument), so nothing else in the class changes.
 */
public final class PluginTransformer {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final String HOOKS = Type.getInternalName(Hooks.class);
    private static final Map<String, Target> TARGETS = new HashMap<>();

    private static final java.util.Set<String> LISTENING = java.util.Set.of("java/net/ServerSocket.<init>", "java/nio/channels/ServerSocketChannel.bind", "java/nio/channels/AsynchronousServerSocketChannel.bind");

    private record Target(String name, String descriptor) {
    }

    static {
        for (final Method method : Hooks.class.getDeclaredMethods()) {
            final Hook hook = method.getAnnotation(Hook.class);
            if (hook == null) {
                continue;
            }
            final String descriptor = Type.getMethodDescriptor(method);
            final Type[] all = Type.getArgumentTypes(method);
            final Type[] original = hook.isStatic() ? all : java.util.Arrays.copyOfRange(all, 1, all.length);
            for (final String owner : hook.owner()) {
                TARGETS.put(owner + '.' + hook.name() + Type.getMethodDescriptor(Type.getReturnType(method), original), new Target(method.getName(), descriptor));
            }
        }
    }

    private PluginTransformer() {
    }

    /** Hook where Paper processes the bytes of every plugin class. */
    public static byte[] transform(final byte[] original) {
        if (original == null) {
            return null;
        }
        try {
            final ClassReader reader = new ClassReader(original);
            final ClassWriter writer = new ClassWriter(reader, 0);
            final Redirector redirector = new Redirector(writer);
            reader.accept(redirector, 0);
            return redirector.changed ? writer.toByteArray() : original;
        } catch (final RuntimeException ex) { // obfuscated beyond what ASM can read; Java may still load it
            LOGGER.warn("[Security] A plugin class could not be checked: {}", ex.toString());
            return original;
        }
    }

    private static final class Redirector extends ClassVisitor {
        private boolean changed;

        Redirector(final ClassVisitor next) {
            super(Opcodes.ASM9, next);
        }

        @Override
        public MethodVisitor visitMethod(final int access, final String name, final String descriptor, final String signature, final String[] exceptions) {
            return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                @Override
                public void visitMethodInsn(final int opcode, final String owner, final String name, final String descriptor, final boolean isInterface) {
                    final Target target = opcode == Opcodes.INVOKESPECIAL ? null : TARGETS.get(owner + '.' + name + descriptor);
                    if (LISTENING.contains(owner + '.' + name)) { // runs in front of the original call and leaves the stack alone
                        Redirector.this.changed = true;
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS, "listening", "()V", false);
                    }
                    if (target == null) {
                        super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
                    } else {
                        Redirector.this.changed = true;
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, HOOKS, target.name, target.descriptor, false);
                    }
                }

                /** Method references such as Player::getAddress. */
                @Override
                public void visitInvokeDynamicInsn(final String name, final String descriptor, final Handle bootstrap, final Object... arguments) {
                    final Object[] updated = arguments.clone();
                    for (int i = 0; i < updated.length; i++) {
                        if (updated[i] instanceof final Handle handle && handle.getTag() != Opcodes.H_INVOKESPECIAL && handle.getTag() != Opcodes.H_NEWINVOKESPECIAL) {
                            final Target target = TARGETS.get(handle.getOwner() + '.' + handle.getName() + handle.getDesc());
                            if (target != null) {
                                Redirector.this.changed = true;
                                updated[i] = new Handle(Opcodes.H_INVOKESTATIC, HOOKS, target.name, target.descriptor, false);
                            }
                        }
                    }
                    super.visitInvokeDynamicInsn(name, descriptor, bootstrap, updated);
                }
            };
        }
    }
}
