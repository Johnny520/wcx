# Java 脚本（BeanShell）开发文档

> 本文档对应 WCX **v348+** 的脚本子系统，API 以 `ScriptWaBridge` 为准。
>
> 文中出现的所有方法名、参数类型、字段名均取自 dev 分支真实源码
> （`app/src/main/java/h/Hchat/hooks/items/script/` 与 `app/src/main/java/me/hd/wauxv/`），未做推测；
> 源码里不存在的接口本文一律不收录。

---

## 1. 简介

「Java 脚本」是 WCX 内置的一个 **BeanShell 脚本插件系统**：你只要按约定建一个插件目录，写一个
`main.java`（Java 语法，但不是编译型代码，由 BeanShell 解释执行）加一个 `info.prop`，
把目录丢进手机上的脚本目录，WCX 就会自动加载、自动在微信事件发生时回调你的函数。

它和「脚本引擎」里那种单文件 `.bsh` 脚本不是同一套东西：本文描述的是 **插件目录形式**
（有插件 ID、有 `info.prop`、有独立的配置与日志、可单独开关），运行在 `WCX/脚本插件/` 下。

### 1.1 能做什么

| 能力 | 说明 |
| --- | --- |
| 收消息 | `onHandleMsg(msg)`，文本/图片/语音/视频/引用/文件/系统消息等全部可拿到，带类型判断辅助方法 |
| 自动回复 / 发消息 | 文本（支持 `@` 群成员）、图片、原图、语音、视频、表情、文件、位置、XML、小程序、音乐、分享卡片、引用回复、拍一拍、收藏转发 |
| 撤回 / 干预发送 | `wa.revokeMsg(msgId)`；`onClickSendBtn` / `onLongClickSendBtn` 可拦截用户发出的消息 |
| 查好友 / 查群 | 好友列表、群列表、群成员列表（含群昵称、地区、性别）、头像 URL、公众号列表 |
| 群管理 | 拉人进群、邀请进群、踢人、改标签、获取群名/群备注/成员群昵称 |
| 标签管理 | 标签列表、按标签取联系人、新建标签、给好友打标签 |
| 监听事件 | 进群/退群（`onMemberChange`）、好友申请（`onNewFriend`）、收包（`onProtobufPacket`） |
| 图片/视频自动获取 | `onImageDownload` / `onVideoDownload` / `onFinderMediaDownload`，微信收到即下载到本地并回调路径 |
| 菜单注入 | 长按聊天消息的菜单项（`registerMessageMenu`）、聊天输入栏「+」菜单（`registerPlusMenu`） |
| 网络 | GET / POST / 文件下载 / 图片下载（OkHttp 封装，后台线程执行） |
| 朋友圈 | 拉取朋友圈列表、发布纯文字/图文/视频/实况照片、刷新朋友圈 |
| 系统能力 | 系统通知、Toast、对话框（提示/确认/输入/单选/多选）、本地配置读写、文件读写、日志 |
| 深度能力 | Xposed Hook（`hookBefore/hookAfter/hookReplace`）、DexKit 找类找方法、加载额外 dex / so |

### 1.2 运行形态

- 每个插件一个 **独立的 BeanShell `Interpreter` 实例**，变量与函数互不干扰。
- 每个插件有独立的 `ScriptWaBridge`（即脚本里的 `wa` 对象）、独立的延迟任务队列与异步线程池。
- 插件卸载/重载时，Runtime 会调用 `onUnload()`，取消该插件所有 `wa.delay` 任务与异步回调，并摘掉 `wa` 里挂的 Hook。
- 首次加载会把脚本编译成快照缓存（`<插件目录>/*.bshs`），之后加载走缓存，速度更快。

---

## 2. 插件目录结构

### 2.1 目录位置

脚本根目录由 `ScriptPluginRuntime.scriptDir(context)` 决定：

```
<外部媒体目录>/WCX/脚本插件/
```

实践上就是：

```
/storage/emulated/0/Android/media/<微信包名>/WCX/脚本插件/
```

（若设备无法取到外部媒体目录，会退回 `/storage/emulated/0/Android/media/<微信包名>`；目录在首次启动时自动创建。）

在这个根目录下，**每一个子目录就是一个插件**，目录名就是插件 ID（`pluginId`）：

```
WCX/脚本插件/
├── 我的自动回复/            ← 插件目录，目录名 = pluginId
│   ├── main.java           ← 必须存在，脚本入口（文件名固定）
│   ├── info.prop           ← 插件元信息（可选，缺失时用目录名当插件名）
│   ├── README.md           ← 可选，插件说明
│   ├── config.prop         ← 运行时自动生成：getString/putString 这类配置的落盘位置
│   └── log.txt             ← 运行时自动生成：log() 与加载错误的追加日志
└── 进群欢迎/
    └── main.java
```

缓存目录（`cacheDir`，可用于存下载文件等临时数据）在 `WCX/Cache/`，与脚本目录同级。

> 只认 `main.java`。其它 `.java` 文件不会自动加载，需要你在 `main.java` 里用 `loadJava("lib.java")` 手动加载。
> 目录内还可以放插件自己的资源文件（图片、dex、so 等），通过 `pluginDir` 拼接绝对路径访问。

### 2.2 `info.prop` 的 key

`info.prop` 用 Java `Properties` 格式解析（UTF-8，`key=value` 一行一条）。Runtime 实际读取的 key **只有下面 5 个**：

| key | 类型 | 是否必需 | 说明 |
| --- | --- | --- | --- |
| `name` | String | 否 | 插件显示名。为空或缺省时用目录名 |
| `author` | String | 否 | 作者，显示在插件管理页 |
| `version` | String | 否 | 版本号字符串（不做版本比较，纯展示） |
| `updateTime` | String | 否 | 更新时间字符串（纯展示） |
| `process` | String | 否 | 生效进程。取值 `main`（默认）、`appbrand`、`all`；多个值可用 `,` `;` `\|` 或空格分隔。**填了非法值 → 该插件被拒绝加载**并写错误日志 |

示例：

```properties
name=自动回复助手
author=你的名字
version=1.0.0
updateTime=2026-01-01
process=main
```

几个容易踩的点（都来自源码行为）：

- **`enabled` 不是 `info.prop` 的 key**。插件开关存在 WCX 的偏好设置里（`Hchat_script_plugin_config`），
  默认值 `false`，必须去插件管理页手动开启；全局总开关默认也是关闭的。
- `description` 目前**没有被解析**，写了也不会显示。想写说明请放 `README.md`。
- `info.prop` 体积上限 1 MB，且不允许是符号链接。

### 2.3 日志文件 `log.txt`

- `log(...)` 与 `toast(...)` 之外的运行时日志都会追加写入插件目录下的 `log.txt`，
  格式：`[yyyy-MM-dd HH:mm:ss.SSS] 内容`。
