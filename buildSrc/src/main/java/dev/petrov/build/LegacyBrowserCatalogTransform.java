package dev.petrov.build;

import com.android.build.api.instrumentation.AsmClassVisitorFactory;
import com.android.build.api.instrumentation.ClassContext;
import com.android.build.api.instrumentation.ClassData;
import com.android.build.api.instrumentation.InstrumentationParameters;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Retains the public catalog for framework MediaBrowser requests without controller identity. */
public abstract class LegacyBrowserCatalogTransform implements AsmClassVisitorFactory<InstrumentationParameters.None> {
    private static final String STUB = "androidx/media3/session/MediaLibraryServiceLegacyStub";
    private static final String LEGACY = "androidx/media3/session/legacy/";
    private static final String REMOTE = "L" + LEGACY + "MediaSessionManager$RemoteUserInfo;";
    private static final String REQUEST = "Ljava/lang/String;L" + LEGACY + "MediaBrowserServiceCompat$Result;";
    private static final String OPTIONS = "Landroid/os/Bundle;";
    private static final String CATALOG = "dev/petrov/ymplayer2/playback/FrameworkBrowserCatalog";

    @Override public boolean isInstrumentable(ClassData data) {
        return STUB.replace('/', '.').equals(data.getClassName());
    }

    @Override public ClassVisitor createClassVisitor(ClassContext context, ClassVisitor next) {
        return new ClassVisitor(Opcodes.ASM9, next) {
            private int childrenMethods;
            private int itemMethods;

            @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                    String signature, String[] exceptions) {
                MethodVisitor method = super.visitMethod(access, name, descriptor, signature, exceptions);
                boolean children = "onLoadChildren".equals(name) && descriptor.equals("(" + REQUEST + OPTIONS + ")V");
                boolean item = "onLoadItem".equals(name) && descriptor.equals("(" + REQUEST + ")V");
                if (!children && !item) return method;
                if ((access & Opcodes.ACC_STATIC) != 0) throw incompatible();
                if (children) childrenMethods++;
                else itemMethods++;
                return new MethodVisitor(Opcodes.ASM9, method) {
                    @Override public void visitCode() {
                        super.visitCode();
                        super.visitVarInsn(Opcodes.ALOAD, 0);
                        super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, STUB, "getCurrentBrowserInfo", "()" + REMOTE, false);
                        super.visitVarInsn(Opcodes.ALOAD, 1);
                        super.visitVarInsn(Opcodes.ALOAD, 2);
                        if (children) super.visitVarInsn(Opcodes.ALOAD, 3);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, CATALOG, children ? "loadChildren" : "loadItem",
                                "(" + REMOTE + REQUEST + (children ? OPTIONS : "") + ")Z", false);
                        Label normalDispatch = new Label();
                        super.visitJumpInsn(Opcodes.IFEQ, normalDispatch);
                        super.visitInsn(Opcodes.RETURN);
                        super.visitLabel(normalDispatch);
                    }
                };
            }

            @Override public void visitEnd() {
                if (childrenMethods != 1 || itemMethods != 1) throw incompatible();
                super.visitEnd();
            }
        };
    }

    private static IllegalStateException incompatible() {
        return new IllegalStateException("Media3 browser compatibility contract changed: re-audit MediaLibraryServiceLegacyStub.");
    }
}
