/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 */

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 给 androidx.compose.foundation:foundation 1.7.6 打一个方法级补丁。
 *
 * <p>补丁对象：{@code MultiSelectionLayout.createSubSelections(Selection)}。当 Selection 的两个
 * anchor 落在同一个 selectable（selectableId 相同）时，1.7.6 只做 {@code check(handlesCrossed 与
 * offset 顺序一致)}，不满足就抛 {@code IllegalStateException: unexpectedly miss-crossed selection}
 * （r13 用户崩溃：拖动选择手柄时 start=97 / end=81 但 handlesCrossed=false）。
 * 同一个版本的 {@code SingleSelectionLayout} 在同一位置做的是「uncross handles」normalize，
 * 上游 2026-12-11 的修复（b/595191399，SelectionLayout.kt 的
 * normalizeSingleSelectableHandlesCrossed）也是同样语义。发布版暂未包含该修复，所以在这里
 * 把 MultiSelectionLayout 的同一 selectable 分支替换为：
 *
 * <pre>
 *   if (selection.start.selectableId == selection.end.selectableId) {
 *     boolean should = selection.start.offset > selection.end.offset;
 *     Selection normalized = selection.handlesCrossed == should
 *         ? selection : new Selection(selection.start, selection.end, should);
 *     return longObjectMapOf(selection.start.selectableId, normalized);
 *   }
 * </pre>
 *
 * <p>实现方式：在方法开头用 ASM 前插这段字节码；原方法里同 selectable 的 check 分支因此
 * 不可达（保留无害），其余多 selectable 逻辑不变。
 *
 * <p>用法：
 * <pre>
 *   javac -cp asm-9.8.jar -d build PatchFoundation.java
 *   java -cp "build;asm-9.8.jar" PatchFoundation foundation-release.aar out.aar
 * </pre>
 *
 * <p>输入 AAR 是 Maven 上的
 * {@code androidx.compose.foundation:foundation-android:1.7.6}（见 README.md 的 sha256）。
 */
public final class PatchFoundation {

    private static final String MULTI =
            "androidx/compose/foundation/text/selection/MultiSelectionLayout";
    private static final String SELECTION =
            "androidx/compose/foundation/text/selection/Selection";
    private static final String ANCHOR =
            "androidx/compose/foundation/text/selection/Selection$AnchorInfo";
    private static final String LONG_OBJECT_MAP = "androidx/collection/LongObjectMap";
    private static final String LONG_OBJECT_MAP_KT = "androidx/collection/LongObjectMapKt";
    private static final String METHOD = "createSubSelections";
    private static final String METHOD_DESC =
            "(L" + SELECTION + ";)L" + LONG_OBJECT_MAP + ";";

