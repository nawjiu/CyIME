# 删除键上的小黑（Cat on the delete key）

![删除键上的小黑](docs/cat-delete-key.png)

这个 fork 在 CyIME 上加了一个彩蛋：**把删除键的键面换成一只小黑猫**。默认关闭，在
「设置 › 按键与手势 › 删除键」里打开。

基线版本：上游 **1.15.109**（`release/1.15`，4cee4c8），本改动是它之上的一次提交。

## 做了什么

- **只换画法，不动功能。** 点按删除、长按连删（按「长按删除速度」）、左右滑动连续删字、
  上滑清空、下滑撤回、按住符号键当 Ctrl+退格 —— 全部照旧走原来的回调链，
  `onClick / onLongClick / onPress / onRelease / onSwipe*` 一个都没改。
- **待机**：原地眨眼，偶尔扭头看一眼键；一直不按会打盹（闭眼两秒再醒）。
- **按下**：整只往键的方向探身压下去，头跟着转向按键的方向；按住连删时爪子一下一下地点。
- **松手**：探身收回，头转回正面。

## 「伸手」是怎么做的

参考 [KuroCat](https://github.com/qianyiai/KuroCat)（MIT）里猫爪按键盘的做法：爪子不是逐帧翻图，
而是一个连续量 —— 按下时快速追到键位上，松手按更慢的曲线收回，头部另起一条更慢的跟随
（原实现是 `1 - exp(-42·dt)` 追键位、`pokeTime > 0.13s` 后回到 idle）。这里换算成 Compose 的
`Animatable` + `tween`，静止时不请求帧，不占渲染。

头部朝向用动作表里原生的转头序列（4 帧，越转越侧）做**相邻帧淡入淡出**：`turn` 是 0~4 的
连续量，小数部分就是两帧的混合比例，所以头转过去是连贯的，不会一格一格跳。

## 素材

`app/src/main/res/drawable-nodpi/cat_del_*.png` 由用户提供的 8×11 动作表裁切而来：

- 每帧按**连通域**取紧包围盒（不是按固定网格切，格子有偏移也不会切到旁边的猫）；
- 白底用从四边泛洪填充去掉，保留眼睛、爪子内部的白色；
- 全部帧按**躯干区域 IoU 最大**配准（`body IoU 0.87–0.97`），再统一裁到并集包围盒，
  保证换帧时身体不漂、脚在同一条线上。

## 代码位置

| 文件 | 作用 |
| --- | --- |
| `settings/CatDeleteKeyPreferences.kt` | 开关（`kime_settings` 里的 `cat_delete_key_enabled`），Compose 状态 |
| `ui/keyboard/CatDeleteKeyMascot.kt` | 帧表、探身/转头动画、绘制 |
| `ui/keyboard/KeyButton.kt` | `SwipeableIconKeyButton(catMascot = true)` 时用小猫顶掉退格图标 |
| `ui/keyboard/KeyboardLayout.kt` | 26 键 / 注音的删除键 |
| `ui/keyboard/T9KeyboardLayout.kt` | 九键右侧栏的删除键 |
| `ui/settings/InputExperienceSettings.kt` | 设置里的开关 |

## 构建

推 Tag 或手动跑 Actions 的 `Build and Test APK`，产物是 debug APK（无需签名配置）：

```bash
git push origin main          # build.yml 会跑
# 或 Actions 页面手动 workflow_dispatch
```
