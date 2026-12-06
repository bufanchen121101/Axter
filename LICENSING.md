# 许可说明 / Licensing

Axter（原 AxManagerD）是**完全开源**项目：原创代码整体适用
**GNU General Public License v3.0（GPL-3.0）**，许可原文见根目录 [`LICENSE`](LICENSE)。

GPL-3.0 是 OSI 认可的开源许可：可以自由使用、研究、修改、分发（含商业使用），
但**分发衍生作品时必须同样以 GPL-3.0 开源**，并提供对应的完整源代码。

## 1. 本项目原创代码

- 许可：**GNU GPL-3.0**（`LICENSE`，逐字节照录官方版本，MD5 `1ebbd3e34237af26da5dc08a4e440464`）
- 版权：Copyright (c) 2026 bufanchen121101
- 分发要求（GPL-3.0 §4–§6）：
  - 随附本许可全文与版权声明；
  - 修改过的文件需标注修改；
  - 以二进制形式分发时，须同时提供对应的完整源代码（同一渠道提供或书面承诺提供）。

## 2. 第三方组件

第三方依赖（AndroidX、Kotlin、OkHttp、Shizuku、Dhizuku 等）保留各自许可，
其授权不因本项目采用 GPL-3.0 而改变。GPL-3.0 与这些许可（Apache-2.0、MIT 等）
兼容，可以合法地与之组合分发。

当前树**不包含** LSPatch 的源码或二进制（相关集成已于 1.4.0 移除）。
从 `v1.3.1` 及更早的 tag 取代码时，其中的 LSPatch 派生部分适用 GPL-3.0，
与本项目当前许可一致。

| 路径（仅历史版本存在） | 来源 | 许可 |
| --- | --- | --- |
| `lspatch-core/`、`manager/src/main/java/org/lsposed/lspatch/`、`manager/src/main/aidl/org/lsposed/lspatch/` | [LSPatch](https://github.com/LSPosed/LSPatch) 及其派生代码 | GNU GPL-3.0 |
| `manager/src/main/assets/lspatch.jar`、`manager/src/main/assets/lspatch/` | LSPatch 预编译产物 | GNU GPL-3.0 |
| `lspatch-core/libs/apkzlib-fork.jar`、`pxb.android.*`、`com.wind.meditor.*` | 各自上游项目 | 保留原有许可（Apache-2.0 等），见文件头部声明 |

## 3. 模块（Modules）

运行在本框架上的模块由各自作者授权，与本仓库许可无关；
若模块包含或静态链接了本项目代码，则该模块整体须遵循 GPL-3.0。

## 4. 免责声明

本项目仅供学习与研究使用，请遵守当地法律法规，使用者自行承担一切风险。
GPL-3.0 §15、§16 已明确：本软件不提供任何担保。

---

## English summary

Axter (formerly AxManagerD) is **fully open source**. The original code is
licensed under the **GNU General Public License v3.0 (GPL-3.0)**; the full text
is in [`LICENSE`](LICENSE).

You may use, study, modify and redistribute it, including commercially, but any
distributed derivative work must also be licensed under GPL-3.0 and ship the
corresponding complete source code (GPL-3.0 §4–§6).

Third-party components keep their own licenses (Apache-2.0, MIT, etc.), which are
compatible with GPL-3.0. The current tree ships no LSPatch code or binaries;
older tags (`v1.3.1` and earlier) did, and those parts are GPL-3.0 as well.

Modules running on this framework are licensed by their own authors. If a module
contains or links this project's code, the module as a whole must be GPL-3.0.
