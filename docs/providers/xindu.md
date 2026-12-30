# Xindu

Choose **Xindu** during setup or under **Agent → AI provider**. Existing profiles
keep their current provider. Xindu is available for DeepSeek Harness and Claude Code.

1. Tap **Get a Xindu API key** to open [Xindu](https://xindu.xyz). Use a key issued for Xindu.
2. In setup, paste the key and tap **Find available models**. On the Agent screen, save
   the key under **Credentials**, then tap **Discover models**. The app requests
   `GET https://xindu.xyz/v1/models` with your key. Access depends on your account.
3. Select a model. If the catalog is unavailable, enter an exact model ID or choose
   an example on the Agent screen. Verify that the model supports the tools you need.
4. **Continue** during setup and **Test connection** on the Agent screen send a
   small inference request that may be billed. The Xindu preset skips automatic
   connection tests at startup and after saving.

The API root is fixed at `https://xindu.xyz/v1`. DeepSeek Harness uses Responses
for `gpt-6.3-astra` and Chat Completions for other models, including
`claude-opus-5-6` and `gemini-4-argon`. The Claude Code adapter only uses Chat
Completions. Choose a model that supports that endpoint when using Claude Code.

## 中文

在首次设置或 **代理 → AI 提供商** 中选择 **Xindu**。点击 **获取 Xindu API 密钥**
打开 [Xindu](https://xindu.xyz)。首次设置时粘贴密钥并查找可用模型。已有配置可在
凭据区保存 Xindu 专用密钥，再手动发现模型。若列表无法加载，可输入准确的模型 ID。
示例模型的可用性和工具调用支持取决于账号及模型。

首次设置时点击继续，或在代理页点击测试连接，都会发送一次可能计费的推理请求。
Xindu 不在启动或保存后自动测试。DeepSeek Harness 使用 Responses 调用
`gpt-6.3-astra`，其他模型使用 Chat Completions。Claude Code 适配器仅支持
Chat Completions，请选择兼容该接口的模型。