- 插件**加载失败**时，Runtime 会往 `log.txt` 写一条：
  `[时间] ERROR 插件加载失败` + 异常类名 + 异常 message。
- 同一时间也会写一份到 WCX 的 Xposed 日志（前缀 `[Hchat:Script]`）。
- `log.txt` 是纯追加，不会自动轮转，长期运行的插件建议自己在 `onLoad` 里按体积清理一次。

### 2.4 脚本里可以直接用的全局对象

Runtime 在创建解释器时预先注入了这些变量（名字固定，注意大小写）：

| 全局变量 | 类型 | 说明 |
| --- | --- | --- |
| `wa` / `waBridge` | `ScriptWaBridge` | 主力 API 对象，见第 5 节 |
| `http` / `httpClient` | `ScriptWaBridge` | 与 `wa` 是同一个对象（历史别名） |
| `bridge` | `ScriptPluginBridge` | 底层桥：日志、Toast、对话框、菜单注册、配置读写、反射、Hook |
| `audio` / `audioBridge` | `ScriptAudioBridge` | 音频转码（silk/m4a/mp3 互转） |
| `context` / `hostContext` | `Context` | 宿主 Context（Application） |
| `classLoader` | `ClassLoader` | 宿主 ClassLoader |
| `scriptDir` / `scriptDirFile` | `String` / `File` | 脚本根目录 |
| `pluginDir` / `pluginDirFile` | `String` / `File` | 当前插件目录 |
| `cacheDir` / `cacheDirFile` | `String` / `File` | 缓存目录（`WCX/Cache`） |
| `pluginId` / `pluginName` / `pluginAuthor` / `pluginVersion` / `pluginUpdateTime` | `String` | 当前插件信息 |
| `processName` / `pluginProcess` | `String` | 当前进程名 / 插件生效进程 |
| `isMainProcess` / `isAppBrandProcess` | `boolean` | 进程判断便捷布尔值 |
| `hostVerName` / `hostVerCode` / `hostVerClient` | `String` / `long` / `String` | 微信版本信息 |
| `moduleVer` | `String` | WCX 模块版本 |
| `startedAt` | `String` | 解释器创建时间 |
| `apis` | 对象 | 直接拿 `WeChatApis` 入口（进阶用法） |
| `dexKit` / `dexKitBridge` / `dexFinder` / `dexBridgeHolder` | 对象 | DexKit 相关（进阶用法） |

同时预置了一批**内置函数**（BeanShell 全局方法，直接调即可）：

| 分类 | 函数 |
| --- | --- |
| 日志 / 提示 | `log(Object msg)`、`toast(Object msg)` |
| 对话框 | `showModuleDialog(title, message[, position])`、`showModuleConfirmDialog(title, message[, position], Consumer)`、`showModuleInputDialog(title, summary, initialValue, placeholder[, position], Consumer)`、`showModuleChoiceDialog(title, summary, List choices[, position], Consumer)`、`showModuleMultiChoiceDialog(title, summary, List choices, Set initialSelected[, position], Consumer)` |
| 菜单 | `registerPlusMenu(title[, iconPath][, front], Consumer)`、`registerMessageMenu(title[, iconPath][, front], Consumer)`、`removeMenu(handle)` |
| 配置 | `getString(key, default)`、`getStringSet(key, default)`、`getBoolean/getInt/getFloat/getLong(key, default)`、`putString/putStringSet/putBoolean/putInt/putFloat/putLong(key, value)` |
| 反射 | `findClass(name)`、`firstMethod(instance, name[, paramCount])`、`firstConstructor(instance, paramCount)`、`firstField(instance, name)`、`invokeMethod(...)`、`createInstance(...)`、`getField(instance, name)`、`setField(instance, name, value)` |
| Hook | `hookBefore(Member, Consumer)`、`hookAfter(Member, Consumer)`、`hookReplace(Member, Function)`、`unhook(handle)` |
| 脚本管理 | `reloadPlugin()`、`eval(code)`、`loadJava(path)`、`evalSnapshot(path)`、`compileSnapshot(path)`、`loadDex(path)`、`loadSo(path)` |
| 回调别名 | `useCallback(name, methodName)`、`useOnLoad`、`useOnUnload`、`useOpenSettings`、`useOnHandleMsg`、`useOnClickSendBtn`、`useOnLongClickSendBtn`、`useOnImageDownload`、`useOnVideoDownload`、`useOnFinderMediaDownload`、`useOnMemberChange`、`useOnNewFriend`、`useOnProtobufPacket` |
| 协议 | `sendProtobufPacket(uri, cgiId, json[, callback])` 等多个重载 |
| 朋友圈 | `prepareSnsPostMedia(snsId, Consumer)` |
| DexKit | `findClassList(...)`、`findMemberList(...)` |

> 还有一批和 `wa` **同名**的快捷函数（如 `sendText(talker, content)`、`getGroupName(roomId)`、`download(...)`）。
> 注意：这些快捷函数的返回类型多为 `void`，会把 `wa` 的返回值吞掉。**需要布尔结果时请写成 `wa.sendText(...)`。**

---

## 3. 最小可运行示例：收到消息自动回复

### 3.1 `info.prop`

```properties
name=自动回复
author=demo
version=1.0.0
process=main
```

### 3.2 `main.java`

```java
// 文件：<WCX 脚本目录>/自动回复/main.java
// 功能：好友发「在吗」自动回一句；群里 @ 我也回一句

void onLoad() {
    log("自动回复插件已加载，版本 " + pluginVersion);
}

void onHandleMsg(Object msg) {
    // 自己发出的消息不处理
    if (msg.isSend()) {
        return;
    }
    if (!msg.isText()) {
        return;
    }

    String talker = msg.getTalker();      // 会话 ID：好友 wxid 或 xxx@chatroom
    String sender = msg.getSender();      // 实际发送者 wxid（群里是群成员 wxid）
    String text   = msg.getContent();     // 文本内容

    if (text == null) {
        return;
    }

    // 私聊关键词回复
    if (!msg.isGroupChat()) {
        if (text.equals("在吗")) {
            wa.sendText(talker, "在的，有事直接说~");
        }
        return;
    }

    // 群聊：被 @ 时回复
    if (msg.isAtMe()) {
        wa.sendText(talker, "[AtWx=" + sender + "] 收到，稍后回复你");
    }
}
```

### 3.3 让它跑起来

1. 把上面两个文件放进 `WCX/脚本插件/自动回复/`。
2. 打开 WCX → 模块设置 → **脚本插件**：打开总开关，再打开刚才这个插件的开关。
3. 无需重启微信：Runtime 用 `FileObserver` 监听脚本目录，新增/修改 `main.java` 会自动加载或重载（重载防抖 500 ms）。
4. 在微信里给自己发一条「在吗」测试；不生效就看 `WCX/脚本插件/自动回复/log.txt`。

---

## 4. 回调方法一览表

