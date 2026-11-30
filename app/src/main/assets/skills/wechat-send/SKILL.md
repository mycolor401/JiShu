# 微信发消息

## 用途
在微信里给指定联系人发送一条消息。

## 步骤
1. `sh` 执行 `am start -n com.tencent.mm/.ui.LauncherUI`（或 `ui_action` open_app com.tencent.mm）。
2. 等待 2 秒（`sh`: `sleep 2`），然后 `ui_dump` 看屏幕。
3. 点「通讯录」：`ui_action` click_text 通讯录。
4. 滚动查找联系人：`ui_dump`，若未出现则 `ui_action` swipe(x=540,y=1600,x2=540,y2=800) 后重试。
5. 点联系人 → 点「发消息」→ `ui_action` input(text="要发的内容")。
6. 点「发送」，再 `ui_dump` 确认消息气泡出现。

## 注意
- 发送属于不可撤销动作，执行前必须先向用户确认内容。
- 微信版本差异大，控件文本可能是「发消息」或「聊天」，找不到就 dump 后按实际文本点。