    private PatchFoundation() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("usage: PatchFoundation <input-foundation.aar> <output.aar>");
            System.exit(2);
        }
        Path input = Path.of(args[0]);
        Path output = Path.of(args[1]);
        if (output.getParent() != null) {
            Files.createDirectories(output.getParent());
        }

        try (ZipFile zip = new ZipFile(input.toFile());
             ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(output))) {
            boolean patched = false;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                ZipEntry copy = new ZipEntry(entry.getName());
                copy.setTime(entry.getTime());
                zos.putNextEntry(copy);
                byte[] data = readAll(zip.getInputStream(entry));
                if ("classes.jar".equals(entry.getName())) {
                    byte[][] patchedHolder = new byte[1][];
                    byte[] newJar = patchClassesJar(data, patchedHolder);
                    zos.write(newJar);
                    patched = patchedHolder[0] != null;
                } else {
                    zos.write(data);
                }
                zos.closeEntry();
            }
            if (!patched) {
                throw new IllegalStateException("MultiSelectionLayout.createSubSelections not found in " + input);
            }
        }
        System.out.println("patched: " + output + " (" + Files.size(output) + " bytes)");
    }

    private static byte[] patchClassesJar(byte[] jarBytes, byte[][] patchedHolder) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(jarBytes));
             ZipOutputStream zos = new ZipOutputStream(out)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                ZipEntry copy = new ZipEntry(entry.getName());
                copy.setTime(entry.getTime());
                zos.putNextEntry(copy);
                byte[] data = readAll(zis);
                if ((MULTI + ".class").equals(entry.getName())) {
                    data = patchClass(data);
                    patchedHolder[0] = data;
                }
                zos.write(data);
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static byte[] patchClass(byte[] classBytes) {
        ClassReader reader = new ClassReader(classBytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES) {
            @Override
            protected String getCommonSuperClass(String type1, String type2) {
                return type1.equals(type2) ? type1 : "java/lang/Object";
            }
        };
        ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String descriptor, String signature, String[] exceptions) {
                MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (METHOD.equals(name) && METHOD_DESC.equals(descriptor)) {
                    return new MethodVisitor(Opcodes.ASM9, mv) {
                        @Override
                        public void visitCode() {
                            super.visitCode();
                            emitNormalizePrefix(this);
                        }
                    };
                }
                return mv;
            }
        };
        reader.accept(visitor, 0);
        return writer.toByteArray();
    }

    /**
     * 在方法开头插入同 selectable 的 normalize 提前返回。局部变量槽 2（boolean should）与
     * 3（Selection normalized）在本方法里原代码是从槽 2 开始「先写后读」的，这里用 2/3 与之
     * 相容（同一代码路径上原方法会在写入后再读）。
     */
    private static void emitNormalizePrefix(MethodVisitor mv) {
        Label notSame = new Label();
        Label notCrossed = new Label();
        Label gotShould = new Label();
        Label sameCrossed = new Label();
        Label mapReady = new Label();

        String anchorDesc = "L" + ANCHOR + ";";
        String selectionDesc = "L" + SELECTION + ";";

        // if (selection.start.selectableId != selection.end.selectableId) goto notSame;
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SELECTION, "getStart", "()" + anchorDesc, false);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, ANCHOR, "getSelectableId", "()J", false);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SELECTION, "getEnd", "()" + anchorDesc, false);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, ANCHOR, "getSelectableId", "()J", false);
        mv.visitInsn(Opcodes.LCMP);
        mv.visitJumpInsn(Opcodes.IFNE, notSame);

        // should = selection.start.offset > selection.end.offset;
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SELECTION, "getStart", "()" + anchorDesc, false);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, ANCHOR, "getOffset", "()I", false);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SELECTION, "getEnd", "()" + anchorDesc, false);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, ANCHOR, "getOffset", "()I", false);
        mv.visitJumpInsn(Opcodes.IF_ICMPLE, notCrossed);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitJumpInsn(Opcodes.GOTO, gotShould);
        mv.visitLabel(notCrossed);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitLabel(gotShould);
        mv.visitVarInsn(Opcodes.ISTORE, 2);

        // normalized = handlesCrossed == should ? selection
        //              : new Selection(selection.start, selection.end, should);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SELECTION, "getHandlesCrossed", "()Z", false);
        mv.visitVarInsn(Opcodes.ILOAD, 2);
        mv.visitJumpInsn(Opcodes.IF_ICMPEQ, sameCrossed);
        mv.visitTypeInsn(Opcodes.NEW, SELECTION);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SELECTION, "getStart", "()" + anchorDesc, false);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SELECTION, "getEnd", "()" + anchorDesc, false);
        mv.visitVarInsn(Opcodes.ILOAD, 2);
        mv.visitMethodInsn(
                Opcodes.INVOKESPECIAL, SELECTION, "<init>", "(" + anchorDesc + anchorDesc + "Z)V", false);
        mv.visitJumpInsn(Opcodes.GOTO, mapReady);
        mv.visitLabel(sameCrossed);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitLabel(mapReady);
        mv.visitVarInsn(Opcodes.ASTORE, 3);

        // return LongObjectMapKt.longObjectMapOf(selection.start.selectableId, normalized);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SELECTION, "getStart", "()" + anchorDesc, false);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, ANCHOR, "getSelectableId", "()J", false);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitMethodInsn(
                Opcodes.INVOKESTATIC,
                LONG_OBJECT_MAP_KT,
                "longObjectMapOf",
                "(JLjava/lang/Object;)L" + LONG_OBJECT_MAP + ";",
                false);
        mv.visitInsn(Opcodes.ARETURN);

        mv.visitLabel(notSame);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