脚本里**不需要注册**，只要在 `main.java` 顶层**定义同名方法**即可（BeanShell 顶层方法会进入全局命名空间，Runtime 直接
`eval("onHandleMsg(__hchat_msg_info);")` 这样调用）。

| 回调函数 | 参数 | 触发时机 | 返回值 |
| --- | --- | --- | --- |
| `onLoad()` | 无 | 插件加载成功后（开关已开、进程匹配、脚本编译完成） | 忽略 |
| `onUnload()` | 无 | 插件被关闭 / 重载 / 模块卸载前 | 忽略 |
| `openSettings()` | 无 | 在插件管理页点击该插件的「设置」入口（**必须定义了这个函数，入口才会出现**） | 忽略 |
| `onHandleMsg(Object msg)` | `ScriptMessageBean` | 每条新消息（含自己发出、群消息、系统消息）。**运行在后台线程**，Runtime 内部有消息去重窗口 | 忽略 |
| `onClickSendBtn(String text)` | 输入框文本 | 用户点击聊天发送按钮、消息发出前 | `boolean`，**返回 true 表示拦截这次发送** |
| `onLongClickSendBtn(String text)` | 输入框文本 | 用户长按聊天发送按钮 | `boolean`，同上 |
| `onImageDownload(Object msg, String imagePath, String talker, String senderWxid)` | 消息对象、落地图片路径、会话 ID、发送者 | 收到图片消息并自动下载完成后 | 忽略 |
| `onVideoDownload(Object msg, String videoPath, String talker, String senderWxid)` | 消息对象、视频路径、会话 ID、发送者 | 收到视频消息并自动下载完成后 | 忽略 |
| `onFinderMediaDownload(Object msg, String mediaPath, String talker, String senderWxid)` | 消息对象、媒体路径、会话 ID、发送者 | 收到视频号媒体并下载完成后 | 忽略 |
| `onMemberChange(String type, String groupWxid, String userWxid, String userName)` | 变动类型、群 ID、成员 wxid、成员群昵称 | 群成员发生变动（进群 / 退群）。`type` 取值 **`join`** 或 **`left`** | 忽略 |
| `onNewFriend(String wxid, String ticket, int scene)` | 申请人 wxid、验证 ticket、来源场景值 | 收到好友申请 | 忽略 |
| `onProtobufPacket(Object packet)` | 收包对象 | 微信收到 protobuf 包 | 忽略 |

### 4.1 关键机制：回调是「文本扫描」出来的

Runtime 判断一个插件有没有某回调，**先对 `main.java` 源文本做正则扫描**：

- 出现 `onHandleMsg(` 这样的字面量调用写法，或
- 出现 `useCallback("onHandleMsg", "方法名")`，或
- 出现 `useOnHandleMsg("方法名")`，

才会认为该插件注册了这个回调（也只有这时才会去挂对应的 Hook，否则完全零开销）。
所以：

- 用**别名函数**时必须显式声明一次，例如：

```java
void myHandler(Object msg) {
    // 真正的处理逻辑
}

// 告诉 Runtime：onHandleMsg 实际由 myHandler 承担
useOnHandleMsg("myHandler");
```

- 反过来，如果你在注释或字符串里写了 `onHandleMsg(`，也会被当成声明（可能白挂一次 Hook，无害但不干净）。
- 加载完成后，Runtime 还会以**解释器命名空间里的方法表**为准再校验一次，方法真的不存在时不会报错刷屏。

### 4.2 回调的线程模型（重要）

| 回调 | 执行线程 |
| --- | --- |
| `onHandleMsg` | 后台分发线程（消息队列容量 128，塞满会丢事件并打日志） |
| `onImageDownload` / `onVideoDownload` / `onFinderMediaDownload` | 后台线程（队列容量 32，同一消息 10 分钟内去重） |
| `onMemberChange` / `onNewFriend` | 后台线程 |
| `onClickSendBtn` / `onLongClickSendBtn` | 微信 UI 调用栈（一般就是主线程），**回调耗时 ≥ 50 ms 会被打慢日志，务必轻量** |
| `onLoad` / `onUnload` / `openSettings` | 加载线程 / 调用线程（非主线程） |

结论：**不要在回调里直接操作 UI**。需要 Toast / 对话框 / Activity 时，用 `wa.delay(0L, runnable)` 切回主线程
（主进程下 `wa.delay` 走主线程 `Handler`）。

---

## 5. `wa` 对象 API 一览

格式：`Java 调用写法` → 返回类型；说明。
全部方法都来自 `ScriptWaBridge` 的公开 `fun`，共 **141 个（含重载）**（另有 1 个仅内部使用的 `bindPluginLog`，脚本中不可用也未收录），
参数类型按 Kotlin 可空签名转写为 Java 习惯写法。

### 5.1 账号与上下文（6）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `wa.getLoginWxid()` | `String` | 当前登录的微信 wxid |
| `wa.getLoginAlias()` | `String` | 当前登录的微信号（alias） |
| `wa.getTargetTalker()` | `String` | 当前聊天界面正在和谁聊（会话 ID） |
| `wa.getTopActivity()` | `Activity` | 当前前台 Activity |
| `wa.getDatabaseApi()` | `Object` | 微信数据库 API（进阶） |
| `wa.getOfficialList()` | `List<Object>` | 公众号联系人列表（微信内部对象，字段需反射） |

