package com.flipauto;

import android.view.WindowInsets;

/**
 * 外屏窗口边衬采样。
 *
 * <p>最大窗口度量在系统切换页面 / 输入法 / 导航手势后可能短暂变化，直接拿它给白条定位会让
 * 白条在两次重建之间「上移」一截。这里只接受来自完整外屏窗口、且显示器／方向／尺寸／密度／缺口
 * 都与当前挂载一致的实测边衬；未取得有效实测时沿用最大窗口回退。系统导航边衬变化时旧实测立即
 * 作废，避免白条继续使用之前页面的数据。
 *
 * <p>不轮询、不持久化；同一几何内的边衬变化通过 {@link #observe} 触发一次重新布局。
 */
final class CoverWindowInsets {
    record Geometry(int displayId, int rotation, int width, int height, float density, String cutout) { }

    private Geometry geometry;
    private WindowInsets actual;
    private WindowInsets maximum;
    private long revision, sampledAt;
    private boolean deferred;
    private String observation = "尚未收到完整外屏窗口边衬";

    WindowInsets resolve(Geometry current, WindowInsets maximum) {
        return resolve(current, maximum, false);
    }

    WindowInsets resolve(Geometry current, WindowInsets maximum, boolean editing) {
        if (!current.equals(geometry)) reset(current);
        if (maximum != null) deferred = (actual != null || this.maximum != null) && editing && !same(this.maximum, maximum);
        if (maximum != null && !deferred) {
            if ((this.maximum != null || actual != null) && !same(this.maximum, maximum)) {
                actual = null; revision++;
                observation = "最大窗口边衬已变化，旧实测失效；等待新的完整窗口边衬事件";
            }
            this.maximum = new WindowInsets(maximum);
        }
        return actual != null ? actual : deferred || maximum == null ? this.maximum : maximum;
    }

    long sampleRevision() { return deferred ? -1 : revision; }
    boolean deferred() { return deferred; }

    /** 接受一次完整外屏窗口的实测边衬。返回 true 表示采用的值发生了变化。 */
    boolean observe(Geometry mounted, Geometry current, int viewDisplayId, float viewDensity,
                    DockGeometry.Box frame, WindowInsets insets, long eventRevision) {
        // 迟到的旧 host 不能覆盖更新后的显示器／方向样本。
        if (!mounted.equals(current) || !current.equals(geometry) || deferred || eventRevision < 0 || eventRevision != revision) return false;
        WindowInsets previous = actual;
        String rejected = current.displayId() <= 0 || viewDisplayId != current.displayId() ? "显示器不匹配"
            : Float.compare(viewDensity, current.density()) != 0 ? "密度不匹配"
            : insets != null && insets.isVisible(WindowInsets.Type.ime()) ? "输入法显示期间暂缓更新"
            : !frame.equals(new DockGeometry.Box(0, 0, current.width(), current.height())) ? "窗口尚未覆盖完整外屏"
            : insets == null || insets.isConsumed() ? "窗口边衬尚不可用" : null;
        // 输入法改变尺寸或替换 host 后的首次布局会在最大窗口/实测之间来回跳，
        // 只保留同一几何下的有效实测。
        if (rejected == null) { actual = new WindowInsets(insets); sampledAt = android.os.SystemClock.elapsedRealtime(); }
        observation = (rejected == null ? "完整外屏窗口已校验" : (actual == null ? "回退原因=" : "保留同几何上次有效实测；当前采样未采用：") + rejected)
            + ", frame=" + frame + ", viewDisplay=" + viewDisplayId + ", density=" + viewDensity;
        return !same(previous, actual);
    }

    String source() { return actual == null ? "最大窗口回退" : "全屏实测"; }

    String diagnostics() {
        return "边衬来源=" + source() + ", 边衬代次=" + revision + ", 编辑会话延后更新=" + deferred + "\n全屏采样=" + observation
            + (actual == null ? "" : "\n实测事件时间=" + sampledAt + "ms（开机后）\n全屏强制手势=" + actual.getInsets(WindowInsets.Type.mandatorySystemGestures())
            + ", 可见导航=" + actual.getInsets(WindowInsets.Type.navigationBars())
            + ", 忽略可见性的导航=" + actual.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
            + ", 缺口=" + actual.getDisplayCutout());
    }

    void reset() { reset(null); }

    private void reset(Geometry next) {
        geometry = next; actual = null; maximum = null; revision++; sampledAt = 0; deferred = false;
        observation = "尚未收到当前显示器／方向的完整窗口边衬";
    }

    private static boolean same(WindowInsets a, WindowInsets b) {
        if (a == null || b == null) return a == b;
        int[] types = {WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout(),
            WindowInsets.Type.mandatorySystemGestures(), WindowInsets.Type.navigationBars()};
        for (int type : types) if (!a.getInsets(type).equals(b.getInsets(type))) return false;
        return a.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
            .equals(b.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()));
    }
}
