# ForgeFlow MES

**ForgeFlow MES 是一套面向离散制造车间的生产执行系统。** 计划员可以把带图稿的 Excel 订单导入系统，车间员工用手机扫码报工，质检员记录返工与放行结果。管理人员按一张工单的流水号，就能查到它走过哪些工序、目前由谁处理、还有多少件待交付。

项目采用 Java、Spring Boot 和 MyBatis，提供 Vue 3 管理端、移动网页与微信小程序。使用 Docker Compose 即可在本机启动服务，另有 6 张模拟工单用于试用。

[启动独立环境](#启动独立环境) · [试用和验证](#试用和验证) · [结构与技术栈](#结构与技术栈) · [数据安全](SECURITY.md) · [授权说明](NOTICE.md)

ForgeFlow MES 社区版采用 [MIT 许可证](LICENSE)，允许商用、修改和再分发。分发时请保留版权和许可声明。第三方组件的适用条款见[授权说明](NOTICE.md)。

> 本地试用请仅使用模拟数据。

![生产订单工作台，展示 6 张模拟工单的流水号、工序、数量和交期](docs/images/orders.png)

## 一张订单如何走完车间

| 谁在使用 | 可以做什么 |
| --- | --- |
| 订单员 | 手动建单或批量导入 Excel，读取内嵌图稿，核对重复订单和续单来源 |
| 生产计划员 | 根据材料、工艺和印刷需求匹配路线模板，核对有歧义的工艺描述 |
| 车间员工 | 扫码查单、分批报工、上传工序照片，记录跨工序交接 |
| 质检员 | 核对到货和合格数量，追踪不合格品的返工、复检与放行 |
| 包装与仓库人员 | 分箱、核对数量、登记出货，按工单追溯批次 |
| 生产主管 | 从看板查看进度与异常，按部门和岗位管理操作权限 |

### 自动选路示例

两张工单都使用铜材和烤漆工艺，一张要求丝印，另一张注明「无需印刷」。系统会为前者匹配带印刷的路线，为后者跳过印刷环节。如果同一张单同时写着「丝印」和「无需印刷」，系统会保留冲突，交给计划员核对。

可查看 [网页端匹配逻辑](web/src/route-model.js)、[Excel 导入逻辑](scripts/order_import/current.py) 和 [选路测试](scripts/order_import/test_routing.py)，了解不同材料与工艺组合如何影响后续工序。

## 启动独立环境

准备 Git、PowerShell 7 和 Docker Compose v2。Docker Desktop 使用 Linux 容器，首次构建需要从公共依赖源下载镜像、Maven 和 npm 软件包。启动前请确认 Docker 使用本机引擎。

在 PowerShell 中获取项目并启动测试环境。已有本地源码时，直接在项目根目录执行最后两条命令。

```powershell
git clone https://github.com/nx2004-d/forgeflow-mes.git
Set-Location forgeflow-mes
./scripts/local.ps1 start -Environment test
./scripts/local.ps1 smoke -Environment test
```

打开 <http://127.0.0.1:49082>。管理员用户名为 `admin`。初次运行自动生成随机口令，保存在本机忽略文件 `.env.test` 的 `LOCAL_ADMIN_PASSWORD` 项中。请妥善保管此文件，不要将整份配置发给其他人。

| 模式 | 网页端口 | 接口端口 | MySQL 库名 | Compose 项目 |
| --- | --- | --- | --- | --- |
| test | 49082 | 49080 | forgeflow_test | forgeflow-collab-test |
| dev | 48082 | 48080 | forgeflow_dev | forgeflow-collab-dev |

两种环境分别使用独立卷和随机凭据，默认只监听本机。MySQL 和 Valkey 不对宿主机发布端口。开发环境把命令中的 `test` 换成 `dev`，配置保存到 `.env.dev`。若 Docker 提示地址池耗尽，请向本机管理员申请未占用的子网，不要清理其他项目的网络或卷。

从旧版升级时，先备份数据库、运行文件和本机配置，再重新构建。缓存服务沿用 Compose 服务名 `redis`，改用 Valkey 和独立的 `valkey` 卷。旧 `redis` 卷保留，缓存和登录会话不迁移，首次升级后需重新登录。请勿将旧缓存卷直接挂到新服务。数据库仍使用 MySQL，自定义 JDBC 地址请参照 [Compose 配置](compose.yaml) 为 MariaDB Connector/J 启用 `permitMysqlScheme=true`。报表统一使用 Noto Sans SC，已有模板请复核换行和分页。

## 试用和验证

新库初始化时只有基础数据。可选的演示脚本在空业务库生成 6 张虚构工单，写入前检查本地 Docker 项目、卷归属和数据状态。请在首次创建工单之前导入。

```powershell
./scripts/seed-samples.ps1 -Environment test
./scripts/seed-samples.ps1 -Environment test -VerifyOnly
./scripts/local.ps1 status -Environment test
```

进入「订单管理 → 生产订单」，找到模拟工单 `990005`，打开详情查看印刷任务。还可以比较进行中的工单与已关单记录，查看各自的工序和数量。部分模拟记录没有图片。

工作结束时用 `./scripts/local.ps1 stop -Environment test` 停止本项目服务，数据卷会保留。再次启动仍使用原口令。不要用新建的配置覆盖已有数据库的配置文件。

## 结构与技术栈

| 目录 | 用途 |
| --- | --- |
| backend | JDK 8、Maven、Spring Boot、MyBatis。包含 admin、common、framework、system、quartz、generator、mes、print 八个模块 |
| backend/sql | MySQL 空库定义、基础种子、版本台账及增量迁移 |
| web | Vue 3、Vite、Element Plus 主工作台及移动网页 |
| legacy-web | 旧版 Vue 管理端，保留打印设计、基础维护等页面 |
| miniapp | uni-app、H5 与微信小程序 |
| scripts/order_import | Excel 订单与内嵌图稿解析、批量导入、日常开单模板及校验 |
| tools/recognition | 本地图片索引、图号检索与匹配工具 |
| infra | MySQL、Valkey、Java、Nginx 容器配置及可选本机网关 |

## 工艺路线和业务数据

保留材料、工艺与印刷需求驱动的自动选路，包含 8 个基础模板及可选工序。支持显式工序、模板扩展和工艺顺序，信息不完整时进入核对流程。印刷人员由使用者填写或由本机人员配置提供。自定义字典使用合成示例，不含客户清单。

可通过下列命令生成一份空白 Excel 日常开单模板。按需安装 Python 依赖，目录和文件请留在仓库之外。测试导入要求普通授权岗位账号和隔离测试端口，禁止连接业务库。

```sh
python -m pip install -r scripts/order_import/requirements.txt
python -m scripts.order_import.daily template --sheet Orders --output ../sample-orders.xlsx
python -m scripts.order_import.daily scan --help
```

知识资料、训练权重和外部识别服务不随源码提供。知识目录为空时不读取任何资料。若在本机使用自备的合成材料，需配置 `forgeflow.recognition.knowledge-dir` 和允许读取的工作表 `forgeflow.recognition.knowledge-sheets`。外部模型还需要单独的模型与密钥文件配置。未获许可时不要传送资料。

## 单独构建

在对应子目录执行下表命令，各前端模块使用独立的依赖锁。后端单元测试在没有专用数据库及文件目录时会跳过部分集成用例。

| 目录 | 环境和命令 |
| --- | --- |
| backend | JDK 8 和 Maven 3.9，运行 `mvn -B -ntp test`，打包运行 `mvn -pl forgeflow-admin -am package` |
| web | Node.js 22.12 或更新，依次运行 `npm ci`、`npm test`、`npm run build:prod` |
| legacy-web | 参照本目录 .nvmrc，依次运行 `npm ci --legacy-peer-deps`、`node tests/schedule.cjs`、`node tests/calendar.cjs`、`npm run build:prod`。使用较新 Node 时旧工具链可能需要在单次构建环境设置 NODE_OPTIONS=--openssl-legacy-provider |
| miniapp | Node.js 22，运行 `pnpm install --frozen-lockfile`、`pnpm test`、`pnpm build:h5`、`pnpm build:mp-weixin` |

微信 AppID 保持空白，开发者需自行配置项目身份和合法服务域名。扫码根地址默认使用不可解析的演示域名。真机扫码前需要为独立部署配置可信的 HTTPS 服务和 `FORGEFLOW_FLOW_SCAN_BASE_URL`。

## 数据库升级

容器按空库种子的基线核对迁移文件和校验值，后续升级只能追加迁移。已执行的脚本缺失、校验值改变、上次执行中断都会阻止自动继续。遇到问题请先保留数据卷和配置，核对迁移台账及实际表结构，切勿直接把失败记录改为成功。社区版只支持自身初始化的独立数据库，不要接入其他系统的数据卷。