### 5.2 消息发送（37）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `wa.sendText(talker, content)` | `boolean` | 发文本。群聊内容里写 `[AtWx=wxid]` 会自动转成 @，`notify@all` 表示 @所有人 |
| `wa.sendText(talker, content, callback)` | `void` | 异步发文本，回调在线程池里执行（成功 `0L`、失败 `null`） |
| `wa.sendQuoteMsg(talker, msgId, content)` | `boolean` | 引用某条消息回复 |
| `wa.sendQuoteMsg(talker, content, msgId)` | `boolean` | 同上，参数顺序变体 |
| `wa.sendImage(talker, path)` | `boolean` | 发图片（会压缩） |
| `wa.sendImage(talker, path, appId)` | `boolean` | 同上，指定 appId |
| `wa.sendOriginalImage(talker, path)` | `boolean` | 发原图 |
| `wa.sendVoice(talker, path)` | `boolean` | 发语音 |
| `wa.sendVoice(talker, path, durationSeconds)` | `boolean` | 发语音并指定时长（秒） |
| `wa.sendVideo(talker, path)` | `boolean` | 发视频 |
| `wa.sendEmoji(talker, path)` | `boolean` | 发自定义表情 |
| `wa.sendFile(talker, path)` | `boolean` | 发文件 |
| `wa.sendFile(talker, path, title)` | `boolean` | 发文件并指定显示名 |
| `wa.sendLocation(talker, poiName, label, x, y, scale)` | `boolean` | 发位置（经纬度是字符串） |
| `wa.sendLocation(talker, jsonObj)` | `boolean` | 发位置（JSONObject 形式） |
| `wa.sendXmlMsg(talker, content)` | `boolean` | 发原始 XML 消息（进阶层出不穷的玩法） |
| `wa.sendPat(talker, pattedUser)` | `boolean` | 拍一拍 |
| `wa.sendShareCard(talker, wxid)` | `boolean` | 发名片 |
| `wa.sendAppBrandMsg(talker, title, pagePath, ghName)` | `boolean` | 发小程序卡片 |
| `wa.sendMediaMsg(talker, mediaMessage, appId)` | `boolean` | 发送已有媒体消息对象 |
| `wa.sendFavorite(talker, localId)` | `boolean` | 转发收藏（long 型 localId） |
| `wa.sendFavorite(talker, localId)` | `boolean` | 转发收藏（String 型 localId） |
| `wa.shareText(talker, text, appId)` | `boolean` | 以「分享」形态发文本 |
| `wa.shareFile(talker, title, filePath, appId)` | `boolean` | 以「分享」形态发文件 |
| `wa.shareWebpage(talker, title, description, webpageUrl, thumbData, appId)` | `boolean` | 分享网页链接卡 |
| `wa.shareVideo(talker, title, description, videoUrl, thumbData, appId)` | `boolean` | 分享视频卡 |
| `wa.shareMusic(talker, title, description, musicUrl, musicDataUrl, thumbData, appId)` | `boolean` | 分享音乐卡 |
| `wa.shareMusicVideo(talker, title, description, musicUrl, musicDataUrl, singerName, duration, songLyric, thumbData, appId)` | `boolean` | 分享音乐视频卡 |
| `wa.shareMiniProgram(talker, title, description, userName, path, thumbData, appId)` | `boolean` | 分享任意小程序 |
| `wa.revokeMsg(msgId)` | `boolean` | 撤回消息 |
| `wa.insertSystemMsg(talker, content, createTime)` | `long` | 本地插入一条系统消息，返回新 msgId |
| `wa.queryHistoryMsg(talker, startTime, count)` | `List<MsgInfoBean>` | 查历史消息（startTime 毫秒时间戳），见第 6 节 |
| `wa.getUnreadCount(talker)` | `int` | 某会话未读数 |
| `wa.getAllUnreadCount()` | `int` | 全部未读数 |
| `wa.clearUnread(talker)` | `boolean` | 清某会话未读 |
| `wa.clearAllUnread()` | `boolean` | 清全部未读 |
| `wa.deleteConversation(talker)` | `boolean` | 删除会话 |

> `thumbData` 参数是 `byte[]`（缩略图原始字节），传 `null` 表示不带缩略图。

### 5.3 联系人 / 好友（15）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `wa.getFriendList()` | `List<FriendInfo>` | 好友对象列表（`getWxid()/getNickname()/getRemarkName()/getDisplayName()/getGender()/getProvince()/getCity()/getRegion()/getAvatarUrl()/getType()` 等） |
| `wa.getFriendListInfo()` | `List<Map>` | 好友列表转 Map，key：`wxid` `nickname` `remarkName` `displayName` `customWxId` `gender` `province` `city` `region` `avatarUrl` `avatarBackupUrl` `type` |
| `wa.getFriendName(friendWxid)` | `String` | 好友显示名（备注优先） |
| `wa.getFriendName(friendWxid, roomId)` | `String` | 同上，指定群上下文（取群昵称） |
| `wa.getFriendNickName(friendWxid)` | `String` | 好友昵称 |
| `wa.getFriendRemarkName(friendWxid)` | `String` | 好友备注 |
| `wa.getFriendDisplayName(friendWxid, roomId)` | `String` | 群内显示名（群昵称 > 昵称） |
| `wa.getFriendGender(friendWxid)` | `int` | 性别（微信原始值，1 男 2 女） |
| `wa.getFriendProvince(friendWxid)` | `String` | 省 |
| `wa.getFriendCity(friendWxid)` | `String` | 市 |
| `wa.getFriendRegion(friendWxid)` | `String` | 地区拼接串 |
| `wa.getAvatarUrl(username)` | `String` | 大头像 URL |
| `wa.getAvatarUrl(username, isBigHeadImg)` | `String` | 指定大小头像 URL |
| `wa.verifyUser(wxid, ticket, scene)` | `boolean` | 通过好友申请（ticket 来自 `onNewFriend`） |
| `wa.verifyUser(wxid, ticket, scene, privacy)` | `boolean` | 同上，带隐私位 |

### 5.4 群与群成员（20）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `wa.getGroupList()` | `List<GroupInfo>` | 群对象列表（`getRoomId()/getName()/getRemarkName()/getDisplayName()/getOwner()/getMemberList()/getMemberCount()/getRawDisplayNames()`） |
| `wa.getGroupListInfo()` | `List<Map>` | 群列表转 Map，key：`roomId` `name` `nickname` `remarkName` `displayName` `owner` `memberCount` `memberList` `rawDisplayNames` |
| `wa.getGroupMemberList(groupWxid)` | `List<String>` | 群成员 wxid 列表 |
| `wa.getGroupMemberListInfo(groupWxid)` | `List<Map>` | 群成员 Map 列表，key：`wxid` `displayName` `groupNick` `groupNickName` `rawGroupNickName` `nickname` `remarkName` `customWxId` `gender` `province` `city` `region` `avatarUrl` |
| `wa.getGroupMemberCount(groupWxid)` | `int` | 群成员数 |
| `wa.getGroupName(groupWxid)` | `String` | 群名称 |
| `wa.getChatroomName(chatroomId)` | `String` | 同 `getGroupName` |
| `wa.getGroupRemarkName(groupWxid)` | `String` | 群备注 |
| `wa.getGroupMemberName(groupWxid, memberWxid)` | `String` | 成员群内显示名 |
| `wa.getGroupNickName(groupWxid, memberWxid)` | `String` | 成员群昵称 |
| `wa.getGroupMemberGender(groupWxid, memberWxid)` | `int` | 成员性别 |
| `wa.getGroupMemberProvince(groupWxid, memberWxid)` | `String` | 成员省 |
| `wa.getGroupMemberCity(groupWxid, memberWxid)` | `String` | 成员市 |
| `wa.getGroupMemberRegion(groupWxid, memberWxid)` | `String` | 成员地区 |
| `wa.addChatroomMember(chatroomId, addMember)` | `boolean` | 直接拉人进群（不需对方同意） |
| `wa.addChatroomMember(chatroomId, addMemberList)` | `boolean` | 批量拉人 |
| `wa.inviteChatroomMember(chatroomId, inviteMember)` | `boolean` | 邀请进群（需对方同意） |
| `wa.inviteChatroomMember(chatroomId, inviteMemberList)` | `boolean` | 批量邀请 |
| `wa.delChatroomMember(chatroomId, delMember)` | `boolean` | 踢人 |
| `wa.delChatroomMember(chatroomId, delMemberList)` | `boolean` | 批量踢人 |

