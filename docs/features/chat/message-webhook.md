# 消息推送

> 把收到的消息以 JSON POST 到自建 Webhook

## 类别

聊天

## 类型

可开关 & 可点击

## 描述

用于接入自己的机器人、工单系统或消息归档服务。只出站，不修改任何微信行为。

## 设置项

| 设置项 | 说明 |
| --- | --- |
| 启用 | 总开关 |
| Webhook 地址 | 需以 http 开头 |
| 关键词 | 留空推送全部，否则只推送命中的消息 |
| 包含群消息 | 是否推送群消息 |
| 包含自己发送 | 是否推送自己发出的消息 |

## 请求格式

`Content-Type: application/json`，字段：`talker` `isGroup` `sender` `type` `content` `createTime` `timestamp`。

超时 8 秒，失败只记日志、不重试。
