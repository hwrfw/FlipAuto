# 双白条偶发上移修复

## 现象

通知中心／控制中心的双白条入口有时整体上移，白条下方出现一段空白。

## 根因

白条的垂直位置由 `DockGeometry.panelEntry(..., homeInset)` 决定：

```java
int bottom = Math.min(safe.bottom(), height - Math.max(0, homeInset));
```

原实现每次重建窗口都直接读 `WindowManager.getMaximumWindowMetrics().getWindowInsets()`：

- 最大窗口边衬是**当前窗口状态**的快照，切换应用、输入法、导航手势后会短暂变化；
- `homeInset` 没有进入窗口重建签名 `signature`，所以边衬变了也不会重排，白条继续用上一页面的数据；
- 反过来说，如果别的因素（方向、密度、缺口记录）触发了重建，而此刻读到的边衬恰好偏大，白条就被整体上移。

上游项目在 0.18.42/0.18.43 用「校验过的完整外屏窗口边衬 + 边衬变化时失效旧样本」解决了同类「底部留白」问题，FlipAuto 未包含该修复。

## 修改

1. 新增 `CoverWindowInsets`：
   - 只接受来自完整外屏窗口、且显示器／方向／尺寸／密度／缺口与当前挂载一致的实测边衬；
   - 未取得实测前回退到最大窗口度量；
   - 系统导航／手势边衬变化时旧实测立即失效，编辑与键盘会话期间延后更新。
2. `CoverService`：
   - `panelHost` 上监听 `onApplyWindowInsets` 并在布局完成后校验采样；
   - 白条 `homeInset`、正文安全区、导航避让统一改用校验后的边衬；
   - 边衬纳入重建签名，真正变化时会重排白条；
   - 只有边衬变化且面板／控制编辑打开时延后重建，面板收起后再执行，避免手势中途被关掉；
   - 诊断页输出边衬来源、采样代次和最大窗口读数，便于真机对照。
3. `DockGeometryTest`：新增回归用例，锁定「同一边衬重复计算结果一致、边衬变化后白条按新值定位」。

## 验证

- `DockGeometryTest` + `PanelDragTest`：27 项 JVM 单元测试全部通过。
- `CoverWindowInsets` 通过 Android API stub 编译；采样行为验证：最大窗口回退 → 完整窗口实测接管 → 系统边衬变化失效 → 错误显示器／错误窗口尺寸被拒绝 → 旋转后重置。
- 沙箱无 Android SDK，未执行完整 Gradle 构建或真机验证；需在 Z Flip5 外屏复测慢速上滑、切应用返回、旋转后的白条命中与边缘位置。
