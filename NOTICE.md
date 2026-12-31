# 授权与第三方组件

除另有声明的内容外，ForgeFlow MES 社区版的代码与配套文档采用 [MIT 许可证](LICENSE)。在软件副本或其实质性部分中，请保留相应的版权声明和许可声明。

## 上游代码与第三方组件

- 后端和旧版前端包含 ktg 的代码。请保留[后端原始 MIT 声明](backend/LICENSE)和[旧版前端原始 MIT 声明](legacy-web/LICENSE)中的版权与许可信息。
- 旧版管理端随附的 PDF.js 保留 Mozilla Foundation 版权声明，适用 [Apache License 2.0](legacy-web/public/pdf/LICENSE-APACHE-2.0.txt)。字符映射表和字体另有声明，见 [CMaps](legacy-web/public/pdf/web/cmaps/LICENSE)、[Foxit](legacy-web/public/pdf/web/standard_fonts/LICENSE_FOXIT) 和 [Liberation](legacy-web/public/pdf/web/standard_fonts/LICENSE_LIBERATION)。
- [旧版排产时间轴](legacy-web/src/views/mes/pro/schedule/ganttx.vue)由项目使用 Vue 和 CSS 实现，适用根目录的 MIT 许可证。
- 旧版排班日历使用 [lunar-javascript](https://github.com/6tail/lunar-javascript) 1.8.2（MIT，Copyright © 2018 6tail）。交付打包后的网页时请保留[该包的许可声明](legacy-web/public/LICENSE-lunar-javascript.txt)。
- [UReport 报表适配](backend/forgeflow-admin/src/main/resources/META-INF/NOTICE-Report-JDBC.txt)包含基于 Bstek UReport 2.2.9 修改的文件，保留 [Apache 2.0 许可证](backend/forgeflow-admin/src/main/resources/META-INF/LICENSE-UReport.txt)及变更说明。报表字体使用 [Noto Sans SC，SIL OFL 1.1](backend/forgeflow-mes/src/main/resources/reports/fonts/OFL-NotoSansSC.txt)。
- 其他第三方库、报表字体和图标按各自的许可条款使用。分发构建产物时，请一并提供适用的第三方声明。

## 商用与交付

仓库提供源码、依赖清单和构建脚本。自行部署与向客户交付 JAR、网页资源包、运行环境或容器镜像时，涉及的组件和义务可能不同。下表列出需要单独核对的部分。

| 组件 | 交付时注意 |
| --- | --- |
| [Valkey](https://valkey.io/topics/introduction/) | 缓存服务使用 BSD 许可的 Valkey。再分发时保留所需的版权、许可条件与免责声明。 |
| [MySQL Community Server](https://www.mysql.com/about/legal/licensing/oem/) | Compose 单独拉取 MySQL 8.0.44，仓库不包含数据库二进制。若随商业产品交付数据库或其镜像，先核对 GPL 义务或另行取得适用授权。 |
| [MariaDB Connector/J](https://mariadb.com/docs/connectors/mariadb-connector-j/about-mariadb-connector-j) 和 [OpenPDF](https://github.com/LibrePDF/OpenPDF) | JDBC 驱动适用 LGPL 2.1 或更高版本。OpenPDF 1.3.45 可按 MPL 2.0 或 LGPL 2.1 使用。对应源码地址见[后端声明](backend/forgeflow-admin/src/main/resources/META-INF/NOTICE-Report-JDBC.txt)。分发时按所选条款提供许可文本及所需的对应源码，并满足适用的库替换或重新链接要求。 |
| [旧版打印插件](https://github.com/CcSimple/vue-plugin-hiprint#开源使用说明) | `vue-plugin-hiprint` 0.0.60 的包装层为 MIT。内含的 jQuery Hiprint 2.5.4 由 www.hinnn.com 持有版权，可按 LGPL 或商业许可使用。使用 LGPL 时，交付网页包需保留声明、提供适用的源码和重新构建或替换该库的途径。外接打印客户端需另核授权。 |
| [uni-app](https://dcloud.io/license/uni-app.html) | H5 和微信小程序使用框架的开源包。DCloud 的闭源运行时、原生 App 打包服务和第三方平台服务另有条款。 |
| [OpenCV Python](https://github.com/opencv/opencv-python#licensing) | 可选识别工具使用 headless 版本。若交付预编译 wheel 或整套 Python 环境，须核对实际包含的 FFmpeg 等第三方库及其许可声明。 |

向客户交付前，请按构建版本和目标平台核对最终文件清单。尤其要检查前端打包合并的脚本、JAR 内的依赖、容器基础镜像及操作系统软件包。此处列出的上游链接方便查阅，不能替代需要随产品提供的声明、许可文本或源码。

## 提交贡献

提交贡献时，请仅使用有权公开的代码、合成数据和演示图片，保留适用的第三方声明。请勿提交企业订单、客户图稿、个人资料或运行凭据。
