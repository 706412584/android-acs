import androidx.collection.LongObjectMap;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 验证 compose-foundation 补丁：
 *   - 原版 foundation 1.7.6：同 selectable、start.offset>end.offset、handlesCrossed=false 的
 *     Selection 调 MultiSelectionLayout.createSubSelections 会抛
 *     IllegalStateException("unexpectedly miss-crossed selection")；
 *   - 打补丁版：不抛，返回的 sub-selection 被 normalize 成 handlesCrossed=true，
 *     offset 不变；正常 Selection（start<end, crossed=false）保持不变。
 *
 * 用法：java -cp ... VerifyPatch original|patched
 */
public final class VerifyPatch {

    private static Class<?> anchor;
    private static Class<?> selectionC;
    private static Constructor<?> anchorCtor;
    private static Constructor<?> selCtor;
    private static Method m;

    public static void main(String[] args) throws Exception {
        boolean expectPatched = args.length > 0 && "patched".equals(args[0]);

        anchor = Class.forName("androidx.compose.foundation.text.selection.Selection$AnchorInfo");
        selectionC = Class.forName("androidx.compose.foundation.text.selection.Selection");
        Class<?> dirC = Class.forName("androidx.compose.ui.text.style.ResolvedTextDirection");
        Object ltr = dirC.getEnumConstants()[0];
        anchorCtor = anchor.getConstructor(dirC, int.class, long.class);
        selCtor = selectionC.getConstructor(anchor, anchor, boolean.class);

        Class<?> multiC = Class.forName("androidx.compose.foundation.text.selection.MultiSelectionLayout");
        Constructor<?> multiCtor = multiC.getConstructor(
                Class.forName("androidx.collection.LongIntMap"),
                java.util.List.class, int.class, int.class, boolean.class, selectionC);
        multiCtor.setAccessible(true);
        // 构造要求 infoList.size > 1；同 selectable 路径不碰 infoList，用 Unsafe 跳过
        // SelectableInfo 的构造（它需要 TextLayoutResult，JVM 上造不出来也无所谓）。
        Class<?> infoC = Class.forName("androidx.compose.foundation.text.selection.SelectableInfo");
        java.lang.reflect.Field uf = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) uf.get(null);
        Object info1 = unsafe.allocateInstance(infoC);
        Object info2 = unsafe.allocateInstance(infoC);
        Object layout = multiCtor.newInstance(null, java.util.List.of(info1, info2), 0, 0, true, null);
        m = multiC.getMethod("createSubSelections", selectionC);
        m.setAccessible(true);

        // 1) 崩溃选区：同 selectable 14，start=97 > end=81，handlesCrossed=false。
        Object bad = selCtor.newInstance(
                anchorCtor.newInstance(ltr, 97, 14L),
                anchorCtor.newInstance(ltr, 81, 14L),
                false);
        if (expectPatched) {
            LongObjectMap<?> map = (LongObjectMap<?>) m.invoke(layout, bad);
            Object out = map.get(14L);
            int s = offsetOf("getStart", out);
            int e = offsetOf("getEnd", out);
            boolean crossed = (Boolean) selectionC.getMethod("getHandlesCrossed").invoke(out);
            System.out.println("patched: start=" + s + " end=" + e + " crossed=" + crossed);
            if (s != 97 || e != 81 || !crossed) {
                throw new AssertionError("normalize wrong: " + s + "/" + e + "/" + crossed);
            }
        } else {
            try {
                m.invoke(layout, bad);
                throw new AssertionError("original did not throw");
            } catch (InvocationTargetException ite) {
                Throwable cause = ite.getCause();
                System.out.println("original threw: " + cause);
                if (!(cause instanceof IllegalStateException)) {
                    throw new AssertionError("unexpected exception", cause);
                }
            }
        }

        // 2) 正常选区（start<end, crossed=false）两种版本都必须原样返回。
        Object good = selCtor.newInstance(
                anchorCtor.newInstance(ltr, 81, 14L),
                anchorCtor.newInstance(ltr, 97, 14L),
                false);
        LongObjectMap<?> map2 = (LongObjectMap<?>) m.invoke(layout, good);
        Object out2 = map2.get(14L);
        boolean crossed2 = (Boolean) selectionC.getMethod("getHandlesCrossed").invoke(out2);
        System.out.println("normal: crossed=" + crossed2 + " start=" + offsetOf("getStart", out2)
                + " end=" + offsetOf("getEnd", out2));
        if (crossed2 || offsetOf("getStart", out2) != 81 || offsetOf("getEnd", out2) != 97) {
            throw new AssertionError("normal selection changed");
        }

        // 3) 反向：start<end 但 handlesCrossed=true → patched normalize 为 false。
        if (expectPatched) {
            Object weird = selCtor.newInstance(
                    anchorCtor.newInstance(ltr, 81, 14L),
                    anchorCtor.newInstance(ltr, 97, 14L),
                    true);
            LongObjectMap<?> map3 = (LongObjectMap<?>) m.invoke(layout, weird);
            Object out3 = map3.get(14L);
            boolean crossed3 = (Boolean) selectionC.getMethod("getHandlesCrossed").invoke(out3);
            System.out.println("weird: crossed=" + crossed3);
            if (crossed3) {
                throw new AssertionError("weird selection not normalized");
            }
        }
        System.out.println("OK " + (expectPatched ? "patched" : "original"));
    }

    private static int offsetOf(String getter, Object selection) throws Exception {
        Object anchorObj = selectionC.getMethod(getter).invoke(selection);
        return (Integer) anchor.getMethod("getOffset").invoke(anchorObj);
    }
}