> 关于「改群昵称」：当前 `ScriptWaBridge` **没有提供**修改群内昵称/群名的封装方法，本文不编造。
> 需要该能力只能走 `apis` / `findClass` + `invokeMethod` 反射调用微信内部方法，属于进阶且易随版本失效的用法。

### 5.5 标签（7）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `wa.getContactLabelList()` | `List<ContactLabelBean>` | 标签对象列表 |
| `wa.getContactLabelListInfo()` | `List<Map>` | 标签转 Map，key：`labelId` `id` `labelName` `name` `userNameList` `usernameList` `contactList` |
| `wa.getContactByLabelId(labelId)` | `List<String>` | 某标签下的 wxid 列表 |
| `wa.getContactByLabelName(labelName)` | `List<String>` | 按标签名取 wxid 列表 |
| `wa.addContactLabel(labelName)` | `String` | 新建标签，返回新标签 ID |
| `wa.modifyContactLabelList(username, labelName)` | `boolean` | 给好友打标签（单个） |
| `wa.modifyContactLabelList(username, labelNames)` | `boolean` | 给好友打标签（多个，注意是覆盖语义） |

### 5.6 朋友圈（33）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `wa.getSnsPostList()` | `List<Object>` | 拉取朋友圈列表（默认 50 条） |
| `wa.getSnsPostList(limit)` | `List<Object>` | 指定条数 |
| `wa.getSnsPostList(userName, limit)` | `List<Object>` | 指定某人 + 条数 |
| `wa.getSnsPost(snsId)` | `Object` | 取单条朋友圈 |
| `wa.publishSnsPost(prepared)` | `boolean` | 发布朋友圈（`prepared` 来自 `prepareSnsPostMedia`） |
| `wa.refreshSnsTimeline()` | `boolean` | 刷新朋友圈时间线 |
| `wa.uploadText(content)` | `boolean` | 发纯文字朋友圈 |
| `wa.uploadText(content, sdkId, sdkAppName)` | `boolean` | 同上，指定来源标识 |
| `wa.uploadText(jsonObj)` | `boolean` | 同上，JSONObject 形式 |
| `wa.uploadTextAndPicList(content, picPath)` | `boolean` | 发图文朋友圈（单图） |
| `wa.uploadTextAndPicList(content, picPath, sdkId, sdkAppName)` | `boolean` | 同上，指定来源 |
| `wa.uploadTextAndPicList(content, picPathList)` | `boolean` | 发图文朋友圈（多图） |
| `wa.uploadTextAndPicList(content, picPathList, sdkId, sdkAppName)` | `boolean` | 同上，指定来源 |
| `wa.uploadTextAndPicList(jsonObj)` | `boolean` | JSONObject 形式 |
| `wa.uploadVideo(videoPath)` | `boolean` | 发视频朋友圈 |
| `wa.uploadVideo(jsonObj)` | `boolean` | JSONObject 形式 |
| `wa.uploadTextAndVideo(content, videoPath)` | `boolean` | 文字 + 视频 |
| `wa.uploadTextAndVideo(content, videoPath, sdkId, sdkAppName)` | `boolean` | 同上，指定来源 |
| `wa.uploadTextAndVideo(jsonObj)` | `boolean` | JSONObject 形式 |
| `wa.uploadLivePhoto(livePhotoPath)` | `boolean` | 发实况照片 |
| `wa.uploadLivePhoto(imagePath, videoPath)` | `boolean` | 实况照片（图 + 视频分离路径） |
| `wa.uploadLivePhoto(jsonObj)` | `boolean` | JSONObject 形式 |
| `wa.uploadLivePhotoList(livePhotoList)` | `boolean` | 多条实况照片 |
| `wa.uploadLivePhotoList(jsonObj)` | `boolean` | JSONObject 形式 |
| `wa.uploadTextAndLivePhoto(content, livePhotoPath)` | `boolean` | 文字 + 实况照片 |
| `wa.uploadTextAndLivePhoto(content, livePhotoPath, sdkId, sdkAppName)` | `boolean` | 同上，指定来源 |
| `wa.uploadTextAndLivePhoto(content, imagePath, videoPath)` | `boolean` | 文字 + 图 + 视频 |
| `wa.uploadTextAndLivePhoto(content, imagePath, videoPath, sdkId, sdkAppName)` | `boolean` | 同上，指定来源 |
| `wa.uploadTextAndLivePhoto(jsonObj)` | `boolean` | JSONObject 形式 |
| `wa.uploadTextAndLivePhotoList(content, livePhotoList)` | `boolean` | 文字 + 多条实况 |
| `wa.uploadTextAndLivePhotoList(content, livePhotoList, sdkId, sdkAppName)` | `boolean` | 同上，指定来源 |
| `wa.uploadTextAndLivePhotoList(jsonObj)` | `boolean` | JSONObject 形式 |
| `wa.uploadDeviceStep(step)` | `boolean` | 上传微信运动步数 |

### 5.7 收藏（2）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `wa.getFavoriteList(limit)` | `List<Map>` | 收藏列表，key：`localId` `id` `type` `typeLabel` `title` `summary` `rawTitle` `rawSummary` `totalSizeBytes` `updateTimeMillis` `tags` |
| `wa.getFavorite(localId)` | `Map` | 单条收藏详情（同上 key 结构） |

### 5.8 工具：延迟 / 通知 / 时长（3）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `wa.delay(millis, runnable)` | `void` | 延迟执行。主进程投递到**主线程** `Handler`；单插件待执行上限 128，全局 512 槽，超限丢弃并打日志 |
| `wa.notify(title, text)` | `void` | 发系统通知（走微信的通知通道） |
| `wa.getDuration(filePath)` | `long` | 取音视频文件时长（毫秒），silk 语音也能识别 |

### 5.9 网络（10）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `wa.get(url, headerMap, callback)` | `void` | 异步 GET（默认超时 30s），回调收到响应体字符串，失败为 `null` |
| `wa.get(url, headerMap, timeoutSeconds, callback)` | `void` | 同上，自定义超时 |
| `wa.post(url, paramMap, headerMap, callback)` | `void` | 异步 POST，`paramMap` 按表单或 JSON 提交（依 `Content-Type`） |
| `wa.post(url, paramMap, headerMap, timeoutSeconds, callback)` | `void` | 同上，自定义超时 |
| `wa.download(url, path, headerMap, callback)` | `void` | 下载文件到 `path`，回调收到 `File`（失败 `null`） |
| `wa.download(url, path, headerMap, timeoutSeconds, callback)` | `void` | 同上，自定义超时 |
| `wa.downloadImage(url, callback)` | `void` | 下载网络图片到缓存，回调 `File` |
| `wa.downloadImage(url, fileName, callback)` | `void` | 下载并指定文件名 |
| `wa.downloadImages(urlList, callback)` | `void` | 批量下载图片，回调 `List<File>` |
| `wa.downloadImages(urlList, prefix, callback)` | `void` | 批量下载并指定文件名前缀 |

