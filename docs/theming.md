# 整套主题

在「设置 → 外观 → 主题」选择 Plaza 经典或夜航后，字体、圆角、首页帖子排版和设置分组一起切换。开启「使用自选配色」后，切换主题会沿用当前配色。关闭开关即可使用主题自带的配色，已选颜色和收藏仍会保留。

## 从设置到界面

1. `:shared` 的 `SettingsRepository.setThemePack` 只写入稳定的 `theme_pack` ID。读取时，缺失或未知的 ID 回退到 Plaza 经典，磁盘上的值保持原样。旧版的 `home_post_layout`、`theme_appearance` 和 `theme_settings_group` 不再参与解析。没有配色开关记录的旧配置仍按原有色源、角色和色彩风格判断是否启用自选配色。
2. `:ui` 的 [ThemePack.kt](../ui/src/commonMain/kotlin/io/github/nodyssey/ui/theme/ThemePack.kt) 把每个 ID 映射到一份不可变的主题定义。设置页从 `ThemePackId.entries` 生成选项，和应用根节点共用这份映射。
3. [NodysseyTheme.kt](../ui/src/commonMain/kotlin/io/github/nodyssey/ui/settings/theme/NodysseyTheme.kt) 在导航树上方解析明暗、配色和动效。墨水屏优先使用浅色纸面和无动画，系统减少动态效果仍然生效。阅读字号、单手模式和配色偏好独立于主题。
4. `PlazaTheme` 将颜色、字体和形状交给 Material。`LocalThemePack` 让首页和设置分组读取同一份主题定义。首页通过 `PostFrame` 排列头像、署名、标题和统计，分页占位也使用相同实现。置顶、点击、共享元素、分页键和滚动状态由原页面管理。设置分组直接使用 `GroupCard.divided`，保留行内状态和交互语义。

## 添加主题

在 `ThemePackId` 增加稳定 ID，在 `ThemePack.kt` 的穷尽式 `when` 中补齐定义，并提供简中、繁中和英文名称与简介。优先复用 Material 的主题参数和已有组件。只有布局结构确实不同，才像 [PostFrame.kt](../ui/src/commonMain/kotlin/io/github/nodyssey/ui/theme/PostFrame.kt) 一样提供新的排版实现。业务页面无需判断主题 ID。

`ThemePackTest` 验证旧配置和偏好保留，`NodysseyThemeTest` 验证配色及系统约束，`ThemeSettingsScreenTest` 和 `PostListScreenTest` 覆盖实际切换、滚动和点击。需要对照深浅色时运行下列命令，输出在 `ui/build/outputs/renders/`。

```sh
./gradlew :ui:testAndroidHostTest -PrenderUi --tests '*ThemeSettingsScreenRenderTest' --tests '*PostListScreenRenderTest'
```