> 网络回调都在**后台线程池**里执行（该插件独立线程池：2 线程 + 128 队列），可以直接调 `wa.sendText`，
> 但 UI 操作请用 `wa.delay(0L, ...)` 切主线程。

### 5.10 微信媒体文件下载（8）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `wa.downloadImg(md5, cdnUrl, aesKey, savePath)` | `void` | 按 CDN 参数下载微信图片（同步阻塞式提交） |
| `wa.downloadImg(md5, cdnUrl, aesKey, savePath, callback)` | `void` | 同上，带 `PluginCallBack.DownloadCallback` 回调 |
| `wa.downloadImg(imageMsg, savePath)` | `void` | 用消息里的图片对象下载 |
| `wa.downloadImg(imageMsg, savePath, callback)` | `void` | 同上，带回调 |
| `wa.downloadVideo(md5, cdnUrl, aesKey, savePath, callback)` | `void` | 按 CDN 参数下载微信视频 |
| `wa.downloadVideo(videoMessage, savePath, callback)` | `void` | 用消息里的视频对象下载（最常用） |
| `wa.downloadFinderMedia(finderFeedOrMessage, savePath, callback)` | `void` | 下载视频号媒体 |
| `wa.downloadFinderMedia(finderFeedOrMessage, mediaIndex, savePath, callback)` | `void` | 下载视频号第 N 个媒体 |

回调接口（`PluginCallBack.DownloadCallback`）：`onSuccess(File file)`、`onError(Exception e)`、`onProgress(int progress)`（默认空实现）；
`PluginCallBack.HttpCallback`：`onSuccess(int statusCode, String response)`、`onError(Exception e)`。

### 5.11 菜单 / Toast / 对话框（走 `bridge`，但脚本已封装成全局函数）

| 调用 | 返回 | 说明 |
| --- | --- | --- |
| `registerMessageMenu(title, Consumer)` | `Object` | 注册「长按聊天消息」菜单项，回调参数是消息对象；返回句柄 |
| `registerMessageMenu(title, iconPath, Consumer)` | `Object` | 带图标（`iconPath` 可为插件目录内的相对路径） |
| `registerMessageMenu(title, iconPath, front, Consumer)` | `Object` | `front=true` 置顶 |
| `registerPlusMenu(title, Consumer)` | `Object` | 注册聊天输入栏「+」菜单项，回调参数是当前 Activity |
| `registerPlusMenu(title, iconPath, Consumer)` / `registerPlusMenu(title, iconPath, front, Consumer)` | `Object` | 带图标 / 置顶 |
| `removeMenu(handle)` | `void` | 移除菜单项（一般在 `onUnload` 调） |
| `toast(Object)` | `void` | 弹 Toast（自动带插件名前缀） |
| `log(Object)` | `void` | 写 `log.txt` + Xposed 日志 |
| `showModuleDialog(title, message[, position])` | `boolean` | 只读提示对话框 |
| `showModuleConfirmDialog(title, message[, position], Consumer)` | `boolean` | 确认对话框，回调 `Boolean` |
| `showModuleInputDialog(title, summary, initialValue, placeholder[, position], Consumer)` | `boolean` | 输入对话框，回调 `String` |
| `showModuleChoiceDialog(title, summary, List choices[, position], Consumer)` | `boolean` | 单选，回调 `Integer` 索引 |
| `showModuleMultiChoiceDialog(title, summary, List choices, Set initialSelected[, position], Consumer)` | `boolean` | 多选，回调 `Set<Integer>` |

---

## 6. `MsgInfoBean` 字段表

`onHandleMsg` 拿到的对象是 `ScriptMessageBean`，它 **继承自 `MsgInfoBean`**，
所以下面所有字段都能直接 `msg.字段名` 读（BeanShell 里字段是 public 的）。

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `xml` | `String` | 消息原始 XML（图片/文件/引用/小程序等类型的关键信息都在这里） |
| `sender` | `String` | 实际发送者 wxid（群消息是群成员，私聊等于 talker） |
| `senderId` | `String` | 同 `sender` |
| `sendTalker` | `String` | 同 `sender` |
| `talker` | `String` | 会话 ID（好友 wxid，或 `xxx@chatroom`） |
| `talkerId` | `String` | 同 `talker` |
| `content` | `String` | 消息文本内容（非文本消息是 XML 或描述串） |
| `text` | `String` | 同 `content` |
| `msgId` | `long` | 本地消息 ID（撤回、引用回复要用它） |
| `msgType` | `String` | 消息类型（字符串形式的数字，`1` 文本、`3` 图片、`34` 语音、`43`/`62` 视频、`47` 表情、`48` 位置、`49` app 消息…） |
| `type` | `String` | 同 `msgType` |
| `createTime` | `long` | 消息时间戳（**秒**） |
| `msgSvrId` | `long` | 服务端消息 ID |
| `msgSource` | `String` | 消息来源串（群消息里的 `msgsource`） |
| `selfWxId` | `String` | 收消息时的登录账号 wxid |
| `source` | `String` | 数据来源标识（如 `message_db`） |
| `kind` | `String` | 消息种类标识 |
| `nativeUrl` | `String` | 原生 URL（媒体类消息可达） |

### 6.1 `ScriptMessageBean` 提供的辅助方法

比读字段更省事，推荐优先用这些：

| 分类 | 方法 | 说明 |
| --- | --- | --- |
| 基础取值 | `getContent()` `getText()` `getTalker()` `getTalkerId()` `getSender()` `getSendTalker()` `getSenderId()` `getMsgId()` `getMsgType()` `getType()` `getCreateTime()` `getCreateTimeSeconds()` `getMsgSvrId()` `getMsgSource()` `getSelfWxId()` `getXml()` `getSource()` `getKind()` `getNativeUrl()` | 与字段一一对应，`getCreateTimeSeconds()` 返回秒 |
| 结构化 | `getAtUserList()` `getImageMsg()` `getVideoMsg()` `getQuoteMsg()` `getFileMsg()` `getTransferMsg()` `getPatMsg()` `getMessage()` `getStoredMessage()` | 取被 @ 的 wxid 列表、各类子消息对象、底层原始消息 |
| 方向/场景 | `isSend()` `isSelf()` `isGroupChat()` `isOpenIM()` `isOfficialAccount()` | 谁发的、是否群聊 |
| 类型判断 | `isText()` `isImage()` `isVoice()` `isVideo()` `isAppMsg()` `isApp()` `isEmoji()` `isLocation()` `isSystem()` `isRedPacket()` `isRedBag()` `isTransfer()` `isQuote()` `isFile()` `isLink()` `isMusic()` `isNote()` `isShareCard()` `isVoip()` `isVoipVoice()` `isVoipVideo()` `isVideoNumberVideo()` `isPat()` `isRecalled()` `isAnnounceAll()` `isNotifyAll()` | 布尔判断，最常用 |
| @ 判断 | `isAtMe()` | 这条群消息是否 @ 了我 |

`MsgInfoBean.ImageMsg`（`getImageMsg()` 的返回类型）字段：
`md5` `bigImgUrl` `midImgUrl` `thumbUrl` `key` `bigLength` `midLength` `thumbLength`，
以及便捷方法 `getCdnUrl()` `getAesKey()`（`aesKey` 就是 `key`）。

`FriendInfo` 主要 getter：`getWxid()/getWxId()/getUserName()/getUsername()`、`getNickname()/getNickName()`、
`getRemark()/getRemarkName()`、`getName()/getDisplayName()`、`getAlias()`、`getAvatarUrl()`、`getAvatarBackupUrl()`、
`getEncryptedUsername()`、`getProvince()`、`getCity()`、`getRegion()`、`getGender()/getSex()`、`getType()`、`isGroup()`、`isOfficialAccount()`。

`GroupInfo` 主要 getter：`getRoomId()/getChatroomId()/getWxid()`、`getUserName()`、`getName()/getNickname()/getNickName()`、
`getRemark()/getRemarkName()`、`getDisplayName()`、`getOwner()`、`getMemberList()`、`getMemberCount()/memberCount()`、`getRawDisplayNames()`。

---

## 7. 常见坑

### 7.1 线程

- **收消息回调不在主线程**：`onHandleMsg`、`onImageDownload`、`onVideoDownload`、`onFinderMediaDownload`、
  `onMemberChange`、`onNewFriend` 都在后台线程执行（消息分发队列容量 128、媒体下载队列 32，塞满会丢事件）。
- **发送/查询类 API 自身不做线程检查**，在回调线程里直接调用 `wa.sendText(...)` 是正常用法。
- **UI 必须切主线程**：`toast`、对话框、`getTopActivity()` 操作界面时，用：

```java
wa.delay(0L, new Runnable() {
    public void run() {
        toast("这是一条主线程 Toast");
    }
});
```

- `onClickSendBtn` / `onLongClickSendBtn` 在微信发送流程里同步执行，**耗时 ≥ 50 ms 就会打慢日志**，别在里面发网络请求。
- 延迟任务有配额：单插件 128 个待执行任务、全局 512 槽，超限**静默丢弃**并打日志。`onUnload` 后所有待执行任务自动取消。

### 7.2 异常谁捕获

- 所有回调外层都是 `try/catch`：异常被 Runtime 捕获 → 写 `log.txt` + Xposed 日志（`[Hchat:Script] ... 回调失败`），
  **不会**让微信崩溃，但该回调本次执行中断（后续代码不跑）。
- `onLoad` 抛异常 = 插件加载失败，`log.txt` 里会有 `ERROR 插件加载失败` + 异常类型和信息。
- 发送类方法内部大量用 `runCatching` 兜底，参数不合法或底层失败时返回 `false` 而不是抛异常；但**还是建议自己判返回值**。
- 回调不存在（比如你写了 `useOnHandleMsg("myHandler")` 但方法名拼错）属于「未定义函数」类错误，会被识别并**静默跳过**，不刷日志。

### 7.3 插件不生效怎么排查

按顺序排查，命中率从高到低：

1. **开关**：模块设置 → 脚本插件，全局总开关默认关（`DEFAULT_ENABLE=false`），每个插件开关也默认关（`DEFAULT_PLUGIN_ENABLE=false`）。
2. **文件名**：必须是 `main.java`（大小写敏感）。放成 `Main.java`、`main.js` 一律不加载。
3. **目录层级**：必须是 `WCX/脚本插件/<插件目录>/main.java`，不要多套一层，也不要直接放 `WCX/脚本插件/main.java`。
4. **`process` 配错**：`info.prop` 里 `process` 写了非法值 → 插件被拒绝加载，`log.txt` 有记录。只想在主进程跑就删掉这行或写 `main`。
5. **回调没被识别**：函数名写错（`onHandleMessage`）、参数个数不对、或者只写在了字符串/注释里。检查 `main.java` 里是否真的出现 `onHandleMsg(`。
6. **看 `log.txt`**：加载失败、回调异常、延迟队列满、下载失败都会写这里。
7. **看 WCX 日志**：过滤 `[Hchat:Script]` 前缀（Xposed/模块日志页）。
8. **看插件管理页**：插件是否出现在列表里（说明目录/`main.java` 被识别）、名称/作者/版本是否显示正确（说明 `info.prop` 解析正常）、是否有「设置」入口（说明 `openSettings()` 被识别）。
9. **改完文件不用重启**：保存 `main.java` 后会自动重载（防抖 500 ms）。如果改的是 `info.prop`，只刷新列表不自动重载，需要手动重载插件或重启微信。
10. **确认微信版本**：`wa` 的大部分能力依赖 WCX 的 DexKit 适配结果，首次启动需要等适配完成（`DexReady`）后插件才会被加载。

### 7.4 Release 构建、签名与类名混淆

- release 默认开启 R8（`isMinifyEnabled = true`，除非用 `-PdisableMinify` 构建）。
- `proguard-rules.pro` 里为了脚本子系统专门加了 keep 规则：
  `-keep class bsh.**`、`-keep class me.hd.wauxv.**`、`-keep class h.Hchat.**`、
  `-keep class me.hd.wauxv.plugin.api.callback.**`、`-keep class me.hd.wauxv.data.bean.**`、
  `-keep class org.luckypray.dexkit.DexKitBridge`、`-keep class me.yun.silk.**`。
  **所以脚本里 `import h.Hchat.hooks.items.script.ScriptWaBridge;`、`import me.hd.wauxv.data.bean.MsgInfoBean;` 这类写法在 release 上是安全的。**
- 但除此之外**不要 import 完全限定名去碰非 keep 的类**：一旦某个类被 R8 重命名/裁剪，脚本会抛
  `Class: Xxx not found in namespace`，表现为**所有插件都加载失败**（这是这个子系统最典型的翻车方式）。
  优先使用 Runtime 预置的全局对象与内置函数，它们已经替你 import 好了。
- **微信自身的类名/方法签名永远不要写死**。微信每个版本都会改名，写死等于下个版本必挂。
  需要深入时用 `findClass(name)` + `firstMethod/invokeMethod` / `hookBefore(handle)`，或走 `apis`。
- **签名**：debug/release 必须使用同一套签名才能覆盖安装（release 找不到固定 keystore 时不签名，CI 会做签名校验兜底）。
  签名不一致时只能卸载重装，会导致微信数据丢失 —— 调试脚本时务必确认装的是同一签名的包。
- 插件目录里如果打包了 dex/so：`loadDex(path)` / `loadSo(path)` 只支持 ARM64 微信进程，且 dex/so 会被复制到缓存目录并校验摘要。

---

## 8. 进阶示例

### 8.1 定时任务：每 30 分钟给文件传输助手发一条心跳

利用 `wa.delay` + 递归重新调度（`onUnload` 时会自动取消，无需手工清理）：

```java
long INTERVAL_MS = 30L * 60L * 1000L;

void onLoad() {
    log("心跳插件已加载");
    tick();                       // 立即执行第一次
}

void tick() {
    wa.delay(INTERVAL_MS, new Runnable() {
        public void run() {
            String now = new java.text.SimpleDateFormat("HH:mm:ss")
                    .format(new java.util.Date());
            wa.sendText("filehelper", "心跳 @" + now + "，账号 " + wa.getLoginWxid());
            tick();               // 排下一次
        }
    });
}

void onUnload() {
    log("心跳插件已卸载");
}
```

> 注意事项：这是**单链递归**，同一时刻只有 1 个待执行任务，不会撞上 128 的配额上限；
> 若你并发排多个定时器，请自己控制任务数量。

### 8.2 关键词监控：命中关键词就推送提醒

把要监控的词写在插件自己的配置里（`config.prop`，用 `getString` / `putString` 读写），
命中后通知自己并把原消息转发到指定会话：

```java
String[] KEYWORDS = new String[] { "故障", "报警", "宕机" };

void onLoad() {
    // 首次运行时写入默认配置（已存在则返回已有值）
    String target = getString("notify_talker", "filehelper");
    log("监控目标会话：" + target);
}

void onHandleMsg(Object msg) {
    if (msg.isSend()) {
        return;
    }
    if (!msg.isText()) {
        return;
    }

    String text = msg.getContent();
    if (text == null) {
        return;
    }

    for (int i = 0; i < KEYWORDS.length; i++) {
        if (text.indexOf(KEYWORDS[i]) >= 0) {
            String talker = msg.getTalker();
            String sender = msg.getSender();
            String where = msg.isGroupChat() ? wa.getGroupName(talker) : "私聊";
            String alert = "[关键词:" + KEYWORDS[i] + "] " + where +
                    " / " + wa.getFriendName(sender) + " 说：" + text;

            wa.notify("关键词提醒", alert);
            wa.sendText(getString("notify_talker", "filehelper"), alert);
            log(alert);
            return;
        }
    }
}
```

### 8.3 群成员变动：进群发欢迎、退群发通知

```java
void onMemberChange(String type, String groupWxid, String userWxid, String userName) {
    String groupName = wa.getGroupName(groupWxid);
    if (groupName == null || groupName.length() == 0) {
        groupName = groupWxid;
    }

    if ("join".equals(type)) {
        // userName 是成员的群昵称，可能为空，兜底用好友名
        String name = (userName == null || userName.length() == 0)
                ? wa.getFriendName(userWxid)
                : userName;
        wa.sendText(groupWxid, "[AtWx=" + userWxid + "] 欢迎新成员「" + name + "」加入 " + groupName + "！");
    } else if ("left".equals(type)) {
        wa.sendText(groupWxid, "成员 " + userName + " 已退出本群。");
    }
}

void onNewFriend(String wxid, String ticket, int scene) {
    log("收到好友申请: " + wxid + " scene=" + scene);
    toast("收到新的好友申请: " + wa.getFriendName(wxid));
    // 自动通过（谨慎使用）：
    // wa.verifyUser(wxid, ticket, scene);
}
```

> `type` 只有 `join` / `left` 两种取值，用 `"join".equals(type)` 而不是 `==`。
> 进群事件既可能来自群成员快照 diff，也可能来自入群系统消息解析，Runtime 已做去重。

### 8.4 微信菜单注入：长按消息菜单 + 输入栏「+」菜单

```java
Object messageMenu;
Object plusMenu;

void onLoad() {
    // 1) 长按聊天消息的菜单项：回调参数是消息对象
    messageMenu = registerMessageMenu("复制发送者并引用回复", new java.util.function.Consumer() {
        public void accept(Object m) {
            String sender = m.getSender();
            String talker = m.getTalker();
            String quote = "[AtWx=" + sender + "] ";
            if (m.isGroupChat()) {
                wa.sendQuoteMsg(talker, m.getMsgId(), quote + "已收到你的消息");
            } else {
                wa.sendText(talker, "已收到你的消息");
            }
            toast("发送者: " + sender);
        }
    });

    // 2) 聊天输入栏「+」菜单项：回调参数是当前 Activity
    plusMenu = registerPlusMenu("发一条自我介绍", "icon.png", new java.util.function.Consumer() {
        public void accept(Object activity) {
            String talker = wa.getTargetTalker();
            if (talker == null || talker.length() == 0) {
                toast("请先打开一个聊天窗口");
                return;
            }
            wa.sendText(talker, "你好，我是 " + wa.getLoginAlias());
        }
    });

    log("菜单已注册");
}

void onUnload() {
    removeMenu(messageMenu);
    removeMenu(plusMenu);
}
```

> 图标 `icon.png` 是插件目录内的相对路径（也可传绝对路径），文件不存在时菜单仍会注册、只是没图标。
> 菜单句柄务必在 `onUnload` 里 `removeMenu`，否则重载后会残留重复菜单项。

### 8.5 附：一个更完整的功能骨架

```java
void onLoad() {
    log("加载完成，模块版本 " + moduleVer + "，微信 " + hostVerName);
    // 插件首次运行初始化
    if (getString("inited", "").length() == 0) {
        putString("inited", "1");
        putString("notify_talker", "filehelper");
    }
}

void openSettings() {
    showModuleInputDialog("设置", "提醒发送到哪个会话", getString("notify_talker", "filehelper"),
            "wxid 或 filehelper", new java.util.function.Consumer() {
        public void accept(Object value) {
            putString("notify_talker", String.valueOf(value));
            toast("已保存: " + value);
        }
    });
}

void onHandleMsg(Object msg) {
    // 业务逻辑
}

void onUnload() {
    log("已卸载");
}
```

---

## 附：本文对应源码位置

| 内容 | 文件 |
| --- | --- |
| `wa` 对象全部 API | `app/src/main/java/h/Hchat/hooks/items/script/ScriptWaBridge.kt` |
| Toast / 对话框 / 菜单 / 配置 / 反射 / Hook | `ScriptPluginBridge.kt` |
| 插件加载、`info.prop` 解析、全局变量与内置函数（prelude） | `ScriptPluginRuntime.kt` |
| 消息回调对象与其辅助方法 | `ScriptMessageBean.kt` / `me/hd/wauxv/data/bean/MsgInfoBean.java` |
| 各回调的触发点与参数 | `ScriptMessageHook.kt`、`ScriptSendButtonHook.kt`、`ScriptMemberChangeHook.kt`、`ScriptNewFriendHook.kt` |
| 下载回调接口 | `me/hd/wauxv/plugin/api/callback/PluginCallBack.java` |
